package com.andhook.app.frida

import com.andhook.app.core.frida.FusePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusePolicyTest {

    @Test
    fun threeConsecutiveFailuresFuseTheApp() {
        val p = FusePolicy(threshold = 3)
        assertFalse(p.recordFailure("com.a", "refused", 1000).fused)
        assertFalse(p.recordFailure("com.a", "refused", 2000).fused)
        val third = p.recordFailure("com.a", "refused", 3000)
        assertTrue(third.fused)
        assertTrue(third.reason.contains("3"))
        assertTrue(p.isFused("com.a"))
        assertFalse(p.isFused("com.b"))
        // stays fused even if more failures arrive
        val fourth = p.recordFailure("com.a", "again", 4000)
        assertTrue(fourth.fused)
        assertEquals(third.fusedAt, fourth.fusedAt)
    }

    @Test
    fun successResetsConsecutiveFailures() {
        val p = FusePolicy(threshold = 3)
        p.recordFailure("com.a", "e1", 1)
        p.recordFailure("com.a", "e2", 2)
        assertEquals(0, p.recordSuccess("com.a").consecutiveFailures)
        p.recordFailure("com.a", "e3", 3)
        p.recordFailure("com.a", "e4", 4)
        assertFalse(p.isFused("com.a"))
        assertTrue(p.recordFailure("com.a", "e5", 5).fused)
    }

    @Test
    fun twoCrashesWithinThirtySecondsFuseTheApp() {
        val p = FusePolicy(crashLimit = 2, crashWindowMs = 30_000)
        assertFalse(p.recordCrash("com.a", 1_000, "SIGSEGV").fused)
        val second = p.recordCrash("com.a", 20_000, "SIGSEGV")
        assertTrue(second.fused)
        assertTrue(second.reason.contains("崩溃"))
        assertTrue(second.reason.contains("SIGSEGV"))
    }

    @Test
    fun crashesOutsideWindowArePruned() {
        val p = FusePolicy(crashLimit = 2, crashWindowMs = 30_000)
        p.recordCrash("com.a", 1_000)
        val late = p.recordCrash("com.a", 45_000)
        assertFalse(late.fused)
        assertEquals(listOf(45_000L), late.crashTimes)
        assertTrue(p.recordCrash("com.a", 60_000).fused)
    }

    @Test
    fun manualRecoveryClearsEverything() {
        val p = FusePolicy()
        repeat(3) { p.recordFailure("com.a", "x", 1) }
        assertTrue(p.isFused("com.a"))
        p.clear("com.a")
        assertFalse(p.isFused("com.a"))
        assertEquals(FusePolicy.State(), p.state("com.a"))
        assertFalse(p.recordFailure("com.a", "x", 2).fused)
    }

    @Test
    fun customThresholdIsRespected() {
        val p = FusePolicy(threshold = 2)
        p.recordFailure("com.a", "x", 1)
        assertTrue(p.recordFailure("com.a", "x", 2).fused)
    }
}
