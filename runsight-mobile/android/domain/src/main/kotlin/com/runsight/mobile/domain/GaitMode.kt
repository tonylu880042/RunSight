package com.runsight.mobile.domain

enum class GaitMode { UNKNOWN, WALKING, SLOW_JOG, RUNNING }

/** Causal display/coaching modes. Thresholds are product heuristics, not measured flight time. */
internal class GaitModeTracker {
    private var stable = GaitMode.UNKNOWN
    private var pending = GaitMode.UNKNOWN
    private var lastVote = -1L
    private var lastGood = -1L

    fun update(now: Long, steps: List<Long>, spm: Double?, bounce: Double?, supportMs: Double?): GaitMode {
        // A repeated metrics packet cannot cast another vote.
        if (now - lastGood > 1000) {
            stable = GaitMode.UNKNOWN
            pending = GaitMode.UNKNOWN
        }
        if (spm == null || spm !in 65.0..240.0 || steps.size < 4 ||
            now - steps.last() !in 0L..(120000 / spm).toLong().coerceAtMost(1100)) return GaitMode.UNKNOWN
        val period = 60000 / spm
        val intervals = steps.takeLast(4).zipWithNext { a, b -> (b-a) / period }
        if (intervals.count { it in .65..1.35 } < 2) return GaitMode.UNKNOWN
        val ratio = supportMs?.div(period)
        val jogging = when {
            ratio != null && ratio in 1.06..1.65 -> false
            ratio != null && ratio in 0.35..0.94 -> true
            bounce == null || bounce !in 1.0..20.0 -> return GaitMode.UNKNOWN
            spm <= 125 || (spm <= 140 && bounce <= 4) -> false
            (spm >= 135 && bounce >= 5) || (spm >= 160 && bounce >= 2.5) -> true
            else -> return GaitMode.UNKNOWN
        }
        val threshold = when (stable) {
            GaitMode.RUNNING -> 161
            GaitMode.SLOW_JOG -> 169
            else -> 165
        }
        val candidate = when {
            !jogging -> GaitMode.WALKING
            spm >= threshold -> GaitMode.RUNNING
            else -> GaitMode.SLOW_JOG
        }
        lastGood = now
        if (steps.last() > lastVote) {
            if (pending == candidate) stable = candidate
            pending = candidate
            lastVote = steps.last()
        }
        return if (stable == candidate) stable else GaitMode.UNKNOWN
    }
}
