package com.andhook.app.core.frida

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

    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "andhook-su").apply { isDaemon = true }
    }

    @Volatile
    private var rootChecked = false

    @Volatile
    private var rootAvailable = false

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

    /** True when `su` exists and yields uid 0. Result is cached after the first success. */
    fun isRootAvailable(force: Boolean = false): Boolean {
        if (rootChecked && !force && rootAvailable) return true
        val r = run("id", timeoutSec = 8)
        rootChecked = true
        val hasUid0 = r.ok && Regex("uid=0\\b").containsMatchIn(r.output)
        if (!rootAvailable && hasUid0) logger("root shell available")
        rootAvailable = hasUid0
        return hasUid0
    }
}