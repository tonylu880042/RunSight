public enum GaitMode: String, Sendable {
    case unknown, walking, slowJog = "slow_jog", running
}

/// Same causal step votes and hysteresis as the Kotlin phone.
struct GaitModeTracker {
    private var stable = GaitMode.unknown
    private var pending = GaitMode.unknown
    private var lastVote: Int64 = -1
    private var lastGood: Int64 = -1

    mutating func update(now: Int64, steps: [Int64], spm: Double?, bounce: Double?, supportMs: Double?) -> GaitMode {
        if now - lastGood > 1000 {
            stable = .unknown
            pending = .unknown
        }
        guard let spm, (65...240).contains(spm), steps.count >= 4, let latest = steps.last,
              (0...min(1100, Int64(120000 / spm))).contains(now - latest) else { return .unknown }
        let period = 60000 / spm
        let recent = steps.suffix(4)
        let intervals = zip(recent, recent.dropFirst()).map { Double($1 - $0) / period }
        guard intervals.filter({ (0.65...1.35).contains($0) }).count >= 2 else { return .unknown }
        let ratio = supportMs.map { $0 / period }
        let jogging: Bool
        if let ratio, (1.06...1.65).contains(ratio) { jogging = false }
        else if let ratio, (0.35...0.94).contains(ratio) { jogging = true }
        else if let bounce, (1...20).contains(bounce) {
            if spm <= 125 || (spm <= 140 && bounce <= 4) { jogging = false }
            else if (spm >= 135 && bounce >= 5) || (spm >= 160 && bounce >= 2.5) { jogging = true }
            else { return .unknown }
        } else { return .unknown }
        let threshold: Double = stable == .running ? 161 : (stable == .slowJog ? 169 : 165)
        let candidate: GaitMode = !jogging ? .walking : (spm >= threshold ? .running : .slowJog)
        lastGood = now
        if latest > lastVote {
            if pending == candidate { stable = candidate }
            pending = candidate
            lastVote = latest
        }
        return stable == candidate ? stable : .unknown
    }
}
