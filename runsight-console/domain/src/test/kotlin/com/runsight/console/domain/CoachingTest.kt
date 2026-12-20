package com.runsight.console.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoachingTest {
    @Test fun walkingAndJoggingOverrideBeltSpeedAndNeverShareRunningBaseline() {
        val coach = GenerateCoachingAdviceUseCase()
        fun tick(ms: Long, mode: GaitMode, speed: Double, spm: Double) =
            coach(good.copy(gaitMode = mode, cadenceSpm = spm), treadmill(ms).copy(speedKmh = speed), ms)
        for (ms in 0L..10000L step 100) {
            val out = tick(ms, GaitMode.WALKING, 7.0, 124.0)
            assertEquals(0, out.runningS)
            assertNull(out.advice)
        }
        for (ms in 10100L..106000L step 100) {
            val out = tick(ms, GaitMode.SLOW_JOG, 5.5, 148.0)
            assertNull(out.advice)
            assertFalse(out.speak)
        }
        assertEquals(148.0, coach.baseline?.cadenceSpm)
        var alerts = 0
        for (ms in 106100L..110000L step 100) {
            val out = tick(ms, GaitMode.SLOW_JOG, 5.5, 137.0)
            if (out.speak) {
                assertEquals(Issue.CADENCE_LOW, out.advice?.issue)
                assertTrue(out.advice!!.slowJog)
                alerts++
            }
        }
        assertEquals(1, alerts)
        val walk = tick(110100, GaitMode.WALKING, 7.0, 130.0)
        assertNull(walk.advice)
        assertEquals(walk.runningS, coach(null, treadmill(111000), 111000).runningS)
        val run = tick(111100, GaitMode.RUNNING, 8.0, 175.0)
        assertTrue(run.recalibrating)
        assertNull(run.baseline)
        assertNull(run.advice)
        for (ms in 111200L..117000L step 100) tick(ms, GaitMode.RUNNING, 8.0, 175.0)
        assertEquals(175.0, coach.baseline?.cadenceSpm)
        val lost = coach(good.copy(gaitMode = GaitMode.RUNNING, confidence = .1), treadmill(117100), 117100)
        assertEquals(GaitMode.UNKNOWN, lost.gaitMode)
        assertFalse(lost.speak)
        assertEquals(lost.runningS, tick(120000, GaitMode.UNKNOWN, 10.0, 175.0).runningS)
    }

    @Test fun slowStartAndRecoveryPauseTheClockAtTheBoundary() {
        val coach = GenerateCoachingAdviceUseCase()
        fun at(s: Long, speed: Double) = coach(good, treadmill(s*1000).copy(speedKmh = speed), s*1000)
        assertEquals(0, at(60, 6.4).runningS)
        assertEquals(0, at(61, 6.5).runningS)
        assertEquals(30, at(91, 6.5).runningS)
        val walk = at(100, 4.0)
        assertFalse(walk.speak)
        assertNull(walk.advice)
        assertEquals(30, at(110, 7.0).runningS)
        assertEquals(31, at(111, 7.0).runningS)
    }

    @Test fun avatarClockUsesRelativeTimeAndRejectsReplay() {
        val clock = MotionClock()
        val hit = MotionSample.Contact(Side.LEFT, 9900, true)
        val m = MotionSample(10000, List(6) { null }, true, hit)
        clock.accept(m, 120.0, 100)
        assertEquals(.6f, clock.phase, .001f)
        assertTrue(clock.advance(200))
        assertEquals(.7f, clock.phase, .001f)
        clock.accept(m, 120.0, 440)
        assertFalse(clock.advance(451))
        assertFalse(clock.rail)
        assertFalse(clock.anchored)
    }

    private val good = GaitMetrics(
        cadenceSpm = 175.0,
        verticalOscillationCm = 8.0,
        pelvicTiltDeg = 0.0,
        pelvicDropMaxDeg = Sided(4.0, 4.0),
        stepTimeMs = Sided(343.0, 343.0),
        confidence = 0.9,
        stepCount = 0,
    )

    private fun treadmill(ms: Long, status: WorkoutStatus = WorkoutStatus.RUNNING) =
        TreadmillState(status, speedKmh = 10.0, inclinePct = 1.0, heartRateBpm = 150, elapsedS = (ms / 1000).toInt(), distanceM = null)

    /** 以 10 Hz 餵資料，回傳每一筆輸出（時間 ms → 輸出）。 */
    private fun GenerateCoachingAdviceUseCase.run(from: Long, until: Long, m: GaitMetrics) =
        (from until until step 100).associateWith { this(m, treadmill(it), it) }

    @Test
    fun goldenWindowSustainAndVoiceCooldown() {
        val coach = GenerateCoachingAdviceUseCase()

        val warmup = coach.run(0, 30_000, good.copy(cadenceSpm = 150.0)) // 暖身期再差也不評分
        assertTrue(warmup.values.all { it.phase == SessionPhase.WARMUP && it.advice == null })

        val base = coach.run(30_000, 90_000, good)
        assertTrue(base.values.all { it.phase == SessionPhase.BASELINE && it.advice == null })

        coach.run(90_000, 120_000, good).values.forEach { assertNull(it.advice) }
        assertEquals(Baseline(voCm = 8.0, pelvicDropDeg = 4.0, cadenceSpm = 175.0), coach.baseline)

        // 步頻掉到 160：持續 3 秒才觸發，觸發當下播語音。
        val slow = coach.run(120_000, 130_000, good.copy(cadenceSpm = 160.0))
        assertNull(slow[122_900]!!.advice)
        assertEquals(Issue.CADENCE_LOW, slow[123_000]!!.advice?.issue)
        assertTrue(slow[123_000]!!.speak)
        assertEquals(1, slow.values.count { it.speak })

        // 步頻恢復，但振幅 10 cm > 基準 8 × 1.2：靠個人基準抓到（低於絕對門檻 10 不算）。
        val bouncy = coach.run(130_000, 170_000, good.copy(verticalOscillationCm = 10.0))
        assertEquals(Issue.CADENCE_LOW, bouncy[132_900]!!.advice?.issue)
        val vo = bouncy[133_000]!!
        assertEquals(Issue.VERTICAL_OSCILLATION_HIGH, vo.advice?.issue)
        assertFalse(vo.speak) // 上次語音在 123 s，冷卻到 168 s
        assertEquals(listOf(168_000L), bouncy.filterValues { it.speak }.keys.toList())

        // 建議坡度 1% → 2%，跑者調到 2% 才算達標。
        val advice = vo.advice!!
        assertEquals(2.0, advice.targetInclinePct)
        assertEquals(false, advice.isMetBy(treadmill(0).copy(inclinePct = 1.5)))
        assertEquals(true, advice.isMetBy(treadmill(0).copy(inclinePct = 2.0)))
        assertNull(slow[123_000]!!.advice!!.isMetBy(treadmill(0))) // 步頻建議沒有機台目標

        // 運動結束：全部重置。
        val end = coach(good, treadmill(170_000, WorkoutStatus.FINISHED), 170_000)
        assertEquals(SessionPhase.IDLE, end.phase)
        assertNull(coach.baseline)
    }

    @Test
    fun fatigueLeanAndBeltDrift() {
        val posture = good.copy(trunkLeanDeg = 5.0, beltPositionCm = 40.0)
        fun fresh() = GenerateCoachingAdviceUseCase().also { it.run(0, 90_000, posture) }

        // 只有一項偏離基準（前傾 +6°）：不算疲勞，但前傾本身觸發（相對基準）。
        val lean = fresh().run(90_000, 95_000, posture.copy(trunkLeanDeg = 11.0))
        assertEquals(1, lean[94_000]!!.formDrift)
        assertEquals(Issue.TRUNK_LEAN, lean[94_000]!!.advice?.issue)

        // 前傾 +6° 加上步頻掉 8：兩項偏離 = 疲勞，優先於個別項目，建議降速。
        val tired = fresh().run(90_000, 95_000, posture.copy(trunkLeanDeg = 11.0, cadenceSpm = 167.0))
        val fatigue = tired[94_000]!!
        assertEquals(2, fatigue.formDrift)
        assertEquals(Issue.FORM_FATIGUE, fatigue.advice?.issue)
        assertEquals(9.5, fatigue.advice?.targetSpeedKmh)

        // 先只有前傾，之後步頻也掉：疲勞優先序較高，直接取代前傾建議。
        val coach = fresh()
        coach.run(90_000, 95_000, posture.copy(trunkLeanDeg = 11.0))
        val upgraded = coach.run(95_000, 99_000, posture.copy(trunkLeanDeg = 11.0, cadenceSpm = 167.0))
        assertEquals(Issue.TRUNK_LEAN, upgraded[97_900]!!.advice?.issue)
        assertEquals(Issue.FORM_FATIGUE, upgraded[98_000]!!.advice?.issue)

        // 往後漂 30 cm：跑帶提示，方向正確。
        val belt = fresh().run(90_000, 95_000, posture.copy(beltPositionCm = 10.0))[94_000]!!.advice!!
        assertEquals(Issue.BELT_DRIFT, belt.issue)
        assertEquals(-1, belt.direction)
    }

    @Test
    fun lowConfidenceFreezesTimers() {
        val coach = GenerateCoachingAdviceUseCase()
        coach.run(0, 90_000, good)
        coach.run(90_000, 92_000, good.copy(cadenceSpm = 160.0))
        // 追蹤品質差的期間不計時、不觸發。
        coach.run(92_000, 100_000, good.copy(cadenceSpm = 160.0, confidence = 0.3)).values.forEach { assertNull(it.advice) }
    }

    @Test
    fun runningEconomy() {
        val e = calculateRunningEconomy(good.copy(cadenceSpm = 180.0), treadmill(0).copy(speedKmh = 10.8))!!
        assertEquals(1.0, e.stepLengthM, 1e-9)
        assertEquals(8.0, e.verticalRatioPct!!, 1e-9)
        assertEquals(1.2, e.metersPerBeat!!, 1e-9)
        assertNull(calculateRunningEconomy(good, treadmill(0).copy(speedKmh = 0.0)))
    }

    @Test
    fun walkingWarmupDoesNotPolluteBaselineOrTriggerCadenceAlarm() {
        val coach = GenerateCoachingAdviceUseCase()
        // 前 120 秒以 5.0 km/h 走路（步頻 115 spm）：不發警報、也不推進跑步基準計時。
        for (ms in 0L until 120_000L step 100L) {
            val out = coach(good.copy(cadenceSpm = 115.0), treadmill(ms).copy(speedKmh = 5.0), ms)
            assertEquals(SessionPhase.WARMUP, out.phase)
            assertNull(out.advice)
            assertNull(coach.baseline)
        }
        // 120 秒起加速至 10.0 km/h 開跑：120–150s 為暖身，150–210s 建立乾淨的跑步基準（175 spm）。
        val runWarmup = coach.run(120_000, 150_000, good)
        assertTrue(runWarmup.values.all { it.phase == SessionPhase.WARMUP })
        val runBase = coach.run(150_000, 210_000, good)
        assertTrue(runBase.values.all { it.phase == SessionPhase.BASELINE })
        val guard = coach(good, treadmill(210_000), 210_000)
        assertEquals(SessionPhase.GUARDING, guard.phase)
        assertEquals(175.0, coach.baseline?.cadenceSpm)
    }

    @Test
    fun speedAdaptiveBaselineToleratesNaturalSpeedChanges() {
        val posture = good.copy(cadenceSpm = 175.0, trunkLeanDeg = 5.0)
        val coach = GenerateCoachingAdviceUseCase()
        coach.run(0, 90_000, posture) // 10.0 km/h 建立基準

        // 減速至 7.5 km/h 恢復慢跑（步頻自然降到 168 spm、前傾 3.5°）：配速補償後不應誤判疲勞或步頻過低。
        for (ms in 90_000L until 96_000L step 100L) {
            val out = coach(posture.copy(cadenceSpm = 168.0, trunkLeanDeg = 3.5), treadmill(ms).copy(speedKmh = 7.5), ms)
            assertNull(out.advice)
            assertEquals(0, out.formDrift)
        }
        // 加速至 14.0 km/h 衝刺（步頻升至 186 spm、前傾自然增至 7.4°）：也不應誤判前傾異常。
        for (ms in 96_000L until 102_000L step 100L) {
            val out = coach(posture.copy(cadenceSpm = 186.0, trunkLeanDeg = 7.4), treadmill(ms).copy(speedKmh = 14.0), ms)
            assertNull(out.advice)
        }
    }

    @Test
    fun overstrideWithStiffKneeTriggersCoachingCue() {
        val coach = GenerateCoachingAdviceUseCase()
        coach.run(0, 90_000, good)
        // 跨步前伸 25 cm 且觸地膝屈曲角僅 14°（過直鎖死）→ 持續 3 秒觸發 OVERSTRIDE。
        val over = coach.run(90_000, 95_000, good.copy(overstrideCm = 25.0, kneeFlexionDeg = 14.0))
        assertEquals(Issue.OVERSTRIDE, over[93_500]!!.advice?.issue)
    }
}
