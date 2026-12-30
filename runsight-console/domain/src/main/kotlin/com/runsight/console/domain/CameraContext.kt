package com.runsight.console.domain

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

enum class CameraPosition {
    FRONT, FRONT_RIGHT, RIGHT, BACK_RIGHT, BACK, BACK_LEFT, LEFT, FRONT_LEFT;

    val sideOn get() = this == LEFT || this == RIGHT
    val straight get() = this == FRONT || this == BACK
    val oblique get() = !sideOn && !straight
}

data class CameraContext(
    val position: CameraPosition? = null,
    val yawDeg: Double? = null,
    val lens: String? = null,
    val epoch: String? = null,
    val mismatch: Boolean = false,
    val runnerLocked: Boolean = true,
) {
    // 左右由 sin 的符號決定，前後由 cos 的符號決定。舊版沒有 yaw 時僅採用已選方位。
    val conflicted: Boolean get() {
        if (mismatch) return true
        val yaw = radians ?: return false
        val x = sin(yaw)
        val z = cos(yaw)
        return when (position) {
            CameraPosition.FRONT -> z >= 0 || abs(x) >= 0.30
            CameraPosition.BACK -> z <= 0 || abs(x) >= 0.30
            CameraPosition.LEFT -> x >= 0 || abs(z) >= 0.30
            CameraPosition.RIGHT -> x <= 0 || abs(z) >= 0.30
            CameraPosition.BACK_LEFT -> x > -0.30 || z < 0.30
            CameraPosition.BACK_RIGHT -> x < 0.30 || z < 0.30
            CameraPosition.FRONT_LEFT -> x > -0.30 || z > -0.30
            CameraPosition.FRONT_RIGHT -> x < 0.30 || z > -0.30
            null -> false
        }
    }

    // 同一組座標系內的自動角度微調不應反覆重建基準。
    fun changedFrom(old: CameraContext) =
        runnerLocked != old.runnerLocked || position != old.position || lens != old.lens || epoch != old.epoch ||
            (yawDeg != null && old.yawDeg != null && abs(Math.IEEEremainder(yawDeg - old.yawDeg, 360.0)) >= 15.0)

    private val radians get() = yawDeg?.let(Math::toRadians)
    val lateral get() = position?.sideOn != true && radians?.let { abs(cos(it)) >= 0.30 } != false
    val sagittal get() = position?.straight != true && radians?.let { abs(sin(it)) >= 0.30 } != false
    val priority get() = when {
        position?.sideOn == true -> sidePriority
        position?.straight == true -> straightPriority
        position?.oblique == true -> obliquePriority
        else -> Issue.entries
    }

    private companion object {
        val sidePriority = listOf(Issue.FORM_FATIGUE, Issue.OVERSTRIDE, Issue.TRUNK_LEAN,
            Issue.BELT_DRIFT, Issue.CADENCE_LOW, Issue.VERTICAL_OSCILLATION_HIGH, Issue.ASYMMETRY)
        val straightPriority = listOf(Issue.FORM_FATIGUE, Issue.PELVIC_DROP, Issue.ASYMMETRY,
            Issue.CADENCE_LOW, Issue.VERTICAL_OSCILLATION_HIGH)
        val obliquePriority = listOf(Issue.FORM_FATIGUE, Issue.PELVIC_DROP, Issue.CADENCE_LOW,
            Issue.VERTICAL_OSCILLATION_HIGH, Issue.ASYMMETRY, Issue.OVERSTRIDE, Issue.BELT_DRIFT, Issue.CHECK_SIDE_VIEW)
    }
}

/** HUD 和判斷引擎共用同一份可用量測。v1 舊手機缺個別信心值時沿用整體分數。 */
fun GaitMetrics.reliable(minConfidence: Double = 0.5): GaitMetrics {
    val valid = camera.runnerLocked && !camera.conflicted && confidence in minConfidence..1.0
    fun ok(key: String, projected: Boolean = false): Boolean {
        val threshold = if (projected && camera.position?.oblique == true) maxOf(minConfidence, 0.65) else minConfidence
        return valid && (metricConfidence[key] ?: confidence) in threshold..1.0
    }
    return copy(
        confidence = if (camera.runnerLocked) confidence else 0.0,
        gaitMode = gaitMode?.let {
            if (valid && ok("cadence_spm") && cadenceSpm != null && cadenceSpm in 65.0..240.0) it
            else GaitMode.UNKNOWN
        },
        motion = motion?.takeIf { valid },
        cadenceSpm = cadenceSpm?.takeIf { ok("cadence_spm") && it.isFinite() && it > 0 },
        verticalOscillationCm = verticalOscillationCm?.takeIf { ok("vertical_oscillation_cm") && it.isFinite() },
        pelvicTiltDeg = pelvicTiltDeg?.takeIf { camera.lateral && ok("pelvic_tilt_deg", true) && it.isFinite() },
        pelvicDropMaxDeg = pelvicDropMaxDeg?.takeIf { camera.lateral && ok("pelvic_drop_max_deg", true) &&
            it.left.isFinite() && it.right.isFinite() },
        stepTimeMs = stepTimeMs?.takeIf { ok("step_time_ms") && it.validTimes() },
        groundContactMs = groundContactMs?.takeIf { camera.sagittal && ok("ground_contact_ms", true) && it.validTimes() },
        trunkLeanDeg = trunkLeanDeg?.takeIf { camera.sagittal && ok("trunk_lean_deg", true) && it.isFinite() },
        beltPositionCm = beltPositionCm?.takeIf { camera.sagittal && ok("belt_position_cm", true) && it.isFinite() },
        overstrideCm = overstrideCm?.takeIf { camera.sagittal && ok("overstride_cm", true) && it.isFinite() },
        kneeFlexionDeg = kneeFlexionDeg?.takeIf { camera.sagittal && ok("knee_flexion_deg", true) && it.isFinite() },
    )
}

private fun Sided<Double>.validTimes() = left.isFinite() && right.isFinite() && left > 0 && right > 0

/** Legacy phones omit setup. Never assign a side while the phone requests repositioning. */
internal val GaitMetrics.hasReliableTimingView: Boolean
    get() = setup == null || setup.hint == "clear"
