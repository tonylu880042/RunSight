import Foundation

/// 取景品質只用原始影像座標，不能用重力校正後的畫面判斷出框。
public enum Framing: String, Sendable, CaseIterable {
    case center, closer, wider, head, feet, clear, unknown

    static func check(_ f: PoseFrame, width: Double, height: Double, hipX: Double, torso: Double, ultraWide: Bool) -> Self {
        guard width > 0, height > 0, hipX.isFinite, torso.isFinite else { return .unknown }
        if !(0.20...0.80).contains(hipX / width) { return .center }
        if torso / height < (ultraWide ? 0.10 : 0.15) { return .closer }
        if torso / height > 0.36 { return .wider }
        func visible(_ i: Int) -> Bool {
            let p = f[i]
            return p.score >= 0.40 && (0.02...0.98).contains(p.x / width) && (0.02...0.98).contains(p.y / height)
        }
        if ![0, 3, 4, 17].contains(where: visible) { return .head }
        for j in 0...1 {
            if !visible(15+j) || !(visible(20+j) || visible(24+j)) { return .feet }
        }
        return .clear
    }
}

struct FramingWindow {
    private var stable: Framing = .unknown
    private var recent: [(Int64, Framing)] = []
    mutating func observe(_ value: Framing, at ts: Int64) {
        recent.removeAll { ts - $0.0 > 800 || $0.0 >= ts }
        if recent.isEmpty { stable = .unknown }
        recent.append((ts, value))
        // Switch only with a clear majority. A single foot swing must not flip the instructions.
        if recent.count >= 5, ts - recent[0].0 >= 400 {
            let counts = Dictionary(grouping: recent, by: { $0.1 }).mapValues { $0.count }
            if let winner = counts.first(where: { $0.value * 3 >= recent.count * 2 }) {
                stable = winner.key
            } else if (counts[stable] ?? 0) * 3 < recent.count {
                stable = .unknown
            }
        }
    }
    func result(at ts: Int64) -> Framing {
        guard let first = recent.first, let last = recent.last, ts - last.0 <= 500,
              last.0 - first.0 >= 400, recent.count >= 5 else { return .unknown }
        return stable
    }
}

public enum CoachingMetric: String, CaseIterable, Sendable {
    case cadence, bounce, pelvis, balance, stride, lean, belt

    public func supported(_ p: CameraPosition) -> Bool {
        switch self {
        case .pelvis: p.measuresLateral
        case .stride, .belt: p.measuresSagittal
        case .lean: !p.measuresLateral
        default: true
        }
    }
}

public extension GaitMetrics {
    // 依 Wire 精度判讀，與 Console reliable() 相同。斜角無法直接指導前傾。
    var availableCoaching: [CoachingMetric] {
        guard runnerLock == .locked, !cameraMismatch, (50...100).contains((confidence * 100).rounded()) else { return [] }
        func ok(_ key: String, projected: Bool = false) -> Bool {
            let minimum = projected && cameraPosition.isFullMetrics ? 65.0 : 50.0
            return (minimum...100).contains(((metricConfidence[key] ?? confidence) * 100).rounded())
        }
        func timed(_ value: Sided<Double>?) -> Bool {
            guard let value else { return false }
            return value.left > 0 && value.right > 0
        }
        return CoachingMetric.allCases.filter { metric in
            guard metric.supported(cameraPosition) else { return false }
            switch metric {
            case .cadence: return (cadenceSpm ?? 0) > 0 && ok("cadence_spm")
            case .bounce: return verticalOscillationCm != nil && ok("vertical_oscillation_cm")
            case .pelvis: return pelvicDropMaxDeg != nil && ok("pelvic_drop_max_deg", projected: true)
            case .balance: return (timed(stepTimeMs) && ok("step_time_ms")) ||
                (cameraPosition.measuresSagittal && timed(groundContactMs) && ok("ground_contact_ms", projected: true))
            case .stride: return overstrideCm != nil && kneeFlexionDeg != nil &&
                ok("overstride_cm", projected: true) && ok("knee_flexion_deg", projected: true)
            case .lean: return trunkLeanDeg != nil && ok("trunk_lean_deg", projected: true)
            case .belt: return beltPositionCm != nil && ok("belt_position_cm", projected: true)
            }
        }
    }

    var setupHint: String {
        if cameraMismatch { return "position" }
        if runnerLock == .lost || runnerLock == .uncertain { return "relock" }
        if framing == .closer || framing == .wider { return framing.rawValue }
        if runnerLock != .locked {
            return framing == .clear || framing == .unknown ? "searching" : framing.rawValue
        }
        if confidence < 0.495 { return "unstable" }
        if let angle = estimatedObliqueDeg?.rounded(), angle >= 60 {
            return abs(cameraYawDeg) < 90 ? "toward_back" : "toward_front"
        }
        if framing == .center { return "center" }
        if let angle = estimatedObliqueDeg?.rounded(), angle <= 30 { return "toward_side" }
        if framing == .head || framing == .feet { return framing.rawValue }
        if pelvisLimited { return "hips" }
        if stepCount < 3 || framing == .unknown || (cameraPosition.isFullMetrics && estimatedObliqueDeg == nil) { return "checking" }
        return "clear"
    }

    var cameraSetup: [String: Any] {
        var result: [String: Any] = ["hint": setupHint, "framing": framing.rawValue,
                                     "available": availableCoaching.map { $0.rawValue }]
        if runnerLock == .locked && !cameraMismatch, let angle = estimatedObliqueDeg {
            result["oblique_deg"] = Int(angle.rounded())
        }
        return result
    }
}
