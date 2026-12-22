package com.andhook.app.core.frida

/**
 * Whitelisted root shell commands (DESIGN §3.5 / §11 SuManager).
 *
 * Every command string executed through [SuManager] is produced here; inputs are
 * restricted to digits (ports, pids) or whitelisted path/package identifiers, and
 * the final string is re-validated by [isAllowed] before execution.
 */
object RootCommands {
    const val DIR = "/data/local/tmp/andhook"
    const val BIN_NAME = "frida-server-arm64"
    const val BIN_PATH = "$DIR/$BIN_NAME"
    const val PID_FILE = "$DIR/server.pid"
    const val LOG_FILE = "$DIR/server.log"
    const val XZ_NAME = "frida-server-arm64.xz"

    /** Asset path inside the APK (packaged by scripts/fetch_frida.sh in release builds). */
    const val ASSET_PATH = "frida/frida-server-arm64.xz"

    private val SAFE_NAME = Regex("^[A-Za-z0-9._-]{1,64}$")
    private val SAFE_CACHE_PATH = Regex("^/[A-Za-z0-9._/-]{1,255}$")
    private val SAFE_PKG = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")

    private fun validPort(port: Int): Int {
        require(port in 1..65535) { "invalid port: $port" }
        return port
    }

    private fun validPid(pid: Int): Int {
        require(pid > 0) { "invalid pid: $pid" }
        return pid
    }

    private fun safeName(name: String): String {
        require(SAFE_NAME.matches(name) && name != "." && name != "..") { "invalid file name: $name" }
        return name
    }

    private fun safePkg(pkg: String): String {
        require(SAFE_PKG.matches(pkg)) { "invalid package name: $pkg" }
        return pkg
    }

    fun ensureDir(): String = "mkdir -p $DIR && chmod 755 $DIR"

    fun id(): String = "id"

    fun testExecutable(): String = "test -x $BIN_PATH"

    fun testFile(name: String): String = "test -f $DIR/${safeName(name)}"

    fun listDir(): String = "ls -l $DIR"

    fun copyFromCache(cachePath: String, name: String): String {
        require(SAFE_CACHE_PATH.matches(cachePath)) { "invalid cache path" }
        return "cp $cachePath $DIR/${safeName(name)}"
    }

    /** Decompress `$DIR/<name>.xz` into the binary (toybox xz, decompress only). */
    fun decompressXz(name: String): String {
        val n = safeName(name)
        return "cd $DIR && xz -d -c $n > $BIN_NAME.tmp && mv $BIN_NAME.tmp $BIN_NAME && chmod 755 $BIN_NAME"
    }

    fun hasXz(): String = "command -v xz"

    fun chmodExec(): String = "chmod 755 $BIN_PATH"

    /** Starts frida-server bound to loopback; writes pid to [PID_FILE]. */
    fun startServer(port: Int): String {
        val p = validPort(port)
        return "cd $DIR && (./$BIN_NAME -l 127.0.0.1:$p > $LOG_FILE 2>&1 < /dev/null & echo \$! > $PID_FILE)"
    }

    fun readPid(): String = "cat $PID_FILE"

    fun isAlive(pid: Int): String = "kill -0 ${validPid(pid)}"

    /** Stops the server recorded in the pid file (and removes the pid file). */
    fun stopServer(): String =
        "if [ -f $PID_FILE ]; then kill \$(cat $PID_FILE) 2>/dev/null; rm -f $PID_FILE; fi; true"

    fun tailLog(lines: Int = 20): String = "tail -n ${lines.coerceIn(1, 200)} $LOG_FILE"

    fun forceStop(pkg: String): String = "am force-stop ${safePkg(pkg)}"

    /** Reads Android 16 cgroup-v2 freezer flag(s) for a PID (prints 0/1; no-op if absent). */
    fun readCgroupFreeze(pid: Int): String {
        val p = validPid(pid)
        return freezeLoop(p, "cat")
    }

    /** Sets cgroup-v2 freezer flag(s) to 0 for a PID so frida can attach to cached apps. */
    fun unfreezePid(pid: Int): String {
        val p = validPid(pid)
        return freezeLoop(p, "echo 0 >")
    }

    private fun freezeLoop(pid: Int, action: String): String =
        "for f in /sys/fs/cgroup/apps/uid_*/pid_$pid/cgroup.freeze /sys/fs/cgroup/*/pid_$pid/cgroup.freeze; " +
            "do [ -f \"\$f\" ] && $action \"\$f\"; done; true"

    /** Launches the launcher activity of [pkg] (monkey is present on AOSP images). */
    fun launchApp(pkg: String): String = "monkey -p ${safePkg(pkg)} -c android.intent.category.LAUNCHER 1"

    /**
     * Full process table readable as root. Needed on Android 16 where an app uid
     * cannot read other processes' /proc entries (hidepid) and Frida reports the
     * app label instead of the package for renamed main processes.
     * Format: PID PPID UID ARGS.
     */
    fun listProcesses(): String = "ps -A -o PID,PPID,UID,ARGS"

    /** Fallback process table using comm/name when a toybox build lacks ARGS. */
    fun listProcessesByName(): String = "ps -A -o PID,PPID,UID,NAME"

    /** Last-resort default process table (`ps -A`), parsed by its PID/PPID/NAME header. */
    fun listProcessesDefault(): String = "ps -A"

    /** Best-effort crash buffer snapshot used to enrich CRASH / EXIT records. */
    fun crashLogcat(): String = "logcat -d -b crash -t 200"

    /** Defense in depth: only strings produced by this object may reach `su -c`. */
    fun isAllowed(command: String): Boolean {
        if (command.isEmpty() || command.length > 512) return false
        return PATTERNS.any { it.matches(command) }
    }

    private fun esc(s: String): String = Regex.escape(s)

    private val START_RE = Regex(
        esc("cd $DIR && (./$BIN_NAME -l 127.0.0.1:") +
            "\\d{1,5}" +
            esc(" > $LOG_FILE 2>&1 < /dev/null & echo \$! > $PID_FILE)")
    )
    private val STOP_RE = Regex(
        esc("if [ -f $PID_FILE ]; then kill \$(cat $PID_FILE) 2>/dev/null; rm -f $PID_FILE; fi; true")
    )
    private val DECOMPRESS_RE = Regex(
        esc("cd $DIR && xz -d -c ") + "[A-Za-z0-9._-]{1,64}" +
            esc(" > $BIN_NAME.tmp && mv $BIN_NAME.tmp $BIN_NAME && chmod 755 $BIN_NAME")
    )
    private val NAME = "[A-Za-z0-9._-]{1,64}"

    private val PATTERNS: List<Regex> = listOf(
        Regex("id"),
        Regex(esc("mkdir -p $DIR && chmod 755 $DIR")),
        Regex(esc("test -x $BIN_PATH")),
        Regex(esc("test -f $DIR/") + NAME),
        Regex(esc("ls -l $DIR")),
        Regex(esc("cp /") + "[A-Za-z0-9._/-]{1,255} " + esc("$DIR/") + NAME),
        DECOMPRESS_RE,
        Regex(esc("command -v xz")),
        Regex(esc("chmod 755 $BIN_PATH")),
        START_RE,
        Regex(esc("cat $PID_FILE")),
        Regex("kill -0 \\d{1,7}"),
        Regex("kill \\d{1,7} 2>/dev/null; true"),
        STOP_RE,
        Regex(esc("tail -n ") + "\\d{1,3} " + esc("$LOG_FILE")),
        Regex("am force-stop [A-Za-z0-9_.]+"),
        Regex("monkey -p [A-Za-z0-9_.]+ -c android\\.intent\\.category\\.LAUNCHER 1"),
        Regex(esc("ps -A -o PID,PPID,UID,ARGS")),
        Regex(esc("ps -A -o PID,PPID,UID,NAME")),
        Regex(esc("ps -A")),
        Regex(esc("logcat -d -b crash -t 200")),
        freezeRegex("cat"),
        freezeRegex("echo 0 >"),
    )

    private fun freezeRegex(action: String): Regex = Regex(
        Regex.escape("for f in /sys/fs/cgroup/apps/uid_*/pid_") + "\\d{1,7}" +
            Regex.escape("/cgroup.freeze /sys/fs/cgroup/*/pid_") + "\\d{1,7}" +
            Regex.escape("/cgroup.freeze; do [ -f \"\$f\" ] && $action \"\$f\"; done; true")
    )
}
