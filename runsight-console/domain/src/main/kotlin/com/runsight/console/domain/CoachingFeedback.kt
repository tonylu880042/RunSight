package com.runsight.console.domain

import kotlin.math.abs
import kotlin.math.max

/** Only camera observations advance the evidence window. An expired cue may still
 * have a pending follow-up, but never across a change of runner or workout load. */
internal class CoachingFeedback(private val config: CoachingConfig) {
    private data class Reading(val at: Long, val m: GaitMetrics)
    private val history = ArrayDeque<Reading>()
    private var load: Pair<Double, Double>? = null
    private var followUp: FollowUp? = null
    private class FollowUp(
        val cue: CoachingAdvice,
        val started: Long,
        val targets: Set<Issue>,
        val before: List<GaitMetrics>,
        val cadence: Double?,
        val lean: Double?,
        val base: Baseline,
    ) {
        var since: Long? = null
        var verified: Long? = null
        var selected = false
    }

    fun clear() {
        history.clear()
        followUp = null
    }

    fun checkLoad(t: TreadmillState) {
        val current = t.speedKmh to t.inclinePct
        if (current != load) clear()
        load = current
    }

    fun observe(now: Long, m: GaitMetrics) {
        val last = history.lastOrNull()
        if (last != null && (last.m.gaitMode != m.gaitMode || now - last.at > 600)) clear()
        if (history.lastOrNull()?.at?.let { it >= now } == true) return
        history.addLast(Reading(now, m))
        while (history.size > 1 && history[1].at <= now - 5000) history.removeFirst()
    }

    fun steadyCadence(): Int? {
        if (history.isEmpty() || history.last().at - history.first().at < 5000) return null
        val rates = history.map { it.m.cadenceSpm ?: return null }
        val median = rates.sorted()[rates.size / 2]
        // Allow occasional quantization noise, but never praise a current excursion.
        if (abs(rates.last() - median) > 5 || rates.count { abs(it - median) <= 5 } * 10 < rates.size * 9) return null
        return kotlin.math.round(median).toInt()
    }

    fun started(now: Long, cue: CoachingAdvice?, drift: Set<Issue>, base: Baseline?, speed: Double?) {
        followUp = null
        if (cue == null || base == null || speed == null ||
            cue.issue == Issue.BELT_DRIFT || cue.issue == Issue.CHECK_SIDE_VIEW ||
            load != (cue.fromSpeedKmh to cue.fromInclinePct)) return
        val readings = history.filter { now - it.at in 0..3500 }
        if (readings.isEmpty() || now - readings.first().at < 3000 || now - readings.last().at > 600) return
        val targets = if (cue.issue == Issue.FORM_FATIGUE) drift else setOf(cue.issue)
        if (targets.isEmpty()) return
        val delta = cue.fromSpeedKmh - speed
        followUp = FollowUp(cue, now, targets, readings.filter { now - it.at <= 3000 }.map { it.m },
            base.cadenceSpm?.plus(delta * config.cadenceSpeedSlopeSpmPerKmh),
            base.leanDeg?.plus(delta * config.leanSpeedSlopeDegPerKmh), base)
    }

    private fun GaitMetrics.drop(side: Side?): Double? = pelvicDropMaxDeg?.let {
        when (side) { Side.LEFT -> it.left; Side.RIGHT -> it.right; null -> max(it.left, it.right) }
    }

    /** null means evidence was lost, false means the original deviation remains. */
    private fun FollowUp.improved(issue: Issue, m: GaitMetrics): Boolean? {
        fun median(value: (GaitMetrics) -> Double?): Double? {
            val data = before.map { value(it) ?: return null }.sorted()
            return data.getOrNull(data.size / 2)
        }
        return when (issue) {
            Issue.CADENCE_LOW -> abs((m.cadenceSpm ?: return null) - (cadence ?: return null)) <= 3
            Issue.ASYMMETRY -> {
                if (!m.hasReliableTimingView || (m.groundContactMs != null) != cue.usesContactTime) return null
                (m.balanceLeftPct ?: return null) in 48.0..52.0
            }
            Issue.VERTICAL_OSCILLATION_HIGH -> {
                val vo = m.verticalOscillationCm ?: return null
                vo <= (median { it.verticalOscillationCm } ?: return null) - .5 &&
                    vo <= config.voMaxCm && vo <= (base.voCm ?: return null) * 1.1
            }
            Issue.PELVIC_DROP -> {
                val worst = m.drop(null) ?: return null
                worst <= config.pelvicDropMaxDeg && worst <= (base.pelvicDropDeg ?: return null) + 2 &&
                    worst <= (median { it.drop(null) } ?: return null) - 1 &&
                    (m.drop(cue.side) ?: return null) <= (median { it.drop(cue.side) } ?: return null) - 1
            }
            Issue.OVERSTRIDE -> {
                val over = m.overstrideCm ?: return null
                val knee = m.kneeFlexionDeg ?: return null
                over <= config.overstrideMaxCm && knee >= config.overstrideMaxKneeFlexionDeg &&
                    over <= (median { it.overstrideCm } ?: return null) - 2
            }
            Issue.TRUNK_LEAN -> {
                val angle = m.trunkLeanDeg ?: return null
                m.camera.position?.sideOn == true && angle in config.leanMinDeg..config.leanMaxDeg &&
                    abs(angle - (lean ?: return null)) <= 3
            }
            else -> null
        }
    }

    fun check(now: Long, m: GaitMetrics, issues: Set<Issue>, active: CoachingAdvice?) {
        val f = followUp ?: return
        val age = now - f.started
        val results = f.targets.map { f.improved(it, m) }
        if (age >= 50000 || (age > 30000 && f.verified == null) || null in results ||
            (active != null && active != f.cue) || issues.any { it != f.cue.issue && it !in f.targets }) {
            followUp = null
        } else if (false in results || issues.isNotEmpty()) {
            if (f.verified != null) followUp = null
            f.since = null
        } else {
            if (f.since == null) f.since = now
            if (age >= 15000 && now - requireNotNull(f.since) >= 5000 && f.verified == null) f.verified = now
        }
    }

    fun display(now: Long): Issue? = followUp?.takeIf { f ->
        f.verified?.let { now - it in 0 until 3000 } == true
    }?.cue?.issue

    fun selectSpeech(now: Long): Issue? {
        val f = followUp ?: return null
        if (f.selected || f.verified == null || now - f.started !in 45000 until 50000) return null
        f.selected = true
        return f.cue.issue
    }

    val speaking get() = followUp?.takeIf { it.selected }?.cue?.issue
}
