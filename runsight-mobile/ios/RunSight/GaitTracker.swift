import CoreVideo
import Foundation
import QuartzCore
import RunSightDomain

/// 跑步機取景區 → 原始骨架與跑者連續性檢查 → 濾波骨架與步態分析。
/// 依影像時間每 100 ms 輸出 gait.metrics、每 1 s 輸出 pose.status。只在相機佇列上呼叫。
final class GaitTracker {
    enum Output {
        case metrics(GaitMetrics, Camera.Lens)
        case event(GaitEvent)
        case status([String: Any])
        /// 給畫面疊骨架：關鍵點（影像像素）與影像大小。
        case skeleton([Keypoint], CGSize)
        /// 關鍵點方向與目前選擇的 `CameraPosition` 持續矛盾時回傳建議方位；恢復一致時回傳 nil。
        case positionMismatch(CameraPosition?)
    }

    private let pose: PoseEstimator
    private var config = GaitConfig()
    /// 相機佇列上取得目前手機重力姿態（由 `MotionMonitor` 提供），用於消除歪斜與仰俯拍。
    var attitudeProvider: (() -> CameraAttitude)?
    private var engine: AnalyzeGaitUseCase
    private var filter = OneEuroFilter()
    private var lens: Camera.Lens = .wide
    private var lastSuggested: CameraPosition?
    private var box: CGRect?
    private var lastLock: RunnerLock = .searching
    private var frameIndex = 0
    private var workoutIdle = false
    private var lastMetricsMs: Int64 = 0
    private var lastStatusMs: Int64 = 0
    private var processed = 0
    private var inferenceMs: [Double] = []

    init(position: CameraPosition = .backLeft) throws {
        pose = try PoseEstimator()
        config.cameraPosition = position
        engine = AnalyzeGaitUseCase(config: config)
    }

    /// hello.ack 帶來的身高（或手機端設定）：保留目前拍攝方位並重建引擎。
    func setRunnerHeight(_ cm: Double?) {
        let newHeight = cm ?? 170.0
        guard abs(newHeight - config.heightCm) > 0.1 else { return }
        config.heightCm = newHeight
        rebuildEngine(resetSession: false)
    }

    /// 使用者切換拍攝方位：更新幾何參數並重置滑動視窗與濾波器。
    func setCameraPosition(_ position: CameraPosition) {
        guard config.cameraPosition != position else { return }
        config.cameraPosition = position
        rebuildEngine(resetSession: false)
    }

    /// 跑步機處於 idle / finished 時降頻推論（每 3 幀跑 1 幀 ≈ 10 fps），維持畫面骨架預覽同時省電降溫（§5.7）。
    func setWorkoutIdle(_ idle: Bool) {
        workoutIdle = idle
    }

    func captureChanged(_ lens: Camera.Lens) {
        self.lens = lens
        rebuildEngine(resetSession: false)
    }

    /// 中斷連線時呼叫。
    func reset(fullSession: Bool) {
        rebuildEngine(resetSession: fullSession)
    }

    private func rebuildEngine(resetSession: Bool) {
        engine = AnalyzeGaitUseCase(config: config)
        clearTrack()
        lastSuggested = nil
        if resetSession {
            frameIndex = 0
            workoutIdle = false
            lastMetricsMs = 0
            lastStatusMs = 0
            processed = 0
            inferenceMs.removeAll()
        }
    }

    private func clearTrack() {
        box = nil
        lastLock = .searching
        filter = OneEuroFilter()
    }

    func process(_ frame: CVPixelBuffer, tsMs: Int64) -> [Output] {
        var out: [Output] = []
        let size = CGSize(width: CVPixelBufferGetWidth(frame), height: CVPixelBufferGetHeight(frame))
        let currentFrame = frameIndex
        frameIndex += 1

        // 待機省電：每 3 幀推論 1 幀（約 10 fps），不重跑的幀沿用目前骨架畫面，仍照時間點輸出 metrics / status。
        let shouldInfer = !workoutIdle || currentFrame % 3 == 0
        if shouldInfer {
            let t0 = CACurrentMediaTime()
            // 跑步機近景常被扶手截斷，Vision 只回傳背景完整人體。
            // 優先直接評估固定取景區，僅遠景在未鎖定時用 Vision 放大候選人。
            let lane = CGRect(x: 0, y: size.height * 0.04, width: size.width, height: size.height * 0.92)
            var pointsInFrame = try? pose.keypoints(in: frame, box: box ?? lane)
            if box == nil, engine.runnerLock == .searching || engine.runnerLock == .lost {
                let length = pointsInFrame.map {
                    hypot($0[Halpe26.lShoulder].x - $0[Halpe26.lHip].x,
                          $0[Halpe26.lShoulder].y - $0[Halpe26.lHip].y)
                } ?? 0
                if let kps = pointsInFrame, hasValidTorso(kps) {
                    let hip = CGPoint(x: (kps[11].x + kps[12].x) / 2, y: (kps[11].y + kps[12].y) / 2)
                    if length >= size.height * 0.17, length < size.height * 0.23,
                       abs(hip.x - size.width / 2) > size.width * 0.22 {
                        // 邊緣的較小跑者以髖為中心放大，保留同一座標系，避免每幀重新裁切。
                        box = CGRect(x: hip.x - 1.25 * length, y: hip.y - 1.8 * length,
                                     width: 2.5 * length, height: 3.6 * length)
                    }
                }
                if length < size.height * 0.17 { box = pose.person(in: frame) }
                if let candidate = box, let zoomed = try? pose.keypoints(in: frame, box: candidate) {
                    pointsInFrame = zoomed
                }
            }
            if let kps = pointsInFrame, hasValidTorso(kps) {
                inferenceMs.append((CACurrentMediaTime() - t0) * 1000)
                processed += 1
                let smooth = filter(Double(tsMs) / 1000, kps.flatMap { [$0.x, $0.y] })
                let points = kps.indices.map { Keypoint(x: smooth[2 * $0], y: smooth[2 * $0 + 1], score: kps[$0].score) }
                // 分析用幀：依陀螺儀重力向量消除手機歪斜（Roll）與仰俯拍（Pitch）；畫面疊圖仍用原始座標。
                let attitude = attitudeProvider?() ?? .level
                let poseFrame = PoseFrame(tsMs: tsMs, keypoints: points)
                    .leveled(by: attitude, centerX: size.width / 2, centerY: size.height / 2)

                let capture = RunnerObservation(PoseFrame(tsMs: tsMs, keypoints: kps),
                    width: size.width, height: size.height, ultraWide: lens == .ultraWide,
                    color: torsoColor(frame, kps))
                let events = engine.process(poseFrame, capture: capture)
                if engine.suggestedPosition == nil { out += events.map { .event($0) } }
                if engine.runnerLock == .locked { out.append(.skeleton(points, size)) }
            } else {
                engine.missingFrame(at: tsMs)
            }
            if engine.runnerLock != .locked {
                if engine.runnerLock == .lost || (engine.runnerLock == .searching && currentFrame % 30 == 29) { box = nil }
                filter = OneEuroFilter()
                out.append(.skeleton([], size))
            }
            if engine.suggestedPosition != lastSuggested {
                lastSuggested = engine.suggestedPosition
                out.append(.positionMismatch(lastSuggested))
            }
        }

        let changed = lastLock != engine.runnerLock
        lastLock = engine.runnerLock
        if changed || tsMs - lastMetricsMs >= 100 {
            lastMetricsMs = tsMs
            out.append(.metrics(engine.snapshot(nowMs: tsMs), lens))
        }
        if changed || tsMs - lastStatusMs >= 1000 {
            out.append(.status(status(tsMs, elapsedMs: lastStatusMs == 0 ? 1000 : tsMs - lastStatusMs)))
            lastStatusMs = tsMs
        }
        return out
    }

    // 沿著肩髖連線分散取樣，使用色彩中位數，減少手臂、印花與反光的干擾。
    private func torsoColor(_ frame: CVPixelBuffer, _ p: [Keypoint]) -> SIMD3<Double>? {
        guard CVPixelBufferGetPixelFormatType(frame) == kCVPixelFormatType_32BGRA,
              CVPixelBufferLockBaseAddress(frame, .readOnly) == kCVReturnSuccess else { return nil }
        defer { CVPixelBufferUnlockBaseAddress(frame, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(frame) else { return nil }
        let stride = CVPixelBufferGetBytesPerRow(frame)
        let w = CVPixelBufferGetWidth(frame), h = CVPixelBufferGetHeight(frame)
        let shoulder = SIMD2(p[5].x + p[6].x, p[5].y + p[6].y) / 2
        let hip = SIMD2(p[11].x + p[12].x, p[11].y + p[12].y) / 2
        let delta = hip - shoulder
        guard delta.x.isFinite, delta.y.isFinite else { return nil }
        let spacing = max(1, Int(hypot(delta.x, delta.y) / 20))
        var channels = [[UInt8]](repeating: [], count: 3)
        for i in 2...16 {
            let center = shoulder + delta * (Double(i) / 20)
            guard center.x >= 0, center.x < Double(w), center.y >= 0, center.y < Double(h) else { continue }
            for j in -3...3 {
                let u = Int(center.x) + j * spacing, v = Int(center.y)
                guard (0..<w).contains(u), (0..<h).contains(v) else { continue }
                for c in 0..<3 { channels[c].append(base.load(fromByteOffset: v * stride + u * 4 + c, as: UInt8.self)) }
            }
        }
        guard !channels[0].isEmpty else { return nil }
        return SIMD3(channels.map { Double($0.sorted()[$0.count / 2]) })
    }

    private func hasValidTorso(_ points: [Keypoint]) -> Bool {
        if config.cameraPosition.measuresLateral {
            return points[Halpe26.lHip].score >= 0.3 && points[Halpe26.rHip].score >= 0.3
                && points[Halpe26.lShoulder].score >= 0.3 && points[Halpe26.rShoulder].score >= 0.3
        }
        // 純側面允許遠側肩髖被近側遮擋，只要至少一側肩與髖清楚即可。
        let hasHip = max(points[Halpe26.lHip].score, points[Halpe26.rHip].score) >= 0.3
        let hasShoulder = max(points[Halpe26.lShoulder].score, points[Halpe26.rShoulder].score) >= 0.3
        return hasHip && hasShoulder
    }

    private func status(_ nowMs: Int64, elapsedMs: Int64) -> [String: Any] {
        let tracking: String
        switch engine.runnerLock {
        case .searching: tracking = "searching"
        case .locked: tracking = "ok"
        case .uncertain, .lost: tracking = "lost"
        }
        let fps = Double(processed) * 1000 / Double(max(elapsedMs, 1))
        let avg = inferenceMs.isEmpty ? 0 : inferenceMs.reduce(0, +) / Double(inferenceMs.count)
        processed = 0
        inferenceMs.removeAll()
        let thermal: String = switch ProcessInfo.processInfo.thermalState {
        case .nominal: "nominal"
        case .fair: "fair"
        case .serious: "serious"
        case .critical: "critical"
        @unknown default: "nominal"
        }
        return [
            "tracking": tracking,
            "fps": (fps * 10).rounded() / 10,
            "inference_ms": (avg * 10).rounded() / 10,
            "thermal": thermal,
            "camera_position": config.cameraPosition.rawValue,
            "camera_lens": lens.rawValue,
            "camera_mismatch": engine.suggestedPosition != nil,
            "camera_epoch": engine.cameraEpoch,
            "runner_lock": engine.runnerLock.rawValue,
            "camera_yaw_deg": (engine.currentAzimuthDeg * 10).rounded() / 10,
        ]
    }
}
