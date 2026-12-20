package com.runsight.console.domain

data class RunningEconomy(
    val stepLengthM: Double,
    val strideLengthM: Double,
    /** 垂直振幅 / 步長 × 100。越低越經濟（菁英約 6–8%）。 */
    val verticalRatioPct: Double?,
    /** 每次心跳前進的公尺數。越高越有效率。 */
    val metersPerBeat: Double?,
)

/**
 * 沒有攝氧量資料，以 Vertical Ratio 與每次心跳前進距離當跑步經濟性的代理指標。
 * 速度為 0 或步頻未知時回傳 null。
 */
fun calculateRunningEconomy(m: GaitMetrics, t: TreadmillState): RunningEconomy? {
    val cadence = m.cadenceSpm ?: return null
    if (t.speedKmh <= 0 || cadence <= 0) return null
    val speedMps = t.speedKmh / 3.6
    val step = speedMps / (cadence / 60)
    return RunningEconomy(
        stepLengthM = step,
        strideLengthM = step * 2,
        verticalRatioPct = m.verticalOscillationCm?.let { it / (step * 100) * 100 },
        metersPerBeat = t.heartRateBpm?.takeIf { it > 0 }?.let { speedMps * 60 / it },
    )
}
