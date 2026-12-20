package com.runsight.mobile.domain

import kotlinx.coroutines.flow.Flow

enum class Side { LEFT, RIGHT }

enum class StrikePattern(val wire: String) {
    HEEL("heel"),
    MIDFOOT("midfoot"),
    FOREFOOT("forefoot"),
}

/**
 * 手機相對跑者的架設方位（跑者面向正前方）。
 * 方位角 [azimuthDeg] 定義：正後 0°、正右 +90°、正前 180°、正左 −90°。
 */
enum class CameraPosition(val wire: String) {
    FRONT("front"),
    FRONT_RIGHT("front_right"),
    RIGHT("right"),
    BACK_RIGHT("back_right"),
    BACK("back"),
    BACK_LEFT("back_left"),
    LEFT("left"),
    FRONT_LEFT("front_left"),
    ;

    fun azimuthDeg(obliqueDeg: Double = 40.0): Double = when (this) {
        BACK -> 0.0
        BACK_RIGHT -> obliqueDeg
        RIGHT -> 90.0
        FRONT_RIGHT -> 180.0 - obliqueDeg
        FRONT -> 180.0
        FRONT_LEFT -> -(180.0 - obliqueDeg)
        LEFT -> -90.0
        BACK_LEFT -> -obliqueDeg
    }

    val measuresLateral: Boolean get() = this != LEFT && this != RIGHT
    val measuresSagittal: Boolean get() = this != FRONT && this != BACK
    val isFullMetrics: Boolean get() = measuresLateral && measuresSagittal

    companion object {
        fun fromWire(wire: String): CameraPosition? = entries.firstOrNull { it.wire == wire }
    }
}

data class Sided<T>(val left: T, val right: T)

data class Keypoint(val x: Float, val y: Float, val score: Float)

/**
 * 相機重力姿態（由 iOS `CoreMotion` 或 Android `SensorManager` 提供），
 * 用於在步態分析前消除手機左右歪斜（Roll）與仰俯拍（Pitch）造成的角度偏移與垂直比例尺壓縮。
 */
data class CameraAttitude(val rollRad: Double = 0.0, val pitchRad: Double = 0.0) {
    companion object {
        val LEVEL = CameraAttitude(0.0, 0.0)

        fun fromDeviceGravity(gx: Double, gy: Double, gz: Double, frontCamera: Boolean): CameraAttitude {
            val gcx = if (frontCamera) -gx else gx
            val gcy = -gy
            val gcz = if (frontCamera) gz else -gz
            val planar = kotlin.math.hypot(gcx, gcy)
            if (planar < 0.35) return LEVEL
            return CameraAttitude(kotlin.math.atan2(gcx, gcy), kotlin.math.atan2(-gcz, planar))
        }
    }
}

/** 影像座標（px，y 向下），Halpe-26 順序，已經過 One Euro Filter。 */
class PoseFrame(val tsMs: Long, val keypoints: List<Keypoint>) {
    operator fun get(i: Int) = keypoints[i]

    /** 依重力姿態將關鍵點旋轉回真實世界水平／垂直線，並還原仰俯拍（Pitch）造成的垂直投影縮短。 */
    fun leveled(attitude: CameraAttitude, centerX: Double = 360.0, centerY: Double = 640.0): PoseFrame {
        if (kotlin.math.abs(attitude.rollRad) < 1e-4 && kotlin.math.abs(attitude.pitchRad) < 1e-4) return this
        val dxg = kotlin.math.sin(attitude.rollRad)
        val dyg = kotlin.math.cos(attitude.rollRad)
        val cosPitch = kotlin.math.max(kotlin.math.cos(attitude.pitchRad), 0.5)
        val corrected = keypoints.map { k ->
            if (k.score <= 0f) k else {
                val dx = k.x - centerX
                val dy = k.y - centerY
                val rx = centerX + dx * dyg - dy * dxg
                val ry = centerY + (dx * dxg + dy * dyg) / cosPitch
                Keypoint(rx.toFloat(), ry.toFloat(), k.score)
            }
        }
        return PoseFrame(tsMs, corrected)
    }
}

object Halpe26 {
    const val NOSE = 0
    const val L_SHOULDER = 5
    const val R_SHOULDER = 6
    const val L_ELBOW = 7
    const val R_ELBOW = 8
    const val L_WRIST = 9
    const val R_WRIST = 10
    const val L_HIP = 11
    const val R_HIP = 12
    const val L_KNEE = 13
    const val R_KNEE = 14
    const val L_ANKLE = 15
    const val R_ANKLE = 16
    const val L_BIG_TOE = 20
    const val R_BIG_TOE = 21
    const val L_HEEL = 24
    const val R_HEEL = 25
    const val COUNT = 26
}

/** 對應協議 `gait.metrics`。 */
data class GaitMetrics(
    val windowMs: Long,
    val stepCount: Int,
    val cadenceSpm: Double?,
    val verticalOscillationCm: Double?,
    val pelvicTiltDeg: Double?,
    val pelvicDropMaxDeg: Sided<Double>?,
    val groundContactMs: Sided<Double>? = null,
    val stepTimeMs: Sided<Double>?,
    /** 軀幹前傾（+ = 前傾）。 */
    val trunkLeanDeg: Double?,
    /** 骨盆前後位置（+ = 往前），原點任意，只看與基準的差。 */
    val beltPositionCm: Double?,
    /** 觸地瞬間支撐腳踝落在同側髖前方的水平距離（cm）。 */
    val overstrideCm: Double? = null,
    /** 觸地瞬間支撐腿 3D 矢狀膝屈曲角（度）。 */
    val kneeFlexionDeg: Double? = null,
    val confidence: Double,
    val cameraPosition: CameraPosition,
    val cameraYawDeg: Double,
    val cameraEpoch: String,
    val cameraMismatch: Boolean,
    val runnerLock: RunnerLock = RunnerLock.LOCKED,
    val metricConfidence: Map<String, Double>,
    val pelvisLimited: Boolean = false,
    val framing: Framing = Framing.UNKNOWN,
    val estimatedObliqueDeg: Double? = null,
    val motion: LiveMotion? = null,
    val gaitMode: GaitMode = GaitMode.UNKNOWN,
)

/** 由相機層傳入實際焦段，切換鏡頭、方位或身高後須重建 AnalyzeGaitUseCase。 */
fun GaitMetrics.toPayload(lens: String): Map<String, Any?> {
    // Swift Wire 採用最接近值，中點往遠離零的方向取整。
    fun Double.roundedTo(scale: Double): Double =
        kotlin.math.sign(this) * kotlin.math.floor(kotlin.math.abs(this) * scale + 0.5) / scale
    fun Sided<Double>.payload() = mapOf("left" to left.roundedTo(10.0), "right" to right.roundedTo(10.0))
    return mapOf(
        "camera_setup" to cameraSetup(),
        "motion" to motion?.payload(),
        "gait_mode" to gaitMode.name.lowercase(),
        "window_ms" to windowMs,
        "step_count" to stepCount,
        "camera_position" to cameraPosition.wire,
        "camera_yaw_deg" to cameraYawDeg.roundedTo(10.0),
        "camera_lens" to lens,
        "camera_epoch" to cameraEpoch,
        "runner_lock" to runnerLock.name.lowercase(),
        "camera_mismatch" to cameraMismatch,
        "metric_confidence" to metricConfidence.mapValues { it.value.roundedTo(100.0) },
        "confidence" to confidence.roundedTo(100.0),
        "cadence_spm" to cadenceSpm?.roundedTo(10.0),
        "vertical_oscillation_cm" to verticalOscillationCm?.roundedTo(10.0),
        "pelvic_tilt_deg" to pelvicTiltDeg?.roundedTo(10.0),
        "pelvic_drop_max_deg" to pelvicDropMaxDeg?.payload(),
        "step_time_ms" to stepTimeMs?.payload(),
        "ground_contact_ms" to groundContactMs?.payload(),
        "trunk_lean_deg" to trunkLeanDeg?.roundedTo(10.0),
        "belt_position_cm" to beltPositionCm?.roundedTo(10.0),
        "overstride_cm" to overstrideCm?.roundedTo(10.0),
        "knee_flexion_deg" to kneeFlexionDeg?.roundedTo(10.0),
    )
}

sealed interface GaitEvent

/** 對應協議 `gait.step`。 */
data class GaitStep(
    val foot: Side,
    val strikeTs: Long,
    val lateralOffsetCm: Double?,
    val strikePattern: StrikePattern? = null,
) : GaitEvent

/** 對應協議 `gesture`（hand_raise）。 */
data class GestureEvent(val hand: Side, val holdMs: Long) : GaitEvent

/** 實作：CameraX + ONNX 推論，以及 Mock 產生器。 */
interface PoseSource {
    val frames: Flow<PoseFrame>
}
