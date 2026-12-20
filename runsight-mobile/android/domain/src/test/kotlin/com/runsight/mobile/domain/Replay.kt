package com.runsight.mobile.domain

import java.io.File

/**
 * 用錄好的骨架 CSV（tools/pose_eval/extract_keypoints.py 的輸出）重播正式的步態引擎。
 *   ./gradlew :domain:replay -Pcsv=<keypoints.csv> -Pout=<dir> [-Pheight=170] [-Pyaw=40] [-Ppos=back_right]
 * 輸出 metrics.csv（10 Hz snapshot）、steps.csv、gestures.csv。
 */
fun main(args: Array<String>) {
    val (csvPath, outDir) = args
    val pos = args.getOrNull(4)?.let { CameraPosition.fromWire(it) } ?: CameraPosition.BACK_RIGHT
    val config = GaitConfig(
        heightCm = args.getOrNull(2)?.toDouble() ?: 170.0,
        cameraPosition = pos,
        obliqueDeg = args.getOrNull(3)?.toDouble() ?: 40.0,
    )
    val engine = AnalyzeGaitUseCase(config)
    val out = File(outDir).apply { mkdirs() }

    val metrics = File(out, "metrics.csv").printWriter()
    val steps = File(out, "steps.csv").printWriter()
    val gestures = File(out, "gestures.csv").printWriter()
    metrics.println("ts_ms,step_count,cadence_spm,vo_cm,tilt_deg,drop_l_deg,drop_r_deg,step_time_l_ms,step_time_r_ms,confidence,lean_deg,belt_cm,gct_l_ms,gct_r_ms,overstride_cm,knee_flexion_deg,yaw_deg")
    steps.println("ts_ms,foot,lateral_offset_cm,strike_pattern")
    gestures.println("ts_ms,hand,hold_ms")

    var nextSnapshot = 0L
    File(csvPath).useLines { lines ->
        lines.drop(1).forEach { line ->
            val v = line.split(',').map { it.toDouble() }
            val ts = v[0].toLong()
            val kp = List(Halpe26.COUNT) { i -> Keypoint(v[1 + i * 3].toFloat(), v[2 + i * 3].toFloat(), v[3 + i * 3].toFloat()) }
            for (e in engine.process(PoseFrame(ts, kp))) when (e) {
                is GaitStep -> steps.println("$ts,${e.foot},${e.lateralOffsetCm.fmt()},${e.strikePattern?.wire ?: ""}")
                is GestureEvent -> gestures.println("$ts,${e.hand},${e.holdMs}")
            }
            if (ts >= nextSnapshot) {
                val m = engine.snapshot(ts)
                metrics.println(
                    listOf(ts, m.stepCount, m.cadenceSpm.fmt(), m.verticalOscillationCm.fmt(), m.pelvicTiltDeg.fmt(),
                        m.pelvicDropMaxDeg?.left.fmt(), m.pelvicDropMaxDeg?.right.fmt(),
                        m.stepTimeMs?.left.fmt(), m.stepTimeMs?.right.fmt(), m.confidence.fmt(), m.trunkLeanDeg.fmt(), m.beltPositionCm.fmt(),
                        m.groundContactMs?.left.fmt(), m.groundContactMs?.right.fmt(),
                        m.overstrideCm.fmt(), m.kneeFlexionDeg.fmt(), engine.currentAzimuthDeg.fmt()).joinToString(","),
                )
                nextSnapshot = ts + 100
            }
        }
    }
    listOf(metrics, steps, gestures).forEach { it.close() }
    println("replay done → ${out.absolutePath}")
}

private fun Double?.fmt() = this?.let { "%.2f".format(it) } ?: ""
