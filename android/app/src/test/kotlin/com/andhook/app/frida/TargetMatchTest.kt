package com.andhook.app.frida

import com.andhook.app.core.frida.ProcessMatch
import com.andhook.app.core.frida.RuntimeManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.andhook.app.core.InjectNotifier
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
    fun defaultAttachTargetsOnlyPrimaryMainPid() {
        assertEquals(listOf(100), ProcessMatch.targetPids(listOf(100, 105), explicitMulti = false))
        assertEquals(listOf(100, 105, 101, 102), ProcessMatch.targetPids(listOf(100, 105, 101, 102), explicitMulti = true))
        assertEquals(emptyList<Int>(), ProcessMatch.targetPids(emptyList(), explicitMulti = false))
    }

    @Test
    fun missingAppYieldsEmptyList() {
        assertTrue(ProcessMatch.match(procs, "com.not.running", includeSub = true).isEmpty())
    }

    @Test
    fun renamedMainProcessMatchesByLabelAndUid() {
        val entries = listOf(
            RuntimeManager.ProcEntry(20655, "抖音", 10234),
            RuntimeManager.ProcEntry(21584, "com.ss.android.ugc.aweme:sandboxed_process0", 99001),
            RuntimeManager.ProcEntry(22000, "com.other.app", 10235),
        )
        assertEquals(
            listOf(20655),
            ProcessMatch.matchEntries(entries, "com.ss.android.ugc.aweme", includeSub = false, appUid = 10234, label = "抖音"),
        )
        // Isolated sandbox process uses a different uid and is not the main app process.
        assertEquals(
            listOf(20655),
            ProcessMatch.matchEntries(entries, "com.ss.android.ugc.aweme", includeSub = true, appUid = 10234, label = "抖音"),
        )
    }

    @Test
    fun renamedProcessWithoutLabelStillMatchesByUid() {
        val entries = listOf(
            RuntimeManager.ProcEntry(300, "Douyin", 10234),
            RuntimeManager.ProcEntry(301, "com.other", 10235),
        )
        assertEquals(
            listOf(300),
            ProcessMatch.matchEntries(entries, "com.ss.android.ugc.aweme", includeSub = false, appUid = 10234),
        )
    }

    @Test
    fun relaunchCoalescingCoversOnlyTheShortDuplicateWindow() {
        assertTrue(RuntimeManager.shouldCoalesceRelaunch(1000L, 1000L))
        assertTrue(RuntimeManager.shouldCoalesceRelaunch(1000L, 2200L))
        assertFalse(RuntimeManager.shouldCoalesceRelaunch(1000L, 2600L))
        assertFalse(RuntimeManager.shouldCoalesceRelaunch(0L, 1000L))
    }

    @Test
    fun pruneSkipsSessionsCreatedAfterWatcherSnapshot() {
        // Session existed before the snapshot and its pid is missing -> prune.
        assertTrue(RuntimeManager.shouldPruneSession(1000L, 2000L, 42, emptySet()))
        // Session created while the snapshot was being processed -> keep.
        assertFalse(RuntimeManager.shouldPruneSession(2500L, 2000L, 42, emptySet()))
        // Pid is present in the snapshot -> keep.
        assertFalse(RuntimeManager.shouldPruneSession(1000L, 2000L, 42, setOf(42)))
    }

    @Test
    fun transientAttachFailuresDoNotTripTheFuse() {
        assertTrue(RuntimeManager.isTransientAttachError("Timeout was reached"))
        assertTrue(RuntimeManager.isTransientAttachError("attach timed out after 5s"))
        assertTrue(RuntimeManager.isTransientAttachError("Unable to attach to process frozen by the cgroup freezer"))
        assertTrue(RuntimeManager.isTransientAttachError("pid 123 gone"))
        assertFalse(RuntimeManager.isTransientAttachError("Permission denied"))
        assertFalse(RuntimeManager.isTransientAttachError("script syntax error"))
    }

    @Test
    fun injectSuccessPopupTextContainsTargetPidAndScripts() {
        val text = InjectNotifier.successText("抖音", "com.ss.android.ugc.aweme", 23151, 2, "watcher")
        assertTrue(text.contains("抖音"))
        assertTrue(text.contains("23151"))
        assertTrue(text.contains("2 个脚本"))
        assertTrue(text.contains("自动重挂"))
    }

    @Test
    fun phantomForkIsRankedAfterRealZygoteChildMainProcess() {
        val entries = listOf(
            RuntimeManager.ProcEntry(1620, "zygote64", 0),
            RuntimeManager.ProcEntry(3435, "com.greenpoint.android.mc10086.activity", 10431, ppid = 1620, threads = 210),
            RuntimeManager.ProcEntry(3467, "com.greenpoint.android.mc10086.activity", 10431, ppid = 3435, threads = 7),
        )
        assertEquals(
            listOf(3435, 3467),
            ProcessMatch.matchEntries(
                entries, "com.greenpoint.android.mc10086.activity",
                includeSub = false, appUid = 10431, label = "中国移动",
            ),
        )
        // Even without a zygote entry, the high-thread real process comes first.
        val noZygote = listOf(
            RuntimeManager.ProcEntry(3467, "com.demo.app", 10431, ppid = 3435, threads = 7),
            RuntimeManager.ProcEntry(3435, "com.demo.app", 10431, ppid = 1620, threads = 210),
        )
        assertEquals(
            listOf(3435, 3467),
            ProcessMatch.matchEntries(noZygote, "com.demo.app", includeSub = false, appUid = 10431),
        )
    }

    @Test
    fun renamedMainProcessBeatsSamePackageGhostProcess() {
        // Issue #1 retest on Android 16 (hidepid): Frida reports the real main
        // process by its app label "China Mobile" while the packer's phantom fork
        // owns the package name. Merging byName + byUid and ranking the zygote child
        // first keeps the real ART process as the preferred PID.
        val entries = listOf(
            RuntimeManager.ProcEntry(1620, "zygote64", 0),
            RuntimeManager.ProcEntry(16434, "China Mobile", 10431, ppid = 1620, threads = 214),
            RuntimeManager.ProcEntry(16452, "com.greenpoint.android.mc10086.activity", 10431, ppid = 16434, threads = 7),
            RuntimeManager.ProcEntry(16453, "com.greenpoint.android.mc10086.activity:tools", 10431, ppid = 16434, threads = 12),
        )
        assertEquals(
            listOf(16434, 16452),
            ProcessMatch.matchEntries(
                entries, "com.greenpoint.android.mc10086.activity",
                includeSub = false, appUid = 10431, label = "China Mobile",
            ),
        )
        assertEquals(
            listOf(16434, 16452, 16453),
            ProcessMatch.matchEntries(
                entries, "com.greenpoint.android.mc10086.activity",
                includeSub = true, appUid = 10431, label = "China Mobile",
            ),
        )
    }

    @Test
    fun labelFallbackStillFindsRenamedMainWhenUidIsUnavailable() {
        val entries = listOf(
            RuntimeManager.ProcEntry(16434, "China Mobile", -1),
            RuntimeManager.ProcEntry(16452, "com.greenpoint.android.mc10086.activity", -1),
        )
        val matched = ProcessMatch.matchEntries(
            entries, "com.greenpoint.android.mc10086.activity",
            includeSub = false, appUid = 10431, label = "China Mobile",
        )
        assertEquals(listOf(16434, 16452), matched)
    }

    @Test
    fun sameUidSubprocessOnlyIncludedWhenEnabled() {
        val entries = listOf(
            RuntimeManager.ProcEntry(20655, "抖音", 10234),
            RuntimeManager.ProcEntry(20656, "com.ss.android.ugc.aweme:remote", 10234),
        )
        assertEquals(
            listOf(20655),
            ProcessMatch.matchEntries(entries, "com.ss.android.ugc.aweme", includeSub = false, appUid = 10234, label = "抖音"),
        )
        assertEquals(
            listOf(20655, 20656),
            ProcessMatch.matchEntries(entries, "com.ss.android.ugc.aweme", includeSub = true, appUid = 10234, label = "抖音"),
        )
    }
}
