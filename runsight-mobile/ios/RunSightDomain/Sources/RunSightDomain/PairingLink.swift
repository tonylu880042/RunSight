import Foundation

/// Console QR 內的配對資訊（docs/websocket_protocol_v1.md §2.1）。
/// `runsight://pair?relay=wss%3A%2F%2F…%2Frunsight%2Fv1&room=…&token=…&name=…`
public struct PairingLink: Equatable, Sendable {
    public let relay: URL
    public let room: String
    public let token: String
    public let name: String?

    /// 不是 RunSight 配對碼（scheme／host 不對、缺必填、格式不符）→ nil。未知參數忽略。
    public init?(_ uri: String) {
        guard let c = URLComponents(string: uri), c.scheme == "runsight", c.host == "pair" else { return nil }
        var q: [String: String] = [:]
        for item in c.queryItems ?? [] where q[item.name] == nil { q[item.name] = item.value }
        guard let r = q["relay"], let relay = URL(string: r), ["ws", "wss"].contains(relay.scheme),
              let room = q["room"], Self.isId(room),
              let token = q["token"], Self.isId(token)
        else { return nil }
        self.relay = relay
        self.room = room
        self.token = token
        self.name = q["name"].flatMap { $0.isEmpty ? nil : $0 }
    }

    /// 手機連線網址：`{relay}/rooms/{room}/phone`。
    public var phoneURL: URL {
        relay.appendingPathComponent("rooms").appendingPathComponent(room).appendingPathComponent("phone")
    }

    /// 128-bit base64url 無 padding = 22 字元。
    private static func isId(_ s: String) -> Bool {
        s.count == 22 && s.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") }
    }
}
