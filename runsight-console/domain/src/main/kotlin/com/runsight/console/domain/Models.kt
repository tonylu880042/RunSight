package com.runsight.console.domain

enum class GaitMode { UNKNOWN, WALKING, SLOW_JOG, RUNNING }

enum class Side { LEFT, RIGHT }

enum class StrikePattern { HEEL, MIDFOOT, FOREFOOT }

data class Sided<T>(val left: T, val right: T)

/** 來自 Mobile `gait.metrics`。null = 目前無法計算。 */
data class GaitMetrics(
    val cadenceSpm: Double?,
    val verticalOscillationCm: Double?,
    /** 瞬時骨盆傾斜，正值 = 右髖較低（從正後方看）。 */
    val pelvicTiltDeg: Double?,
    /** 該側腳支撐期間，對側骨盆最大下沉角度。 */
    val pelvicDropMaxDeg: Sided<Double>?,
    val stepTimeMs: Sided<Double>?,
    val confidence: Double,
    val stepCount: Int,
    /** 軀幹前傾（+ = 前傾）。 */
    val trunkLeanDeg: Double? = null,
    /** 骨盆前後位置（+ = 往前），原點任意，只看與基準的差。 */
    val beltPositionCm: Double? = null,
    /** 左右腳平均觸地時間（ms）。 */
    val groundContactMs: Sided<Double>? = null,
    /** 觸地瞬間支撐腳踝落在同側髖前方的距離（cm）。 */
    val overstrideCm: Double? = null,
    /** 觸地瞬間支撐腿 3D 矢狀膝屈曲角（度）。 */
    val kneeFlexionDeg: Double? = null,
    val camera: CameraContext = CameraContext(),
    val metricConfidence: Map<String, Double> = emptyMap(),
    val setup: CameraSetup? = null,
    val motion: MotionSample? = null,
    /** null only for a legacy sender. UNKNOWN explicitly suspends scoring. */
    val gaitMode: GaitMode? = null,
) {
    /** 左腳佔比（優先用觸地時間 GCT，未標定前退回步時），50 = 完全對稱。 */
    val balanceLeftPct: Double?
        get() = (groundContactMs ?: stepTimeMs)?.let { it.left * 100 / (it.left + it.right) }
}

/** 來自 Mobile `gait.step`，供落點波紋、跨步交叉與著地型態顯示。 */
data class GaitStep(
    val foot: Side,
    val strikeTs: Long,
    val lateralOffsetCm: Double?,
    val strikePattern: StrikePattern? = null,
)

data class GestureEvent(val hand: Side, val holdMs: Long)

enum class TrackingState { OK, SEARCHING, LOST }
enum class ThermalState { NOMINAL, FAIR, SERIOUS, CRITICAL }

data class PoseStatus(
    val tracking: TrackingState,
    val fps: Double,
    val inferenceMs: Double,
    val thermal: ThermalState,
    val batteryPct: Int?,
    val camera: CameraContext = CameraContext(),
)

enum class WorkoutStatus { IDLE, RUNNING, PAUSED, FINISHED }

data class TreadmillState(
    val status: WorkoutStatus,
    val speedKmh: Double,
    val inclinePct: Double,
    val heartRateBpm: Int?,
    val elapsedS: Int,
    val distanceM: Double?,
)

enum class SessionPhase { IDLE, WARMUP, BASELINE, GUARDING }

/**
 * 教練模式：
 * - [GUARD] 安全守護（預設）：疲勞／骨盆下沉建議降速，振幅過高建議升坡。
 * - [TRAIN] 進階訓練：不要求變更機台速度或坡度，專注於跑姿與節奏修正。
 */
enum class CoachingMode { GUARD, TRAIN }

/** 單次跑步結束後的跑姿摘要。 */
data class RunSummary(
    val totalElapsedS: Int,
    val runningS: Int,
    val guardedS: Int,
    val goodFormPct: Int?,
    val firstFatigueAtS: Int?,
    val topIssues: List<Pair<Issue, Int>>,
    val railHoldCount: Int,
    val railHoldS: Int,
    val baseline: Baseline?,
    val distanceM: Double?,
    val mode: CoachingMode,
)

/**
 * 依優先序排列：前面的異常先給建議。
 * 疲勞（多項指標同時偏離個人基準）排第一，因為它是整體狀態，降速也會一併改善其他項目。
 * 步頻排在振幅前，因為步頻拉高通常振幅也會跟著下降。
 */
enum class Issue { FORM_FATIGUE, PELVIC_DROP, OVERSTRIDE, CADENCE_LOW, VERTICAL_OSCILLATION_HIGH, TRUNK_LEAN, BELT_DRIFT, ASYMMETRY, CHECK_SIDE_VIEW }

data class CoachingAdvice(
    val issue: Issue,
    val issuedAtMs: Long,
    val fromSpeedKmh: Double,
    val fromInclinePct: Double,
    val targetSpeedKmh: Double?,
    val targetInclinePct: Double?,
    /** 方向：TRUNK_LEAN +1 前傾過多／−1 後仰；BELT_DRIFT +1 太靠前／−1 往後漂；其他為 0。文字由呈現層依語系產生。 */
    val direction: Int = 0,
    /** 骨盆為支撐腳，對稱性為時間較長的一側。 */
    val side: Side? = null,
    val usesContactTime: Boolean = false,
    val slowJog: Boolean = false,
) {
    /** 跑者是否已手動調到建議值。null = 此建議沒有速度／坡度目標（純姿勢提示）。 */
    fun isMetBy(t: TreadmillState): Boolean? {
        if (targetSpeedKmh == null && targetInclinePct == null) return null
        return reached(fromSpeedKmh, targetSpeedKmh, t.speedKmh) &&
            reached(fromInclinePct, targetInclinePct, t.inclinePct)
    }

    // 朝建議方向調到（或超過）目標即算達標；0.05 容忍 0.1 級距的浮點誤差。
    private fun reached(from: Double, target: Double?, actual: Double) = when {
        target == null -> true
        target < from -> actual <= target + 0.05
        else -> actual >= target - 0.05
    }
}

/** 已連線的手機。 */
data class Peer(val deviceModel: String, val mock: Boolean)
