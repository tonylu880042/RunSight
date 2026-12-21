package com.runsight.console.domain

import kotlin.test.*

class RailCoachingTest {
    private val camera = CameraContext(position = CameraPosition.BACK_LEFT, epoch = "A")
    private val coach = GenerateCoachingAdviceUseCase(awaitAudioStart = true)
    private val cues = mutableListOf<Pair<Long, RailCue>>()
    private val form = mutableListOf<Long>()
    private fun feed(first: Long, end: Long, left: Boolean? = true, right: Boolean? = null,
                     mode: GaitMode = GaitMode.RUNNING, view: CameraContext = camera,
                     ack: Boolean = true, status: WorkoutStatus = WorkoutStatus.RUNNING,
                     cadence: Double = 175.0, belt: Double = 0.0, ackDelay: Long = 0L) {
        for (ms in first..end step 100L) {
            val motion = MotionSample(ms, List(6){ null }, null, null, true, left, right)
            val m = GaitMetrics(cadence, 7.0, null, null, null, .95, 0, camera = view,
                motion = motion, gaitMode = mode, beltPositionCm = belt)
            val t = TreadmillState(status, 10.0, 0.0, null, (ms / 1000).toInt(), null)
            val out = coach(m, t, ms)
            assertFalse(out.speak && out.railSpeech != null)
            if (out.speak) form.add(ms)
            out.railSpeech?.let { cues.add(ms to it) }
            if (ack && (out.speak || out.railSpeech != null)) coach.voiceStarted(ms + ackDelay, out.railSpeech)
        }
    }

    @Test fun handChangesDoNotRearmOrRepeat() {
        feed(0, 7900)
        feed(8000, 9000, right = true)
        feed(9100, 120000, left = null, right = true)
        assertEquals(listOf(8000L to RailCue.BOTH, 53000L to RailCue.SUSTAINED), cues)
    }

    @Test fun walkingSkipsFirstAndSlowJogUsesEightSeconds() {
        feed(0, 31000, mode = GaitMode.WALKING)
        feed(31100, 32000, mode = GaitMode.UNKNOWN)
        feed(32100, 61000, mode = GaitMode.SLOW_JOG)
        assertEquals(listOf(30000L to RailCue.SUSTAINED), cues)
        feed(61100, 75000, mode = GaitMode.UNKNOWN)
        feed(75100, 84000, mode = GaitMode.SLOW_JOG)
        assertEquals(83100L to RailCue.SINGLE, cues.last())
    }

    @Test fun recoveryRequiresPlaybackAndBothHandsAndFullCooldown() {
        feed(0, 48000)
        feed(48100, 65000, false, false)
        assertEquals(listOf(8000L to RailCue.SINGLE, 53100L to RailCue.RECOVERY), cues)
    }

    @Test fun noLateRecoveryOrStaleLongReminder() {
        feed(0, 40000)
        feed(40100, 60000, false, false)
        feed(60100, 108100, ack = false)
        feed(108200, 120000, false, false)
        // The second event never started audio. No 45 s cooldown or recovery praise is earned.
        assertEquals(listOf(8000L to RailCue.SINGLE, 68100L to RailCue.SINGLE,
            90100L to RailCue.SUSTAINED), cues)
    }

    @Test fun partialRecoveryIsNotEvidence() {
        feed(0, 49000)
        feed(49100, 51000, false, null)
        feed(51100, 62000, false, false)
        assertEquals(listOf(8000L to RailCue.SINGLE), cues)
    }

    @Test fun interruptedEvidenceAndUnsupportedViewNeverAccumulate() {
        feed(0, 7900)
        feed(8000, 15900, view = camera.copy(epoch = "B"))
        feed(16000, 25000, view = camera.copy(position = CameraPosition.BACK))
        feed(25100, 33000)
        feed(33100, 33300, status = WorkoutStatus.PAUSED)
        feed(33400, 41000)
        feed(41100, 49000, mode = GaitMode.UNKNOWN)
        feed(49100, 59000, view = camera.copy(runnerLocked = false))
        feed(59100, 66200)
        feed(67500, 74000)
        assertTrue(cues.isEmpty())
    }

    @Test fun beltWinsTieAndSustainedReplacesBlockedFirst() {
        feed(0, 99900, false, false)
        feed(100000,104900)
        feed(105000,109000, belt = 40.0)
        feed(109100,154000)
        assertEquals(listOf(108000L), form)
        assertEquals(listOf(153000L to RailCue.SUSTAINED), cues)
    }

    @Test fun actualPlaybackStartGovernsSharedCooldown() {
        feed(0, 99900, false, false)
        feed(100000,110000, ackDelay = 300)
        feed(110100,160000, false, false, cadence = 140.0)
        assertEquals(listOf(108000L to RailCue.SINGLE), cues)
        assertEquals(listOf(153300L), form)
    }
}
