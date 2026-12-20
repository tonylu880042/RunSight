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
