package com.runsight.console.data.mock

import com.runsight.console.domain.GaitMetrics
import com.runsight.console.domain.GaitRepository
import com.runsight.console.domain.GaitStep
import com.runsight.console.domain.GestureEvent
import com.runsight.console.domain.MotionSample
import com.runsight.console.domain.Peer
import com.runsight.console.domain.PoseStatus
import com.runsight.console.domain.SessionPhase
import com.runsight.console.domain.Side
import com.runsight.console.domain.Sided
import com.runsight.console.domain.ThermalState
import com.runsight.console.domain.TrackingState
import com.runsight.console.domain.TreadmillFeed
import com.runsight.console.domain.TreadmillState
import com.runsight.console.domain.WorkoutStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * 手機端接上前，給 HUD 開發用的假步態（10 Hz）。數值跟著跑步機走，調速度／坡度就能觸發建議：
 * - 步頻 = 140 + 速度 × 4 → 比速度補償後的個人基準低逾 5 spm 時提醒
 * - 垂直振幅 = 5.5 + 速度 × 0.4 − 坡度 × 0.3 → 12 km/h、坡度 0 超過 10 cm；坡度 +1 即回到 10 以內
 * - 骨盆下沉 = 4 + (速度 − 12) × 1.5 → 14 km/h 以上超過 8°（PELVIC_DROP）；降速 0.5 即改善
 * - 疲勞：在 11 km/h 以上持續跑，60 秒內前傾 +8°、步頻 −12、骨盆 +4° 逐漸累積 → 約 45 秒觸發 FORM_FATIGUE；降速即重置
 * - 跑帶：一次加速 ≥ 1 km/h，跑者先往後漂 30 cm、8 秒內回到原位 → BELT_DRIFT
 */
class MockGaitRepository(treadmill: Flow<TreadmillFeed>) : GaitRepository {

    override val peer: StateFlow<Peer?> = MutableStateFlow(Peer("Mock", mock = true))

    private val stepEvents = MutableSharedFlow<GaitStep>(extraBufferCapacity = 8)
    override val steps: Flow<GaitStep> = stepEvents
    override val gestures: Flow<GestureEvent> = emptyFlow()
    override val poseStatus: Flow<PoseStatus> = flowOf(PoseStatus(TrackingState.OK, 60.0, 11.0, ThermalState.NOMINAL, 80))

    private val origin = System.currentTimeMillis()
    private var stepCount = 0
    private var left = true
    private var lastSpeed = 0.0

    // 只在速度／坡度／狀態改變時重建產生器（treadmill 每秒都會推一筆）。
    @OptIn(ExperimentalCoroutinesApi::class)
    override val metrics: Flow<GaitMetrics> = treadmill
        .map { feed -> feed.state?.takeIf { it.status == WorkoutStatus.RUNNING && it.speedKmh > 0 }?.copy(elapsedS = 0, heartRateBpm = null) }
        .distinctUntilChanged()
        .flatMapLatest { t -> if (t == null) flowOf(IDLE) else running(t) }

    private fun running(t: TreadmillState) = flow {
        val start = System.currentTimeMillis()
        val speedUp = t.speedKmh - lastSpeed >= 1 && lastSpeed > 0
        lastSpeed = t.speedKmh
        val baseCadence = 140 + t.speedKmh * 4
        val vo = 5.5 + t.speedKmh * 0.4 - t.inclinePct * 0.3
        val baseDrop = 4 + max(0.0, t.speedKmh - 12) * 1.5
        var nextStep = start
        var lastContact: MotionSample.Contact? = null
        while (true) {
            val now = System.currentTimeMillis()
            val sampleMs = (now - origin).coerceAtLeast(1L)
            val secs = (now - start) / 1000.0
            val fatigue = if (t.speedKmh >= 11) (secs / 60).coerceAtMost(1.0) else 0.0
            val cadence = baseCadence - 12 * fatigue
            val drop = baseDrop + 4 * fatigue
            val stepMs = 60_000 / cadence
            val belt = 40.0 - if (speedUp) 30 * (1 - secs / 8).coerceIn(0.0, 1.0) else 0.0
            if (now >= nextStep) {
                // 速度 13 以上偶爾出現交叉步。
                val offset = 4 + Random.nextDouble(-1.5, 1.5) - if (t.speedKmh >= 13 && Random.nextInt(4) == 0) 6 else 0
                val foot = if (left) Side.LEFT else Side.RIGHT
                stepEvents.tryEmit(GaitStep(foot, now, offset))
                lastContact = MotionSample.Contact(foot, sampleMs, belt = true)
                left = !left
                stepCount++
                nextStep += stepMs.toLong()
            }
            // 左腳支撐時右髖下沉（正），右腳支撐時左髖下沉（負）。
            val tilt = sin(2 * PI * now / (stepMs * 2)) * drop * 0.8
            val freshContact = lastContact?.takeIf { sampleMs - it.ms in 0..600 }
            emit(
                GaitMetrics(
                    cadenceSpm = cadence + Random.nextDouble(-1.0, 1.0),
                    verticalOscillationCm = vo + Random.nextDouble(-0.2, 0.2),
                    pelvicTiltDeg = tilt,
                    pelvicDropMaxDeg = Sided(drop, drop + 0.3),
                    stepTimeMs = Sided(stepMs, stepMs),
                    confidence = 0.92,
                    stepCount = stepCount,
                    trunkLeanDeg = 5 + 8 * fatigue + Random.nextDouble(-0.5, 0.5),
                    beltPositionCm = belt + Random.nextDouble(-1.0, 1.0),
                    motion = MotionSample(
                        sampleMs = sampleMs,
                        axes = List(6) { null },
                        rail = false,
                        contact = freshContact,
                    ),
                ),
            )
            delay(100)
        }
    }

    override suspend fun send(state: TreadmillState) = Unit
    override suspend fun send(phase: SessionPhase) = Unit

    private companion object {
        val IDLE = GaitMetrics(null, null, null, null, null, confidence = 0.0, stepCount = 0)
    }
}
