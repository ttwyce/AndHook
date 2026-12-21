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
        assertTrue(s.autoAttach)
        assertFalse(s.autoRelaunch)
        assertFalse(s.spawnRelaunch)
        assertFalse(s.autoAttachSubprocess)
        assertFalse(s.autoDexDumpDefault)
        assertFalse(s.mcpEnabled)
        assertFalse(s.mcpLan)
        assertFalse(s.recordStack)
        assertFalse(s.recordBase64)
        assertFalse(s.recordHex)
        assertTrue(s.prelude)
        assertTrue(s.notifyOnInjectSuccess)
        assertTrue(s.backGuard)
        val ext = ExtensionCatalog.defaults()
        assertFalse(ext.optBoolean("all", true))
        assertFalse(ext.optJSONObject("recordSettings")!!.optBoolean("enable", true))
    }

    @Test
    fun injectSuccessNotificationSettingRoundTrips() {
        val json = Settings().copy(notifyOnInjectSuccess = false).toJson()
        assertFalse(Settings.fromJson(json).notifyOnInjectSuccess)
        assertTrue(Settings.fromJson(JSONObject()).notifyOnInjectSuccess)
    }

    @Test
    fun spawnRelaunchSettingDefaultsOffAndRoundTrips() {
        assertFalse(Settings().spawnRelaunch)
        val json = Settings().copy(spawnRelaunch = true).toJson()
        assertTrue(Settings.fromJson(json).spawnRelaunch)
        assertFalse(Settings.fromJson(JSONObject().put("autoRelaunch", true)).spawnRelaunch)
    }

    @Test
    fun backGuardSettingRoundTrips() {
        val json = Settings().copy(backGuard = false).toJson()
        assertFalse(Settings.fromJson(json).backGuard)
        assertTrue(Settings.fromJson(JSONObject()).backGuard)
    }

    @Test
    fun autoDexDumpDefaultSettingDefaultsOffAndRoundTrips() {
        assertFalse(Settings().autoDexDumpDefault)
        val json = Settings().copy(autoDexDumpDefault = true).toJson()
        assertTrue(Settings.fromJson(json).autoDexDumpDefault)
        assertFalse(Settings.fromJson(JSONObject()).autoDexDumpDefault)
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
        assertTrue(migrated.autoAttach)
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
        assertTrue(again.autoAttach)
        dir.deleteRecursively()
    }

    @Test
    fun migratesV2AutoAttachWithoutTouchingOtherChoices() {
        val dir = Files.createTempDirectory("andhook-cfg-v2").toFile()
        val v2 = JSONObject()
            .put("defaultsRev", 2)
            .put("autostart", true)
            .put("autoAttach", false)
            .put("mcpEnabled", true)
            .put("mcpToken", "b".repeat(48))
        File(dir, "settings.json").writeText(v2.toString())
        val loaded = ConfigStore(dir).loadSettings()
        assertTrue(loaded.autoAttach)
        assertTrue(loaded.autostart)
        assertTrue(loaded.mcpEnabled)
        assertEquals(ConfigStore.DEFAULTS_REV, loaded.extra.optInt("defaultsRev"))
        dir.deleteRecursively()
    }
}
