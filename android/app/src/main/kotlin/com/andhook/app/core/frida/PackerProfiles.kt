package com.andhook.app.core.frida

import android.content.Context
import com.andhook.app.core.hook.DexParser
import java.io.File
import java.util.zip.ZipFile

/**
 * Packer ("加固壳") profiles used to classify DEX dump jobs. Only the Bangcle
 * profile (libDexHelper / libSecShell, including the enterprise edition) has an
 * enhanced scan strategy in this version; the other profiles provide feature
 * detection and a labelled generic baseline that can be tuned independently.
 */
object PackerProfiles {
    const val AUTO = "auto"
    const val BANGCLE = "bangcle"
    const val QIHOO = "360"
    const val TENCENT = "tencent"
    const val IJIMAI = "ijiami"
    const val NAGA = "naga"
    const val SELF = "self"

    data class Profile(
        val id: String,
        val label: String,
        val description: String,
        val tip: String,
        val enhanced: Boolean,
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "id" to id,
            "label" to label,
            "description" to description,
            "tip" to tip,
            "enhanced" to enhanced,
        )
    }

    data class Detection(
        val packer: String,
        val label: String,
        val evidence: List<String>,
        val confidence: Int,
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "packer" to packer,
            "label" to label,
            "evidence" to evidence,
            "confidence" to confidence,
        )
    }

    data class DexAnalysis(
        val shell: Boolean,
        val shellClasses: Int,
        val stubMethods: Int,
    )

    val ALL: List<Profile> = listOf(
        Profile(
            AUTO, "自动识别",
            "根据 APK 内的壳库 / Manifest 特征自动选择脱壳策略；未识别时按自研/通用模式扫描。",
            "安装新版后先确认分类结果；识别为梆梆时请先点遍目标页面再脱壳。",
            false,
        ),
        Profile(
            BANGCLE, "梆梆",
            "梆梆专版（含企业版 libDexHelper）：优先匿名、memfd、dex 缓存与数据目录内存；支持被抹掉魔数/版本号的 DEX 头修复、疑似壳 DEX 标记和方法抽取检测。",
            "梆梆企业版业务 DEX 多为懒加载：先把目标应用各页面点一遍再脱壳；若结果提示“方法未还原”，说明存在抽取/NOP，仅靠内存 dump 无法还原被抽走的字节码。",
            true,
        ),
        Profile(
            QIHOO, "360加固",
            "360 加固基础策略：通用内存扫描 + 深度头修复（360 专属增强将在后续版本加入）。",
            "可先点遍目标页面，让业务 DEX 完成解密加载后再脱壳。",
            false,
        ),
        Profile(
            TENCENT, "腾讯乐固",
            "腾讯乐固基础策略：通用内存扫描 + 深度头修复（乐固专属增强将在后续版本加入）。",
            "部分乐固版本会动态修改方法体，内存 DEX 可能不完整；可先点遍目标页面。",
            false,
        ),
        Profile(
            IJIMAI, "爱加密",
            "爱加密基础策略：通用内存扫描 + 深度头修复（爱加密专属增强将在后续版本加入）。",
            "可先点遍目标页面，让业务 DEX 完成解密加载后再脱壳。",
            false,
        ),
        Profile(
            NAGA, "娜迦",
            "娜迦基础策略：通用内存扫描 + 深度头修复（娜迦专属增强将在后续版本加入）。",
            "可先点遍目标页面，让业务 DEX 完成解密加载后再脱壳。",
            false,
        ),
        Profile(
            SELF, "自研/其他",
            "未识别或自研壳通用策略：全内存标准扫描 + 深度头修复。",
            "若结果不完整，可先点遍目标页面再重试，并导出软件内日志查看统计。",
            false,
        ),
    )

    private val PROFILE_MAP = ALL.associateBy { it.id }

    private val LIB_RULES: List<Triple<String, String, List<String>>> = listOf(
        Triple(BANGCLE, "梆梆加固企业版", listOf("libdexhelper.so", "libdexhelper-x86.so")),
        Triple(BANGCLE, "梆梆加固", listOf("libsecshell.so", "libsecexe.so", "libsecmain.so", "libsecpreload.so", "bangcle_classes.jar")),
        Triple(QIHOO, "360加固", listOf("libprotectclass.so")),
        Triple(TENCENT, "腾讯乐固", listOf("libshell.so", "libshella.so", "libshellx.so", "libtup.so", "mix.dex", "mixz.dex")),
        Triple(TENCENT, "腾讯御安全", listOf("libtosprotection.armeabi.so", "libtosprotection.armeabi-v7a.so", "libtosprotection.x86.so")),
        Triple(IJIMAI, "爱加密", listOf("libexecmain.so", "ijiami.dat", "ijiami.ajm")),
        Triple(NAGA, "娜迦", listOf("libchaosvmp.so", "libddog.so", "libfdog.so", "libedog.so")),
    )

    private val MANIFEST_RULES: List<Triple<String, String, List<String>>> = listOf(
        Triple(BANGCLE, "梆梆加固企业版", listOf("com.secneo.apkwrapper")),
        Triple(TENCENT, "腾讯乐固", listOf("com.tencent.stubshell", "txappentry")),
        Triple(QIHOO, "360加固", listOf("com.qihoo.util", "stubapp")),
        Triple(IJIMAI, "爱加密", listOf("s.h.e.l.l.")),
        Triple(NAGA, "娜迦", listOf("com.nagaprotect")),
    )

    private val SHELL_PREFIXES: Map<String, List<String>> = mapOf(
        BANGCLE to listOf("com.secneo.", "com.bangcle.", "cn.bangcle.", "com.bangcle"),
        QIHOO to listOf("com.qihoo.util.", "com.qihoo.protect.", "com.qihoo.legu."),
        TENCENT to listOf("com.tencent.stubshell.", "com.tencent.shell."),
        IJIMAI to listOf("s.h.e.l.l."),
        NAGA to listOf("com.naga.", "com.nagaprotect."),
    )

    fun profile(id: String): Profile = PROFILE_MAP[id] ?: PROFILE_MAP[AUTO]!!

    fun resolveId(requested: String, detected: Detection?): String {
        val r = requested.trim().lowercase()
        if (r.isNotEmpty() && r != AUTO && PROFILE_MAP.containsKey(r)) return r
        return detected?.packer ?: SELF
    }

    fun labelFor(id: String, detected: Detection? = null): String {
        if (id == AUTO) return "自动识别"
        if (detected != null && detected.packer == id) return detected.label
        return profile(id).label
    }

    fun installedApks(context: Context, pkg: String): List<File> {
        return runCatching {
            val info = context.packageManager.getApplicationInfo(pkg, 0)
            val paths = ArrayList<String>()
            info.sourceDir?.let { paths.add(it) }
            info.splitSourceDirs?.let { paths.addAll(it) }
            info.splitPublicSourceDirs?.let { paths.addAll(it) }
            paths.distinct().map { File(it) }.filter { it.isFile }
        }.getOrDefault(emptyList())
    }

    fun detect(apks: List<File>): Detection? {
        if (apks.isEmpty()) return null
        val evidence = LinkedHashSet<String>()
        var packer: String? = null
        var label: String? = null
        fun consider(p: String, l: String, ev: String) {
            if (packer == null) {
                packer = p
                label = l
            } else if (packer == p && label == "梆梆加固" && l == "梆梆加固企业版") {
                label = l
            }
            evidence.add(ev)
        }
        for (apk in apks) {
            val zip = runCatching { ZipFile(apk) }.getOrNull() ?: continue
            zip.use { z ->
                val entries = z.entries()
                while (entries.hasMoreElements()) {
                    val name = entries.nextElement().name
                    val lower = name.lowercase()
                    val base = lower.substringAfterLast('/')
                    for ((p, l, tokens) in LIB_RULES) {
                        val hit = tokens.any { t ->
                            base == t || (t == "libprotectclass.so" && base == t) ||
                                (t == "libdexhelper-x86.so" && base.startsWith("libdexhelper")) ||
                                (p == QIHOO && base.startsWith("libjiagu")) ||
                                (p == IJIMAI && base.startsWith("libijiami"))
                        }
                        if (hit) consider(p, l, "lib/${name.substringAfterLast('/')}" )
                    }
                }
                val manifest = runCatching {
                    val entry = z.getEntry("AndroidManifest.xml") ?: return@runCatching ByteArray(0)
                    if (entry.size in 1..4_000_000) z.getInputStream(entry).use { it.readBytes() } else ByteArray(0)
                }.getOrDefault(ByteArray(0))
                if (manifest.isNotEmpty()) {
                    for ((p, l, tokens) in MANIFEST_RULES) {
                        for (t in tokens) {
                            if (containsBytes(manifest, t.toByteArray(Charsets.UTF_8)) ||
                                containsBytes(manifest, t.toByteArray(Charsets.UTF_16LE))
                            ) {
                                consider(p, l, "AndroidManifest:$t")
                                break
                            }
                        }
                    }
                }
            }
        }
        val p = packer ?: return null
        return Detection(p, label ?: profile(p).label, evidence.take(6), if (evidence.isNotEmpty()) 90 else 50)
    }

    /** Pure byte search to avoid decoding binary AndroidManifest.xml. */
    internal fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    fun analyze(packer: String, dex: DexParser.DexFile): DexAnalysis {
        val prefixes = SHELL_PREFIXES[packer] ?: SHELL_PREFIXES.values.flatten()
        var shellClasses = 0
        var stubMethods = 0
        for (c in dex.classes) {
            val desc = c.descriptor.lowercase()
            val java = c.javaName.lowercase()
            val isShell = prefixes.any { p ->
                desc.startsWith("L" + p.replace('.', '/')) || java.startsWith(p)
            }
            if (isShell) shellClasses++
            for (m in c.methods) {
                // Native (0x100) and abstract (0x400) methods legitimately have no code.
                if (!m.hasCode && (m.accessFlags and 0x500) == 0) stubMethods++
            }
        }
        val shell = dex.classes.isNotEmpty() && shellClasses * 2 >= dex.classes.size
        return DexAnalysis(shell, shellClasses, stubMethods)
    }
}