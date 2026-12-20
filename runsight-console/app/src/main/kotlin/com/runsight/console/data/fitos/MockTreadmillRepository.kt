package com.runsight.console.data.fitos

import com.runsight.console.domain.TreadmillFeed
import com.runsight.console.domain.TreadmillLink
import com.runsight.console.domain.TreadmillRepository
import com.runsight.console.domain.TreadmillState
import com.runsight.console.domain.WorkoutStatus
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update

/**
 * 沒有 FitOS 的一般模擬器用。和真機一樣約每秒推一筆；HUD 上的速度／坡度按鈕
 * 模擬「跑者自己調整機台」，用來測試建議達標閉環。
 */
class MockTreadmillRepository : TreadmillRepository {

    private data class Panel(val status: WorkoutStatus, val speedKmh: Double, val inclinePct: Double)

    private val panel = MutableStateFlow(Panel(WorkoutStatus.IDLE, 0.0, 0.0))

    override fun start() = panel.update {
        it.copy(status = WorkoutStatus.RUNNING, speedKmh = if (it.speedKmh > 0) it.speedKmh else 8.0)
    }
    override fun stop() = panel.update { it.copy(status = WorkoutStatus.FINISHED, speedKmh = 0.0) }
    override fun setSpeedKmh(kmh: Double) = kmh.coerceIn(0.0, 20.0).round1().also { v -> panel.update { it.copy(speedKmh = v) } }
    override fun setInclinePct(pct: Double) = pct.coerceIn(0.0, 15.0).round1().also { v -> panel.update { it.copy(inclinePct = v) } }

    override val feed: Flow<TreadmillFeed> = flow {
        var elapsedS = 0
        var hr = 70.0
        var last = WorkoutStatus.IDLE
        while (true) {
            val p = panel.value
            if (p.status == WorkoutStatus.RUNNING) {
                if (last == WorkoutStatus.IDLE || last == WorkoutStatus.FINISHED) elapsedS = 0
                elapsedS++
            }
            last = p.status
            // 心率緩慢趨近「60 + 速度 × 9 + 坡度 × 3」，模擬生理延遲。
            val target = if (p.status == WorkoutStatus.RUNNING) 60 + p.speedKmh * 9 + p.inclinePct * 3 else 70.0
            hr += (target - hr) * 0.05
            emit(
                TreadmillFeed(
                    TreadmillLink.CONNECTED,
                    TreadmillState(p.status, p.speedKmh, p.inclinePct, hr.toInt(), elapsedS, distanceM = null),
                ),
            )
            delay(1_000)
        }
    }.shareIn(MainScope(), SharingStarted.WhileSubscribed(5_000), replay = 1)

    private fun Double.round1() = Math.round(this * 10) / 10.0
}
