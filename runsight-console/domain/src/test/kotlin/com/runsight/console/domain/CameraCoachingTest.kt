package com.runsight.console.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CameraCoachingTest {
    @Test fun liveFatigueNeedsTwoMatchingBaselineSignals() {
        val setup = CameraSetup("feet", "feet", 45, setOf(CoachingMetric.CADENCE, CoachingMetric.BALANCE, CoachingMetric.PELVIS))
        assertFalse(setup.canMonitorFatigue(null, 2))
        assertFalse(setup.canMonitorFatigue(Baseline(6.0, null, 178.0), 2))
        assertTrue(setup.canMonitorFatigue(Baseline(null, 4.0, 178.0), 2))
    }

    private fun normal(position: CameraPosition) = GaitMetrics(
        cadenceSpm = 180.0,
        verticalOscillationCm = 8.0,
        pelvicTiltDeg = 0.0,
        pelvicDropMaxDeg = Sided(3.0, 3.0),
        stepTimeMs = Sided(333.0, 333.0),
        confidence = 0.95,
        stepCount = 0,
        trunkLeanDeg = 8.0,
        beltPositionCm = 40.0,
        camera = CameraContext(position = position, lens = "1x", epoch = "first"),
    )

    private class Session(base: GaitMetrics) {
        val coach = GenerateCoachingAdviceUseCase()
        private var now = 0L

        init { feed(base, 901) }

        fun feed(m: GaitMetrics, count: Int = 1) = List(count) {
            val treadmill = TreadmillState(WorkoutStatus.RUNNING, 10.0, 1.0, 150, (now / 1000).toInt(), null)
            coach(m, treadmill, now).also { now += 100 }
        }
    }

    @Test
    fun allEightViewsRespectWhichMeasurementsAreObservable() {
        // 刻意讓每個方位都收到完整數字，驗證 Console 本身也能排除不可觀測的項目。
        for (view in CameraPosition.entries) {
            val base = normal(view)
            val lean = Session(base).feed(base.copy(trunkLeanDeg = 20.0), 60).last().advice
            val drop = Session(base).feed(base.copy(pelvicDropMaxDeg = Sided(12.0, 3.0)), 60).last().advice
            val slow = Session(base).feed(base.copy(cadenceSpm = 160.0), 60).last().advice
            assertEquals(Issue.CADENCE_LOW, slow?.issue, view.name)
            when (view) {
                CameraPosition.FRONT, CameraPosition.BACK -> {
                    assertNull(lean, view.name)
                    assertEquals(Issue.PELVIC_DROP, drop?.issue, view.name)
                }
                CameraPosition.LEFT, CameraPosition.RIGHT -> {
                    assertEquals(Issue.TRUNK_LEAN, lean?.issue, view.name)
                    assertEquals(1, lean?.direction, view.name)
                    assertNull(drop, view.name)
                }
                else -> {
                    assertEquals(Issue.CHECK_SIDE_VIEW, lean?.issue, view.name)
                    assertEquals(0, lean?.direction, view.name)
                    assertEquals(Issue.PELVIC_DROP, drop?.issue, view.name)
                }
            }
        }
    }

    @Test
    fun backLeftKeepsCadenceIndependentOfPelvicAndFootQuality() {
        val base = normal(CameraPosition.BACK_LEFT)
        val m = base.copy(
            camera = base.camera.copy(yawDeg = -70.0),
            metricConfidence = mapOf("cadence_spm" to 0.60, "step_time_ms" to 0.42, "pelvic_drop_max_deg" to 0.65),
        )
        assertEquals(base.cadenceSpm, m.reliable().cadenceSpm)
        assertNull(m.reliable().stepTimeMs)
        assertEquals(base.pelvicDropMaxDeg, m.reliable().pelvicDropMaxDeg)
        val narrow = m.copy(pelvicTiltDeg = null, pelvicDropMaxDeg = null).reliable()
        assertNull(narrow.pelvicDropMaxDeg)
        assertEquals(base.cadenceSpm, narrow.cadenceSpm)
        assertNull(m.copy(camera = m.camera.copy(mismatch = true)).reliable().cadenceSpm)
    }

    @Test
    fun sidewaysShoulderShiftNeverProducesOppositeLeanCommands() {
        // 同樣前傾 8°、雙肩右移 6 cm，在左右斜角的投影是 -0.3° 與 16.1°。
        for (view in listOf(CameraPosition.BACK_LEFT, CameraPosition.BACK_RIGHT,
            CameraPosition.FRONT_LEFT, CameraPosition.FRONT_RIGHT)) {
            val base = normal(view)
            for (angle in listOf(-0.3, 16.1)) {
                val out = Session(base).feed(base.copy(trunkLeanDeg = angle), 60)
                assertTrue(out.all { it.advice == null || it.advice.issue == Issue.CHECK_SIDE_VIEW })
                assertEquals(0, out.last().advice?.direction, view.name)
            }
            assertNull(Session(base).feed(base.copy(trunkLeanDeg = 12.0), 60).last().advice)
        }
    }

    @Test
    fun viewLensAndEpochChangesEachInvalidateBeltOriginAndActiveCue() {
        val base = normal(CameraPosition.RIGHT)
        for (camera in listOf(
            base.camera.copy(position = CameraPosition.LEFT),
            base.camera.copy(lens = "0.5x"),
            base.camera.copy(epoch = "second"),
        )) {
            val s = Session(base)
            assertEquals(Issue.BELT_DRIFT, s.feed(base.copy(beltPositionCm = 80.0), 40).last().advice?.issue)
            val moved = base.copy(camera = camera, beltPositionCm = -300.0)
            val first = s.feed(moved).single()
            assertNull(first.advice)
            assertFalse(first.speak)
            assertNull(s.coach.baseline?.beltCm)
            assertTrue(s.feed(moved, 65).all { it.advice == null && !it.speak })
            assertEquals(-300.0, s.coach.baseline?.beltCm)
            assertEquals(Issue.BELT_DRIFT, s.feed(moved.copy(beltPositionCm = -260.0), 40).last().advice?.issue)
        }
    }

    @Test
    fun mismatchImmediatelySuspendsActiveAdvice() {
        val base = normal(CameraPosition.LEFT)
        val lean = base.copy(trunkLeanDeg = 20.0)
        val s = Session(base)
        assertEquals(Issue.TRUNK_LEAN, s.feed(lean, 40).last().advice?.issue)
        val mismatched = lean.copy(camera = base.camera.copy(mismatch = true))
        assertTrue(s.feed(mismatched, 60).all { it.advice == null && !it.speak })
    }

    @Test
    fun weakPelvisDoesNotHideReliableCadenceOrTriggerFatigue() {
        val base = normal(CameraPosition.BACK)
        val bad = base.copy(
            pelvicDropMaxDeg = Sided(12.0, 3.0),
            cadenceSpm = 155.0,
            metricConfidence = mapOf("pelvic_drop_max_deg" to 0.2, "cadence_spm" to 0.9),
        )
        val out = Session(base).feed(bad, 50).last()
        assertEquals(Issue.CADENCE_LOW, out.advice?.issue)
        assertFalse(Issue.PELVIC_DROP in out.drifted)
    }

    @Test
    fun pelvicDropWithoutReliableFootTimingDoesNotNameASide() {
        val base = normal(CameraPosition.BACK_LEFT)
        val m = base.copy(pelvicDropMaxDeg = Sided(12.0, 3.0),
            metricConfidence = mapOf("step_time_ms" to 0.35, "pelvic_drop_max_deg" to 0.75))
        val cue = Session(base).feed(m, 60).last().advice
        assertEquals(Issue.PELVIC_DROP, cue?.issue)
        assertNull(cue?.side)
    }

    @Test
    fun pelvicDropUsesAnatomicalStanceSideEvenFromTheFront() {
        for (view in listOf(CameraPosition.FRONT, CameraPosition.BACK)) {
            val base = normal(view)
            for (side in Side.entries) {
                val drop = if (side == Side.LEFT) Sided(12.0, 3.0) else Sided(3.0, 12.0)
                val advice = Session(base).feed(base.copy(pelvicDropMaxDeg = drop), 50).last().advice
                assertEquals(Issue.PELVIC_DROP, advice?.issue)
                assertEquals(side, advice?.side)
            }
        }
    }

    @Test
    fun timeWithoutTrackingDoesNotCountTowardSustainedIssue() {
        val base = normal(CameraPosition.RIGHT)
        val s = Session(base)
        val slow = base.copy(cadenceSpm = 160.0)
        s.feed(slow, 20)
        s.feed(slow.copy(confidence = 0.2), 80)
        val recovered = s.feed(slow).single()
        assertNull(recovered.advice)
        assertFalse(recovered.speak)
        assertEquals(Issue.CADENCE_LOW, s.feed(slow, 40).last().advice?.issue)
    }

    @Test
    fun reversingBeltDriftNeverKeepsTheOldDirection() {
        val base = normal(CameraPosition.RIGHT)
        val s = Session(base)
        assertEquals(1, s.feed(base.copy(beltPositionCm = 75.0), 40).last().advice?.direction)
        s.feed(base, 20)
        val behind = s.feed(base.copy(beltPositionCm = 5.0), 40)
        assertTrue(behind.none { it.advice?.direction == 1 })
        assertEquals(-1, behind.last().advice?.direction)
    }

    @Test fun yawConflictsAndProjectionQualityGateOnlySupportedMeasurements() {
        val base = normal(CameraPosition.BACK_LEFT)
        val lean = base.copy(trunkLeanDeg = 20.0)
        val opposite = lean.copy(camera = base.camera.copy(yawDeg = 40.0))
        assertTrue(Session(base).feed(opposite, 100).all { it.advice == null })
        val weak = lean.copy(metricConfidence = mapOf("trunk_lean_deg" to 0.6))
        assertNull(Session(base).feed(weak, 50).last().advice)
        val high = lean.copy(camera = base.camera.copy(yawDeg = -42.0))
        assertEquals(Issue.CHECK_SIDE_VIEW, Session(base).feed(high, 50).last().advice?.issue)
    }

    @Test fun priorityAndAnatomicalSideDependOnViewAndReliableTimingSource() {
        for (view in CameraPosition.entries) {
            val base = normal(view)
            val asymmetry = base.copy(stepTimeMs = Sided(290.0, 380.0), groundContactMs = Sided(280.0, 200.0))
            val cue = Session(base).feed(asymmetry, 50).last().advice!!
            assertEquals(Issue.ASYMMETRY, cue.issue)
            assertEquals(if (view.straight) Side.RIGHT else Side.LEFT, cue.side)
            assertEquals(!view.straight, cue.usesContactTime)
            val weakContact = asymmetry.copy(metricConfidence = mapOf("ground_contact_ms" to 0.2))
            val fallback = Session(base).feed(weakContact, 50).last().advice!!
            assertEquals(Side.RIGHT, fallback.side)
            assertFalse(fallback.usesContactTime)
            val competing = asymmetry.copy(cadenceSpm = 160.0, overstrideCm = 28.0, kneeFlexionDeg = 12.0)
            val expected = when {
                view.sideOn -> Issue.OVERSTRIDE
                view.straight -> Issue.ASYMMETRY
                else -> Issue.CADENCE_LOW
            }
            assertEquals(expected, Session(base).feed(competing, 50).last().advice?.issue)
        }
    }

    @Test fun noCueFromMissingKneeOrStaleTreadmillTicks() {
        val base = normal(CameraPosition.RIGHT)
        val s = Session(base)
        val over = base.copy(overstrideCm = 30.0)
        assertNull(s.feed(over, 40).last().advice)
        val active = s.feed(over.copy(kneeFlexionDeg = 10.0), 40).last()
        assertEquals(Issue.OVERSTRIDE, active.advice?.issue)
        val t = TreadmillState(WorkoutStatus.RUNNING, 10.0, 1.0, null, 99, null)
        assertNull(s.coach(null, t, 99_500).advice)
    }

    @Test fun recalibrationRequiresContinuousValidSamplesAndIgnoresSmallYawChanges() {
        val base = normal(CameraPosition.BACK_RIGHT)
        val s = Session(base.copy(camera = base.camera.copy(yawDeg = 40.0)))
        fun yaw(deg: Double) = base.copy(camera = base.camera.copy(yawDeg = deg))
        assertFalse(s.feed(yaw(43.0)).single().recalibrating)
        assertTrue(s.feed(yaw(59.0), 30).last().recalibrating)
        s.feed(yaw(59.0).copy(confidence = 0.1), 40)
        assertTrue(s.feed(yaw(59.0), 30).last().recalibrating)
        assertFalse(s.feed(yaw(59.0), 30).last().recalibrating)
    }
}
