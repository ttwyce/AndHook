package com.andhook.app.core.frida

import android.content.res.AssetManager
import com.andhook.app.core.CoreException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Script file name rules (DESIGN §3.4): flat names only, `.js` suffix, no path traversal. */
object ScriptNames {
    const val GENERATED = "__generated__.js"
    const val MAX_LEN = 64

    private val SAFE = Regex("^[A-Za-z0-9_][A-Za-z0-9._-]{0,58}\\.js$")
    private val PKG = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")

    /** Turns arbitrary user input ("my script", "a/b.js") into a safe file name. */
    fun normalize(raw: String): String {
        var n = raw.trim().replace('\\', '/').substringAfterLast('/')
        n = n.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_')
        if (n.isEmpty()) n = "script"
        if (!n.endsWith(".js")) n += ".js"
        if (n.length > MAX_LEN) n = n.take(MAX_LEN - 3) + ".js"
        if (!SAFE.matches(n)) n = "script.js"
        return n
    }

    fun valid(name: String): Boolean =
        name != GENERATED && name.length <= MAX_LEN && SAFE.matches(name)

    fun validPkg(pkg: String): Boolean = PKG.matches(pkg)
}

/** Built-in script templates (DESIGN §3.4). */
object ScriptTemplates {
    data class Template(val id: String, val title: String, val description: String, val code: String) {
        fun toMap(): Map<String, Any?> = mapOf(
            "id" to id, "title" to title, "description" to description, "code" to code,
        )
    }

    private val SSL_PINNING = """
// SSL Pinning 绕过（OkHttp CertificatePinner / Conscrypt TrustManagerImpl）
// 依赖 prelude 提供的全局 Java（frida-java-bridge）
Java.perform(function () {
  try {
    var CertificatePinner = Java.use('okhttp3.CertificatePinner');
    CertificatePinner.check.overload('java.lang.String', 'java.util.List').implementation = function (host, list) {
      console.log('[SSL] CertificatePinner.check bypassed: ' + host);
      return;
    };
  } catch (e) {
    console.log('[SSL] okhttp3.CertificatePinner unavailable: ' + e);
  }

  try {
    var TrustManagerImpl = Java.use('com.android.org.conscrypt.TrustManagerImpl');
    TrustManagerImpl.verifyChain.implementation = function (untrustedChain, trustAnchorChain, host, clientAuth, ocspData, tlsSctData) {
      console.log('[SSL] TrustManagerImpl.verifyChain bypassed: ' + host);
      return untrustedChain;
    };
  } catch (e) {
    console.log('[SSL] TrustManagerImpl unavailable: ' + e);
  }
});
""".trimStart()

    private val JAVA_HOOK = """
// Java Hook 示例：打印参数、调用原方法并记录结果
Java.perform(function () {
  var Target = Java.use('com.example.app.TargetClass');

  // 按参数签名指定重载；无参写 overload()
  Target.someMethod.overload('java.lang.String').implementation = function (arg) {
    console.log('[hook] someMethod called with ' + arg);
    var result = this.someMethod(arg);
    send({
      type: 'HOOK_RESULT',
      className: 'com.example.app.TargetClass',
      methodName: 'someMethod',
      params: [String(arg)],
      result: String(result)
    });
    return result;
  };
});
""".trimStart()

    private val NATIVE_HOOK = """
// Native Hook 示例：拦截 libc 的 strcmp 并记录参数/返回值
Java.perform(function () {
  var addr = Module.findGlobalExportByName('strcmp');
  if (addr === null) {
    console.log('strcmp not found');
    return;
  }
  Interceptor.attach(addr, {
    onEnter: function (args) {
      this.a = args[0].readCString();
      this.b = args[1].readCString();
    },
    onLeave: function (retval) {
      send({
        type: 'LOG',
        subType: 'native',
        className: 'libc.so',
        methodName: 'strcmp',
        params: [this.a, this.b],
        result: retval.toInt32()
      });
    }
  });
});
""".trimStart()

    private val EMPTY = """
// 空脚本：验证脚本仓库与加载链路
Java.perform(function () {
  console.log('AndHook script loaded');
});
""".trimStart()

    val ALL: List<Template> = listOf(
        Template("ssl-pinning", "SSL Pinning 绕过", "绕过 OkHttp CertificatePinner 与 Conscrypt TrustManagerImpl 的证书校验", SSL_PINNING),
        Template("java-hook", "Java Hook 示例", "按签名 Hook 一个 Java 方法，打印参数并回传结果记录", JAVA_HOOK),
        Template("native-hook", "Native Hook 示例", "Interceptor.attach 拦截 libc strcmp 并记录参数", NATIVE_HOOK),
        Template("empty", "空脚本", "只打印一行日志的最小脚本", EMPTY),
    )

    fun byId(id: String): Template? = ALL.firstOrNull { it.id == id }
}

/**
 * File-backed Frida script repository (DESIGN §3.4):
 *   filesDir/scripts/<pkg>/<name>.js
 *   filesDir/scripts/index.json   -> { "<pkg>": ["enabled.js", ...] }
 */
class ScriptManager(filesDir: File, private val assets: AssetManager? = null) {
    private val root = File(filesDir, "scripts")
    private val indexPath = File(root, "index.json")
    private val lock = Any()

    @Volatile
    private var preludeCache: String? = null

    data class ScriptFile(
        val name: String,
        val size: Long,
        val updatedAt: Long,
        val enabled: Boolean,
        val generated: Boolean = false,
    )

    data class Bundle(val name: String, val source: String)

    init {
        root.mkdirs()
    }

    // ---- index --------------------------------------------------------------

    private fun loadIndex(): JSONObject = runCatching {
        if (indexPath.exists()) JSONObject(indexPath.readText()) else JSONObject()
    }.getOrDefault(JSONObject())

    private fun saveIndex(index: JSONObject) {
        root.mkdirs()
        val tmp = File(root, "index.json.tmp")
        tmp.writeText(index.toString(2))
        if (!tmp.renameTo(indexPath)) {
            indexPath.writeText(index.toString(2))
            tmp.delete()
        }
    }

    private fun enabledSet(index: JSONObject, pkg: String): LinkedHashSet<String> {
        val out = LinkedHashSet<String>()
        val arr = index.optJSONArray(pkg) ?: return out
        for (i in 0 until arr.length()) {
            val n = arr.optString(i)
            if (ScriptNames.valid(n)) out.add(n)
        }
        return out
    }

    private fun putEnabled(index: JSONObject, pkg: String, names: Set<String>) {
        val arr = JSONArray()
        names.sorted().forEach { arr.put(it) }
        index.put(pkg, arr)
    }

    private fun dirOf(pkg: String): File {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        return File(root, pkg)
    }

    // ---- CRUD ---------------------------------------------------------------

    @Synchronized
    fun list(pkg: String): List<ScriptFile> {
        val dir = dirOf(pkg)
        val index = loadIndex()
        val enabled = enabledSet(index, pkg)
        val files = dir.listFiles { f -> f.isFile && ScriptNames.valid(f.name) } ?: return emptyList()
        return files.map { f ->
            ScriptFile(name = f.name, size = f.length(), updatedAt = f.lastModified(), enabled = f.name in enabled)
        }.sortedBy { it.name }
    }

    @Synchronized
    fun read(pkg: String, name: String): String? {
        if (!ScriptNames.valid(name)) return null
        val f = File(dirOf(pkg), name)
        return if (f.isFile) f.readText() else null
    }

    @Synchronized
    fun exists(pkg: String, name: String): Boolean =
        ScriptNames.valid(name) && File(dirOf(pkg), name).isFile

    @Synchronized
    fun save(pkg: String, rawName: String, code: String, enabled: Boolean? = null): ScriptFile {
        val dir = dirOf(pkg)
        dir.mkdirs()
        val name = ScriptNames.normalize(rawName)
        val f = File(dir, name)
        val existedBefore = f.exists()
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(code)
        if (!tmp.renameTo(f)) {
            f.writeText(code)
            tmp.delete()
        }
        val index = loadIndex()
        val set = enabledSet(index, pkg)
        val finalEnabled = when {
            enabled != null -> enabled
            !existedBefore -> true
            else -> name in set
        }
        if (finalEnabled) set.add(name) else set.remove(name)
        putEnabled(index, pkg, set)
        saveIndex(index)
        return ScriptFile(name = name, size = f.length(), updatedAt = f.lastModified(), enabled = finalEnabled)
    }

    @Synchronized
    fun rename(pkg: String, oldName: String, newRawName: String): ScriptFile {
        if (!ScriptNames.valid(oldName)) throw CoreException("INVALID_NAME", "invalid script name: $oldName")
        val dir = dirOf(pkg)
        val src = File(dir, oldName)
        if (!src.isFile) throw CoreException("SCRIPT_NOT_FOUND", "script not found: $oldName")
        val newName = ScriptNames.normalize(newRawName)
        if (newName == oldName) {
            val set = enabledSet(loadIndex(), pkg)
            return ScriptFile(newName, src.length(), src.lastModified(), newName in set)
        }
        val dst = File(dir, newName)
        if (dst.exists()) throw CoreException("SCRIPT_EXISTS", "script already exists: $newName")
        if (!src.renameTo(dst)) throw CoreException("RENAME_FAILED", "cannot rename $oldName -> $newName")
        val index = loadIndex()
        val set = enabledSet(index, pkg)
        val wasEnabled = set.remove(oldName)
        if (wasEnabled) set.add(newName)
        putEnabled(index, pkg, set)
        saveIndex(index)
        return ScriptFile(newName, dst.length(), dst.lastModified(), newName in set)
    }

    @Synchronized
    fun delete(pkg: String, name: String): Boolean {
        if (!ScriptNames.valid(name)) return false
        val dir = dirOf(pkg)
        val f = File(dir, name)
        val removed = f.delete()
        val index = loadIndex()
        val set = enabledSet(index, pkg)
        if (set.remove(name)) {
            putEnabled(index, pkg, set)
            saveIndex(index)
        }
        return removed
    }

    @Synchronized
    fun setEnabled(pkg: String, name: String, enabled: Boolean): Boolean {
        if (!ScriptNames.valid(name)) return false
        val f = File(dirOf(pkg), name)
        if (!f.isFile) return false
        val index = loadIndex()
        val set = enabledSet(index, pkg)
        if (enabled) set.add(name) else set.remove(name)
        putEnabled(index, pkg, set)
        saveIndex(index)
        return true
    }

    @Synchronized
    fun enabledNames(pkg: String): List<String> {
        val dir = dirOf(pkg)
        return enabledSet(loadIndex(), pkg).filter { ScriptNames.valid(it) && File(dir, it).isFile }
    }

    // ---- bundles ------------------------------------------------------------

    /** frida-java-bridge prelude (assets/prelude/java_bridge.js) used to restore global `Java` on Frida 17. */
    fun prelude(): String {
        preludeCache?.let { return it }
        val text = runCatching {
            assets?.open("prelude/java_bridge.js")?.bufferedReader()?.use { it.readText() } ?: ""
        }.getOrDefault("")
        preludeCache = text
        return text
    }

    /** Prepends the Java bridge prelude (when present) plus a one-line readiness probe. */
    fun compose(prelude: String, code: String): String {
        if (prelude.isEmpty()) return code
        return prelude + "\n;\n" + PRELUDE_PROBE + "\n;\n" + code
    }

    /** Enabled user scripts, each prefixed with the prelude when [preludeEnabled]. */
    @Synchronized
    fun bundles(pkg: String, preludeEnabled: Boolean): List<Bundle> {
        val dir = dirOf(pkg)
        val prelude = if (preludeEnabled) prelude() else ""
        return enabledNames(pkg).mapNotNull { name ->
            val f = File(dir, name)
            if (!f.isFile) return@mapNotNull null
            val code = runCatching { f.readText() }.getOrNull() ?: return@mapNotNull null
            Bundle(name, compose(prelude, code))
        }
    }

    companion object {
        /** Emits a diagnostic line so exported logs show whether the Java bridge actually initialized. */
        const val PRELUDE_PROBE: String =
            "try { send({ type: '__AH_READY', stage: 'prelude', ok: typeof Java !== 'undefined', detail: (typeof Java !== 'undefined' ? 'Java bridge ready' : 'Java bridge unavailable') }); } catch (e) {}"
    }

    fun templates(): List<ScriptTemplates.Template> = ScriptTemplates.ALL
}