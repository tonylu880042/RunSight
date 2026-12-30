package com.runsight.console.domain

import kotlin.test.*

class CoachingFeedbackTest {
    private val normal = GaitMetrics(180.0, 7.0, null, Sided(3.0, 4.0), Sided(330.0, 330.0),
        .9, 100, gaitMode = GaitMode.RUNNING, camera = CameraContext(CameraPosition.RIGHT, 90.0))
    private val config = CoachingConfig(warmupEndS = 6, baselineEndS = 10)
    private val slow = normal.copy(cadenceSpm = 172.0)
    private fun GenerateCoachingAdviceUseCase.tick(ms: Long, m: GaitMetrics? = normal, speed: Double = 10.0) =
        this(m, TreadmillState(WorkoutStatus.RUNNING, speed, 0.0, null, (ms / 1000).toInt(), null), ms)

    @Test fun personalTargetAndEarlyFeedback() {
        val coach = GenerateCoachingAdviceUseCase(config)
        for (ms in 0L..15000 step 100) {
            val out = coach.tick(ms, normal.copy(cadenceSpm = 166.0))
            if (ms < 5000) assertNull(out.steadyCadence)
            if (ms == 5000L) assertEquals(166, out.steadyCadence)
            assertNull(out.advice)
        }
    }

    @Test fun walkingMessageRequiresContinuousMeasurements() {
        val coach = GenerateCoachingAdviceUseCase(config)
        val walk = normal.copy(gaitMode = GaitMode.WALKING, cadenceSpm = 120.0)
        for (ms in 0L..2900 step 100) assertFalse(coach.tick(ms, walk).confirmedWalk)
        assertFalse(coach.tick(3000, null).confirmedWalk)
        assertTrue(coach.tick(3100, walk).confirmedWalk)
        assertFalse(coach.tick(3200, normal).confirmedWalk)
        assertFalse(coach.tick(3300, walk).confirmedWalk)
        assertFalse(coach.tick(6900, walk).confirmedWalk)
    }

    @Test fun neverCombineTimeSourcesOrUseBadFramingForSideAdvice() {
        val coach = GenerateCoachingAdviceUseCase(config)
        val asym = normal.copy(stepTimeMs = Sided(300.0, 360.0))
        for (ms in 0L..21000 step 100) {
            val m = when {
                ms < 10000 -> normal
                ms < 15000 -> asym.copy(setup = CameraSetup("center", "center", null, emptySet()))
                ms < 17000 -> asym
                else -> asym.copy(groundContactMs = Sided(210.0, 260.0))
            }
            val out = coach.tick(ms, m)
            if (ms < 20000) assertNull(out.advice)
            else assertTrue(out.advice?.usesContactTime == true)
        }
    }

    @Test fun verifyAfterAudioStartAndOnlyPraiseSustainedRecovery() {
        for (cancel in listOf("none", "noPlayback", "relapse", "speed", "loss", "gap", "camera")) {
            val coach = GenerateCoachingAdviceUseCase(config, awaitAudioStart = true)
            val spoken = mutableListOf<Long>()
            val shown = mutableListOf<Long>()
            for (ms in 0L..66000 step 100) {
                val m = when {
                    ms in 10000L..14500 -> slow
                    ms == 49000L && cancel == "relapse" -> slow
                    ms == 16000L && cancel == "loss" -> normal.copy(confidence = .2)
                    ms in 16000L..17000 && cancel == "gap" -> null
                    ms == 18000L && cancel == "camera" -> normal.copy(camera = normal.camera.copy(epoch = "other"))
                    else -> normal
                }
                val out = coach.tick(ms, m, if (cancel == "speed" && ms == 19000L) 9.5 else 10.0)
                if (ms == 13000L) assertTrue(out.speak)
                if (ms == 13200L && cancel != "noPlayback") coach.voiceStarted(ms, null)
                if (out.recovered != null) shown.add(ms)
                if (out.recoverySpeech != null) {
                    assertEquals(Issue.CADENCE_LOW, out.recoverySpeech)
                    coach.voiceStarted(ms, null)
                    spoken.add(ms)
                }
            }
            assertEquals(if (cancel == "none") listOf(58200L) else emptyList(), spoken, cancel)
            assertEquals(if (cancel == "none" || cancel == "relapse") 28200L else null, shown.firstOrNull(), cancel)
        }
    }

    @Test fun requireTheOriginalMetricsAndConfirmOnlyTheirImprovement() {
        val base = normal.copy(trunkLeanDeg = 5.0, overstrideCm = 15.0, kneeFlexionDeg = 20.0)
        val cases = mapOf(
            Issue.OVERSTRIDE to base.copy(overstrideCm = 26.0, kneeFlexionDeg = 14.0),
            Issue.TRUNK_LEAN to base.copy(trunkLeanDeg = 16.0),
            Issue.VERTICAL_OSCILLATION_HIGH to base.copy(verticalOscillationCm = 11.0),
            Issue.ASYMMETRY to base.copy(stepTimeMs = Sided(270.0, 390.0)),
            Issue.FORM_FATIGUE to base.copy(cadenceSpm = 165.0, verticalOscillationCm = 11.0),
            Issue.PELVIC_DROP to base.copy(pelvicDropMaxDeg = Sided(11.0, 3.0),
                camera = CameraContext(CameraPosition.BACK, 0.0))
        )
        for ((issue, bad) in cases) {
            val coach = GenerateCoachingAdviceUseCase(config)
            val good = base.copy(camera = bad.camera)
            for (ms in 0L..28000 step 100) {
                val out = coach.tick(ms, if (ms in 10000L..14000) bad else good)
                if (ms == 13000L) assertEquals(issue, out.advice?.issue)
                if (ms == 28000L) assertEquals(issue, out.recovered)
            }
        }
    }

    @Test fun changingSourceCannotConfirmSymmetry() {
        val coach = GenerateCoachingAdviceUseCase(config)
        for (ms in 0L..60000 step 100) {
            val out = coach.tick(ms, when {
                ms < 10000 -> normal
                ms <= 14000 -> normal.copy(stepTimeMs = Sided(270.0, 390.0))
                else -> normal.copy(groundContactMs = Sided(210.0, 210.0))
            })
            if (ms == 13000L) assertTrue(out.speak)
            assertNull(out.recovered)
            assertNull(out.recoverySpeech)
        }
    }
}
