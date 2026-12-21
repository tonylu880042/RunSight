package com.runsight.console.data.relay

import com.runsight.console.domain.CameraContext
import com.runsight.console.domain.CameraPosition
import com.runsight.console.domain.reliable
import com.runsight.console.domain.liveSetup
import com.runsight.console.domain.CoachingMetric
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject

class GaitPayloadTest {
    @Test fun missingModeIsLegacyButUnknownAndUntrustedModesPauseScoring() {
        val p = JSONObject("""{"runner_lock":"locked","camera_epoch":"a","camera_position":"back_left",
            "confidence":0.9,"cadence_spm":148}""")
        fun read() = p.gaitMetrics(p.cameraContext(CameraContext())).reliable().gaitMode?.name
        assertNull(read())
        p.put("gait_mode", "slow_jog")
        assertEquals("SLOW_JOG", read())
        p.put("gait_mode", "future")
        assertEquals("UNKNOWN", read())
        p.put("gait_mode", "running").put("runner_lock","lost")
        assertEquals("UNKNOWN", read())
    }

    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "RUNSIGHT_PACKETS", matches = ".+")
    @Test fun phoneStreamReplay() {
        val files = java.io.File(requireNotNull(System.getenv("RUNSIGHT_PACKETS"))).listFiles()!!.filter { it.extension == "jsonl" }
        assertTrue(files.isNotEmpty())
        for (file in files) {
            var context = CameraContext()
            val coach = com.runsight.console.domain.GenerateCoachingAdviceUseCase()
            var index = 0L
            var accepted = 0
            var visible = 0
            var longest = 0L
            var since: Long? = null
            val voices = mutableListOf<String>()
            val modes = mutableMapOf<String, Int>()
            file.forEachLine { line ->
                val packet = JSONObject(line)
                if (packet.getString("type") != "gait.metrics") return@forEachLine
                val p = packet.getJSONObject("payload")
                context = p.cameraContext(context)
                val m = p.gaitMetrics(context)
                if (!p.isNull("motion")) {
                    assertTrue(m.motion != null)
                    accepted++
                }
                val reliable = m.reliable()
                // Inject a constant slow belt speed to isolate the new decision from speed.
                val t = com.runsight.console.domain.TreadmillState(
                    com.runsight.console.domain.WorkoutStatus.RUNNING, 5.5, 0.0, null, (index / 10).toInt(), null)
                val out = coach(m, t, index++ * 100)
                assertEquals(reliable.gaitMode, out.gaitMode)
                val motion = reliable.motion
                if (motion != null && motion.holding && reliable.gaitMode != null &&
                    reliable.gaitMode != com.runsight.console.domain.GaitMode.UNKNOWN) {
                    val first = since ?: motion.sampleMs.also { since = it }
                    longest = maxOf(longest, motion.sampleMs - first)
                } else since = null
                out.railSpeech?.let { cue ->
                    assertTrue(cue == com.runsight.console.domain.RailCue.RECOVERY || longest >= 8000)
                    voices += "${motion?.sampleMs}:${cue.name}"
                    coach.voiceStarted((index-1)*100, cue)
                }
                val mode = reliable.gaitMode?.name ?: "legacy"
                modes[mode] = (modes[mode] ?: 0) + 1
                if (reliable.motion != null && reliable.cadenceSpm != null) visible++
            }
            assertTrue(visible > 0)
            if (longest < 8000) assertTrue(voices.isEmpty())
            println("REPLAY ${file.name} longestMs=$longest rail=$voices accepted=$accepted visible=$visible modes=$modes")
        }
    }

    @Test fun motionIsOptionalAndGatedByLockViewAndCaptureTime() {
        val p = JSONObject("""{"runner_lock":"locked","camera_epoch":"a","camera_position":"back_left",
            "cadence_spm":175,"motion":{"v":1,"sample_ms":1000,"joints":[10,-20,null,33,45,60],
            "rail":true,"contact":{"foot":"left","ts":930,"source":"belt"}}}""")
        fun read() = p.gaitMetrics(p.cameraContext(CameraContext()))
        assertEquals(-.2f, read().motion!!.axes[1])
        assertTrue(read().motion!!.contact!!.belt)
        p.getJSONObject("motion").put("rail", JSONObject.NULL).put("rail_left",true)
        assertNull(read().motion!!.leftRail)
        p.getJSONObject("motion").put("rail_filtered",true)
        assertTrue(read().motion!!.holding)
        assertTrue(read().motion!!.leftRail == true)
        assertNull(read().motion!!.rightRail)
        p.put("camera_position", "back")
        assertNull(read().motion!!.rail)
        assertNull(read().motion!!.leftRail)
        assertNull(read().motion!!.axes[0])
        assertEquals(.6f, read().motion!!.axes[5])
        p.put("runner_lock", "uncertain")
        assertNull(read().motion)
        p.put("runner_lock", "locked")
        p.getJSONObject("motion").getJSONObject("contact").put("ts", 1001)
        assertNull(read().motion)
        assertEquals(175.0, read().cadenceSpm)
        p.getJSONObject("motion").put("v", 2)
        assertNull(read().motion)
    }

    @Test fun setupCannotOverrideViewConfidenceOrLock() {
        val p = JSONObject("""{"camera_position":"back_left","confidence":0.9,"cadence_spm":180,
           "pelvic_drop_max_deg":{"left":4,"right":5},"trunk_lean_deg":7,
           "metric_confidence":{"pelvic_drop_max_deg":0.64},
           "camera_setup":{"hint":"feet","framing":"feet","oblique_deg":47,
           "available":["cadence","lean","pelvis","other"]}}""")
        val m = p.gaitMetrics(p.cameraContext(CameraContext()))
        assertEquals(setOf(CoachingMetric.CADENCE), m.liveSetup()?.available)
        assertEquals(47, m.liveSetup()?.obliqueDeg)
        assertTrue(m.copy(confidence = 0.0).liveSetup()!!.available.isEmpty())
        assertTrue(m.copy(camera = m.camera.copy(runnerLocked = false)).liveSetup()!!.available.isEmpty())
        assertNull(JSONObject().gaitMetrics(m.camera).liveSetup())
    }


    @Test fun oldPhoneCanUpdateViewThroughStatusWithoutReusingYaw() {
        val hello = JSONObject("""{"camera_position":"left"}""").cameraContext(CameraContext())
        val status = JSONObject("""{"camera_yaw_deg":-90,"camera_mismatch":true}""").cameraContext(hello)
        assertTrue(JSONObject().cameraContext(status).conflicted)
        val next = JSONObject("""{"camera_position":"back"}""").cameraContext(status)
        assertNull(next.yawDeg)
        assertFalse(next.conflicted)
        val packet = JSONObject("""{"confidence":0.9,"cadence_spm":160,"trunk_lean_deg":20}""")
        val m = packet.gaitMetrics(packet.cameraContext(next)).reliable()
        assertEquals(160.0, m.cadenceSpm)
        assertNull(m.trunkLeanDeg)
    }

    @Test fun measurementCarriesNewViewAndSelectiveConfidence() {
        val packet = JSONObject("""{
            "camera_position":"front_right","camera_lens":"0.5x","camera_yaw_deg":140,
            "camera_epoch":"b","camera_mismatch":false,"confidence":0.92,
            "cadence_spm":161,"trunk_lean_deg":20,"ground_contact_ms":{"left":238,"right":239},
            "metric_confidence":{"cadence_spm":0.91,"trunk_lean_deg":0.6,"ground_contact_ms":null}
        }""")
        val old = CameraContext(CameraPosition.LEFT, -90.0, "1x", "a", true)
        val camera = packet.cameraContext(old)
        assertEquals(CameraContext(CameraPosition.FRONT_RIGHT, 140.0, "0.5x", "b", false), camera)
        val m = packet.gaitMetrics(camera).reliable()
        assertEquals(161.0, m.cadenceSpm)
        assertNull(m.trunkLeanDeg)
        assertNull(m.groundContactMs)
    }
}
