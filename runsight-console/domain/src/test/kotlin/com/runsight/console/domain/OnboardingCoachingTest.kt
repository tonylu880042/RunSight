package com.runsight.console.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OnboardingCoachingTest {
    private val good = GaitMetrics(
        cadenceSpm = 175.0,
        verticalOscillationCm = 8.0,
        pelvicTiltDeg = 0.0,
        pelvicDropMaxDeg = Sided(4.0, 4.0),
        stepTimeMs = Sided(343.0, 343.0),
        confidence = 0.9,
        stepCount = 0,
        gaitMode = GaitMode.RUNNING,
    )

    private fun treadmill(ms: Long, status: WorkoutStatus = WorkoutStatus.RUNNING, speed: Double = 10.0) =
        TreadmillState(status, speedKmh = speed, inclinePct = 1.0, heartRateBpm = 140, elapsedS = (ms / 1000).toInt(), distanceM = null)

    @Test
    fun fullRunEmitsWelcomeBaselineGuardingAndSteadyOnceEach() {
        val coach = GenerateCoachingAdviceUseCase()
        val fired = mutableListOf<Pair<Long, OnboardingCue>>()
        for (ms in 0L..185_000L step 100) {
            val out = coach(good, treadmill(ms), ms)
            out.onboardingSpeech?.let { fired += ms to it }
        }
        assertEquals(
            listOf(
                OnboardingCue.WELCOME,
                OnboardingCue.BASELINE_START,
                OnboardingCue.GUARDING_READY,
                OnboardingCue.STEADY_FORM,
            ),
            fired.map { it.second },
        )
        assertEquals(0L, fired[0].first)
        assertEquals(30_000L, fired[1].first)
        assertEquals(90_000L, fired[2].first)
        assertTrue(fired[3].first in 180_000L..181_000L)
    }

    @Test
    fun cameraCheckFiresAfterSixSecondsWithoutReliableFrame() {
        val coach = GenerateCoachingAdviceUseCase()
        val lost = good.copy(confidence = 0.1)
        val fired = mutableListOf<Pair<Long, OnboardingCue>>()
        for (ms in 0L..10_000L step 100) {
            coach(lost, treadmill(ms), ms).onboardingSpeech?.let { fired += ms to it }
        }
        assertEquals(listOf(6_000L to OnboardingCue.CAMERA_CHECK), fired)
    }

    @Test
    fun walkingWarmupFiresAfter45SecondsOfWalking() {
        val coach = GenerateCoachingAdviceUseCase()
        val walk = good.copy(gaitMode = GaitMode.WALKING, cadenceSpm = 115.0)
        val fired = mutableListOf<Pair<Long, OnboardingCue>>()
        for (ms in 0L..50_000L step 100) {
            coach(walk, treadmill(ms, speed = 4.5), ms).onboardingSpeech?.let { fired += ms to it }
        }
        assertEquals(listOf(OnboardingCue.WELCOME, OnboardingCue.WALKING_WARMUP), fired.map { it.second })
        assertEquals(45_000L, fired[1].first)
    }

    @Test
    fun onboardingDoesNotBlockFormAlertAndSuppressesSteadyAfterAlert() {
        val coach = GenerateCoachingAdviceUseCase()
        for (ms in 0L..90_000L step 100) {
            coach(good, treadmill(ms), ms)
        }
        // 90s 播了 GUARDING_READY；緊接著 91s 開始步頻過低，滿 3 秒（94s）應立刻播報異常，不被冷卻擋住。
        var formSpokeAt: Long? = null
        for (ms in 90_100L..95_000L step 100) {
            val out = coach(good.copy(cadenceSpm = 155.0), treadmill(ms), ms)
            if (out.speak) formSpokeAt = ms
        }
        assertTrue(formSpokeAt != null && formSpokeAt <= 94_000L)

        // 之後就算連續跑好 100 秒，因為已出現過異常提醒，不再播 STEADY_FORM。
        val steadyFired = (95_100L..200_000L step 100).any { ms ->
            coach(good, treadmill(ms), ms).onboardingSpeech == OnboardingCue.STEADY_FORM
        }
        assertFalse(steadyFired)
    }

    @Test
    fun pauseDoesNotRepeatWelcomeButIdleResetsSession() {
        val coach = GenerateCoachingAdviceUseCase()
        assertEquals(OnboardingCue.WELCOME, coach(good, treadmill(0), 0).onboardingSpeech)
        assertNull(coach(good, treadmill(5_000, WorkoutStatus.PAUSED), 5_000).onboardingSpeech)
        assertNull(coach(good, treadmill(10_000, WorkoutStatus.RUNNING), 10_000).onboardingSpeech)

        assertNull(coach(good, treadmill(12_000, WorkoutStatus.IDLE), 12_000).onboardingSpeech)
        assertEquals(OnboardingCue.WELCOME, coach(good, treadmill(0, WorkoutStatus.RUNNING), 15_000).onboardingSpeech)
    }
}
