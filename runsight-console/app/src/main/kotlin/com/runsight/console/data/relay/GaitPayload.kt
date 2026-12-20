package com.runsight.console.data.relay

import com.runsight.console.domain.CameraSetup
import com.runsight.console.domain.CoachingMetric
import com.runsight.console.domain.CameraContext
import com.runsight.console.domain.CameraPosition
import com.runsight.console.domain.GaitMetrics
import com.runsight.console.domain.Sided
import org.json.JSONObject

internal fun JSONObject.num(key: String) = optDouble(key).takeIf { it.isFinite() }
private fun JSONObject.sided(key: String): Sided<Double>? {
    val pair = optJSONObject(key) ?: return null
    return Sided(pair.num("left") ?: return null, pair.num("right") ?: return null)
}

// v1 舊手機只有 hello 和 pose.status 帶方位。換方位時不可沿用上一個 yaw。
internal fun JSONObject.cameraContext(previous: CameraContext): CameraContext {
    val position = if (!has("camera_position")) previous.position else
        CameraPosition.entries.firstOrNull { it.name.equals(optString("camera_position"), ignoreCase = true) }
    val epoch = optString("camera_epoch", "").takeIf { it.isNotBlank() } ?: previous.epoch
    val lens = optString("camera_lens", "").takeIf { it.isNotBlank() } ?: previous.lens
    val same = position == previous.position && epoch == previous.epoch && lens == previous.lens
    return CameraContext(
        position = position,
        yawDeg = num("camera_yaw_deg")?.takeIf { it in -180.0..180.0 } ?: previous.yawDeg.takeIf { same },
        lens = lens,
        epoch = epoch,
        mismatch = optBoolean("camera_mismatch", same && previous.mismatch),
        // 舊版未傳欄位時保留既有行為。一旦失鎖，缺值或未知狀態都不能恢復判讀。
        runnerLocked = if (has("runner_lock")) optString("runner_lock") == "locked" else previous.runnerLocked,
    )
}

internal fun JSONObject.gaitMetrics(camera: CameraContext): GaitMetrics {
    val scores = optJSONObject("metric_confidence")
    val report = optJSONObject("camera_setup")?.let { data ->
        val list = data.optJSONArray("available")
        val available = (0 until (list?.length() ?: 0)).mapNotNull { i ->
            CoachingMetric.entries.firstOrNull { it.name.equals(list?.optString(i), ignoreCase = true) }
        }.toSet()
        CameraSetup(data.optString("hint", "checking"), data.optString("framing", "unknown"),
            data.num("oblique_deg")?.takeIf { it in 20.0..70.0 }?.toInt(), available)
    }
    return GaitMetrics(
        setup = report,
        cadenceSpm = num("cadence_spm"),
        verticalOscillationCm = num("vertical_oscillation_cm"),
        pelvicTiltDeg = num("pelvic_tilt_deg"),
        pelvicDropMaxDeg = sided("pelvic_drop_max_deg"),
        stepTimeMs = sided("step_time_ms"),
        confidence = optDouble("confidence", 0.0),
        stepCount = optInt("step_count"),
        trunkLeanDeg = num("trunk_lean_deg"),
        beltPositionCm = num("belt_position_cm"),
        groundContactMs = sided("ground_contact_ms"),
        overstrideCm = num("overstride_cm"),
        kneeFlexionDeg = num("knee_flexion_deg"),
        camera = camera,
        metricConfidence = scores?.keys()?.asSequence()?.associateWith { key ->
            scores.num(key)?.takeIf { it in 0.0..1.0 } ?: 0.0
        }.orEmpty(),
    )
}
