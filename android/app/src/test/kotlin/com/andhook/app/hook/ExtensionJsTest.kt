package com.andhook.app.core.hook

import com.andhook.app.core.model.Settings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExtensionJsTest {

    private fun allOn(): JSONObject {
        val ext = ExtensionCatalog.defaults()
        ext.put("all", true)
        for (sw in ExtensionCatalog.SWITCHES) {
            val v = ext.opt(sw.key)
            when (v) {
                is JSONObject -> {
                    if (v.has("enable")) v.put("enable", true) else v.put("enabled", true)
                }
                else -> ext.put(sw.key, true)
            }
        }
        val gs = ext.getJSONObject("guiseSign")
        gs.put("entries", JSONArray("[{\"hex\":\"30820122\"}]"))
        return ext
    }

    @Test fun disabledAllProducesEmptyScript() {
        val out = ExtensionJs.generate(ExtensionCatalog.defaults(), Settings())
        assertEquals("", out)
    }

    @Test fun nullConfigProducesEmptyScript() {
        assertEquals("", ExtensionJs.generate(null, Settings()))
    }

    @Test fun enabledScriptContainsAllSupportedHooksAndValidExtJson() {
        val out = ExtensionJs.generate(allOn(), Settings())
        assertTrue(out.trimStart().startsWith("// AndHook extensions script"))
        assertTrue(out.contains("Java.perform(function () {"))
        assertTrue(out.trimEnd().endsWith("})();"))
        for (marker in listOf(
            "android.util.Base64", "java.security.MessageDigest", "javax.crypto.Mac", "javax.crypto.Cipher",
            "android.widget.Toast", "android.app.Dialog", "android.content.pm.Signature",
            "android.content.ClipboardManager", "java.lang.System", "java.io.FileInputStream",
            "android.net.NetworkCapabilities", "android.provider.Settings\$Global",
        )) {
            assertTrue("missing hook for $marker", out.contains(marker))
        }
        // EXT JSON must be valid and normalized (every known key present)
        val line = out.lineSequence().first { it.trim().startsWith("var EXT = ") }.trim()
        val json = line.removePrefix("var EXT = ").trimEnd(';')
        val parsed = JSONObject(json)
        assertTrue(parsed.getBoolean("all"))
        assertEquals(true, parsed.getJSONObject("filterClipboard").getBoolean("enabled"))
        assertTrue(parsed.getJSONObject("guiseSign").getJSONArray("entries").length() == 1)
        // stack toggle flows from settings
        assertTrue(ExtensionJs.generate(allOn(), Settings(recordStack = true)).contains("var __ah_wantStack = true;"))
        assertEquals(true, ExtensionJs.generate(allOn(), Settings(recordStack = false)).contains("var __ah_wantStack = true;"))
        val noStack = allOn()
        noStack.getJSONObject("recordSettings").put("enableStack", false)
        assertTrue(ExtensionJs.generate(noStack, Settings(recordStack = false)).contains("var __ah_wantStack = false;"))
        // explicit enableStack in the extension config wins over the global default
        assertTrue(ExtensionJs.generate(noStack, Settings(recordStack = true)).contains("var __ah_wantStack = false;"))
        // dump for external JS parser verification
        val dump = File(System.getProperty("java.io.tmpdir") ?: "/tmp", "andhook_ext_gen.js")
        dump.writeText(out)
    }

    @Test fun disabledSubSwitchReflectedInExtJson() {
        val ext = allOn()
        ext.getJSONObject("messageDigest").put("enable", false)
        ext.put("base64", false)
        ext.put("blockAdb", false)
        val out = ExtensionJs.generate(ext, Settings())
        val line = out.lineSequence().first { it.trim().startsWith("var EXT = ") }.trim()
        val parsed = JSONObject(line.removePrefix("var EXT = ").trimEnd(';'))
        assertFalse(parsed.getJSONObject("messageDigest").getBoolean("enable"))
        assertFalse(parsed.getBoolean("base64"))
        assertFalse(parsed.getBoolean("blockAdb"))
        // every block is runtime-guarded by the EXT flag
        assertTrue(out.contains("if (EXT.messageDigest && EXT.messageDigest.enable === true)"))
        assertTrue(out.contains("if (EXT.base64 === true)"))
        assertTrue(out.contains("if (EXT.blockAdb === true)"))
        assertTrue(out.contains("if (EXT.recordToast === true)"))
    }

    @Test fun enabledScriptReportsInstallStatusForExtensions() {
        val out = ExtensionJs.generate(allOn(), Settings())
        assertTrue(out.contains("__ah_extDone("))
        assertTrue(out.contains("__ah_extFailHook("))
        assertTrue(out.contains("type: '__AH_READY', stage: 'extensions'"))
        assertTrue(out.contains("type: 'EXT_STATUS'"))
        assertEquals(12, Regex("__ah_extDone\\('").findAll(out).count())
        assertEquals(12, Regex("__ah_extFailHook\\('").findAll(out).count())
        for (name in listOf(
            "base64", "messageDigest", "hmac", "cipher", "recordToast", "dialog",
            "signature", "filterClipboard", "exitConfig", "fileMonitor", "detectVpn", "blockAdb",
        )) {
            assertTrue("missing success marker for $name", out.contains("__ah_extDone('$name')"))
            assertTrue("missing failure marker for $name", out.contains("__ah_extFailHook('$name'"))
        }
    }

    @Test fun unsupportedSwitchIsIgnored() {
        val ext = ExtensionCatalog.defaults()
        ext.put("all", true)
        ext.put("blockDialog", true)
        ext.put("recordUrl", true)
        val out = ExtensionJs.generate(ext, Settings())
        // no JS code is generated for unsupported switches
        assertFalse(out.contains("WebView"))
        assertFalse(out.contains("PopupWindow"))
    }

    @Test fun netCaptureIsOptionalPartOfHookSource() {
        val cfg = com.andhook.app.core.model.AppConfig(pkg = "com.demo.app")
        assertFalse(HookSource.generate(cfg, Settings(), netCapture = false).contains("AndHook network capture"))
        val net = HookSource.generate(cfg, Settings(), netCapture = true)
        assertTrue(net.contains("AndHook network capture"))
        assertTrue(net.contains("okhttp3.Request\$Builder"))
        assertTrue(net.contains("java.net.HttpURLConnection"))
        assertFalse(net.contains("\\\$"))
        java.io.File(System.getProperty("java.io.tmpdir") ?: "/tmp", "andhook_net_gen.js").writeText(NetCaptureJs.generate())
    }

    @Test fun hookSourceCombinesHooksAndExtensions() {
        val cfg = com.andhook.app.core.model.AppConfig(pkg = "com.demo.app")
        val hooksOnly = HookSource.generate(cfg, Settings())
        assertEquals("", hooksOnly) // no hooks, no extension
        val withExt = cfg.copy(extensions = allOn())
        val both = HookSource.generate(withExt, Settings())
        assertTrue(both.contains("AndHook extensions script"))
    }
}