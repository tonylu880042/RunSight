import AVFoundation
import Observation
import os
import RunSightDomain
import SwiftUI
import UIKit

@main
struct RunSightApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @State private var model = AppModel()

    var body: some Scene {
        WindowGroup {
            ContentView(model: model)
                .environment(\.locale, Locale(identifier: model.language.rawValue))
                .onChange(of: scenePhase) { _, phase in model.handleScenePhase(phase) }
        }
    }
}

/// App 顯示語系：預設英文（`en`），不受手機系統繁中設定影響，方便直接向歐美客戶展示；亦可在方位卡內一鍵切回繁中。
enum AppLanguage: String, CaseIterable, Sendable {
    case en = "en"
    case zhHant = "zh-Hant"

    var badge: String {
        switch self {
        case .en: "EN"
        case .zhHant: "繁中"
        }
    }

    func tr(_ key: String) -> String {
        guard self == .zhHant,
              let path = Bundle.main.path(forResource: rawValue, ofType: "lproj"),
              let bundle = Bundle(path: path)
        else { return key }
        return bundle.localizedString(forKey: key, value: key, table: nil)
    }
}

/// 掃碼 → 連 Console → 推論並上傳。
/// 開發用啟動參數：
///   `-pair <runsight://…>` 略過掃碼
///   `-replay <影片路徑>` 以影片取代相機（模擬器）
///   `-position <back_left|back_right|…>` 指定拍攝方位
@MainActor @Observable
final class AppModel {
    private(set) var relay: RelayClient?
    private(set) var notice: String?
    private(set) var cameraAccess: Camera.Access = .pending
    private(set) var frontCamera: Bool
    private(set) var lens: Camera.Lens
    private(set) var hasUltraWide = false
    private(set) var cameraPosition: CameraPosition
    private(set) var suggestedPosition: CameraPosition?
    private(set) var language: AppLanguage
    /// 手機端設定的跑者身高（cm）；Console hello.ack 若有帶 runner.height_cm 則以 Console 為準。
    private(set) var runnerHeightCm: Double
    /// 相機實際鎖定幀率（60 / 30）。
    private(set) var cameraFps = 30
    var showPositionPicker = false

    /// 最新骨架（影像像素）與影像大小，給畫面疊圖。
    private(set) var skeleton: [Keypoint] = []
    private(set) var imageSize = CGSize(width: 720, height: 1280)
    private(set) var tracking = "searching"
    private(set) var fps = 0.0
    private(set) var cadence: Double?

    let camera = Camera()
    private let motion = MotionMonitor()
    @ObservationIgnored private let frontLock = OSAllocatedUnfairLock(initialState: false)
    private var consoleHeightCm: Double?
    private var tracker: GaitTracker?
    private var replaying = false
    private var savedBackLens: Camera.Lens
    private var dismissedSuggestion: CameraPosition?
    /// 相機佇列讀取：未配對時不推論，只掃碼（省電、省熱）。
    @ObservationIgnored private let paired = OSAllocatedUnfairLock(initialState: false)
    private(set) var lastMetrics: GaitMetrics?
    @ObservationIgnored private var previewTimeout: Task<Void, Never>?

    init() {
        let defaults = UserDefaults.standard
        let initialFront = defaults.bool(forKey: "frontCamera")
        let initialBackLens = defaults.string(forKey: "cameraLens").flatMap(Camera.Lens.init(rawValue:)) ?? .wide
        let initialPos = defaults.string(forKey: "position").flatMap(CameraPosition.init(rawValue:))
            ?? defaults.string(forKey: "cameraPosition").flatMap(CameraPosition.init(rawValue:))
            ?? .backLeft
        let initialLang = defaults.string(forKey: "appLanguage").flatMap(AppLanguage.init(rawValue:)) ?? .en

        frontCamera = initialFront
        savedBackLens = initialBackLens
        lens = initialFront ? .wide : initialBackLens
        cameraPosition = initialPos
        language = initialLang
        let savedHeight = defaults.double(forKey: "runnerHeightCm")
        runnerHeightCm = (120...220).contains(savedHeight) ? savedHeight : 170
        frontLock.withLock { $0 = initialFront }

        UIApplication.shared.isIdleTimerDisabled = true
        UIDevice.current.isBatteryMonitoringEnabled = true
        do {
            tracker = try GaitTracker(position: initialPos)
        } catch {
            notice = "Pose model failed to load: \(error.localizedDescription)"
        }
        if let tracker {
            let motion = motion, frontLock = frontLock, height = runnerHeightCm
            tracker.attitudeProvider = { motion.attitude(frontCamera: frontLock.withLock { $0 }) }
            camera.onCaptureChange = { lens, front in
                frontLock.withLock { $0 = front }
                tracker.captureChanged(lens)
            }
            camera.queue.async { tracker.setRunnerHeight(height) }
        }
        motion.start()

        camera.onQR = { [weak self] in self?.scanned($0) }
        let tracker = tracker, paired = paired
        camera.onFrame = { [weak self] buf, ts in
            guard let tracker, paired.withLock({ $0 }) else { return }
            let out = tracker.process(buf, tsMs: ts)
            DispatchQueue.main.async { self?.apply(out) }
        }

        if let uri = defaults.string(forKey: "pair") { scanned(uri) } else { camera.scanning = true }
        if let path = defaults.string(forKey: "replay") {
            replaying = true
            cameraAccess = .unavailable
            camera.replay(URL(fileURLWithPath: path))
        } else {
            startCamera()
        }
    }

    private func startCamera() {
        camera.start(position: frontCamera ? .front : .back, lens: lens) { [weak self] state in
            self?.applyCameraState(state)
        }
    }

    private func applyCameraState(_ state: Camera.State) {
        cameraAccess = state.access
        frontCamera = state.position == .front
        lens = state.lens
        hasUltraWide = state.hasUltraWide
        cameraFps = state.fps
        relay?.cameraFps = state.fps
        relay?.cameraLens = state.lens.rawValue
        if !frontCamera { savedBackLens = state.lens }
    }

    /// 手機端設定跑者身高（Console 未提供時作為像素 → 公分比例尺依據）。
    func setRunnerHeight(_ cm: Double) {
        let clamped = min(max(cm.rounded(), 120), 220)
        runnerHeightCm = clamped
        UserDefaults.standard.set(clamped, forKey: "runnerHeightCm")
        applyEffectiveHeight()
    }

    private func applyEffectiveHeight() {
        guard let tracker else { return }
        let effective = consoleHeightCm ?? runnerHeightCm
        camera.queue.async { tracker.setRunnerHeight(effective) }
    }

    func handleScenePhase(_ phase: ScenePhase) {
        guard !replaying else { return }
        switch phase {
        case .active:
            if cameraAccess == .denied && AVCaptureDevice.authorizationStatus(for: .video) == .authorized {
                startCamera()
            } else {
                camera.setRunning(true)
            }
            motion.start()
        case .background:
            camera.setRunning(false)
            motion.stop()
        default:
            break
        }
    }

    func toggleCamera() {
        let nextFront = !frontCamera
        let targetLens: Camera.Lens = nextFront ? .wide : savedBackLens
        camera.switchCapture(position: nextFront ? .front : .back, lens: targetLens) { [weak self] state in
            guard let self else { return }
            let changed = (state.position == .front) != self.frontCamera || state.lens != self.lens
            self.applyCameraState(state)
            UserDefaults.standard.set(self.frontCamera, forKey: "frontCamera")
            if changed { self.resetTrackingPreview() }
        }
    }

    func selectLens(_ target: Camera.Lens) {
        guard target != lens else { return }
        camera.switchCapture(position: frontCamera ? .front : .back, lens: target) { [weak self] state in
            guard let self else { return }
            let changed = state.lens != self.lens
            self.applyCameraState(state)
            if !self.frontCamera {
                UserDefaults.standard.set(self.lens.rawValue, forKey: "cameraLens")
            }
            if changed { self.resetTrackingPreview() }
        }
    }

    func selectPosition(_ position: CameraPosition) {
        showPositionPicker = false
        guard position != cameraPosition else { return }
        cameraPosition = position
        resetTrackingPreview()
        relay?.cameraPosition = position
        UserDefaults.standard.set(position.rawValue, forKey: "cameraPosition")
        if let tracker {
            camera.queue.async { tracker.setCameraPosition(position) }
        }
    }

    func selectLanguage(_ lang: AppLanguage) {
        language = lang
        relay?.language = lang
        UserDefaults.standard.set(lang.rawValue, forKey: "appLanguage")
    }

    func tr(_ key: String) -> String { language.tr(key) }

    func dismissMismatch() {
        dismissedSuggestion = suggestedPosition
        suggestedPosition = nil
    }

    func openSettings() {
        guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
        UIApplication.shared.open(url)
    }

    private func resetTrackingPreview() {
        skeleton = []
        suggestedPosition = nil
        dismissedSuggestion = nil
        cadence = nil
        previewTimeout?.cancel()
        lastMetrics = nil
    }

    func scanned(_ uri: String) {
        guard relay == nil else { return }
        guard let link = PairingLink(uri) else {
            notice = tr("This is not a RunSight pairing code.")
            return
        }
        notice = nil
        camera.scanning = false
        let r = RelayClient(link, cameraPosition: cameraPosition, language: language)
        r.cameraFps = cameraFps
        r.cameraLens = lens.rawValue
        r.onRunnerHeight = { [weak self] cm in
            guard let self else { return }
            self.consoleHeightCm = cm
            self.applyEffectiveHeight()
        }
        r.onTreadmillStatus = { [weak self] status in
            guard let self, let tracker = self.tracker else { return }
            let idle = status == "idle" || status == "finished"
            self.camera.queue.async { tracker.setWorkoutIdle(idle) }
        }
        relay = r
        paired.withLock { $0 = true }
    }

    func disconnect(_ message: String? = nil) {
        relay?.stop()
        relay = nil
        consoleHeightCm = nil
        applyEffectiveHeight()
        paired.withLock { $0 = false }
        resetTrackingPreview()
        fps = 0
        tracking = "searching"
        notice = message
        if let tracker {
            camera.queue.async { tracker.reset(fullSession: true) }
        }
        camera.scanning = true
    }

    private func apply(_ out: [GaitTracker.Output]) {
        guard let relay else { return }
        if case .ended(let why) = relay.state { return disconnect(why) }
        for o in out {
            switch o {
            case .skeleton(let k, let size):
                skeleton = k
                imageSize = size
            case .positionMismatch(let suggested):
                if let suggested, suggested != dismissedSuggestion {
                    suggestedPosition = suggested
                } else if suggested == nil {
                    suggestedPosition = nil
                }
            case .metrics(let m, let captureLens):
                guard m.cameraPosition == cameraPosition, captureLens == lens else { continue }
                if !m.cameraMismatch {
                    suggestedPosition = nil
                    dismissedSuggestion = nil
                }
                cadence = m.availableCoaching.contains(.cadence) ? m.cadenceSpm : nil
                lastMetrics = m
                previewTimeout?.cancel()
                previewTimeout = Task { [weak self] in
                    try? await Task.sleep(for: .milliseconds(600))
                    guard !Task.isCancelled else { return }
                    self?.resetTrackingPreview()
                }
                relay.send("gait.metrics", Wire.metrics(m, lens: captureLens))
            case .event(.step(let foot, let ts, let offset, let strike)):
                relay.send("gait.step", Wire.step(foot, ts, offset, strike))
            case .event(.gesture(let hand, let hold)):
                relay.send("gesture", Wire.gesture(hand, hold))
            case .status(var s):
                tracking = s["tracking"] as? String ?? tracking
                fps = s["fps"] as? Double ?? 0
                let battery = UIDevice.current.batteryLevel
                s["battery_pct"] = battery < 0 ? NSNull() : Int((battery * 100).rounded())
                relay.send("pose.status", s)
                #if DEBUG
                if let m = lastMetrics {
                    print(String(format: "gait pos=%@ cadence=%@ vo=%@ lean=%@ belt=%@ conf=%.2f fps=%.1f inf=%@ms tracking=%@",
                                 cameraPosition.rawValue, "\(m.cadenceSpm ?? -1)", "\(m.verticalOscillationCm ?? -1)",
                                 "\(m.trunkLeanDeg ?? -1)", "\(m.beltPositionCm ?? -1)", m.confidence, fps,
                                 "\(s["inference_ms"] ?? 0)", tracking))
                }
                #endif
            }
        }
    }
}

/// Domain → 協議 payload（欄位名稱與單位見 docs/websocket_protocol_v1.md §5）。
enum Wire {
    static func metrics(_ m: GaitMetrics, lens: Camera.Lens) -> [String: Any] {
        [
            "camera_setup": m.cameraSetup,
            "gait_mode": m.gaitMode.rawValue,
            "motion": m.motion?.payload as Any? ?? NSNull(),
            "window_ms": m.windowMs,
            "camera_position": m.cameraPosition.rawValue,
            "camera_yaw_deg": round1(m.cameraYawDeg),
            "camera_epoch": m.cameraEpoch,
            "runner_lock": m.runnerLock.rawValue,
            "camera_lens": lens.rawValue,
            "camera_mismatch": m.cameraMismatch,
            "metric_confidence": m.metricConfidence.mapValues { ($0 * 100).rounded() / 100 },
            "step_count": m.stepCount,
            "cadence_spm": num(m.cadenceSpm),
            "vertical_oscillation_cm": num(m.verticalOscillationCm),
            "pelvic_tilt_deg": num(m.pelvicTiltDeg),
            "pelvic_drop_max_deg": sided(m.pelvicDropMaxDeg),
            "ground_contact_ms": sided(m.groundContactMs),
            "step_time_ms": sided(m.stepTimeMs),
            "trunk_lean_deg": num(m.trunkLeanDeg),
            "belt_position_cm": num(m.beltPositionCm),
            "overstride_cm": num(m.overstrideCm),
            "knee_flexion_deg": num(m.kneeFlexionDeg),
            "confidence": (m.confidence * 100).rounded() / 100,
        ]
    }

    static func step(_ foot: Side, _ ts: Int64, _ offset: Double?, _ strike: StrikePattern?) -> [String: Any] {
        [
            "foot": foot == .left ? "left" : "right",
            "strike_ts": ts,
            "lateral_offset_cm": num(offset),
            "strike_pattern": strike?.rawValue ?? NSNull(),
        ]
    }

    static func gesture(_ hand: Side, _ hold: Int64) -> [String: Any] {
        ["gesture": "hand_raise", "hand": hand == .left ? "left" : "right", "hold_ms": hold]
    }

    private static func num(_ v: Double?) -> Any { v.map(round1) ?? NSNull() }
    private static func sided(_ s: Sided<Double>?) -> Any { s.map { ["left": round1($0.left), "right": round1($0.right)] } ?? NSNull() }
    private static func round1(_ v: Double) -> Double { (v * 10).rounded() / 10 }
}
