import Foundation
import Testing
@testable import RunSightDomain

/// 以 3D 解剖座標合成一位跑者（180 spm、垂直振幅 8 cm、支撐期對側骨盆下沉 atan(3/60)、
/// 軀幹前傾 8°、跑帶往前漂 1 cm/s、落點外側 5 cm、支撐期腳跟在髖後方 15 cm、腳長 22 cm），
/// 依真實方位角 α 投影到 2D 相機畫面，驗證全部 8 個拍攝位置與方位防呆偵測。
struct AnalyzeGaitTests {
    @Test func fullEngineRecognizesDifferentStepPeriodsAndExpires() {
        let cases: [(Int64, GaitMode)] = [(110, .walking), (150, .slowJog), (180, .running)]
        for (spm, expected) in cases {
            let engine = AnalyzeGaitUseCase(config: GaitConfig(cameraPosition: .back))
            for t in stride(from: Int64(0), through: 8000, by: 20) {
                let pose = frame(t * spm / 180, view: .back)
                _ = engine.process(PoseFrame(tsMs: t, keypoints: pose.keypoints))
                if t % 100 == 0 { _ = engine.snapshot(nowMs: t) }
            }
            #expect(engine.snapshot(nowMs: 8000).gaitMode == expected)
            #expect(engine.snapshot(nowMs: 8800).gaitMode == .unknown)
        }
    }

    @Test func railNeedsContinuousEvidence() {
        var f = RailFilter()
        #expect(f.update(6535,true) == nil)
        #expect(f.update(6635,true) == nil)
        #expect(f.update(6735,nil) == nil)
        for t in stride(from: Int64(6800), through: 7900, by: 100) { #expect(f.update(t,true) == nil) }
        #expect(f.update(8000,true) == true)
        #expect(f.update(8100,nil) == true)
        for t in stride(from: Int64(8200), through: 8700, by: 100) { #expect(f.update(t,false) == true) }
        #expect(f.update(8800,false) == false)
        #expect(f.update(9200,true) == nil)
    }

    @Test func stationaryLeftDoesNotFreezeMovingOrHiddenRight() throws {
        var tracker = MotionTracker()
        for t in stride(from: Int64(0), through: 3000, by: 100) {
            var pts = frame(t, view: .backLeft).keypoints
            pts[5] = Keypoint(x: 370, y: 400, score: 0.9)
            pts[6] = Keypoint(x: 400, y: 400, score: 0.9)
            pts[9] = Keypoint(x: 330, y: 475, score: 0.9)
            pts[10] = Keypoint(x: t % 200 == 0 ? 450 : 400, y: 475, score: t < 2400 ? 0.9 : 0.1)
            tracker.observe(PoseFrame(tsMs: t, keypoints: pts), torso: 100, sinYaw: -0.7, events: [],
                            belt: LiveMotion.Contact(foot: .left, time: t, belt: true))
            let snapshot = tracker.snapshot(t)
            let m = try #require(snapshot)
            if t >= 2100 { #expect(m.leftRail == true) }
            if t == 2200 { #expect(m.rightRail == false) }
            if t == 3000 { #expect(m.rightRail == nil) }
            #expect(m.rail != true)
        }
    }

    @Test func motionUsesOnlyRecentObservations() throws {
        var tracker = MotionTracker()
        let hit = LiveMotion.Contact(foot: .left, time: 820, belt: true)
        for t in stride(from: Int64(0), through: 900, by: 100) {
            var pts = frame(t, view: .backLeft).keypoints
            pts[9] = Keypoint(x: 370, y: 500, score: 0.9)
            pts[10] = Keypoint(x: 380, y: 501, score: 0.9)
            tracker.observe(PoseFrame(tsMs: t, keypoints: pts), torso: 100 + Double(t)/20,
                            sinYaw: -0.7, events: [], belt: hit)
        }
        let firstMotion = tracker.snapshot(900)
        let m = try #require(firstMotion)
        #expect(m.rail == nil)
        #expect(m.payload["rail_filtered"] as? Bool == true)
        #expect(m.contact?.time == 820)
        #expect(m.channels.count == 6 && m.channels[2] != nil)
        #expect(m.channels[5] == nil)
        #expect(JSONSerialization.isValidJSONObject(m.payload))
        #expect(tracker.snapshot(1101) == nil)
        tracker.observe(frame(1250, view: .back), torso: 100, sinYaw: nil, events: [], belt: nil)
        let lastMotion = tracker.snapshot(1250)
        let reset = try #require(lastMotion)
        #expect(reset.channels.allSatisfy { $0 == nil })
        #expect(reset.contact == nil && reset.rail == nil)
        #expect(JSONSerialization.isValidJSONObject(reset.payload))
    }

    @Test func setupChecksRawBoundsAndRejectsStaleFrames() {
        var pts = frame(0, view: .backLeft).keypoints
        func check(_ width: Double, _ height: Double) -> Framing {
            RunnerObservation(PoseFrame(tsMs: 0, keypoints: pts), width: width, height: height).framing
        }
        pts[17] = Keypoint(x: 400, y: 420, score: 0.8)
        #expect(check(800, 1000) == .closer)
        #expect(check(2400, 1000) == .center)
        #expect(check(800, 650) == .feet)
        var window = FramingWindow()
        for i in 0..<5 { window.observe(.feet, at: Int64(i * 100)) }
        window.observe(.clear, at: 500)
        #expect(window.result(at: 500) == .feet)
        #expect(window.result(at: 1100) == .unknown)
    }

    @Test func obliqueSetupUsesCorrectAxisAndExpires() {
        for view in [CameraPosition.backLeft, .frontRight] {
            let engine = AnalyzeGaitUseCase(config: GaitConfig(cameraPosition: view))
            for i in 0..<100 {
                _ = engine.process(frame(Int64(i * 33), view: view, actualObliqueDeg: 68))
            }
            let m = engine.snapshot(nowMs: 3300)
            #expect(m.setupHint == (view == .backLeft ? "toward_back" : "toward_front"))
            #expect(!m.availableCoaching.contains(.lean))
            #expect(engine.snapshot(nowMs: 4500).availableCoaching.isEmpty)
        }
    }

    @Test func setupUsesRealYawAndViewSpecificReliableMeasurements() {
        for view in CameraPosition.allCases {
            let engine = AnalyzeGaitUseCase(config: GaitConfig(cameraPosition: view))
            #expect(engine.snapshot(nowMs: 0).cameraSetup["oblique_deg"] == nil)
            for i in 0..<180 {
                _ = engine.process(frame(Int64(i * 33), view: view))
            }
            let m = engine.snapshot(nowMs: 5940)
            #expect(m.availableCoaching.contains(.cadence))
            #expect(m.availableCoaching.contains(.lean) == !view.measuresLateral)
            #expect(m.availableCoaching.contains(.pelvis) == view.measuresLateral)
            #expect((m.estimatedObliqueDeg != nil) == view.isFullMetrics)
            engine.missingFrame(at: 6000)
            let lost = engine.snapshot(nowMs: 6000)
            #expect(lost.availableCoaching.isEmpty && lost.estimatedObliqueDeg == nil)
        }
    }

    let cmPerPx = 0.5
    let stepMs = 60_000.0 / 180

    /// 3D（公分：+X 跑者右、+Y 向下、+Z 跑者前）→ 方位 α 的未鏡像 2D 畫面像素。
    func frame(
        _ ts: Int64,
        view: CameraPosition,
        actualObliqueDeg: Double = 40.0,
        heelBackCm: Double = 15,
        standing: Bool = false,
        occludeFarSide: Bool = false
    ) -> PoseFrame {
        let rad = view.azimuthDeg(obliqueDeg: actualObliqueDeg) * .pi / 180
        let cosA = cos(rad), sinA = sin(rad)
        let t = Double(ts)
        let leftStance = Int((t / stepMs).rounded()) % 2 == 0
        let pelvisYCm = standing
            ? 1.5 * sin(2 * .pi * t / 450)
            : 4.0 * cos(2 * .pi * t / stepMs) // 峰對峰 8 cm
        let torsoCm = 170.0 * 0.288
        // 支撐中期對側骨盆下沉達極值（±0.75 cm → 髖寬 30 cm 下 atan(3/60)），騰空最高點回到水平（0）。
        let dyCm = standing ? 0.0 : 0.75 * cos(.pi * t / stepMs)
        let driftZCm = standing ? 0.0 : t / 1000.0 // 1 cm/s 往前
        let leanZCm = torsoCm * tan(8 * Double.pi / 180)
        let shoulderYCm = pelvisYCm - torsoCm
        let raiseRight = standing ? Int(t / 300) % 2 == 0 : (8_000...9_500).contains(ts)

        var kp = Array(repeating: Keypoint(x: 0, y: 0, score: 0), count: Halpe26.count)
        func put(_ i: Int, xRightCm: Double, yDownCm: Double, zFwdCm: Double, score: Double = 0.9) {
            let px = 400 + (xRightCm * cosA + zFwdCm * sinA) / cmPerPx
            let py = 600 + yDownCm / cmPerPx
            kp[i] = Keypoint(x: px, y: py, score: score)
        }

        // 純側面時遠端肩髖可能被近端遮擋（正右側遮左肩髖、正左側遮右肩髖）。
        let lTorsoScore = (occludeFarSide && view == .right) ? 0.1 : 0.9
        let rTorsoScore = (occludeFarSide && view == .left) ? 0.1 : 0.9

        put(Halpe26.lShoulder, xRightCm: -18, yDownCm: shoulderYCm, zFwdCm: driftZCm + leanZCm, score: lTorsoScore)
        put(Halpe26.rShoulder, xRightCm: +18, yDownCm: shoulderYCm, zFwdCm: driftZCm + leanZCm, score: rTorsoScore)
        put(Halpe26.lHip, xRightCm: -15, yDownCm: pelvisYCm - dyCm, zFwdCm: driftZCm, score: lTorsoScore)
        put(Halpe26.rHip, xRightCm: +15, yDownCm: pelvisYCm + dyCm, zFwdCm: driftZCm, score: rTorsoScore)
        put(Halpe26.lWrist, xRightCm: -22, yDownCm: pelvisYCm - 10, zFwdCm: driftZCm)
        put(Halpe26.rWrist, xRightCm: +22, yDownCm: raiseRight ? shoulderYCm - 15 : pelvisYCm - 10, zFwdCm: driftZCm)

        let lFootYCm = standing ? 150.0 : (leftStance ? 150.0 : 125.0)
        let rFootYCm = standing ? 150.0 : (leftStance ? 125.0 : 150.0)
        let footLengthCm = 22.0
        put(Halpe26.lHeel, xRightCm: -5, yDownCm: lFootYCm, zFwdCm: driftZCm - heelBackCm)
        put(Halpe26.lBigToe, xRightCm: -5, yDownCm: lFootYCm - 2.5, zFwdCm: driftZCm - heelBackCm + footLengthCm)
        put(Halpe26.rHeel, xRightCm: +5, yDownCm: rFootYCm, zFwdCm: driftZCm - heelBackCm)
        put(Halpe26.rBigToe, xRightCm: +5, yDownCm: rFootYCm - 2.5, zFwdCm: driftZCm - heelBackCm + footLengthCm)
        return PoseFrame(tsMs: ts, keypoints: kp)
    }

    @Test(arguments: [CameraPosition.backLeft, .backRight, .frontLeft, .frontRight])
    func obliquePositionsMeasureAllMetrics(_ pos: CameraPosition) throws {
        let config = GaitConfig(cameraPosition: pos)
        let engine = AnalyzeGaitUseCase(config: config)
        let events = (0..<600).flatMap { engine.process(frame(Int64((Double($0) * 1000 / 60).rounded()), view: pos)) }
        let m = engine.snapshot(nowMs: 10_000)

        #expect(abs(try #require(m.cadenceSpm) - 180) < 1)
        #expect(abs(try #require(m.verticalOscillationCm) - 8) < 0.5)
        let expectedDrop = atan(3.0 / 60) * 180 / .pi
        let drop = try #require(m.pelvicDropMaxDeg)
        #expect(abs(drop.left - expectedDrop) < 0.15 && abs(drop.right - expectedDrop) < 0.15)
        let st = try #require(m.stepTimeMs)
        #expect(abs(st.left - stepMs) < 20 && abs(st.right - stepMs) < 20)
        #expect(m.confidence > 0.8)
        #expect(abs(try #require(m.trunkLeanDeg) - 8) < 0.3)

        let early = AnalyzeGaitUseCase(config: config)
        for i in 0..<120 { _ = early.process(frame(Int64((Double(i) * 1000 / 60).rounded()), view: pos)) }
        let drift = try #require(m.beltPositionCm) - (try #require(early.snapshot(nowMs: 2_000).beltPositionCm))
        #expect(abs(drift - 7) < 0.3)

        let steps = events.compactMap { e -> (Side, Double?)? in
            if case let .step(foot, _, offset, _) = e { return (foot, offset) } else { return nil }
        }
        #expect(steps.count >= 28)
        #expect(zip(steps, steps.dropFirst()).allSatisfy { $0.0 != $1.0 })
        #expect(steps.first?.1 == nil)
        #expect(steps.dropFirst().allSatisfy { abs(($0.1 ?? .nan) - 5) < 0.3 })

        let gestures = events.compactMap { e -> (Side, Int64)? in
            if case let .gesture(hand, hold) = e { return (hand, hold) } else { return nil }
        }
        #expect(gestures.count == 1 && gestures.first?.0 == Side.right)
    }

    @Test(arguments: [CameraPosition.front, .back])
    func frontAndBackMeasureLateralButOmitSagittal(_ pos: CameraPosition) throws {
        let engine = AnalyzeGaitUseCase(config: GaitConfig(cameraPosition: pos))
        let events = (0..<600).flatMap { engine.process(frame(Int64((Double($0) * 1000 / 60).rounded()), view: pos)) }
        let m = engine.snapshot(nowMs: 10_000)

        #expect(abs(try #require(m.cadenceSpm) - 180) < 1)
        #expect(abs(try #require(m.verticalOscillationCm) - 8) < 0.5)
        let expectedDrop = atan(3.0 / 60) * 180 / .pi
        let drop = try #require(m.pelvicDropMaxDeg)
        #expect(abs(drop.left - expectedDrop) < 0.15 && abs(drop.right - expectedDrop) < 0.15)
        #expect(m.trunkLeanDeg == nil)
        #expect(m.beltPositionCm == nil)

        let offsets = events.compactMap { e -> Double? in
            if case let .step(_, _, o, _) = e { return o } else { return nil }
        }
        #expect(offsets.count >= 27)
        #expect(offsets.allSatisfy { abs($0 - 5) < 0.3 })
    }

    @Test(arguments: [CameraPosition.left, .right])
    func pureSidePositionsMeasureSagittalEvenWithFarSideOccluded(_ pos: CameraPosition) throws {
        let config = GaitConfig(cameraPosition: pos)
        let engine = AnalyzeGaitUseCase(config: config)
        let events = (0..<600).flatMap {
            engine.process(frame(Int64((Double($0) * 1000 / 60).rounded()), view: pos, occludeFarSide: true))
        }
        let m = engine.snapshot(nowMs: 10_000)

        #expect(abs(try #require(m.cadenceSpm) - 180) < 1)
        #expect(abs(try #require(m.verticalOscillationCm) - 8) < 0.5)
        #expect(abs(try #require(m.trunkLeanDeg) - 8) < 0.3)
        #expect(m.pelvicTiltDeg == nil)
        #expect(m.pelvicDropMaxDeg == nil)

        let early = AnalyzeGaitUseCase(config: config)
        for i in 0..<120 {
            _ = early.process(frame(Int64((Double(i) * 1000 / 60).rounded()), view: pos, occludeFarSide: true))
        }
        let drift = try #require(m.beltPositionCm) - (try #require(early.snapshot(nowMs: 2_000).beltPositionCm))
        #expect(abs(drift - 7) < 0.3)

        let steps = events.compactMap { e -> (Side, Double?)? in
            if case let .step(foot, _, offset, _) = e { return (foot, offset) } else { return nil }
        }
        #expect(steps.count >= 28)
        #expect(steps.allSatisfy { $0.1 == nil }) // 純側面無法判斷交叉步
    }

    @Test func standingAndWavingIsNotRunning() {
        let engine = AnalyzeGaitUseCase()
        let steps = (0..<600).flatMap { engine.process(frame(Int64((Double($0) * 1000 / 60).rounded()), view: .backLeft, standing: true)) }
            .filter { if case .step = $0 { true } else { false } }
        #expect(steps.isEmpty)
        #expect(engine.snapshot(nowMs: 10_000).cadenceSpm == nil)
    }

    @Test func positionMismatchDetectorCatchesWrongQuadrantWithoutFalseAlarms() {
        for pos in CameraPosition.allCases {
            var detector = PositionMismatchDetector()
            for i in 0..<90 {
                let suggestion = detector.observe(frame(Int64(i * 33), view: pos), selected: pos)
                #expect(suggestion == nil, "方位 \(pos) 正確時不應誤報，卻建議 \(String(describing: suggestion))")
            }
        }

        // 選了左後側，實際架在右後側 → 建議 .backRight
        var lr = PositionMismatchDetector()
        var suggested: CameraPosition?
        for i in 0..<90 { suggested = lr.observe(frame(Int64(i * 33), view: .backRight), selected: .backLeft) ?? suggested }
        #expect(suggested == .backRight)

        // 選了左後側，實際架在左前側 → 建議 .frontLeft
        var fb = PositionMismatchDetector()
        suggested = nil
        for i in 0..<90 { suggested = fb.observe(frame(Int64(i * 33), view: .frontLeft), selected: .backLeft) ?? suggested }
        #expect(suggested == .frontLeft)

        // 選了正背面，實際架在正右側 → 建議 .right
        var cs = PositionMismatchDetector()
        suggested = nil
        for i in 0..<90 { suggested = cs.observe(frame(Int64(i * 33), view: .right), selected: .back) ?? suggested }
        #expect(suggested == .right)
    }

    @Test func gravityAttitudeRemovesCameraRollAndPitchDistortion() throws {
        // 手機順時針歪斜 12°、往上仰拍 18°：未校正時骨盆會多出 12° 假下沉、垂直比例尺被壓縮 cos(18°)。
        let roll = 12.0 * .pi / 180
        let pitch = 18.0 * .pi / 180
        // 後鏡頭直立時裝置重力為 (gx = cos(pitch)*sin(roll), gy = -cos(pitch)*cos(roll), gz = sin(pitch))
        let gx = cos(pitch) * sin(roll)
        let gy = -cos(pitch) * cos(roll)
        let gz = sin(pitch)
        let attitude = CameraAttitude.fromDeviceGravity(gx: gx, gy: gy, gz: gz, frontCamera: false)
        #expect(abs(attitude.rollRad - roll) < 1e-6)
        #expect(abs(attitude.pitchRad - pitch) < 1e-6)

        // 把正常跑者畫面施以相機歪斜 + 仰拍壓縮，再經過 .leveled(by: attitude) 應完全還原。
        let engine = AnalyzeGaitUseCase(config: GaitConfig(cameraPosition: .backLeft))
        let cosP = cos(pitch), sinR = sin(roll), cosR = cos(roll)
        for i in 0..<600 {
            let clean = frame(Int64((Double(i) * 1000 / 60).rounded()), view: .backLeft)
            let distortedKps = clean.keypoints.map { k -> Keypoint in
                guard k.score > 0 else { return k }
                let dx = k.x - 400, dy = (k.y - 600) * cosP
                // 世界座標投影到順時針歪斜 roll 的相機：逆轉 -roll
                let tx = 400 + dx * cosR + dy * sinR
                let ty = 600 - dx * sinR + dy * cosR
                return Keypoint(x: tx, y: ty, score: k.score)
            }
            let raw = PoseFrame(tsMs: clean.tsMs, keypoints: distortedKps)
            _ = engine.process(raw.leveled(by: attitude, centerX: 400, centerY: 600))
        }
        let m = engine.snapshot(nowMs: 10_000)
        let expectedDrop = atan(3.0 / 60) * 180 / .pi
        let drop = try #require(m.pelvicDropMaxDeg)
        #expect(abs(drop.left - expectedDrop) < 0.2 && abs(drop.right - expectedDrop) < 0.2)
        #expect(abs(try #require(m.trunkLeanDeg) - 8) < 0.35)
        #expect(abs(try #require(m.verticalOscillationCm) - 8) < 0.5)
    }

    @Test(arguments: [25.0, 58.0])
    func autoYawCalibratesArbitraryObliquePlacement(_ actualDeg: Double) throws {
        // 使用者選 .backLeft（預設 40°），但腳架實際擺在 25° 或 58°：自動校正後前傾與骨盆仍準確。
        let engine = AnalyzeGaitUseCase(config: GaitConfig(cameraPosition: .backLeft))
        for i in 0..<600 {
            _ = engine.process(frame(Int64((Double(i) * 1000 / 60).rounded()), view: .backLeft, actualObliqueDeg: actualDeg))
        }
        let m = engine.snapshot(nowMs: 10_000)
        #expect(abs(abs(engine.currentAzimuthDeg) - actualDeg) < 3.0)
        #expect(abs(try #require(m.trunkLeanDeg) - 8) < 0.45)
        let expectedDrop = atan(3.0 / 60) * 180 / .pi
        let drop = try #require(m.pelvicDropMaxDeg)
        #expect(abs(drop.left - expectedDrop) < 0.25 && abs(drop.right - expectedDrop) < 0.25)
    }

    /// 具完整跑帶前後擺腿軌跡與膝踝 3D 矢狀運動的合成跑者（跨步週期 666.7 ms、支撐期 GCT = 240 ms）。
    private func beltStrideFrame(
        _ ts: Int64,
        view: CameraPosition,
        strike: StrikePattern,
        overstrideAtICCm: Double,
        kneeFlexionAtICDeg: Double
    ) -> PoseFrame {
        let rad = view.azimuthDeg() * .pi / 180
        let cosA = cos(rad), sinA = sin(rad)
        let strideMs = 2 * stepMs // 666.67 ms 一跨步（左 + 右）
        let stanceRatio = 240.0 / strideMs // 0.36 支撐期 = 240 ms
        let t = Double(ts)
        let pelvisYCm = 4.0 * cos(2 * .pi * t / stepMs)
        let torsoCm = 170.0 * 0.288
        let shoulderYCm = pelvisYCm - torsoCm

        var kp = Array(repeating: Keypoint(x: 0, y: 0, score: 0), count: Halpe26.count)
        func put(_ i: Int, xRightCm: Double, yDownCm: Double, zFwdCm: Double) {
            // 加上斜率 0.08 的畫面跑帶傾斜，驗證自標定能克服斜視角跑帶下移
            let px = 400 + (xRightCm * cosA + zFwdCm * sinA) / cmPerPx
            let beltTiltPx = 0.08 * (px - 400)
            let py = 600 + yDownCm / cmPerPx + beltTiltPx
            kp[i] = Keypoint(x: px, y: py, score: 0.92)
        }

        put(Halpe26.lShoulder, xRightCm: -18, yDownCm: shoulderYCm, zFwdCm: 4)
        put(Halpe26.rShoulder, xRightCm: +18, yDownCm: shoulderYCm, zFwdCm: 4)
        put(Halpe26.lHip, xRightCm: -15, yDownCm: pelvisYCm, zFwdCm: 0)
        put(Halpe26.rHip, xRightCm: +15, yDownCm: pelvisYCm, zFwdCm: 0)

        func putLeg(isLeft: Bool, phaseOffset: Double) {
            let xSide = isLeft ? -8.0 : 8.0
            var u = ((t / strideMs) + phaseOffset).truncatingRemainder(dividingBy: 1.0)
            if u < 0 { u += 1.0 }
            let groundYCm = 86.0 // 跑帶相對髖基準深度
            let zIC = overstrideAtICCm
            let zTO = -22.0

            let ankZ: Double
            let liftCm: Double
            let pitchCm: Double // >0 腳尖翹起（腳跟著地），<0 腳跟抬起（前足著地）
            if u < stanceRatio {
                // 支撐期：腳踩在跑帶上被等速往後帶（zIC → zTO），觸地初期逐漸放平
                let s = u / stanceRatio
                ankZ = zIC + (zTO - zIC) * s
                liftCm = 0
                let initPitch = strike == .heel ? 3.2 : (strike == .forefoot ? -3.2 : 0.0)
                pitchCm = initPitch * max(0, 1 - s * 3)
            } else {
                // 擺盪期：離地抬腳往前擺回 zIC，在即將觸地前（s > 0.85）預備著地姿態
                let s = (u - stanceRatio) / (1 - stanceRatio)
                ankZ = zTO + (zIC - zTO) * (0.5 - 0.5 * cos(.pi * s))
                liftCm = 18.0 * sin(.pi * s)
                let initPitch = strike == .heel ? 3.2 : (strike == .forefoot ? -3.2 : 0.0)
                pitchCm = s > 0.8 ? initPitch : 0
            }
            let ankY = groundYCm - liftCm

            // 由觸地膝屈曲角幾何反推膝關節 3D 矢狀位置（大腿=小腿，對稱等腰三角形夾角 = kneeFlexionAtICDeg）
            let legVecZ = ankZ, legVecY = ankY - pelvisYCm
            let halfZ = legVecZ / 2, halfY = legVecY / 2
            let d = hypot(legVecZ, legVecY)
            let sag = (d / 2) * tan((kneeFlexionAtICDeg / 2) * .pi / 180)
            // 膝蓋朝前方（+Z）微彎凸出：垂直於 Hip->Ankle 的單位向量 (+legVecY/d, -legVecZ/d)
            let kneeZ = halfZ + sag * (legVecY / d)
            let kneeY = pelvisYCm + halfY - sag * (legVecZ / d)

            put(isLeft ? Halpe26.lKnee : Halpe26.rKnee, xRightCm: xSide, yDownCm: kneeY, zFwdCm: kneeZ)
            put(isLeft ? Halpe26.lAnkle : Halpe26.rAnkle, xRightCm: xSide, yDownCm: ankY - 4, zFwdCm: ankZ)
            let heelLift = max(0, -pitchCm)
            let toeLift = max(0, pitchCm)
            put(isLeft ? Halpe26.lHeel : Halpe26.rHeel, xRightCm: xSide, yDownCm: ankY - heelLift, zFwdCm: ankZ - 5)
            put(isLeft ? Halpe26.lBigToe : Halpe26.rBigToe, xRightCm: xSide, yDownCm: ankY - toeLift, zFwdCm: ankZ + 17)
        }

        putLeg(isLeft: true, phaseOffset: 0.0)
        putLeg(isLeft: false, phaseOffset: 0.5)
        return PoseFrame(tsMs: ts, keypoints: kp)
    }

    @Test func beltCalibrationUnlocksGctStrikePatternAnd3DOverstride() throws {
        // 情境 A：腳跟著地 + Overstriding（前伸 24 cm、膝屈曲僅 12°）@ 左後側 60 fps
        let overEngine = AnalyzeGaitUseCase(config: GaitConfig(cameraPosition: .backLeft, autoCalibrateYaw: false))
        var strikes: [StrikePattern] = []
        for i in 0..<600 {
            let f = beltStrideFrame(
                Int64((Double(i) * 1000 / 60).rounded()),
                view: .backLeft,
                strike: .heel,
                overstrideAtICCm: 24.0,
                kneeFlexionAtICDeg: 12.0
            )
            for e in overEngine.process(f) {
                if case let .step(_, _, _, sp?) = e { strikes.append(sp) }
            }
        }
        let mOver = overEngine.snapshot(nowMs: 10_000)
        let gct = try #require(mOver.groundContactMs)
        #expect(abs(gct.left - 240) < 28 && abs(gct.right - 240) < 28)
        #expect(strikes.suffix(6).allSatisfy { $0 == .heel })
        #expect(abs(try #require(mOver.overstrideCm) - 24) < 3.5)
        #expect(abs(try #require(mOver.kneeFlexionDeg) - 12) < 3.5)

        // 情境 B：前足著地 + 良好落地（前伸 9 cm、膝微彎 24°）@ 正右側 60 fps
        let goodEngine = AnalyzeGaitUseCase(config: GaitConfig(cameraPosition: .right, autoCalibrateYaw: false))
        var foreStrikes: [StrikePattern] = []
        for i in 0..<600 {
            let f = beltStrideFrame(
                Int64((Double(i) * 1000 / 60).rounded()),
                view: .right,
                strike: .forefoot,
                overstrideAtICCm: 9.0,
                kneeFlexionAtICDeg: 24.0
            )
            for e in goodEngine.process(f) {
                if case let .step(_, _, _, sp?) = e { foreStrikes.append(sp) }
            }
        }
        let mGood = goodEngine.snapshot(nowMs: 10_000)
        #expect(foreStrikes.suffix(6).allSatisfy { $0 == .forefoot })
        #expect(abs(try #require(mGood.overstrideCm) - 9) < 3.5)
        #expect(abs(try #require(mGood.kneeFlexionDeg) - 24) < 3.5)
    }

    @Test func trackingExpiryAndStableBeltOrigin() {
        let engine = AnalyzeGaitUseCase()
        _ = engine.process(frame(0, view: .backLeft))
        #expect(engine.snapshot(nowMs: 0).beltPositionCm == 0)
        #expect(engine.snapshot(nowMs: 1100).confidence == 0)
        #expect(engine.snapshot(nowMs: 1100).trunkLeanDeg == nil)
    }

    @Test func briefAgreementDoesNotReopenCoaching() {
        var detector = PositionMismatchDetector(windowSize: 3)
        for i in 0..<10 {
            let view: CameraPosition = i < 5 ? .backRight : .backLeft
            let result = detector.observe(frame(Int64(i * 33), view: view), selected: .backLeft)
            if i >= 2 { #expect(result == .backRight) }
        }
        for i in 10..<20 {
            let result = detector.observe(frame(Int64(i * 33), view: .backLeft), selected: .backLeft)
            if i == 19 { #expect(result == nil) }
        }
    }

    @Test func movingCameraDoesNotFlickerBetweenConflictingSuggestions() {
        var check = PositionMismatchDetector(windowSize: 3)
        for i in 0..<24 {
            let actual: CameraPosition = i < 6 ? .backRight : .frontRight
            let result = check.observe(frame(Int64(i * 33), view: actual), selected: .backLeft)
            if i == 9 { #expect(result == .backRight) }
            if i == 23 { #expect(result == .frontRight) }
        }
    }

    @Test func laneAndReacquisitionRequireFreshEvidence() {
        let engine = AnalyzeGaitUseCase()
        for i in 0..<60 {
            let f = frame(Int64(i * 33), view: .backLeft)
            let obs = RunnerObservation(f, width: i < 20 ? 405 : 800, height: 800)
            _ = engine.process(f, capture: obs)
            if i < 20 { #expect(engine.runnerLock != .locked) }
        }
        #expect(engine.runnerLock == .locked)
        let epoch = engine.cameraEpoch
        engine.missingFrame(at: 1980)
        #expect(engine.runnerLock == .uncertain && epoch != engine.cameraEpoch)
        let fresh = engine.cameraEpoch
        for i in 61..<90 {
            let f = frame(Int64(i * 33), view: .backLeft)
            _ = engine.process(f, capture: RunnerObservation(f, width: 800, height: 800))
            if i < 65 { #expect(engine.runnerLock != .locked) }
        }
        #expect(engine.runnerLock == .locked && fresh == engine.cameraEpoch)
        #expect(engine.snapshot(nowMs: 3700).runnerLock == .lost)
    }

    @Test func cameraRequiresMotionAndRejectsAnotherShirt() {
        let engine = AnalyzeGaitUseCase()
        func feed(_ i: Int, standing: Bool, color: Double) -> GaitMetrics {
            let f = frame(Int64(i * 33), view: .backLeft, standing: standing)
            let observation = RunnerObservation(f, width: 800, height: 800, color: .init(repeating: color))
            _ = engine.process(f, capture: observation)
            return engine.snapshot(nowMs: f.tsMs)
        }
        for i in 0..<40 { _ = feed(i, standing: true, color: 25) }
        #expect(engine.runnerLock != .locked)
        for i in 40..<80 { _ = feed(i, standing: false, color: 25) }
        #expect(engine.runnerLock == .locked)
        let epoch = engine.cameraEpoch
        let blocked = feed(80, standing: false, color: 220)
        #expect(blocked.runnerLock == .uncertain && blocked.cameraEpoch != epoch)
        for i in 81..<150 { _ = feed(i, standing: true, color: 220) }
        #expect(engine.runnerLock != .locked)
    }

    @Test func spectatorCannotInheritRunnerHistory() {
        let engine = AnalyzeGaitUseCase()
        for i in 0..<150 { _ = engine.process(frame(Int64(i * 33), view: .backLeft)) }
        let prior = engine.snapshot(nowMs: 4920)
        #expect(prior.cadenceSpm != nil)
        for i in 150..<162 {
            let f = frame(Int64(i * 33), view: .backLeft)
            let person = f.keypoints.map { Keypoint(x: $0.x * 0.51 + 360, y: $0.y * 0.51 + 290, score: $0.score) }
            #expect(engine.process(PoseFrame(tsMs: f.tsMs, keypoints: person)).isEmpty)
            let m = engine.snapshot(nowMs: f.tsMs)
            #expect(m.cameraEpoch != prior.cameraEpoch && m.confidence == 0)
            #expect(m.cadenceSpm == nil && m.trunkLeanDeg == nil)
        }
    }

    @Test func ankleMotionCanSupportCadenceWithoutToeOrHeel() throws {
        let engine = AnalyzeGaitUseCase()
        for i in 0..<180 {
            let f = frame(Int64(i * 33), view: .backLeft)
            var pts = f.keypoints
            for j in [0, 1] {
                pts[15+j] = pts[24+j]
                for index in [20+j, 24+j] { pts[index] = Keypoint(x: 0, y: 0, score: 0) }
            }
            _ = engine.process(PoseFrame(tsMs: f.tsMs, keypoints: pts))
        }
        let m = engine.snapshot(nowMs: 5940)
        #expect(abs(try #require(m.cadenceSpm) - 180) < 3)
        #expect((m.metricConfidence["cadence_spm"] ?? 0) >= 0.5)
        #expect(m.groundContactMs == nil && m.overstrideCm == nil && m.stepTimeMs == nil)
    }

    @Test func occludedFeetNeedMatchingKneesAndAnklesForDrop() {
        for agree in [true, false] {
            let engine = AnalyzeGaitUseCase()
            for i in 0..<180 {
                let f = frame(Int64(i * 33), view: .backLeft)
                var pts = f.keypoints
                for j in 0...1 {
                    let heel = f[24 + j]
                    pts[15 + j] = heel
                    pts[13 + j] = Keypoint(x: heel.x, y: f[agree ? 24 + j : 25 - j].y - 90, score: 0.8)
                    for index in [20 + j, 24 + j] { pts[index] = Keypoint(x: 0, y: 0, score: 0) }
                }
                _ = engine.process(PoseFrame(tsMs: f.tsMs, keypoints: pts))
            }
            let m = engine.snapshot(nowMs: 5940)
            #expect((m.pelvicDropMaxDeg != nil) == agree)
            #expect(m.stepTimeMs == nil && m.groundContactMs == nil)
        }
    }

    @Test func sideToleratesSmallRotationButNotClearOblique() {
        var near = PositionMismatchDetector(), clear = PositionMismatchDetector()
        var result: CameraPosition?
        for i in 0..<90 {
            let t = Int64(i * 33)
            let f = frame(t, view: .frontLeft, actualObliqueDeg: 66)
            #expect(near.observe(f, selected: .left) == nil)
            result = clear.observe(frame(t, view: .frontLeft), selected: .left)
        }
        #expect(result == .frontLeft)
        var transition = PositionMismatchDetector(windowSize: 1)
        _ = transition.observe(frame(0, view: .frontLeft), selected: .left)
        for i in 1...20 {
            let f = frame(Int64(i * 33), view: .frontLeft, actualObliqueDeg: 66)
            let suggestion = transition.observe(f, selected: .left)
            #expect(suggestion == (i < 20 ? .frontLeft : nil))
        }
    }

    @Test func pelvicDropConfidenceUsesHipQualityAndClearAlternatingSupport() throws {
        func measure(hipScore: Double = 0.9, hideRightFoot: Bool = false) -> GaitMetrics {
            let engine = AnalyzeGaitUseCase(config: GaitConfig(cameraPosition: .backLeft))
            for i in 0..<180 {
                let f = frame(Int64(i * 33), view: .backLeft)
                var points = f.keypoints
                func rescore(_ index: Int, _ score: Double) {
                    let p = points[index]
                    points[index] = Keypoint(x: p.x, y: p.y, score: score)
                }
                for j in [Halpe26.lHip, Halpe26.rHip] { rescore(j, hipScore) }
                for j in [Halpe26.lHeel, Halpe26.lBigToe] { rescore(j, 0.56) }
                for j in [Halpe26.rHeel, Halpe26.rBigToe] { rescore(j, hideRightFoot ? 0 : 0.56) }
                _ = engine.process(PoseFrame(tsMs: f.tsMs, keypoints: points))
            }
            return engine.snapshot(nowMs: 5940)
        }

        let clear = measure()
        _ = try #require(clear.pelvicDropMaxDeg)
        #expect(try #require(clear.metricConfidence["pelvic_drop_max_deg"]) >= 0.65)
        for weak in [measure(hipScore: 0.45), measure(hideRightFoot: true)] {
            #expect(try #require(weak.metricConfidence["pelvic_drop_max_deg"]) < 0.65)
        }
    }

    @Test func cadenceCorrectsOnlyStableSameFootGaps() {
        let times: [Int64] = [0, 300, 600, 900, 1200, 1500, 2100]
        var events: [(Int64, Side?)] = times.map { ($0, ($0 / 300) % 2 == 0 ? .left : .right) }
        #expect(AnalyzeGaitUseCase.estimateCadence(events) == 200)
        events[6].1 = .left
        #expect(AnalyzeGaitUseCase.estimateCadence(events) == 360000.0 / 2100)
        events[6].1 = nil
        #expect(AnalyzeGaitUseCase.estimateCadence(events) == 360000.0 / 2100)
    }

    @Test func narrowHipsAloneDoNotProvePureSideView() {
        var oblique = PositionMismatchDetector()
        var side = PositionMismatchDetector()
        var sideSuggestion: CameraPosition?
        for i in 0..<90 {
            let f = frame(Int64(i * 33), view: .left)
            sideSuggestion = side.observe(f, selected: .backLeft)
            var points = f.keypoints
            let torso = hypot(f[Halpe26.lShoulder].x - f[Halpe26.lHip].x,
                              f[Halpe26.lShoulder].y - (f[Halpe26.lHip].y + f[Halpe26.rHip].y) / 2)
            func widen(_ left: Int, _ right: Int, _ ratio: Double) {
                for (index, sign) in [(left, -1.0), (right, 1.0)] {
                    let p = f[index]
                    points[index] = Keypoint(x: p.x + sign * torso * ratio / 2, y: p.y, score: p.score)
                }
            }
            widen(Halpe26.lHip, Halpe26.rHip, 0.07)
            widen(Halpe26.lShoulder, Halpe26.rShoulder, 0.20)
            let nearSide = PoseFrame(tsMs: f.tsMs, keypoints: points)
            let suggestion = oblique.observe(nearSide, selected: .backLeft)
            #expect(suggestion == nil)
        }
        #expect(sideSuggestion == .left)
    }

    @Test func obliqueSelectionDetectsStraightRearView() {
        var detector = PositionMismatchDetector()
        var result: CameraPosition?
        for i in 0..<90 {
            result = detector.observe(frame(Int64(i * 33), view: .back), selected: .backLeft)
        }
        #expect(result == .back)
    }

    @Test(arguments: [CameraPosition.left, .right, .backLeft, .backRight, .frontLeft, .frontRight])
    func contactEstimatePreservesOverstrideThreshold(_ pos: CameraPosition) throws {
        let engine = AnalyzeGaitUseCase(config: GaitConfig(cameraPosition: pos))
        for i in 0..<480 {
            _ = engine.process(beltStrideFrame(Int64((Double(i) * 1000 / 60).rounded()),
                view: pos, strike: .heel, overstrideAtICCm: 24, kneeFlexionAtICDeg: 12))
        }
        let m = engine.snapshot(nowMs: 8000)
        #expect(try #require(m.overstrideCm) > 22)
        #expect(try #require(m.kneeFlexionDeg) < 18)
    }

    @Test func cameraEvidenceSurvivesMissingFeetUntilReconfirmed() {
        let engine = AnalyzeGaitUseCase()
        for i in 0..<60 { _ = engine.process(frame(Int64(i * 33), view: .backRight)) }
        let first = engine.snapshot(nowMs: 1950)
        #expect(first.cameraMismatch)
        for i in 60..<90 {
            var points = frame(Int64(i * 33), view: .backRight).keypoints
            for j in [20,21,24,25] { points[j] = Keypoint(x: 0, y: 0, score: 0) }
            _ = engine.process(PoseFrame(tsMs: Int64(i * 33), keypoints: points))
        }
        let occluded = engine.snapshot(nowMs: 2950)
        #expect(occluded.cameraMismatch)
        #expect(occluded.metricConfidence["cadence_spm"] == 0)
        #expect(occluded.metricConfidence["trunk_lean_deg"] ?? 0 > 0.5)
        #expect(engine.snapshot(nowMs: 4000).cameraEpoch != first.cameraEpoch)
    }
}
