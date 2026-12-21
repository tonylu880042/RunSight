package com.runsight.mobile.domain

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 以 3D 解剖座標合成一位跑者（180 spm、垂直振幅 8 cm、支撐期對側骨盆下沉 atan(3/60)、
 * 軀幹前傾 8°、跑帶往前漂 1 cm/s、落點外側 5 cm、支撐期腳跟在髖後方 15 cm、腳長 22 cm），
 * 依真實方位角 α 投影到 2D 相機畫面，與 iOS `AnalyzeGaitTests.swift` 一致驗證全部 8 個拍攝位置。
 */
class AnalyzeGaitTest {
    @Test fun fullEngineRecognizesDifferentStepPeriodsAndExpires() {
        for ((spm, expected) in listOf(110 to GaitMode.WALKING, 150 to GaitMode.SLOW_JOG, 180 to GaitMode.RUNNING)) {
            val engine = AnalyzeGaitUseCase(GaitConfig(cameraPosition = CameraPosition.BACK))
            for (t in 0L..8000L step 20L) {
                val pose = frame(t * spm / 180, CameraPosition.BACK)
                engine.process(PoseFrame(t, pose.keypoints))
                if (t % 100 == 0L) engine.snapshot(t)
            }
            assertEquals(expected, engine.snapshot(8000).gaitMode)
            assertEquals(GaitMode.UNKNOWN, engine.snapshot(8800).gaitMode)
        }
    }

    @Test fun railNeedsContinuousEvidence() {
        val f = RailFilter()
        assertNull(f.update(6535,true))
        assertNull(f.update(6635,true))
        assertNull(f.update(6735,null))
        for (t in 6800L..7900L step 100) assertNull(f.update(t,true))
        assertEquals(true,f.update(8000,true))
        assertEquals(true,f.update(8100,null))
        for (t in 8200L..8700L step 100) assertEquals(true,f.update(t,false))
        assertEquals(false,f.update(8800,false))
        assertNull(f.update(9200,true))
    }

    @Test fun stationaryLeftDoesNotFreezeMovingOrHiddenRight() {
        val tracker = MotionTracker()
        for (t in 0L..3000L step 100L) {
            val pts = frame(t, CameraPosition.BACK_LEFT).keypoints.toMutableList()
            pts[5] = Keypoint(370f,400f,.9f)
            pts[6] = Keypoint(400f,400f,.9f)
            pts[9] = Keypoint(330f,475f,.9f)
            pts[10] = Keypoint(if (t%200L == 0L) 450f else 400f,475f,if (t<2400) .9f else .1f)
            tracker.observe(PoseFrame(t,pts),100.0,-.7,null,LiveMotion.Contact(Side.LEFT,t,true))
            val m = tracker.snapshot(t)!!
            if (t >= 2100) assertEquals(true,m.leftRail)
            if (t == 2200L) assertEquals(false,m.rightRail)
            if (t == 3000L) assertNull(m.rightRail)
            assertTrue(m.rail != true)
        }
    }

    @Test fun motionUsesOnlyRecentObservations() {
        val tracker = MotionTracker()
        val hit = LiveMotion.Contact(Side.LEFT, 820, true)
        for (t in 0L..900L step 100L) {
            val pts = frame(t, CameraPosition.BACK_LEFT).keypoints.toMutableList()
            pts[9] = Keypoint(370f, 500f, .9f)
            pts[10] = Keypoint(380f, 501f, .9f)
            tracker.observe(PoseFrame(t, pts), 100.0+t/20, -.7, null, hit)
        }
        val m = tracker.snapshot(900)!!
        assertNull(m.rail)
        assertEquals(true, m.payload()["rail_filtered"])
        assertEquals(hit, m.contact)
        assertEquals(6, m.channels.size)
        assertTrue(m.channels[2] != null)
        assertNull(m.channels[5])
        assertNull(tracker.snapshot(1101))
        tracker.observe(frame(1250, CameraPosition.BACK), 100.0, null, null, null)
        val reset = tracker.snapshot(1250)!!
        assertTrue(reset.channels.all { it == null })
        assertNull(reset.contact)
        assertNull(reset.rail)
    }

    @Test fun setupChecksRawBoundsAndRejectsStaleFrames() {
        val pts = frame(0, CameraPosition.BACK_LEFT).keypoints.toMutableList()
        pts[17] = Keypoint(400f, 420f, 0.8f)
        fun check(width: Int, height: Int) = RunnerObservation.from(PoseFrame(0, pts), width, height).framing
        assertEquals(Framing.CLOSER, check(800, 1000))
        assertEquals(Framing.CENTER, check(2400, 1000))
        assertEquals(Framing.FEET, check(800, 650))
        val window = FramingWindow()
        repeat(5) { window.observe(Framing.FEET, it * 100L) }
        window.observe(Framing.CLEAR, 500)
        assertEquals(Framing.FEET, window.result(500))
        assertEquals(Framing.UNKNOWN, window.result(1100))
    }

    @Test fun obliqueSetupUsesCorrectAxisAndExpires() {
        for (view in listOf(CameraPosition.BACK_LEFT, CameraPosition.FRONT_RIGHT)) {
            val engine = AnalyzeGaitUseCase(GaitConfig(cameraPosition = view))
            repeat(100) { engine.process(frame(it * 33L, view, actualObliqueDeg = 68.0)) }
            val m = engine.snapshot(3300)
            assertEquals(if (view == CameraPosition.BACK_LEFT) "toward_back" else "toward_front", m.setupHint())
            assertTrue(CoachingMetric.LEAN !in m.availableCoaching())
            assertTrue(engine.snapshot(4500).availableCoaching().isEmpty())
        }
    }

    @Test fun setupUsesRealYawAndViewSpecificReliableMeasurements() {
        for (view in CameraPosition.entries) {
            val engine = AnalyzeGaitUseCase(GaitConfig(cameraPosition = view))
            assertNull(engine.snapshot(0).cameraSetup()["oblique_deg"])
            repeat(180) { engine.process(frame(it * 33L, view)) }
            val m = engine.snapshot(5940)
            val ready = m.availableCoaching()
            assertTrue(CoachingMetric.CADENCE in ready)
            assertEquals(!view.measuresLateral, CoachingMetric.LEAN in ready)
            assertEquals(view.measuresLateral, CoachingMetric.PELVIS in ready)
            assertEquals(view.isFullMetrics, m.estimatedObliqueDeg != null)
            engine.missingFrame(6000)
            val lost = engine.snapshot(6000)
            assertTrue(lost.availableCoaching().isEmpty())
            assertNull(lost.estimatedObliqueDeg)
        }
    }

    private val cmPerPx = 0.5
    private val stepMs = 60_000.0 / 180

    private fun frame(
        ts: Long,
        view: CameraPosition,
        heelBackCm: Double = 15.0,
        standing: Boolean = false,
        occludeFarSide: Boolean = false,
        actualObliqueDeg: Double = 40.0,
    ): PoseFrame {
        val rad = Math.toRadians(view.azimuthDeg(actualObliqueDeg))
        val cosA = cos(rad); val sinA = sin(rad)
        val t = ts.toDouble()
        val leftStance = Math.round(t / stepMs) % 2 == 0L
        val pelvisYCm = if (standing) {
            1.5 * sin(2 * PI * t / 450)
        } else {
            4.0 * cos(2 * PI * t / stepMs)
        }
        val torsoCm = 170.0 * 0.288
        val dyCm = if (standing) 0.0 else 0.75 * cos(PI * t / stepMs)
        val driftZCm = if (standing) 0.0 else t / 1000.0
        val leanZCm = torsoCm * tan(8 * PI / 180)
        val shoulderYCm = pelvisYCm - torsoCm
        val raiseRight = if (standing) (t / 300).toInt() % 2 == 0 else ts in 8_000..9_500

        val kp = MutableList(Halpe26.COUNT) { Keypoint(0f, 0f, 0f) }
        fun put(i: Int, xRightCm: Double, yDownCm: Double, zFwdCm: Double, score: Float = 0.9f) {
            val px = 400 + (xRightCm * cosA + zFwdCm * sinA) / cmPerPx
            val py = 600 + yDownCm / cmPerPx
            kp[i] = Keypoint(px.toFloat(), py.toFloat(), score)
        }

        val lTorsoScore = if (occludeFarSide && view == CameraPosition.RIGHT) 0.1f else 0.9f
        val rTorsoScore = if (occludeFarSide && view == CameraPosition.LEFT) 0.1f else 0.9f

        put(Halpe26.L_SHOULDER, -18.0, shoulderYCm, driftZCm + leanZCm, lTorsoScore)
        put(Halpe26.R_SHOULDER, +18.0, shoulderYCm, driftZCm + leanZCm, rTorsoScore)
        put(Halpe26.L_HIP, -15.0, pelvisYCm - dyCm, driftZCm, lTorsoScore)
        put(Halpe26.R_HIP, +15.0, pelvisYCm + dyCm, driftZCm, rTorsoScore)
        put(Halpe26.L_WRIST, -22.0, pelvisYCm - 10, driftZCm)
        put(Halpe26.R_WRIST, +22.0, if (raiseRight) shoulderYCm - 15 else pelvisYCm - 10, driftZCm)

        val lFootYCm = if (standing || leftStance) 150.0 else 125.0
        val rFootYCm = if (standing || !leftStance) 150.0 else 125.0
        val footLengthCm = 22.0
        put(Halpe26.L_HEEL, -5.0, lFootYCm, driftZCm - heelBackCm)
        put(Halpe26.L_BIG_TOE, -5.0, lFootYCm - 2.5, driftZCm - heelBackCm + footLengthCm)
        put(Halpe26.R_HEEL, +5.0, rFootYCm, driftZCm - heelBackCm)
        put(Halpe26.R_BIG_TOE, +5.0, rFootYCm - 2.5, driftZCm - heelBackCm + footLengthCm)
        return PoseFrame(ts, kp)
    }

    @Test
    fun obliquePositionsMeasureAllMetrics() {
        for (pos in listOf(CameraPosition.BACK_LEFT, CameraPosition.BACK_RIGHT, CameraPosition.FRONT_LEFT, CameraPosition.FRONT_RIGHT)) {
            val config = GaitConfig(cameraPosition = pos)
            val engine = AnalyzeGaitUseCase(config)
            val events = (0 until 600).flatMap { engine.process(frame(Math.round(it * 1000 / 60.0), pos)) }
            val m = engine.snapshot(10_000)

            assertEquals(180.0, m.cadenceSpm!!, 1.0, "$pos cadence")
            assertEquals(8.0, m.verticalOscillationCm!!, 0.5, "$pos vo")
            val drop = Math.toDegrees(atan(3.0 / 60))
            assertEquals(drop, m.pelvicDropMaxDeg!!.left, 0.15, "$pos drop L")
            assertEquals(drop, m.pelvicDropMaxDeg.right, 0.15, "$pos drop R")
            assertEquals(stepMs, m.stepTimeMs!!.left, 20.0)
            assertEquals(stepMs, m.stepTimeMs.right, 20.0)
            assertTrue(m.confidence > 0.8)
            assertEquals(8.0, m.trunkLeanDeg!!, 0.3, "$pos lean")

            val early = AnalyzeGaitUseCase(config).also { e ->
                (0 until 120).forEach { e.process(frame(Math.round(it * 1000 / 60.0), pos)) }
            }.snapshot(2_000)
            assertEquals(7.0, m.beltPositionCm!! - early.beltPositionCm!!, 0.3, "$pos belt drift")

            val steps = events.filterIsInstance<GaitStep>()
            assertTrue(steps.size >= 28)
            assertTrue(steps.zipWithNext().all { (a, b) -> a.foot != b.foot })
            assertNull(steps.first().lateralOffsetCm)
            steps.drop(1).forEach { assertEquals(5.0, it.lateralOffsetCm!!, 0.3, "$pos lateral offset") }

            val gestures = events.filterIsInstance<GestureEvent>()
            assertEquals(1, gestures.size)
            assertEquals(Side.RIGHT, gestures[0].hand)
            assertTrue(abs(gestures[0].holdMs - 1_000) < 20)
        }
    }

    @Test
    fun frontAndBackMeasureLateralButOmitSagittal() {
        for (pos in listOf(CameraPosition.FRONT, CameraPosition.BACK)) {
            val engine = AnalyzeGaitUseCase(GaitConfig(cameraPosition = pos))
            val events = (0 until 600).flatMap { engine.process(frame(Math.round(it * 1000 / 60.0), pos)) }
            val m = engine.snapshot(10_000)

            assertEquals(180.0, m.cadenceSpm!!, 1.0)
            assertEquals(8.0, m.verticalOscillationCm!!, 0.5)
            val drop = Math.toDegrees(atan(3.0 / 60))
            assertEquals(drop, m.pelvicDropMaxDeg!!.left, 0.15)
            assertEquals(drop, m.pelvicDropMaxDeg.right, 0.15)
            assertNull(m.trunkLeanDeg)
            assertNull(m.beltPositionCm)

            val offsets = events.filterIsInstance<GaitStep>().mapNotNull { it.lateralOffsetCm }
            assertTrue(offsets.size >= 27)
            offsets.forEach { assertEquals(5.0, it, 0.3) }
        }
    }

    @Test
    fun pureSidePositionsMeasureSagittalEvenWithFarSideOccluded() {
        for (pos in listOf(CameraPosition.LEFT, CameraPosition.RIGHT)) {
            val config = GaitConfig(cameraPosition = pos)
            val engine = AnalyzeGaitUseCase(config)
            val events = (0 until 600).flatMap {
                engine.process(frame(Math.round(it * 1000 / 60.0), pos, occludeFarSide = true))
            }
            val m = engine.snapshot(10_000)

            assertEquals(180.0, m.cadenceSpm!!, 1.0)
            assertEquals(8.0, m.verticalOscillationCm!!, 0.5)
            assertEquals(8.0, m.trunkLeanDeg!!, 0.3)
            assertNull(m.pelvicTiltDeg)
            assertNull(m.pelvicDropMaxDeg)

            val early = AnalyzeGaitUseCase(config).also { e ->
                (0 until 120).forEach { e.process(frame(Math.round(it * 1000 / 60.0), pos, occludeFarSide = true)) }
            }.snapshot(2_000)
            assertEquals(7.0, m.beltPositionCm!! - early.beltPositionCm!!, 0.3)

            val steps = events.filterIsInstance<GaitStep>()
            assertTrue(steps.size >= 28)
            assertTrue(steps.all { it.lateralOffsetCm == null })
        }
    }

    @Test
    fun standingAndWavingIsNotRunning() {
        val engine = AnalyzeGaitUseCase()
        val steps = (0 until 600).flatMap { engine.process(frame(Math.round(it * 1000 / 60.0), CameraPosition.BACK_LEFT, standing = true)) }
            .filterIsInstance<GaitStep>()
        assertTrue(steps.isEmpty())
        assertNull(engine.snapshot(10_000).cadenceSpm)
    }

    @Test
    fun positionMismatchDetectorCatchesWrongQuadrantWithoutFalseAlarms() {
        for (pos in CameraPosition.entries) {
            val detector = PositionMismatchDetector()
            for (i in 0 until 90) {
                assertNull(detector.observe(frame(i * 33L, pos), pos), "方位 $pos 正確時不應誤報")
            }
        }
        val lr = PositionMismatchDetector()
        var suggested: CameraPosition? = null
        for (i in 0 until 90) suggested = lr.observe(frame(i * 33L, CameraPosition.BACK_RIGHT), CameraPosition.BACK_LEFT) ?: suggested
        assertEquals(CameraPosition.BACK_RIGHT, suggested)

        val fb = PositionMismatchDetector()
        suggested = null
        for (i in 0 until 90) suggested = fb.observe(frame(i * 33L, CameraPosition.FRONT_LEFT), CameraPosition.BACK_LEFT) ?: suggested
        assertEquals(CameraPosition.FRONT_LEFT, suggested)

        val cs = PositionMismatchDetector()
        suggested = null
        for (i in 0 until 90) suggested = cs.observe(frame(i * 33L, CameraPosition.RIGHT), CameraPosition.BACK) ?: suggested
        assertEquals(CameraPosition.RIGHT, suggested)
    }

    @Test fun trackingExpiryAndStableBeltOrigin() {
        val engine = AnalyzeGaitUseCase()
        engine.process(frame(0, CameraPosition.BACK_LEFT))
        assertEquals(0.0, engine.snapshot(0).beltPositionCm)
        assertEquals(0.0, engine.snapshot(1100).confidence)
        assertNull(engine.snapshot(1100).trunkLeanDeg)
    }

    @Test fun movingCameraDoesNotFlickerBetweenConflictingSuggestions() {
        val check = PositionMismatchDetector(windowSize = 3)
        repeat(24) {
            val actual = if (it < 6) CameraPosition.BACK_RIGHT else CameraPosition.FRONT_RIGHT
            val result = check.observe(frame(it * 33L, actual), CameraPosition.BACK_LEFT)
            if (it == 9) assertEquals(CameraPosition.BACK_RIGHT, result)
            if (it == 23) assertEquals(CameraPosition.FRONT_RIGHT, result)
        }
    }

    @Test fun laneAndReacquisitionRequireFreshEvidence() {
        val engine = AnalyzeGaitUseCase()
        repeat(60) {
            val f = frame(it * 33L, CameraPosition.BACK_LEFT)
            engine.process(f, RunnerObservation.from(f, if (it < 20) 405 else 800, 800))
            if (it < 20) assertTrue(engine.runnerLock != RunnerLock.LOCKED)
        }
        assertEquals(RunnerLock.LOCKED, engine.runnerLock)
        val epoch = engine.snapshot(1950).cameraEpoch
        engine.missingFrame(1980)
        val fresh = engine.snapshot(1980)
        assertTrue(fresh.runnerLock == RunnerLock.UNCERTAIN && fresh.cameraEpoch != epoch)
        for (i in 61..89) {
            val f = frame(i * 33L, CameraPosition.BACK_LEFT)
            engine.process(f, RunnerObservation.from(f, 800, 800))
            if (i < 65) assertTrue(engine.runnerLock != RunnerLock.LOCKED)
        }
        assertEquals(RunnerLock.LOCKED, engine.runnerLock)
        assertEquals(fresh.cameraEpoch, engine.snapshot(2950).cameraEpoch)
        assertEquals(RunnerLock.LOST, engine.snapshot(3700).runnerLock)
    }

    @Test fun cameraRequiresMotionAndRejectsAnotherShirt() {
        val engine = AnalyzeGaitUseCase()
        fun feed(i: Int, standing: Boolean, color: Double): GaitMetrics {
            val f = frame(i * 33L, CameraPosition.BACK_LEFT, standing = standing)
            engine.process(f, RunnerObservation.from(f, 800, 800, color = List(3) { color }))
            return engine.snapshot(f.tsMs)
        }
        repeat(40) { feed(it, true, 25.0) }
        assertTrue(engine.runnerLock != RunnerLock.LOCKED)
        for (i in 40..79) feed(i, false, 25.0)
        assertEquals(RunnerLock.LOCKED, engine.runnerLock)
        val epoch = engine.snapshot(2610).cameraEpoch
        val blocked = feed(80, false, 220.0)
        assertTrue(blocked.runnerLock == RunnerLock.UNCERTAIN && blocked.cameraEpoch != epoch)
        for (i in 81..149) feed(i, true, 220.0)
        assertTrue(engine.runnerLock != RunnerLock.LOCKED)
    }

    @Test fun spectatorCannotInheritRunnerHistory() {
        val engine = AnalyzeGaitUseCase()
        repeat(150) { engine.process(frame(it * 33L, CameraPosition.BACK_LEFT)) }
        val prior = engine.snapshot(4920)
        assertTrue(prior.cadenceSpm != null)
        for (i in 150..161) {
            val f = frame(i * 33L, CameraPosition.BACK_LEFT)
            val person = f.keypoints.map { Keypoint(it.x * 0.51f + 360, it.y * 0.51f + 290, it.score) }
            assertTrue(engine.process(PoseFrame(f.tsMs, person)).isEmpty())
            val m = engine.snapshot(f.tsMs)
            assertTrue(m.cameraEpoch != prior.cameraEpoch && m.confidence == 0.0)
            assertNull(m.cadenceSpm)
            assertNull(m.trunkLeanDeg)
        }
    }

    @Test fun ankleMotionCanSupportCadenceWithoutToeOrHeel() {
        val engine = AnalyzeGaitUseCase()
        repeat(180) {
            val f = frame(it * 33L, CameraPosition.BACK_LEFT)
            val pts = f.keypoints.toMutableList()
            for (j in 0..1) {
                pts[15+j] = pts[24+j]
                for (index in listOf(20+j, 24+j)) pts[index] = Keypoint(0f, 0f, 0f)
            }
            engine.process(PoseFrame(f.tsMs, pts))
        }
        val m = engine.snapshot(5940)
        assertTrue(abs(requireNotNull(m.cadenceSpm) - 180) < 3)
        assertTrue(m.metricConfidence.getValue("cadence_spm") >= 0.5)
        assertNull(m.groundContactMs)
        assertNull(m.overstrideCm)
        assertNull(m.stepTimeMs)
    }

    @Test fun occludedFeetNeedMatchingKneesAndAnklesForDrop() {
        for (agree in listOf(true, false)) {
            val engine = AnalyzeGaitUseCase()
            repeat(180) {
                val f = frame(it * 33L, CameraPosition.BACK_LEFT)
                val pts = f.keypoints.toMutableList()
                for (j in 0..1) {
                    val heel = f[24 + j]
                    pts[15 + j] = heel
                    pts[13 + j] = heel.copy(y = f[if (agree) 24 + j else 25 - j].y - 90, score = 0.8f)
                    for (index in listOf(20 + j, 24 + j)) pts[index] = Keypoint(0f, 0f, 0f)
                }
                engine.process(PoseFrame(f.tsMs, pts))
            }
            val m = engine.snapshot(5940)
            assertEquals(agree, m.pelvicDropMaxDeg != null)
            assertNull(m.stepTimeMs)
            assertNull(m.groundContactMs)
        }
    }

    @Test fun sideToleratesSmallRotationButNotClearOblique() {
        val near = PositionMismatchDetector()
        val clear = PositionMismatchDetector()
        var result: CameraPosition? = null
        repeat(90) {
            val t = it * 33L
            assertNull(near.observe(frame(t, CameraPosition.FRONT_LEFT, actualObliqueDeg = 66.0), CameraPosition.LEFT))
            result = clear.observe(frame(t, CameraPosition.FRONT_LEFT), CameraPosition.LEFT)
        }
        assertEquals(CameraPosition.FRONT_LEFT, result)
        val transition = PositionMismatchDetector(windowSize = 1)
        transition.observe(frame(0, CameraPosition.FRONT_LEFT), CameraPosition.LEFT)
        for (i in 1..20) {
            val f = frame(i * 33L, CameraPosition.FRONT_LEFT, actualObliqueDeg = 66.0)
            assertEquals(if (i < 20) CameraPosition.FRONT_LEFT else null, transition.observe(f, CameraPosition.LEFT))
        }
    }

    @Test fun pelvicDropConfidenceUsesHipQualityAndClearAlternatingSupport() {
        fun measure(hipScore: Float = 0.9f, hideRightFoot: Boolean = false): GaitMetrics {
            val engine = AnalyzeGaitUseCase(GaitConfig(cameraPosition = CameraPosition.BACK_LEFT))
            repeat(180) { i ->
                val f = frame(i * 33L, CameraPosition.BACK_LEFT)
                val points = f.keypoints.toMutableList()
                for (j in listOf(Halpe26.L_HIP, Halpe26.R_HIP)) points[j] = f[j].copy(score = hipScore)
                for (j in listOf(Halpe26.L_HEEL, Halpe26.L_BIG_TOE)) points[j] = f[j].copy(score = 0.56f)
                for (j in listOf(Halpe26.R_HEEL, Halpe26.R_BIG_TOE)) {
                    points[j] = f[j].copy(score = if (hideRightFoot) 0f else 0.56f)
                }
                engine.process(PoseFrame(f.tsMs, points))
            }
            return engine.snapshot(5940)
        }

        val clear = measure()
        assertTrue(clear.pelvicDropMaxDeg != null)
        assertTrue(clear.metricConfidence.getValue("pelvic_drop_max_deg") >= 0.65)
        for (weak in listOf(measure(hipScore = 0.45f), measure(hideRightFoot = true))) {
            assertTrue(weak.metricConfidence.getValue("pelvic_drop_max_deg") < 0.65)
        }
    }

    @Test
    fun cadenceCorrectsOnlyStableSameFootGaps() {
        val engine = AnalyzeGaitUseCase()
        val events = listOf(0L, 300L, 600L, 900L, 1200L, 1500L, 2100L).map {
            it to if ((it / 300) % 2 == 0L) Side.LEFT else Side.RIGHT
        }
        assertEquals(200.0, engine.estimateCadence(events))
        for (foot in listOf(Side.LEFT, null)) {
            assertEquals(360000.0 / 2100, engine.estimateCadence(events.dropLast(1) + (2100L to foot)))
        }
    }

    @Test fun narrowHipsAloneDoNotProvePureSideView() {
        val oblique = PositionMismatchDetector()
        val side = PositionMismatchDetector()
        var sideSuggestion: CameraPosition? = null
        repeat(90) { i ->
            val f = frame(i * 33L, CameraPosition.LEFT)
            sideSuggestion = side.observe(f, CameraPosition.BACK_LEFT)
            val points = f.keypoints.toMutableList()
            val torso = kotlin.math.hypot(
                f[Halpe26.L_SHOULDER].x - f[Halpe26.L_HIP].x,
                f[Halpe26.L_SHOULDER].y - (f[Halpe26.L_HIP].y + f[Halpe26.R_HIP].y) / 2,
            )
            fun widen(left: Int, right: Int, ratio: Float) {
                points[left] = f[left].copy(x = f[left].x - torso * ratio / 2)
                points[right] = f[right].copy(x = f[right].x + torso * ratio / 2)
            }
            widen(Halpe26.L_HIP, Halpe26.R_HIP, 0.07f)
            widen(Halpe26.L_SHOULDER, Halpe26.R_SHOULDER, 0.20f)
            val nearSide = PoseFrame(f.tsMs, points)
            assertNull(oblique.observe(nearSide, CameraPosition.BACK_LEFT))
        }
        assertEquals(CameraPosition.LEFT, sideSuggestion)
    }

    @Test fun obliqueSelectionDetectsStraightRearView() {
        val detector = PositionMismatchDetector()
        var result: CameraPosition? = null
        repeat(90) { result = detector.observe(frame(it * 33L, CameraPosition.BACK), CameraPosition.BACK_LEFT) }
        assertEquals(CameraPosition.BACK, result)
    }

    @Test fun briefAgreementDoesNotReopenCoaching() {
        val detector = PositionMismatchDetector(windowSize = 3)
        repeat(20) { i ->
            val view = if (i < 5) CameraPosition.BACK_RIGHT else CameraPosition.BACK_LEFT
            val result = detector.observe(frame(i * 33L, view), CameraPosition.BACK_LEFT)
            if (i in 2..9) assertEquals(CameraPosition.BACK_RIGHT, result)
            if (i == 19) assertNull(result)
        }
    }

    @Test fun payloadUsesTheSamePrecisionAsSwiftAtDecisionThresholds() {
        val m = AnalyzeGaitUseCase().snapshot(0).copy(
            cameraYawDeg = -42.25, overstrideCm = 22.04, kneeFlexionDeg = 17.96,
            confidence = 0.894, metricConfidence = mapOf("overstride_cm" to 0.649),
        )
        val p = m.toPayload("1x")
        assertEquals(-42.3, p["camera_yaw_deg"])
        assertEquals(22.0, p["overstride_cm"])
        assertEquals(18.0, p["knee_flexion_deg"])
        assertEquals(0.89, p["confidence"])
        assertEquals(mapOf("overstride_cm" to 0.65), p["metric_confidence"])
    }

    @Test fun mismatchAndScoresFollowTheSameSnapshot() {
        val engine = AnalyzeGaitUseCase()
        repeat(60) { engine.process(frame(it * 33L, CameraPosition.BACK_RIGHT)) }
        val first = engine.snapshot(1950)
        assertTrue(first.cameraMismatch)
        for (i in 60..89) {
            val points = frame(i * 33L, CameraPosition.BACK_RIGHT).keypoints.toMutableList()
            for (j in listOf(20, 21, 24, 25)) points[j] = Keypoint(0f, 0f, 0f)
            engine.process(PoseFrame(i * 33L, points))
        }
        val m = engine.snapshot(2950)
        assertTrue(m.cameraMismatch)
        val payload = m.toPayload("0.5x")
        assertEquals(true, payload["camera_mismatch"])
        assertEquals("back_left", payload["camera_position"])
        assertEquals("0.5x", payload["camera_lens"])
        assertEquals(first.cameraEpoch, payload["camera_epoch"])
        val scores = payload["metric_confidence"] as Map<*, *>
        assertEquals(m.metricConfidence.keys, scores.keys)
        assertEquals(0.9, scores["trunk_lean_deg"])
        assertEquals(0.0, scores["cadence_spm"])
        assertEquals(0.0, m.metricConfidence["cadence_spm"])
        assertTrue(m.metricConfidence.getValue("trunk_lean_deg") > 0.5)
        assertTrue(engine.snapshot(4000).cameraEpoch != first.cameraEpoch)
    }
}
