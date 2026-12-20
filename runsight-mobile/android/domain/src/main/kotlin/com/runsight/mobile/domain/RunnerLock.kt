package com.runsight.mobile.domain

import kotlin.math.hypot

enum class RunnerLock { SEARCHING, LOCKED, UNCERTAIN, LOST }

/** 相機將未濾波的 Halpe-26 轉為觀測值。色樣僅供本機比對，三通道範圍各為 0..255。 */
data class RunnerObservation(
    val x: Double,
    val y: Double,
    val length: Double,
    val inLane: Boolean,
    val color: List<Double>? = null,
    val camera: Boolean = true,
    val framing: Framing = Framing.UNKNOWN,
) {
    companion object {
        fun from(f: PoseFrame, width: Int = 0, height: Int = 0, ultraWide: Boolean = false,
                 color: List<Double>? = null): RunnerObservation {
            fun center(i: Int, j: Int): Pair<Double, Double> {
                val points = listOf(f[i], f[j]).filter { it.score >= 0.3f }
                return points.map { it.x.toDouble() }.average() to points.map { it.y.toDouble() }.average()
            }
            val (x, y) = center(Halpe26.L_HIP, Halpe26.R_HIP)
            val (sx, sy) = center(Halpe26.L_SHOULDER, Halpe26.R_SHOULDER)
            val length = hypot(x - sx, y - sy)
            val camera = width != 0 || height != 0
            val minLength = if (ultraWide) 0.075 else 0.12
            val inLane = length.isFinite() && length >= 1 && (!camera ||
                (width > 0 && height > 0 && x / width in 0.05..0.95 &&
                    y / height in 0.28..0.82 && y - sy > length * 0.55 && length / height in minLength..0.48))
            return RunnerObservation(x, y, length, inLane, color?.toList(), camera,
                Framing.check(f, width, height, x, length, ultraWide))
        }
    }

    fun matches(prior: RunnerObservation): Boolean {
        if (length / prior.length !in 0.72..1.38 || hypot(x - prior.x, y - prior.y) > prior.length * 0.50) return false
        if (color != null && prior.color != null) {
            if (color.size != 3 || prior.color.size != 3) return false
            val diff = color.indices.sumOf { i -> val delta = color[i] - prior.color[i]; delta * delta }
            if (diff > 3 * 95 * 95) return false
        }
        return true
    }
}

internal class RunnerGate {
    var state = RunnerLock.SEARCHING
        private set
    private var anchor: RunnerObservation? = null
    private var lastMatch: Long? = null
    private var hits = 0
    private val separation = mutableMapOf<Int, Double>()
    private var moving = false

    private fun observeLegs(frame: PoseFrame, length: Double) {
        for (i in listOf(Halpe26.L_KNEE, Halpe26.L_ANKLE, Halpe26.L_HEEL)) {
            val a = frame[i]; val b = frame[i + 1]
            if (minOf(a.score, b.score) < 0.4f) continue
            val displacement = (a.y.toDouble() - b.y) / length
            val initial = separation.getOrPut(i) { displacement }
            if (kotlin.math.abs(displacement - initial) >= 0.14) moving = true
        }
    }

    fun miss(ts: Long) {
        hits = 0
        moving = false
        separation.clear()
        val last = lastMatch ?: return
        state = if (ts - last > 500) RunnerLock.LOST else RunnerLock.UNCERTAIN
        if (ts - last > 1500) anchor = null
    }

    fun expire(now: Long) {
        if (lastMatch?.let { now - it > 500 } == true) miss(now)
    }

    fun accept(obs: RunnerObservation, frame: PoseFrame): Boolean {
        val ts = frame.tsMs
        expire(ts)
        if (!obs.inLane || anchor?.let { !obs.matches(it) } == true) {
            miss(ts)
            return false
        }
        val first = lastMatch == null
        anchor = obs
        lastMatch = ts
        if (state == RunnerLock.LOCKED) return true
        hits++
        if (obs.camera) observeLegs(frame, obs.length)
        if ((first && !obs.camera) || (hits >= 5 && (!obs.camera || moving))) state = RunnerLock.LOCKED
        return state == RunnerLock.LOCKED
    }
}
