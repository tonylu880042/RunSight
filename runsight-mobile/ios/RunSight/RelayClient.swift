import Foundation
import Observation
import RunSightDomain
import UIKit

/// 經雲端中繼連到 Console（docs/websocket_protocol_v1.md）。斷線自動以 0.5 → 8 s 退避重連。
@MainActor @Observable
final class RelayClient {
    enum State: Equatable {
        case connecting
        /// 中繼說房間沒有 Console（4004）：Console 還沒開或剛重啟，持續重試。
        case consoleOffline
        case linked
        /// token 被拒（4001）或被另一支手機取代（4008）：停止，回到掃碼。
        case ended(String)
    }

    struct Treadmill: Equatable {
        var status = "idle"
        var speedKmh = 0.0
        var inclinePct = 0.0
    }

    private(set) var state = State.connecting
    private(set) var consoleName: String
    private(set) var treadmill = Treadmill()
    private(set) var phase = "idle"
    var cameraPosition: CameraPosition
    var language: AppLanguage
    var cameraFps = 30
    var cameraLens = "1x"
    /// hello.ack 的 runner.height_cm（nil = Console 沒提供）。
    var onRunnerHeight: ((Double?) -> Void)?
    /// treadmill.state 的 status 變化（供待機省電降頻）。
    var onTreadmillStatus: ((String) -> Void)?

    private let link: PairingLink
    private var task: URLSessionWebSocketTask?
    private var seq: Int64 = 0
    private var lastTreadmillSeq: Int64 = -1
    private var lastPong = Date()
    private var stopped = false

    init(_ link: PairingLink, cameraPosition: CameraPosition, language: AppLanguage = .en) {
        self.link = link
        self.cameraPosition = cameraPosition
        self.language = language
        consoleName = link.name ?? "Console"
        Task { await run() }
    }

    func stop() {
        stopped = true
        task?.cancel(with: .normalClosure, reason: nil)
    }

    func send(_ type: String, _ payload: [String: Any]) {
        guard state == .linked || type == "hello", let task else { return }
        let env: [String: Any] = ["type": type, "seq": seq, "ts": Self.nowMs(), "payload": payload]
        seq += 1
        guard let data = try? JSONSerialization.data(withJSONObject: env), let text = String(data: data, encoding: .utf8) else { return }
        task.send(.string(text)) { _ in }
    }

    private func run() async {
        var backoff = 0.5
        while !stopped {
            let t = URLSession.shared.webSocketTask(with: link.phoneURL)
            t.maximumMessageSize = 16 * 1024
            task = t
            lastTreadmillSeq = -1
            lastPong = Date()
            t.resume()
            send("hello", Self.hello(link.token, position: cameraPosition, lens: cameraLens, fps: cameraFps))

            let pinger = Task { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(for: .seconds(5))
                    guard let self, !Task.isCancelled else { return }
                    if Date().timeIntervalSince(self.lastPong) > 15 {
                        t.cancel(with: .goingAway, reason: nil)
                        return
                    }
                    t.sendPing { [weak self] err in
                        if err == nil { Task { @MainActor in self?.lastPong = Date() } }
                    }
                }
            }
            do {
                while true {
                    if case .string(let s) = try await t.receive() { handle(s) }
                }
            } catch {}
            pinger.cancel()
            if stopped { return }

            // URLSession 不認得 4xxx 自訂 close code（會變成 .invalid），改看中繼給的 reason（§4.5）。
            let reason = t.closeReason.flatMap { String(data: $0, encoding: .utf8) } ?? ""
            if case .ended = state { return }
            if state == .linked { backoff = 0.5 }
            switch reason {
            case "auth failed": state = .ended(language.tr("The treadmill rejected this pairing code. Scan again.")); return
            case "superseded": state = .ended(language.tr("Another phone connected to this treadmill.")); return
            case "room not open", "console left", "console reconnected": state = .consoleOffline
            default: state = .connecting
            }
            try? await Task.sleep(for: .seconds(backoff))
            backoff = min(backoff * 2, 8)
        }
    }

    private func handle(_ text: String) {
        guard let o = (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any],
              let type = o["type"] as? String else { return }
        let packetSeq = (o["seq"] as? NSNumber)?.int64Value
        let p = o["payload"] as? [String: Any] ?? [:]
        switch type {
        case "hello.ack":
            state = .linked
            if let name = p["console_name"] as? String, !name.isEmpty { consoleName = name }
            onRunnerHeight?((p["runner"] as? [String: Any])?["height_cm"] as? Double)
        case "treadmill.state":
            // 最新值覆蓋訊息：丟棄舊 seq（§3 規則 7）。
            if let packetSeq {
                guard packetSeq >= lastTreadmillSeq else { return }
                lastTreadmillSeq = packetSeq
            }
            let newStatus = p["status"] as? String ?? "idle"
            let changed = newStatus != treadmill.status
            treadmill = Treadmill(
                status: newStatus,
                speedKmh: p["speed_kmh"] as? Double ?? 0,
                inclinePct: p["incline_pct"] as? Double ?? 0
            )
            if changed { onTreadmillStatus?(newStatus) }
        case "session.phase":
            phase = p["phase"] as? String ?? phase
        case "error" where p["code"] as? String == "AUTH_FAILED":
            state = .ended(language.tr("The treadmill rejected this pairing code. Scan again."))
        default:
            break // 未知訊息忽略（§3）
        }
    }

    private static func hello(_ token: String, position: CameraPosition, lens: String, fps: Int) -> [String: Any] {
        [
            "token": token,
            "device_id": deviceId,
            "platform": "ios",
            "device_model": modelName,
            "app_version": Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0.0.0",
            "camera_fps": fps,
            "camera_position": position.rawValue,
            "camera_lens": lens,
            "mock": false,
        ]
    }

    /// 每次安裝產生一次並保存（§5.1）。
    private static let deviceId: String = {
        if let id = UserDefaults.standard.string(forKey: "device_id") { return id }
        let id = UUID().uuidString.lowercased()
        UserDefaults.standard.set(id, forKey: "device_id")
        return id
    }()

    /// 例如 "iPhone15,5"；Console 只拿來顯示。
    private static let modelName: String = {
        var info = utsname()
        uname(&info)
        let id = withUnsafeBytes(of: &info.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
        return id.hasPrefix("arm64") || id.hasPrefix("x86") ? UIDevice.current.model + " Simulator" : id
    }()

    static func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
}
