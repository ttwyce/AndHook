package com.andhook.app.core.frida

import com.andhook.app.core.CoreException
import com.andhook.app.core.model.Settings
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Pure process-name matching used by the watcher (unit tested). */
object ProcessMatch {
    /**
     * Matches main process (`pkg`) and, when [includeSub], subprocesses (`pkg:*`).
     * Main pids come first, each group sorted ascending.
     */
    fun match(procs: List<Pair<Int, String>>, pkg: String, includeSub: Boolean): List<Int> {
        val main = ArrayList<Int>()
        val sub = ArrayList<Int>()
        for ((pid, name) in procs) {
            if (name == pkg) main.add(pid)
            else if (includeSub && name.startsWith("$pkg:")) sub.add(pid)
        }
        return main.sorted() + sub.sorted()
    }

    /**
     * Name matching first, then a UID (and label) fallback for apps that rename
     * their main process argv[0] (e.g. Douyin reports "抖音" instead of the package).
     * Isolated `:sandboxed_process0` processes run under a different UID and are
     * ignored.
     */
    fun matchEntries(
        procs: List<RuntimeManager.ProcEntry>,
        pkg: String,
        includeSub: Boolean,
        appUid: Int = -1,
        label: String = "",
    ): List<Int> {
        val mainByName = procs.filter { it.name == pkg }.map { it.pid }.sorted()
        if (mainByName.isNotEmpty()) {
            val subByName = if (includeSub) {
                procs.filter { it.name.startsWith("$pkg:") }.map { it.pid }.sorted()
            } else {
                emptyList()
            }
            return mainByName + subByName
        }
        val uidProcs = if (appUid > 0) procs.filter { it.uid == appUid } else emptyList()
        val candidates = when {
            uidProcs.isNotEmpty() -> uidProcs
            label.isNotBlank() -> procs.filter { it.name == label }
            else -> emptyList()
        }
        if (candidates.isEmpty()) {
            return if (includeSub) procs.filter { it.name.startsWith("$pkg:") }.map { it.pid }.sorted() else emptyList()
        }
        val main = ArrayList<Int>()
        val sub = ArrayList<Int>()
        for (p in candidates) {
            val subName = p.name.startsWith("$pkg:")
            if (subName) {
                if (includeSub) sub.add(p.pid)
            } else {
                main.add(p.pid)
            }
        }
        return main.sorted() + sub.sorted()
    }
}

/**
 * Sub-second target poller (DESIGN §3.6): detects enabled apps' new pids and asks
 * [RuntimeManager] to auto-attach. Ticks run on a dedicated worker via [post]
 * and never overlap.
 */
class TargetWatcher(
    private val runtime: RuntimeManager,
    private val server: ServerManager,
    private val fuse: FusePolicy,
    private val settingsProvider: () -> Settings,
    private val post: (() -> Unit) -> Unit,
    private val log: (String) -> Unit,
    private val infoLog: (String) -> Unit = { msg -> log(msg) },
) {
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "andhook-watcher").apply { isDaemon = true }
    }
    private val tickQueued = AtomicBoolean(false)
    private val lastPids = HashMap<String, List<Int>>()
    private val frozenNotice = HashMap<String, String>()

    @Volatile
    private var started = false

    fun start() {
        if (started) return
        started = true
        scheduler.scheduleWithFixedDelay({ scheduleTick() }, 500, 600, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        started = false
        scheduler.shutdownNow()
    }

    private fun scheduleTick() {
        if (!started) return
        if (!tickQueued.compareAndSet(false, true)) return
        post {
            try {
                tick()
            } catch (t: Throwable) {
                log("watcher tick failed: ${t.message}")
            } finally {
                tickQueued.set(false)
            }
        }
    }

    /** Must be called on the watcher worker thread. */
    private fun tick() {
        val settings = settingsProvider()
        if (!server.serverInfo.connected) return
        val apps = runtime.enabledAppConfigs()
        if (apps.isEmpty()) return
        val procs = runtime.listProcesses()
        if (procs.isEmpty()) return
        val alivePids = procs.map { it.pid }.toSet()

        // prune sessions whose process vanished without a detach event
        for (cfg in apps) {
            val rt = runtime.getRuntime(cfg.pkg) ?: continue
            for (s in rt.sessions.values.toList()) {
                if (s.pid !in alivePids) runtime.pruneDeadSession(cfg.pkg, s.sessionId, "pid ${s.pid} gone")
            }
        }

        if (!settings.autoAttach) return
        for (cfg in apps) {
            val pkg = cfg.pkg
            if (!cfg.autoAttach) continue
            val includeSub = settings.autoAttachSubprocess && cfg.autoAttachSubprocess
            val pids = ProcessMatch.matchEntries(procs, pkg, includeSub, runtime.appUid(pkg), cfg.appName)
            val previous = lastPids[pkg]
            if (pids != previous) {
                lastPids[pkg] = pids
                frozenNotice.remove(pkg)
                if (pids.isNotEmpty()) {
                    val desc = procs.filter { it.pid in pids }
                        .joinToString(",") { "${it.pid}:${it.name}" }
                    infoLog("watcher: matched $pkg pid=$desc")
                    // A new process instance deserves an immediate try even if the previous
                    // one failed to attach (e.g. it was frozen while starting).
                    runtime.resetBackoff(pkg)
                } else if (!previous.isNullOrEmpty()) {
                    infoLog("watcher: $pkg process gone")
                }
            }
            if (pids.isEmpty()) continue
            if (fuse.isFused(pkg)) continue
            val attached = runtime.sessionPids(pkg)
            val missing = pids.filter { it !in attached }
            if (missing.isEmpty()) continue
            if (System.currentTimeMillis() < runtime.backoffState(pkg).nextAttemptAt) continue
            val key = missing.sorted().joinToString(",")
            if (missing.all { runtime.isFrozen(it) }) {
                if (frozenNotice[pkg] != key) {
                    frozenNotice[pkg] = key
                    log("auto-attach $pkg: 目标进程看似冻结/暂停 (pid=$key)，仍尝试注入")
                }
            } else {
                frozenNotice.remove(pkg)
            }
            infoLog("auto-attach $pkg started (pid=$key) [watcher]")
            try {
                runtime.attach(pkg, "watcher")
            } catch (t: Throwable) {
                if (t is CoreException && t.code == "APP_FROZEN") {
                    if (frozenNotice[pkg] != key) {
                        frozenNotice[pkg] = key
                        log("auto-attach $pkg skipped: 目标进程被系统冻结 (pid=$key)，解除冻结后自动重试")
                    }
                    continue
                }
                log("auto-attach $pkg failed: ${t.message}")
            }
        }
    }
}
