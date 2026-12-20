package com.andhook.app.frida

import com.andhook.app.core.frida.ProcessMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetMatchTest {
    private val procs = listOf(
        100 to "com.example.app",
        101 to "com.example.app:remote",
        102 to "com.example.app:push",
        103 to "com.example.app2",
        104 to "com.other",
        105 to "com.example.app",
    )

    @Test
    fun mainProcessOnlyByDefault() {
        assertEquals(listOf(100, 105), ProcessMatch.match(procs, "com.example.app", includeSub = false))
    }

    @Test
    fun subprocessesAreIncludedWhenEnabledAndSorted() {
        assertEquals(listOf(100, 105, 101, 102), ProcessMatch.match(procs, "com.example.app", includeSub = true))
    }

    @Test
    fun similarPackageNamesDoNotMatch() {
        assertTrue(ProcessMatch.match(procs, "com.example.ap", includeSub = true).isEmpty())
        assertEquals(listOf(103), ProcessMatch.match(procs, "com.example.app2", includeSub = true))
    }

    @Test
    fun missingAppYieldsEmptyList() {
        assertTrue(ProcessMatch.match(procs, "com.not.running", includeSub = true).isEmpty())
    }
}
