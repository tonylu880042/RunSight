package com.runsight.mobile.domain

import kotlin.math.roundToInt

/** 僅用未經重力校正的原始畫面判斷取景。 */
enum class Framing {
    CENTER, CLOSER, WIDER, HEAD, FEET, CLEAR, UNKNOWN;

    companion object {
        fun check(f: PoseFrame, width: Int, height: Int, hipX: Double, torso: Double, ultraWide: Boolean): Framing {
            if (width <= 0 || height <= 0 || !hipX.isFinite() || !torso.isFinite()) return UNKNOWN
            if (hipX / width !in 0.20..0.80) return CENTER
            if (torso / height < (if (ultraWide) 0.10 else 0.15)) return CLOSER
            if (torso / height > 0.36) return WIDER
            fun visible(i: Int): Boolean {
                val p = f[i]
                return p.score >= 0.40f && p.x / width in 0.02f..0.98f && p.y / height in 0.02f..0.98f
            }
            if (listOf(0, 3, 4, 17).none(::visible)) return HEAD
            for (j in 0..1) {
                if (!visible(15+j) || !(visible(20+j) || visible(24+j))) return FEET
            }
            return CLEAR
        }
    }
}

internal class FramingWindow {
    private val recent = ArrayDeque<Pair<Long, Framing>>()
    private var stable = Framing.UNKNOWN
    fun clear() {
        recent.clear()
        stable = Framing.UNKNOWN
    }
    fun observe(value: Framing, ts: Long) {
        recent.removeAll { ts - it.first > 800 || it.first >= ts }
        if (recent.isEmpty()) stable = Framing.UNKNOWN
        recent.addLast(ts to value)
        if (recent.size >= 5 && ts - recent.first().first >= 400) {
            val counts = recent.groupingBy { it.second }.eachCount()
            val winner = counts.entries.firstOrNull { it.value * 3 >= recent.size * 2 }
            if (winner != null) stable = winner.key
            else if ((counts[stable] ?: 0) * 3 < recent.size) stable = Framing.UNKNOWN
        }
    }
    fun result(ts: Long): Framing {
        if (recent.size < 5 || ts - recent.last().first > 500 ||
            recent.last().first - recent.first().first < 400) return Framing.UNKNOWN
        return stable
    }
}

enum class CoachingMetric {
    CADENCE, BOUNCE, PELVIS, BALANCE, STRIDE, LEAN, BELT;

    fun supported(p: CameraPosition) = when (this) {
        PELVIS -> p.measuresLateral
        STRIDE, BELT -> p.measuresSagittal
        LEAN -> !p.measuresLateral
        else -> true
    }
}

// 依 Wire 精度判讀，斜角不直接給前傾指令。
fun GaitMetrics.availableCoaching(): List<CoachingMetric> {
    if (runnerLock != RunnerLock.LOCKED || cameraMismatch || !confidence.isFinite() ||
        (confidence * 100).roundToInt() !in 50..100) return emptyList()
    fun ok(key: String, projected: Boolean = false): Boolean {
        val minimum = if (projected && cameraPosition.isFullMetrics) 65 else 50
        val score = metricConfidence[key] ?: confidence
        return score.isFinite() && (score * 100).roundToInt() in minimum..100
    }
    fun timed(v: Sided<Double>?) = v != null && v.left > 0 && v.right > 0
    return CoachingMetric.entries.filter { metric ->
        metric.supported(cameraPosition) && when (metric) {
            CoachingMetric.CADENCE -> (cadenceSpm ?: 0.0) > 0 && ok("cadence_spm")
            CoachingMetric.BOUNCE -> verticalOscillationCm != null && ok("vertical_oscillation_cm")
            CoachingMetric.PELVIS -> pelvicDropMaxDeg != null && ok("pelvic_drop_max_deg", true)
            CoachingMetric.BALANCE -> (timed(stepTimeMs) && ok("step_time_ms")) ||
                (cameraPosition.measuresSagittal && timed(groundContactMs) && ok("ground_contact_ms", true))
            CoachingMetric.STRIDE -> overstrideCm != null && kneeFlexionDeg != null &&
                ok("overstride_cm", true) && ok("knee_flexion_deg", true)
            CoachingMetric.LEAN -> trunkLeanDeg != null && ok("trunk_lean_deg", true)
            CoachingMetric.BELT -> beltPositionCm != null && ok("belt_position_cm", true)
        }
    }
}

fun GaitMetrics.setupHint(): String = when {
    cameraMismatch -> "position"
    runnerLock == RunnerLock.LOST || runnerLock == RunnerLock.UNCERTAIN -> "relock"
    framing == Framing.CLOSER || framing == Framing.WIDER -> framing.name.lowercase()
    runnerLock != RunnerLock.LOCKED -> if (framing == Framing.CLEAR || framing == Framing.UNKNOWN) "searching" else framing.name.lowercase()
    confidence < 0.495 -> "unstable"
    (estimatedObliqueDeg?.roundToInt() ?: 40) >= 60 -> if (kotlin.math.abs(cameraYawDeg) < 90) "toward_back" else "toward_front"
    framing == Framing.CENTER -> "center"
    (estimatedObliqueDeg?.roundToInt() ?: 40) <= 30 -> "toward_side"
    framing == Framing.HEAD || framing == Framing.FEET -> framing.name.lowercase()
    pelvisLimited -> "hips"
    stepCount < 3 || framing == Framing.UNKNOWN || (cameraPosition.isFullMetrics && estimatedObliqueDeg == null) -> "checking"
    else -> "clear"
}

fun GaitMetrics.cameraSetup(): Map<String, Any> = buildMap {
    put("hint", setupHint())
    put("framing", framing.name.lowercase())
    put("available", availableCoaching().map { it.name.lowercase() })
    if (runnerLock == RunnerLock.LOCKED && !cameraMismatch) {
        estimatedObliqueDeg?.let { put("oblique_deg", it.roundToInt()) }
    }
}
