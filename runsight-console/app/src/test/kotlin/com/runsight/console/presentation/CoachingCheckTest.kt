package com.runsight.console.presentation

import com.runsight.console.domain.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoachingCheckTest {
    private val config = CoachingConfig()
    private val m = GaitMetrics(175.0, 6.0, null, null, null, 0.9, 10,
        camera = CameraContext(CameraPosition.BACK_LEFT, -45.0),
        setup = CameraSetup("clear", "clear", 45, CoachingMetric.entries.toSet()))
    private val idle = CoachUi(peer = Peer("Phone", false), metrics = m,
        treadmill = TreadmillState(WorkoutStatus.IDLE, 0.0, 0.0, null, 0, 0.0))

    @Test fun pairingAndWorkoutAutomaticallySelectLayout() {
        assertNull(idle.copy(peer = null).consoleGuide(config))
        for (status in WorkoutStatus.entries) {
            val ui = idle.copy(treadmill = idle.treadmill!!.copy(status = status))
            val guide = requireNotNull(ui.consoleGuide(config))
            assertEquals(status == WorkoutStatus.IDLE || status == WorkoutStatus.PAUSED, guide.expanded)
            assertEquals(setOf(CoachingMetric.CADENCE, CoachingMetric.BOUNCE), guide.setup.available)
            assertEquals(6, guide.supportedCount)
            assertFalse(guide.supports(CoachingMetric.LEAN))
        }
    }

    @Test fun noStaleCapabilitiesOnLossOrTimeout() {
        for (sample in listOf(null, m.copy(confidence = 0.0, setup = null),
            m.copy(camera = m.camera.copy(runnerLocked = false)),
            m.copy(camera = m.camera.copy(mismatch = true)))) {
            val guide = requireNotNull(idle.copy(metrics = sample).consoleGuide(config))
            assertTrue(guide.setup.available.isEmpty())
            assertNull(guide.setup.obliqueDeg)
        }
        assertNull(idle.copy(metrics = m.copy(setup = null)).consoleGuide(config))
    }

    @Test fun onlyRunningWithPersonalBaselineShowsFatigue() {
        val ui = idle.copy(treadmill = idle.treadmill!!.copy(status = WorkoutStatus.RUNNING, speedKmh = 10.0),
            coaching = CoachingOutput(SessionPhase.GUARDING, null, false, baseline = Baseline(6.0, null, 175.0)))
        assertTrue(ui.consoleGuide(config)!!.fatigue)
        assertFalse(ui.copy(coaching = ui.coaching.copy(recalibrating = true)).consoleGuide(config)!!.fatigue)
        assertFalse(ui.copy(treadmill = ui.treadmill!!.copy(status = WorkoutStatus.PAUSED)).consoleGuide(config)!!.fatigue)
    }
}
