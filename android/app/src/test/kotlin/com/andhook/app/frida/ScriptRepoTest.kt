package com.andhook.app.frida

import com.andhook.app.core.CoreException
import com.andhook.app.core.frida.ScriptManager
import com.andhook.app.core.frida.ScriptNames
import com.andhook.app.core.frida.ScriptTemplates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ScriptRepoTest {
    private val pkg = "com.example.target"

    private fun tempDir(): File = Files.createTempDirectory("andhook-scripts").toFile()

    @Test
    fun nameNormalizationKeepsFlatSafeFiles() {
        assertEquals("my_script.js", ScriptNames.normalize("my script"))
        assertEquals("c.js", ScriptNames.normalize("a/b/c.js"))
        assertEquals("evil.js", ScriptNames.normalize("../evil"))
        assertEquals("x.js", ScriptNames.normalize("x"))
        assertEquals("script.js", ScriptNames.normalize("   "))
        val long = ScriptNames.normalize("a".repeat(120))
        assertTrue(long.length <= ScriptNames.MAX_LEN)
        assertTrue(long.endsWith(".js"))
        assertTrue(ScriptNames.valid(long))
    }

    @Test
    fun validNamesRejectTraversalAndReservedNames() {
        assertTrue(ScriptNames.valid("ok.js"))
        assertTrue(ScriptNames.valid("a_b-c.1.js"))
        assertFalse(ScriptNames.valid("../ok.js"))
        assertFalse(ScriptNames.valid("sub/ok.js"))
        assertFalse(ScriptNames.valid("ok.txt"))
        assertFalse(ScriptNames.valid("ok"))
        assertFalse(ScriptNames.valid("__generated__.js"))
        assertFalse(ScriptNames.valid(".js"))
        assertFalse(ScriptNames.valid(""))
        assertFalse(ScriptNames.validPkg("../evil"))
    }

    @Test
    fun saveListReadEnableRenameDeleteRoundTrip() {
        val dir = tempDir()
        val mgr = ScriptManager(dir)
        val saved = mgr.save(pkg, "hello", "console.log('hi')")
        assertEquals("hello.js", saved.name)
        assertTrue(saved.enabled)
        assertEquals("console.log('hi')", mgr.read(pkg, "hello.js"))

        mgr.save(pkg, "second.js", "// two")
        assertEquals(listOf("hello.js", "second.js"), mgr.list(pkg).map { it.name })
        assertEquals(listOf("hello.js", "second.js"), mgr.enabledNames(pkg))

        assertTrue(mgr.setEnabled(pkg, "second.js", false))
        assertFalse(mgr.list(pkg).first { it.name == "second.js" }.enabled)

        // editing a disabled script must not re-enable it
        val edited = mgr.save(pkg, "second.js", "// two edited")
        assertFalse(edited.enabled)
        assertEquals("// two edited", mgr.read(pkg, "second.js"))

        val renamed = mgr.rename(pkg, "hello.js", "greeting")
        assertEquals("greeting.js", renamed.name)
        assertEquals(listOf("greeting.js"), mgr.enabledNames(pkg))
        assertNull(mgr.read(pkg, "hello.js"))

        // a fresh manager instance sees the persisted index
        val again = ScriptManager(dir)
        assertEquals(listOf("greeting.js"), again.enabledNames(pkg))

        assertTrue(again.delete(pkg, "greeting.js"))
        assertFalse(again.exists(pkg, "greeting.js"))
        assertEquals(listOf("second.js"), again.list(pkg).map { it.name })
    }

    @Test
    fun traversalInputsCannotEscapePackageDirectory() {
        val dir = tempDir()
        val mgr = ScriptManager(dir)
        val saved = mgr.save(pkg, "../../escape.js", "// nope")
        assertEquals("escape.js", saved.name)
        val pkgDir = File(File(dir, "scripts"), pkg)
        assertTrue(File(pkgDir, "escape.js").isFile)
        assertFalse(File(dir.parentFile, "escape.js").exists())
        assertNull(mgr.read(pkg, "../../escape.js"))
        assertFalse(mgr.delete(pkg, "../escape.js"))
        try {
            mgr.list("../other")
            fail("expected INVALID_PKG")
        } catch (e: CoreException) {
            assertEquals("INVALID_PKG", e.code)
        }
    }

    @Test
    fun renameRefusesExistingTarget() {
        val mgr = ScriptManager(tempDir())
        mgr.save(pkg, "a.js", "1")
        mgr.save(pkg, "b.js", "2")
        try {
            mgr.rename(pkg, "a.js", "b.js")
            fail("expected SCRIPT_EXISTS")
        } catch (e: CoreException) {
            assertEquals("SCRIPT_EXISTS", e.code)
        }
    }

    @Test
    fun bundlesIncludeEnabledScriptsWithOptionalPrelude() {
        val mgr = ScriptManager(tempDir())
        mgr.save(pkg, "a.js", "A")
        mgr.save(pkg, "b.js", "B", enabled = false)
        val noPrelude = mgr.bundles(pkg, preludeEnabled = false)
        assertEquals(listOf("a.js"), noPrelude.map { it.name })
        assertEquals("A", noPrelude[0].source)
    }

    @Test
    fun composeAddsJavaBridgeReadyProbeBeforeUserCode() {
        val mgr = ScriptManager(tempDir())
        val wrapped = mgr.compose("var Java = {};", "console.log('user');")
        assertTrue(wrapped.contains("'__AH_READY'"))
        assertTrue(wrapped.indexOf("'__AH_READY'") < wrapped.indexOf("console.log('user')"))
        assertEquals("console.log('user')", mgr.compose("", "console.log('user')"))
    }

    @Test
    fun builtInTemplatesCoverFourUseCases() {
        val all = ScriptTemplates.ALL
        assertEquals(4, all.size)
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertTrue(all.all { it.id.isNotBlank() && it.title.isNotBlank() && it.code.isNotBlank() })
        assertTrue(ScriptTemplates.byId("ssl-pinning")!!.code.contains("CertificatePinner"))
        assertTrue(ScriptTemplates.byId("java-hook")!!.code.contains("Java.perform"))
        assertTrue(ScriptTemplates.byId("native-hook")!!.code.contains("Interceptor.attach"))
        assertTrue(ScriptTemplates.byId("empty")!!.code.contains("console.log"))
        assertNull(ScriptTemplates.byId("nope"))
        assertNotNull(ScriptTemplates.byId("ssl-pinning")?.description)
    }
}
