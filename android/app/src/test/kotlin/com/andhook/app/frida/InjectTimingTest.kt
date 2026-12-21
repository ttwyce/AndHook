package com.andhook.app.frida

import com.andhook.app.core.frida.InjectDelayGate
import com.andhook.app.core.frida.ProcessMatch
import com.andhook.app.core.frida.RuntimeManager
import com.andhook.app.core.model.AppConfig
import com.andhook.app.core.model.InjectTimingRules
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InjectTimingTest {
    private val entries = listOf(
        RuntimeManager.ProcEntry(100, "com.example.app", 10001),
        RuntimeManager.ProcEntry(101, "com.example.app:push", 10001),
        RuntimeManager.ProcEntry(102, "com.example.app:remote", 10001),
        RuntimeManager.ProcEntry(103, "抖音", 10001),
        RuntimeManager.ProcEntry(104, "com.example.app2", 10002),
    )

    @Test
    fun normalizeDelayClampsToSupportedRange() {
        assertEquals(0, InjectTimingRules.normalizeDelay(-5))
        assertEquals(7, InjectTimingRules.normalizeDelay(7))
        assertEquals(300, InjectTimingRules.normalizeDelay(9999))
    }

    @Test
    fun normalizeFilterTrimsDeduplicatesAndBounds() {
        assertEquals("com.foo:push,com.foo:*", InjectTimingRules.normalizeFilter(" com.foo:push , com.foo:*,\ncom.foo:push ,, "))
        assertEquals("", InjectTimingRules.normalizeFilter("  , \n "))
        assertTrue(InjectTimingRules.normalizeFilter((1..30).joinToString(",") { "proc$it" }).length <= InjectTimingRules.MAX_FILTER_LEN)
    }

    @Test
    fun globMatchingSupportsExactAndWildcards() {
        assertTrue(ProcessMatch.globMatch("com.example.app", "com.example.app"))
        assertFalse(ProcessMatch.globMatch("com.example.app", "com.example.app:push"))
        assertTrue(ProcessMatch.globMatch("com.example.app:*", "com.example.app:push"))
        assertTrue(ProcessMatch.globMatch("*:push", "com.example.app:push"))
        assertTrue(ProcessMatch.globMatch("*", "抖音"))
        assertFalse(ProcessMatch.globMatch("*:push", "com.example.app"))
        assertFalse(ProcessMatch.globMatch("com.example.app:*", "com.example.app2:x"))
        assertTrue(ProcessMatch.globMatch("抖音", "抖音"))
    }

    @Test
    fun processFilterOverridesDefaultPackageMatching() {
        assertEquals(listOf(101), ProcessMatch.resolvePids(entries, "com.example.app", includeSub = true, processFilter = "com.example.app:push"))
        assertEquals(listOf(101, 102), ProcessMatch.resolvePids(entries, "com.example.app", includeSub = true, processFilter = "com.example.app:*"))
        assertEquals(listOf(103), ProcessMatch.resolvePids(entries, "com.example.app", includeSub = false, appUid = 10001, label = "Example", processFilter = "抖音"))
        // Empty filter keeps the default package/UID matcher.
        assertEquals(listOf(100, 101, 102), ProcessMatch.resolvePids(entries, "com.example.app", includeSub = true, processFilter = ""))
        // Filter matching nothing yields empty (never falls back to main process).
        assertTrue(ProcessMatch.resolvePids(entries, "com.example.app", includeSub = true, processFilter = "com.example.app:service").isEmpty())
    }

    @Test
    fun delayGateWaitsUntilConfiguredSecondsElapsed() {
        val t0 = 1_000_000L
        assertTrue(InjectDelayGate.shouldWait(t0, t0 + 1_500, 2))
        assertFalse(InjectDelayGate.shouldWait(t0, t0 + 2_000, 2))
        assertFalse(InjectDelayGate.shouldWait(t0, t0 + 5, 0))
        assertFalse(InjectDelayGate.shouldWait(0L, t0, 5))
        assertFalse(InjectDelayGate.shouldWait(t0, t0 - 100, 2))
    }

    @Test
    fun appConfigRoundTripsInjectTimingFieldsAndDefaults() {
        val defaults = AppConfig.fromJson(JSONObject().put("pkg", "com.example.app"))
        assertEquals(0, defaults.injectDelaySec)
        assertEquals("", defaults.processFilter)
        assertFalse(defaults.autoDexDump)

        val cfg = AppConfig(pkg = "com.example.app").copy(injectDelaySec = 300, processFilter = "com.example.app:push,抖音", autoDexDump = true)
        val parsed = AppConfig.fromJson(JSONObject(cfg.toJson().toString()))
        assertEquals(300, parsed.injectDelaySec)
        assertEquals("com.example.app:push,抖音", parsed.processFilter)
        assertTrue(parsed.autoDexDump)
        assertTrue(cfg.toJson().has("injectDelaySec"))
        assertTrue(cfg.toJson().has("processFilter"))
        assertTrue(cfg.toJson().has("autoDexDump"))

        val clamped = AppConfig.fromJson(JSONObject().put("pkg", "com.example.app").put("injectDelaySec", 9999).put("processFilter", " a , a , b "))
        assertEquals(300, clamped.injectDelaySec)
        assertEquals("a,b", clamped.processFilter)
    }
}
