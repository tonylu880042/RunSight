package com.runsight.console.domain

enum class CoachingMetric { CADENCE, BOUNCE, PELVIS, BALANCE, STRIDE, LEAN, BELT }

data class CameraSetup(val hint: String, val framing: String, val obliqueDeg: Int?, val available: Set<CoachingMetric>)

/** Only show mobile claims that survive Console reliability and view checks. */
fun GaitMetrics.liveSetup(): CameraSetup? {
    val report = setup ?: return null
    val m = reliable()
    if (camera.conflicted) return report.copy(hint = "position", available = emptySet(), obliqueDeg = null)
    if (!camera.runnerLocked || confidence !in 0.5..1.0) {
        val hint = report.hint.takeIf { it in setOf("searching", "relock", "center", "closer", "wider", "head", "feet") } ?: "unstable"
        return report.copy(hint = hint, available = emptySet(), obliqueDeg = null)
    }
    val available = report.available.filterTo(mutableSetOf()) {
        when (it) {
            CoachingMetric.CADENCE -> m.cadenceSpm != null
            CoachingMetric.BOUNCE -> m.verticalOscillationCm != null
            CoachingMetric.PELVIS -> m.pelvicDropMaxDeg != null
            CoachingMetric.BALANCE -> m.balanceLeftPct != null
            CoachingMetric.STRIDE -> m.overstrideCm != null && m.kneeFlexionDeg != null
            CoachingMetric.LEAN -> camera.position?.sideOn == true && m.trunkLeanDeg != null
            CoachingMetric.BELT -> m.beltPositionCm != null
        }
    }
    return report.copy(available = available, obliqueDeg = report.obliqueDeg.takeIf { camera.position?.oblique == true })
}

/** Same independent baseline signals as GenerateCoachingAdviceUseCase.degraded. */
fun CameraSetup.canMonitorFatigue(base: Baseline?, minimum: Int): Boolean {
    if (base == null) return false
    return available.count {
        when (it) {
            CoachingMetric.CADENCE -> base.cadenceSpm != null
            CoachingMetric.BOUNCE -> base.voCm != null
            CoachingMetric.PELVIS -> base.pelvicDropDeg != null
            CoachingMetric.LEAN -> base.leanDeg != null
            else -> false
        }
    } >= minimum
}
