package com.runsight.console.data.relay

import com.runsight.console.domain.CameraSetup
import com.runsight.console.domain.CoachingMetric
import com.runsight.console.domain.CameraContext
import com.runsight.console.domain.CameraPosition
import com.runsight.console.domain.GaitMetrics
import com.runsight.console.domain.GaitMode
import com.runsight.console.domain.MotionSample
import com.runsight.console.domain.Side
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
        gaitMode = when {
            !has("gait_mode") -> null
            camera.position == null || camera.epoch == null || camera.conflicted || !camera.runnerLocked ||
                optString("runner_lock") != "locked" || optString("camera_epoch") != camera.epoch -> GaitMode.UNKNOWN
            else -> when (opt("gait_mode")) {
                "walking" -> GaitMode.WALKING
                "slow_jog" -> GaitMode.SLOW_JOG
                "running" -> GaitMode.RUNNING
                else -> GaitMode.UNKNOWN
            }
        },
        motion = motionSample(camera),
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

// Reject the optional extension in isolation. A malformed avatar must not suppress coaching.
private fun JSONObject.motionSample(camera: CameraContext): MotionSample? {
    if (camera.position == null || !camera.runnerLocked || camera.conflicted || camera.epoch == null ||
        optString("runner_lock") != "locked" || optString("camera_epoch") != camera.epoch) return null
    val obj = optJSONObject("motion") ?: return null
    fun integer(v: Any?): Long? = when(v) { is Long -> v; is Int -> v.toLong(); else -> null }
    if (integer(obj.opt("v")) != 1L) return null
    val time = integer(obj.opt("sample_ms"))?.takeIf { it >= 0 } ?: return null
    val raw = obj.optJSONArray("joints")?.takeIf { it.length() == 6 } ?: return null
    val axes = List(6) { i ->
        if (raw.isNull(i)) null else {
            val q = integer(raw.opt(i))?.takeIf { it in -100..100 } ?: return null
            if (i < 5 && !camera.sagittal) null else q / 100f
        }
    }
    val rail = if (obj.isNull("rail") || !camera.sagittal) null else obj.opt("rail") as? Boolean ?: return null
    val hit = if (obj.isNull("contact")) null else {
        val event = obj.optJSONObject("contact") ?: return null
        val foot = when(event.opt("foot")) { "left" -> Side.LEFT; "right" -> Side.RIGHT; else -> return null }
        val ts = integer(event.opt("ts"))?.takeIf { it >= 0 && time - it in 0..600 } ?: return null
        val belt = when(event.opt("source")) { "belt" -> true; "midstance" -> false; else -> return null }
        MotionSample.Contact(foot, ts, belt)
    }
    val filtered = camera.sagittal && obj.opt("rail_filtered") == true
    fun hand(key: String) = if (filtered) obj.opt(key) as? Boolean else null
    return MotionSample(time, axes, rail, hit, filtered, hand("rail_left"), hand("rail_right"))
}
