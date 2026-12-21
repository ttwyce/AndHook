package com.andhook.app.core.frida

import com.andhook.app.core.CoreException
import com.andhook.app.core.model.InjectTimingRules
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
        // Merge name, UID and label matches instead of returning early on a name hit.
        // A packer can fork a same-named phantom process that owns the package name,
        // while the real zygote child runs under the app label ("China Mobile").
        // UID is the authoritative key when available; the name is only a hint.
        val mainMap = LinkedHashMap<Int, RuntimeManager.ProcEntry>()
        fun addMain(p: RuntimeManager.ProcEntry) {
            if (p.name.startsWith("$pkg:")) return
            mainMap.putIfAbsent(p.pid, p)
        }
        procs.filter { it.name == pkg }.forEach(::addMain)
        val uidProcs = if (appUid > 0) procs.filter { it.uid == appUid } else emptyList()
        uidProcs.forEach(::addMain)
        if (uidProcs.isEmpty() && label.isNotBlank()) {
            procs.filter { it.name == label }.forEach(::addMain)
        }
        val subPids = if (includeSub) {
            // When UID metadata is available, isolated sandbox processes live under a
            // different uid and must not be treated as app subprocesses.
            procs.filter {
                it.name.startsWith("$pkg:") && (uidProcs.isEmpty() || it.uid == appUid)
            }.map { it.pid }.distinct().sorted()
        } else emptyList()
        return sortMainProcesses(mainMap.values.toList(), procs) + subPids
    }

    /**
     * A hardened app can fork a same-named "phantom" process (no ART/JVM) whose
     * parent is the real app process. Real Android app processes are forked by
     * zygote and have many threads, so rank zygote children first, then larger
     * thread counts, then lower PID (stable for unit-test fixtures with no /proc metadata).
     */
    private fun sortMainProcesses(main: List<RuntimeManager.ProcEntry>, all: List<RuntimeManager.ProcEntry>): List<Int> {
        fun score(p: RuntimeManager.ProcEntry): Int {
            if (p.ppid > 1) {
                val parent = all.firstOrNull { it.pid == p.ppid }
                if (parent != null && parent.name.contains("zygote", ignoreCase = true)) return 2
                if (parent != null) return 0
            }
            if (p.threads >= 16) return 2
            return 1
        }
        return main.sortedWith(
            compareByDescending<RuntimeManager.ProcEntry> { score(it) }
                .thenByDescending { it.threads }
                .thenBy { it.pid }
        ).map { it.pid }
    }

    /** Glob match for process names: `*` matches any sequence (e.g. `com.foo:*`, `*:push`). */
    fun globMatch(pattern: String, name: String): Boolean {
        if (pattern == "*") return true
        if (pattern.indexOf('*') < 0) return pattern == name
        val regex = Regex("^" + pattern.split('*').joinToString(".*") { Regex.escape(it) } + "$")
        return regex.matches(name)
    }

    /** PIDs whose process name matches any comma-separated pattern in [filter]. */
    fun matchFilter(procs: List<RuntimeManager.ProcEntry>, filter: String): List<Int> {
        val patterns = InjectTimingRules.filterTokens(filter)
        if (patterns.isEmpty()) return emptyList()
        return procs.asSequence()
            .filter { p -> patterns.any { globMatch(it, p.name) } }
            .map { it.pid }
            .distinct()
            .sorted()
            .toList()
    }

    /**
     * PIDs that should be attached by default: a single primary main process unless
     * the caller explicitly opted into multiple targets (subprocess injection or a
     * multi-PID processFilter). Extra matched same-name PIDs remain fallback candidates
     * inside RuntimeManager.attach and are only tried if the primary one fails.
     */
    fun targetPids(pids: List<Int>, explicitMulti: Boolean): List<Int> =
        if (explicitMulti) pids else pids.take(1)

    /**
     * Resolves target PIDs for [pkg]: an explicit [processFilter] overrides the default
     * package/UID matching (and may target subprocesses or renamed processes directly).
     */
    fun resolvePids(
        procs: List<RuntimeManager.ProcEntry>,
        pkg: String,
        includeSub: Boolean,
        appUid: Int = -1,
        label: String = "",
        processFilter: String = "",
    ): List<Int> {
        if (InjectTimingRules.filterTokens(processFilter).isNotEmpty()) {
            return matchFilter(procs, processFilter)
        }
        return matchEntries(procs, pkg, includeSub, appUid, label)
    }
}

/** Pure delay gate used by the watcher (seconds between first seeing a PID and attaching). */
object InjectDelayGate {
    fun shouldWait(firstSeenAt: Long, now: Long, delaySec: Int): Boolean {
        val d = InjectTimingRules.normalizeDelay(delaySec)
        return d > 0 && firstSeenAt > 0L && now >= firstSeenAt && now - firstSeenAt < d * 1000L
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
    /** pkg -> pid -> first time this pid became a candidate for delayed auto-attach. */
    private val pidSeenAt = HashMap<String, HashMap<Int, Long>>()
    private val delayConfigKey = HashMap<String, String>()
    private val delayWaitLogged = HashSet<String>()
    private val filterWaitLogged = HashSet<String>()
    /** Explicitly enabled apps waiting on a one-shot delayed attach (works even if autoAttach is off). */
    private val delayedAttach = HashMap<String, Long>()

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

    /** Drops any pending one-shot delayed attach (e.g. after the app's timing config changes). */
    fun cancelDelayedAttach(pkg: String) {
        runCatching { post { delayedAttach.remove(pkg) } }
    }

    /** Schedules a one-shot delayed attach on the watcher worker (used when enabling an app with delay > 0). */
    fun requestDelayedAttach(pkg: String, delaySec: Int) {
        val delay = InjectTimingRules.normalizeDelay(delaySec)
        post {
            if (delay > 0) {
                delayedAttach[pkg] = System.currentTimeMillis() + delay * 1000L
                infoLog("delayed attach scheduled for $pkg in ${delay}s")
            }
        }
    }

    /**
     * Schedules an immediate attach attempt off the UI request thread so the
     * app switch returns without waiting for native attach / multi-pid retries.
     */
    fun requestImmediateAttach(pkg: String) {
        post {
            if (runtime.enabledAppConfigs().none { it.pkg == pkg }) return@post
            try {
                runtime.attach(pkg, "enabled")
            } catch (t: Throwable) {
                val ce = t as? CoreException
                if (ce?.code == "APP_NOT_RUNNING") return@post
                infoLog("attach on enable $pkg failed: ${ce?.message ?: t.message}")
            }
        }
    }

    /** Schedules a detach on the watcher worker after the UI has already saved enabled=false. */
    fun requestDetach(pkg: String, reason: String = "disabled") {
        post {
            runCatching { runtime.detach(pkg, reason) }
                .onFailure { infoLog("detach $pkg failed: ${it.message}") }
        }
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
        if (!server.serverInfo.connected) {
            runtime.sweepDetachedSessions()
            return
        }
        val apps = runtime.enabledAppConfigs()
        if (apps.isEmpty()) {
            runtime.sweepDetachedSessions()
            return
        }
        val tickStartedAt = System.currentTimeMillis()
        // Cheap native health check first: drop sessions whose frida connection died
        // even if process enumeration is temporarily empty or fails.
        runtime.sweepDetachedSessions()
        val procs = runtime.listProcesses()
        if (procs.isEmpty()) return
        val alivePids = procs.map { it.pid }.toSet()

        if (delayedAttach.isNotEmpty()) {
            val nowMs = System.currentTimeMillis()
            val due = delayedAttach.filterValues { it <= nowMs }.keys.toList()
            for (pkg in due) {
                delayedAttach.remove(pkg)
                if (runtime.enabledAppConfigs().none { it.pkg == pkg }) {
                    infoLog("delayed attach $pkg skipped: app is no longer enabled")
                    continue
                }
                infoLog("delayed attach $pkg started [enabled]")
                try {
                    runtime.attach(pkg, "enabled")
                } catch (t: Throwable) {
                    infoLog("delayed attach $pkg failed: ${t.message}")
                }
            }
        }

        // prune sessions whose process vanished without a detach event
        runtime.pruneDeadSessions(alivePids, tickStartedAt)

        if (!settings.autoAttach) return
        for (cfg in apps) {
            val pkg = cfg.pkg
            if (!cfg.autoAttach) continue
            val includeSub = settings.autoAttachSubprocess && cfg.autoAttachSubprocess
            val filter = cfg.processFilter
            val explicitMulti = filter.isNotBlank() || includeSub
            val resolvedPids = ProcessMatch.resolvePids(procs, pkg, includeSub, runtime.appUid(pkg), cfg.appName, filter)
            val pids = ProcessMatch.targetPids(resolvedPids, explicitMulti)
            val previous = lastPids[pkg]
            if (pids != previous) {
                lastPids[pkg] = pids
                frozenNotice.remove(pkg)
                if (pids.isNotEmpty()) {
                    val appUid = runtime.appUid(pkg)
                    val desc = procs.filter {
                        it.pid in pids || (appUid > 0 && it.uid == appUid && !it.name.startsWith("$pkg:"))
                    }.joinToString(",") { p ->
                        "${p.pid}:${p.name}" +
                            (if (p.uid > 0) "(uid=${p.uid}" + (if (p.ppid > 0) ",ppid=${p.ppid}" else "") + ")" else "")
                    }
                    infoLog("watcher: matched $pkg pid=$desc")
                    // A new process instance deserves an immediate try even if the previous
                    // one failed to attach (e.g. it was frozen while starting).
                    runtime.resetBackoff(pkg)
                    filterWaitLogged.remove("$pkg|$filter")
                } else if (!previous.isNullOrEmpty()) {
                    infoLog("watcher: $pkg process gone")
                }
            }
            if (pids.isEmpty()) {
                pidSeenAt.remove(pkg)
                delayConfigKey.remove(pkg)
                delayWaitLogged.removeAll { it.startsWith("$pkg|") }
                if (InjectTimingRules.filterTokens(filter).isNotEmpty()) {
                    val key = "$pkg|$filter"
                    if (filterWaitLogged.add(key)) {
                        infoLog("watcher: $pkg 等待匹配进程名出现（过滤：$filter）")
                    }
                }
                continue
            }
            filterWaitLogged.remove("$pkg|$filter")
            if (fuse.isFused(pkg)) continue
            val attached = runtime.sessionPidsSnapshot(pkg)
            val missing = when {
                explicitMulti -> pids.filter { it !in attached }
                // Single-main mode: if this package already has a healthy session
                // (including a fallback session after the preferred pid failed),
                // do not keep creating sessions for other same-name processes.
                attached.isNotEmpty() -> emptyList()
                else -> pids
            }
            if (missing.isEmpty()) continue
            val now = System.currentTimeMillis()
            val delaySec = InjectTimingRules.normalizeDelay(cfg.injectDelaySec)
            val cfgKey = "$delaySec|$filter"
            if (delayConfigKey[pkg] != cfgKey) {
                delayConfigKey[pkg] = cfgKey
                pidSeenAt.remove(pkg)
                delayWaitLogged.removeAll { it.startsWith("$pkg|") }
            }
            val ready: List<Int>
            if (delaySec > 0) {
                val seen = pidSeenAt.getOrPut(pkg) { HashMap() }
                // Keep timers only for processes that still exist; every new PID starts
                // its own countdown, so newly spawned subprocesses cannot keep postponing
                // already-mature PIDs.
                seen.keys.retainAll(pids.toSet())
                for (pid in missing) seen.putIfAbsent(pid, now)
                ready = missing.filter { !InjectDelayGate.shouldWait(seen[it] ?: now, now, delaySec) }
                val waiting = missing.filter { it !in ready }
                for (pid in waiting) {
                    if (delayWaitLogged.add("$pkg|$pid")) {
                        infoLog("watcher: $pkg 命中进程 pid=$pid，延迟 ${delaySec}s 后自动注入")
                    }
                }
                if (ready.isEmpty()) continue
            } else {
                ready = missing
                pidSeenAt.remove(pkg)
                delayWaitLogged.removeAll { it.startsWith("$pkg|") }
            }
            if (now < runtime.backoffState(pkg).nextAttemptAt) continue
            val key = ready.sorted().joinToString(",")
            for (pid in ready) delayWaitLogged.remove("$pkg|$pid")
            if (ready.all { runtime.isFrozen(it) }) {
                if (frozenNotice[pkg] != key) {
                    frozenNotice[pkg] = key
                    log("auto-attach $pkg: 目标进程看似冻结/暂停 (pid=$key)，仍尝试注入")
                }
            } else {
                frozenNotice.remove(pkg)
            }
            infoLog("auto-attach $pkg started (pid=$key) [watcher]")
            try {
                if (explicitMulti) {
                    runtime.attach(pkg, "watcher", onlyPids = ready.toSet())
                } else {
                    runtime.attach(pkg, "watcher")
                }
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
