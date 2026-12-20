package com.andhook.app.core.frida

import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs whitelisted commands through `su -c` with a per-call timeout.
 * Commands must come from [RootCommands] (defense-in-depth via [RootCommands.isAllowed]).
 */
class SuManager(private val logger: (String) -> Unit = {}) {

    data class Result(val exitCode: Int, val output: String, val error: String = "") {
        val ok: Boolean get() = exitCode == 0
    }

    /** Result of root activation detection shown on the home screen and in diagnostics. */
    data class RootStatus(
        val active: Boolean,
        val suPresent: Boolean,
        val manager: String = "",
        val reason: String = "",
        val checkedAt: Long = 0L,
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "active" to active,
            "suPresent" to suPresent,
            "manager" to manager,
            "reason" to reason,
            "checkedAt" to checkedAt,
        )
    }

    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "andhook-su").apply { isDaemon = true }
    }

    @Volatile
    private var cachedRoot: RootStatus? = null
    private val rootLock = Any()

    fun run(command: String, timeoutSec: Long = 20): Result {
        if (!RootCommands.isAllowed(command)) {
            logger("blocked non-whitelisted root command")
            return Result(-1, "", "command rejected by whitelist")
        }
        val current = AtomicReference<Process?>()
        val future = pool.submit(Callable {
            val pb = ProcessBuilder("su", "-c", command)
            pb.redirectErrorStream(true)
            val process = pb.start()
            current.set(process)
            runCatching { process.outputStream.close() }
            val text = runCatching {
                process.inputStream.bufferedReader().use { it.readText() }
            }.getOrDefault("")
            val code = process.waitFor()
            Result(code, text.trim())
        })
        return try {
            future.get(timeoutSec, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            runCatching { current.get()?.destroy() }
            Result(-1, "", "timeout after ${timeoutSec}s")
        } catch (e: Exception) {
            val cause = e.cause ?: e
            Result(-1, "", cause.message ?: "su execution failed")
        }
    }

    /** True when `su` exists and yields uid 0. Successful results are cached; failures cached briefly. */
    fun isRootAvailable(force: Boolean = false): Boolean = rootStatus(force).active

    /**
     * Detects whether root is activated: checks for a su binary, then asks it for `id`.
     * A successful grant is cached; failures/timeouts are cached for [FAIL_CACHE_MS] to avoid
     * re-prompting the root manager on every status refresh. Pass [force] to re-check.
     */
    fun rootStatus(force: Boolean = false): RootStatus {
        val cached = cachedRoot
        if (!force && cached != null &&
            (cached.active || System.currentTimeMillis() - cached.checkedAt < FAIL_CACHE_MS)
        ) {
            return cached
        }
        synchronized(rootLock) {
            val again = cachedRoot
            if (!force && again != null &&
                (again.active || System.currentTimeMillis() - again.checkedAt < FAIL_CACHE_MS)
            ) {
                return again
            }
            val status = detectRoot()
            cachedRoot = status
            return status
        }
    }

    private fun detectRoot(): RootStatus {
        val now = System.currentTimeMillis()
        if (!suBinaryPresent()) {
            return RootStatus(false, false, "", "未检测到 su（未 root 或已隐藏）", now)
        }
        val r = run(RootCommands.id(), timeoutSec = ROOT_CHECK_TIMEOUT_SEC)
        if (r.ok && hasRootUid(r.output)) {
            val manager = detectManager()
            logger("root shell available" + if (manager.isNotBlank()) " ($manager)" else "")
            return RootStatus(true, true, manager, "已获得 root 授权", now)
        }
        val reason = when {
            r.error.contains("timeout", ignoreCase = true) -> "等待 root 授权超时"
            r.error.isNotBlank() -> "su 执行失败：${r.error.take(80)}"
            else -> "已检测到 su，但未获得 root 权限"
        }
        return RootStatus(false, true, "", reason, now)
    }

    private fun suBinaryPresent(): Boolean {
        val common = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
            "/debug_ramdisk/su", "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su",
        )
        if (common.any { File(it).exists() }) return true
        val path = System.getenv("PATH") ?: return false
        return path.split(':').any { dir -> dir.isNotBlank() && File(dir, "su").exists() }
    }

    private fun detectManager(): String {
        val output = runCatching {
            val p = ProcessBuilder("su", "-v").redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().use { it.readText() }
            if (!p.waitFor(2, TimeUnit.SECONDS)) {
                p.destroy()
                ""
            } else {
                text
            }
        }.getOrDefault("")
        return managerFromVersion(output)
    }

    companion object {
        private const val FAIL_CACHE_MS = 15_000L
        private const val ROOT_CHECK_TIMEOUT_SEC = 6L

        fun hasRootUid(output: String): Boolean = Regex("\\buid=0(?![0-9])").containsMatchIn(output)

        fun managerFromVersion(version: String): String {
            val l = version.lowercase()
            return when {
                l.contains("magisk") -> "Magisk"
                l.contains("kernelsu") || l.contains("ksu") -> "KernelSU"
                l.contains("apatch") -> "APatch"
                l.isNotBlank() -> "su"
                else -> ""
            }
        }
    }
}
