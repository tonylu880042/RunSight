package com.runsight.console.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoachingV3Test {

    private val cam = CameraContext(position = CameraPosition.BACK_LEFT, yawDeg = -45.0, epoch = "e1", runnerLocked = true)

    private fun metrics(
        cadence: Double = 176.0,
        vo: Double = 7.5,
        drop: Double = 4.0,
        railHeld: Boolean = false,
        sampleMs: Long = 0L,
    ) = GaitMetrics(
        cadenceSpm = cadence,
        verticalOscillationCm = vo,
        pelvicTiltDeg = 1.0,
        pelvicDropMaxDeg = Sided(drop, drop),
        stepTimeMs = Sided(340.0, 340.0),
        confidence = 0.95,
        stepCount = 100,
        trunkLeanDeg = 6.0,
        beltPositionCm = 0.0,
        camera = cam,
        gaitMode = GaitMode.RUNNING,
        motion = MotionSample(
            sampleMs = sampleMs,
            axes = List(6) { 0f },
            rail = railHeld,
            contact = null,
            railFiltered = true,
            leftRail = railHeld,
            rightRail = railHeld,
        ),
    )

    private fun treadmill(status: WorkoutStatus, elapsedS: Int, speedKmh: Double = 10.0, distanceM: Double = 1500.0) =
        TreadmillState(status, speedKmh, 1.0, 145, elapsedS, distanceM)

    private fun warmupAndBaseline(coach: GenerateCoachingAdviceUseCase, mode: CoachingMode): Long {
        var now = 1_000L
        for (s in 1..95) {
            coach(metrics(sampleMs = now), treadmill(WorkoutStatus.RUNNING, s), now, mode)
            now += 1_000L
        }
        return now
    }

    @Test
    fun trainModeOmitsSpeedAndInclineTargetsWhileGuardModeIncludesThem() {
        val guard = GenerateCoachingAdviceUseCase()
        var tGuard = warmupAndBaseline(guard, CoachingMode.GUARD)
        var guardAdvice: CoachingAdvice? = null
        for (i in 0..40) {
            val out = guard(
                metrics(cadence = 160.0, vo = 11.5, drop = 10.0, sampleMs = tGuard),
                treadmill(WorkoutStatus.RUNNING, 96 + i / 10),
                tGuard,
                CoachingMode.GUARD,
            )
            if (out.advice != null) guardAdvice = out.advice
            tGuard += 100L
        }
        assertNotNull(guardAdvice)
        assertEquals(Issue.FORM_FATIGUE, guardAdvice.issue)
        assertEquals(9.5, guardAdvice.targetSpeedKmh)

        val train = GenerateCoachingAdviceUseCase()
        var tTrain = warmupAndBaseline(train, CoachingMode.TRAIN)
        var trainAdvice: CoachingAdvice? = null
        for (i in 0..40) {
            val out = train(
                metrics(cadence = 160.0, vo = 11.5, drop = 10.0, sampleMs = tTrain),
                treadmill(WorkoutStatus.RUNNING, 96 + i / 10),
                tTrain,
                CoachingMode.TRAIN,
            )
            if (out.advice != null) trainAdvice = out.advice
            tTrain += 100L
        }
        assertNotNull(trainAdvice)
        assertEquals(Issue.FORM_FATIGUE, trainAdvice.issue)
        assertNull(trainAdvice.targetSpeedKmh)
        assertNull(trainAdvice.targetInclinePct)
    }

    @Test
    fun switchingToTrainDropsTargetsOfActiveAdviceWithoutWaitingForANewSample() {
        // 疲勞（降速目標）與單項振幅（升坡目標）
        for ((issue, bad) in listOf(
            Issue.FORM_FATIGUE to metrics(cadence = 160.0, vo = 11.5, drop = 10.0),
            Issue.VERTICAL_OSCILLATION_HIGH to metrics(vo = 11.5),
        )) {
            val coach = GenerateCoachingAdviceUseCase()
            var now = warmupAndBaseline(coach, CoachingMode.GUARD)
            val t = treadmill(WorkoutStatus.RUNNING, 96)
            var before: CoachingAdvice? = null
            for (i in 0..40) {
                before = coach(bad.copy(motion = bad.motion?.copy(sampleMs = now)), t, now, CoachingMode.GUARD).advice
                now += 100L
            }
            assertNotNull(before)
            assertEquals(issue, before.issue)
            assertTrue(before.targetSpeedKmh != null || before.targetInclinePct != null)

            val switched = coach(null, t, now, CoachingMode.TRAIN)
            assertEquals(before.copy(targetSpeedKmh = null, targetInclinePct = null), switched.advice)
            assertEquals(false, switched.speak)
            assertEquals(before, coach(null, t, now, CoachingMode.GUARD).advice)
        }
    }

    @Test
    fun finishedWorkoutProducesRunSummaryAndClearsOnNextRun() {
        val coach = GenerateCoachingAdviceUseCase()
        var now = warmupAndBaseline(coach, CoachingMode.GUARD)

        // 10 seconds of good form during GUARDING
        for (i in 0 until 50) {
            coach(metrics(sampleMs = now), treadmill(WorkoutStatus.RUNNING, 96 + i / 5), now, CoachingMode.GUARD)
            now += 200L
        }

        // 2 seconds of rail hold (200ms steps)
        for (i in 0 until 10) {
            coach(metrics(railHeld = true, sampleMs = now), treadmill(WorkoutStatus.RUNNING, 106 + i / 5), now, CoachingMode.GUARD)
            now += 200L
        }

        // 5 seconds of form fatigue
        for (i in 0 until 25) {
            coach(
                metrics(cadence = 160.0, vo = 11.5, drop = 10.0, sampleMs = now),
                treadmill(WorkoutStatus.RUNNING, 108 + i / 5),
                now,
                CoachingMode.GUARD,
            )
            now += 200L
        }

        val finished = coach(null, treadmill(WorkoutStatus.FINISHED, 113, speedKmh = 0.0, distanceM = 2100.0), now, CoachingMode.GUARD)
        val summary = finished.summary
        assertNotNull(summary)
        assertEquals(113, summary.totalElapsedS)
        assertEquals(2100.0, summary.distanceM)
        assertEquals(CoachingMode.GUARD, summary.mode)
        assertNotNull(summary.goodFormPct)
        assertTrue(summary.goodFormPct in 1..99)
        assertNotNull(summary.firstFatigueAtS)
        assertEquals(1, summary.railHoldCount)
        assertTrue(summary.railHoldS >= 1)
        assertTrue(summary.topIssues.any { it.first == Issue.FORM_FATIGUE })
        assertNotNull(summary.baseline)

        // Subsequent FINISHED tick keeps showing the same summary
        val stillFinished = coach(null, treadmill(WorkoutStatus.FINISHED, 113, speedKmh = 0.0, distanceM = 2100.0), now + 1_000L)
        assertEquals(summary, stillFinished.summary)

        // Starting a new run clears the previous summary
        val nextRun = coach(metrics(sampleMs = now + 2_000L), treadmill(WorkoutStatus.RUNNING, 1), now + 2_000L)
        assertNull(nextRun.summary)
    }
}
