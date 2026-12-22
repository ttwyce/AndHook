package com.andhook.app.core

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Routes facade requests onto independent lanes so a slow mutation/native
 * attach never blocks cheap UI reads, and icon encoding never blocks either.
 *
 *  - write lane: single thread, preserves ordering for all state mutations
 *  - read lane: small pool for list/detail/status reads
 *  - icon lane: single thread for lazy app icon encoding
 */
class FacadeLanes(
    private val writeExecutor: ExecutorService,
    private val readExecutor: ExecutorService,
    private val iconExecutor: ExecutorService,
) {
    fun isReadMethod(method: String): Boolean = method in READ_METHODS

    fun isIconMethod(method: String): Boolean = method in ICON_METHODS

    fun <T> submit(method: String, timeoutSec: Long = 60, block: () -> T): T {
        val laneName = when {
            isIconMethod(method) -> "icon"
            isReadMethod(method) -> "read"
            else -> "write"
        }
        // The single write lane may invoke internal helpers synchronously.
        if (laneName == "write" && Thread.currentThread().name == "andhook-facade") {
            return block()
        }
        val executor = when (laneName) {
            "icon" -> iconExecutor
            "read" -> readExecutor
            else -> writeExecutor
        }
        val future = executor.submit(Callable { block() })
        return try {
            future.get(timeoutSec, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is CoreException) throw cause
            throw CoreException("INTERNAL", cause?.message ?: "internal error", "")
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw CoreException("TIMEOUT", "operation timed out after ${timeoutSec}s")
        }
    }

    fun shutdownNow() {
        runCatching { writeExecutor.shutdownNow() }
        runCatching { readExecutor.shutdownNow() }
        runCatching { iconExecutor.shutdownNow() }
    }

    companion object {
        val ICON_METHODS: Set<String> = setOf(
            "appIcons", "appIcon",
        )

        val READ_METHODS: Set<String> = setOf(
            "getStatus", "getSettings", "ping", "serverStatus",
            "appList", "appGet", "appPid",
            "hookList", "hookGet", "hookExportJs",
            "extensionGet", "extensionOptions",
            "listScripts", "scriptOverview", "scriptGet", "scriptCheck", "scriptStatus", "scriptTemplates", "scriptLogs",
            "getRecords", "recordList", "recordGet", "recordStats", "recordExport",
            "logList", "logSessions", "logExport", "getEngineLogs",
            "dexFiles", "dexParse", "dexDumpProfiles", "dexDumpList", "dexDumpParse", "smaliParse",
            "netCaptureStatus", "netList", "netBody",
            "configExport", "deviceInfo", "mcpInfo", "diagnosticsExport", "diagRun",
        )
    }
}