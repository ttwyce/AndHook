package com.andhook.app.core.frida

/**
 * Circuit breaker for auto-attach (DESIGN §3.6 / §6.6):
 *  - N consecutive attach/load failures (default 3) -> fused
 *  - >= 2 target crashes within 30 s -> fused
 *  - manual recovery ([clear]) resets everything
 */
class FusePolicy(
    private val threshold: Int = 3,
    private val crashWindowMs: Long = 30_000L,
    private val crashLimit: Int = 2,
) {
    data class State(
        val consecutiveFailures: Int = 0,
        val crashTimes: List<Long> = emptyList(),
        val fused: Boolean = false,
        val reason: String = "",
        val fusedAt: Long = 0L,
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "consecutiveFailures" to consecutiveFailures,
            "fused" to fused,
            "reason" to reason,
            "fusedAt" to fusedAt,
        )
    }

    private val states = HashMap<String, State>()

    @Synchronized
    fun recordFailure(pkg: String, reason: String, now: Long): State {
        val prev = states[pkg] ?: State()
        if (prev.fused) return prev
        val failures = prev.consecutiveFailures + 1
        val next = if (failures >= threshold) {
            prev.copy(
                consecutiveFailures = failures,
                fused = true,
                reason = "连续 $failures 次注入失败：$reason",
                fusedAt = now,
            )
        } else {
            prev.copy(consecutiveFailures = failures)
        }
        states[pkg] = next
        return next
    }

    @Synchronized
    fun recordSuccess(pkg: String): State {
        val prev = states[pkg] ?: State()
        if (prev.fused) return prev
        val next = prev.copy(consecutiveFailures = 0)
        states[pkg] = next
        return next
    }

    @Synchronized
    fun recordCrash(pkg: String, now: Long, summary: String = ""): State {
        val prev = states[pkg] ?: State()
        if (prev.fused) return prev
        val recent = (prev.crashTimes + now).filter { now - it <= crashWindowMs }
        val next = if (recent.size >= crashLimit) {
            prev.copy(
                crashTimes = recent,
                fused = true,
                reason = "目标 30 秒内崩溃 ${recent.size} 次" + if (summary.isNotBlank()) "：$summary" else "",
                fusedAt = now,
            )
        } else {
            prev.copy(crashTimes = recent)
        }
        states[pkg] = next
        return next
    }

    @Synchronized
    fun clear(pkg: String) {
        states.remove(pkg)
    }

    @Synchronized
    fun isFused(pkg: String): Boolean = states[pkg]?.fused == true

    @Synchronized
    fun state(pkg: String): State = states[pkg] ?: State()

    @Synchronized
    fun snapshot(): Map<String, State> = HashMap(states)
}