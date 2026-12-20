package com.runsight.console.presentation

import com.runsight.console.domain.*
import com.runsight.mobile.domain.GaitModeTracker
import kotlin.math.*

/** Synthetic observations. The mobile classifier and Console coaching engine run unchanged. */
internal class GaitSession {
    private val tracker = GaitModeTracker()
    private val coach = GenerateCoachingAdviceUseCase()
    private val steps = ArrayDeque<Long>()
    private var phase = 0.0
    private var count = 0

    fun frame(ms: Long): CoachUi {
        val seconds = ms / 1000.0
        val speed = when {
            seconds < 7 -> 3.0
            seconds < 119 -> 5.5
            seconds < 163 -> 8.0
            else -> 5.0
        }
        val cadence = when {
            seconds < 7 -> 96.0
            seconds < 16 -> 132.0
            seconds < 108 -> 148.0
            seconds < 115 -> 137.0
            seconds < 119 -> 148.0
            seconds < 163 -> 178.0
            else -> 118.0
        }
        val support = when {
            seconds < 7 -> 760.0
            seconds < 16 -> 514.0
            seconds < 119 -> 310.0
            seconds < 163 -> 244.0
            else -> 598.0
        }
        val bounce = when {
            seconds < 7 -> 2.8
            seconds < 16 -> 3.6
            seconds < 119 -> 5.8
            seconds < 163 -> 7.9
            else -> 3.1
        }
        val now = ms + 5000
        phase += cadence / 600
        if (phase >= 1) {
            phase -= 1
            steps.addLast(now - (phase * 60000 / cadence).roundToLong())
            if (steps.size > 4) steps.removeFirst()
            count++
        }
        val mode = tracker.update(now, steps.toList(), cadence, bounce, support)
        val cycle = PI * (count + phase)
        val hit = steps.lastOrNull()?.let { MotionSample.Contact(if (count%2 == 0) Side.RIGHT else Side.LEFT, it, true) }
        val axes = listOf(.43, .55, .57, .58, .48, -.45).map { cos(cycle + it).toFloat() }
        val strideFault = seconds >= 152 && seconds < 159
        val m = GaitMetrics(cadence, bounce, 2.7*cos(cycle-.8), Sided(3.1, 2.7),
            Sided(60000/cadence, 60000/cadence), .97, count, trunkLeanDeg = 6.0,
            beltPositionCm = 1.4*sin(seconds), groundContactMs = if (support <= 420) Sided(support,support) else null,
            overstrideCm = if (strideFault) 27.0 else 12.0, kneeFlexionDeg = if (strideFault) 14.0 else 24.0,
            camera = CameraContext(CameraPosition.BACK_LEFT, -43.0, "1x", "sim"),
            motion = MotionSample(now, axes, false, hit), gaitMode = GaitMode.valueOf(mode.name))
        val t = TreadmillState(WorkoutStatus.RUNNING, speed, 0.0, null, max(0,ms.toInt()/1000), null)
        val output = coach(m, t, now)
        return CoachUi(TreadmillLink.CONNECTED, t, Peer("Simulated gait", true), m, output,
            economy = calculateRunningEconomy(m,t))
    }
}
