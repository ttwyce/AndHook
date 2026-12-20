package com.andhook.app

import com.andhook.app.core.ConfigStore
import com.andhook.app.core.hook.ExtensionCatalog
import com.andhook.app.core.model.Settings
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SettingsDefaultsTest {
    @Test
    fun defaultsKeepOptionalFeaturesOff() {
        val s = Settings()
        assertFalse(s.autostart)
        assertFalse(s.autoAttach)
        assertFalse(s.autoRelaunch)
        assertFalse(s.autoAttachSubprocess)
        assertFalse(s.mcpEnabled)
        assertFalse(s.mcpLan)
        assertFalse(s.recordStack)
        assertFalse(s.recordBase64)
        assertFalse(s.recordHex)
        assertTrue(s.prelude)
        val ext = ExtensionCatalog.defaults()
        assertFalse(ext.optBoolean("all", true))
        assertFalse(ext.optJSONObject("recordSettings")!!.optBoolean("enable", true))
    }

    @Test
    fun migratesLegacyAutoEnabledSettingsOnce() {
        val dir = Files.createTempDirectory("andhook-cfg").toFile()
        val legacy = JSONObject()
            .put("autostart", true)
            .put("autoAttach", true)
            .put("mcpEnabled", true)
            .put("recordStack", true)
            .put("recordBase64", true)
            .put("recordHex", true)
            .put("mcpToken", "a".repeat(48))
        File(dir, "settings.json").writeText(legacy.toString())

        val store = ConfigStore(dir)
        val migrated = store.loadSettings()
        assertFalse(migrated.autostart)
        assertFalse(migrated.autoAttach)
        assertFalse(migrated.mcpEnabled)
        assertFalse(migrated.recordStack)
        assertFalse(migrated.recordBase64)
        assertFalse(migrated.recordHex)
        assertEquals(ConfigStore.DEFAULTS_REV, migrated.extra.optInt("defaultsRev"))

        // Once the user turns a feature on it must survive the next load.
        store.saveSettings(migrated.copy(autostart = true, mcpEnabled = true))
        val again = store.loadSettings()
        assertTrue(again.autostart)
        assertTrue(again.mcpEnabled)
        dir.deleteRecursively()
    }
}
