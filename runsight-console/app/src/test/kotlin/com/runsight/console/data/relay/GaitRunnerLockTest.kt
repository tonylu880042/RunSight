package com.runsight.console.data.relay

import com.runsight.console.domain.CameraContext
import com.runsight.console.domain.GenerateCoachingAdviceUseCase
import com.runsight.console.domain.Issue
import com.runsight.console.domain.TreadmillState
import com.runsight.console.domain.WorkoutStatus
import com.runsight.console.domain.reliable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject

class GaitRunnerLockTest {
    private fun packet() = JSONObject("""{
        "confidence":0.98, "cadence_spm":180, "trunk_lean_deg":8, "belt_position_cm":40,
        "metric_confidence":{"cadence_spm":0.99,"trunk_lean_deg":0.99,"belt_position_cm":0.99}
    }""")

    @Test
    fun highPoseScoresCannotOverrideMissingOrUncertainRunnerIdentity() {
        val locked = JSONObject("""{"runner_lock":"locked","camera_epoch":"a"}""").cameraContext(CameraContext())
        for (state in listOf("searching", "uncertain", "lost", "future_state")) {
            val sample = packet().put("runner_lock", state)
            val m = sample.gaitMetrics(sample.cameraContext(locked)).reliable()
            assertNull(m.cadenceSpm, state)
            assertNull(m.trunkLeanDeg, state)
            assertNull(m.beltPositionCm, state)
        }
    }

    @Test
    fun statusPersistsWithinEpochUntilExplicitLock() {
        val status = JSONObject("""{"camera_epoch":"a","tracking":"ok","runner_lock":"uncertain"}""")
        val missing = packet().put("camera_epoch", "a")
        val inherited = missing.cameraContext(status.cameraContext(CameraContext()))
        assertNull(missing.gaitMetrics(inherited).reliable().cadenceSpm)
        val fresh = packet().put("runner_lock", "locked")
        val locked = fresh.cameraContext(inherited)
        assertEquals(180.0, fresh.gaitMetrics(locked).reliable().cadenceSpm)
        assertEquals(180.0, missing.gaitMetrics(missing.cameraContext(locked)).reliable().cadenceSpm)
    }

    @Test
    fun legacyPhoneWithoutCameraOrLockFieldsRemainsUsable() {
        val old = JSONObject("""{"confidence":0.95,"cadence_spm":175}""")
        assertEquals(175.0, old.gaitMetrics(old.cameraContext(CameraContext())).reliable().cadenceSpm)
    }

    @Test
    fun lossRetractsCueAndRequiresFiveSecondsOfNewBaselineEvenInSameEpoch() {
        val coach = GenerateCoachingAdviceUseCase()
        var camera = CameraContext()
        var now = 0L
        fun feed(p: JSONObject, n: Int) = List(n) {
            camera = p.cameraContext(camera)
            val t = TreadmillState(WorkoutStatus.RUNNING, 10.0, 1.0, 150, (now / 1000).toInt(), null)
            coach(p.gaitMetrics(camera), t, now).also { now += 100 }
        }

        val initial = packet().put("camera_position", "right").put("camera_epoch", "a").put("runner_lock", "locked")
        feed(initial, 901)
        assertEquals(Issue.BELT_DRIFT, feed(packet().put("belt_position_cm", 80), 40).last().advice?.issue)
        val loss = feed(packet().put("runner_lock", "lost").put("belt_position_cm", 80), 1).single()
        assertNull(loss.advice)
        assertFalse(loss.speak)

        val newRunner = packet().put("runner_lock", "locked").put("camera_epoch", "a").put("belt_position_cm", -200)
        val rebuilding = feed(newRunner, 50)
        assertTrue(rebuilding.all { it.recalibrating && it.baseline == null && it.advice == null && !it.speak })
        val ready = feed(newRunner, 1).single()
        assertFalse(ready.recalibrating)
        assertEquals(-200.0, ready.baseline?.beltCm)
        assertNull(ready.advice)
        assertEquals(Issue.BELT_DRIFT, feed(newRunner.put("belt_position_cm", -160), 40).last().advice?.issue)
    }
}
