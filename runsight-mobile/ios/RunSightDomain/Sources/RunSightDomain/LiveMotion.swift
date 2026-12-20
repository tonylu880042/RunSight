import Foundation

public struct LiveMotion: Sendable {
    public struct Contact: Sendable {
        public let foot: Side
        public let time: Int64
        public let belt: Bool
    }
    public let sampleMs: Int64
    public let channels: [Int?]
    public let rail: Bool?
    public let contact: Contact?

    public var payload: [String: Any] {
        var result: [String: Any] = ["v": 1, "sample_ms": sampleMs,
            "joints": channels.map { $0 as Any? ?? NSNull() }, "rail": rail as Any? ?? NSNull(),
            "contact": NSNull()]
        if let hit = contact {
            result["contact"] = ["foot": hit.foot == .left ? "left" : "right",
                "ts": hit.time, "source": hit.belt ? "belt" : "midstance"] as [String: Any]
        }
        return result
    }
}

// Causal counterpart of Android MotionTracker. Do not use future frames or manual anchors.
struct MotionTracker {
    private struct Row {
        let t: Int64
        let axes: [Double?]
        let wrists: [Double]?
        let torso: Double
    }
    private var rows: [Row] = []
    private var anchor: LiveMotion.Contact?

    mutating func observe(_ f: PoseFrame, torso: Double, sinYaw: Double?, events: [GaitEvent], belt: LiveMotion.Contact?) {
        guard torso.isFinite, torso >= 1 else { return }
        let now = f.tsMs
        if let last = rows.last {
            guard now > last.t else { return }
            if now - last.t > 250 { rows.removeAll(); anchor = nil }
        }
        while let first = rows.first, now - first.t > 1000 || rows.count >= 90 { rows.removeFirst() }
        func usable(_ i: Int) -> Bool { f[i].score >= 0.43 && f[i].x.isFinite && f[i].y.isFinite }
        func axis(_ i: Int, vertical: Bool = false) -> Double? {
            guard usable(i), usable(i+1) else { return nil }
            if vertical { return (f[i].y - f[i+1].y) / torso }
            guard let yaw = sinYaw else { return nil }
            return (f[i].x - f[i+1].x) / torso * (yaw < 0 ? 1 : -1)
        }
        let wrists = sinYaw != nil && usable(9) && usable(10)
            ? [f[9].x, f[9].y, f[10].x, f[10].y] : nil
        rows.append(Row(t: now, axes: [axis(7).map { -$0 }, axis(9).map { -$0 }, axis(11),
            axis(13), axis(15), axis(15, vertical: true)], wrists: wrists, torso: torso))
        var hit = belt.flatMap { (0...180).contains(now - $0.time) ? $0 : nil }
        for event in events where hit == nil {
            if case .step(let foot, let ts, _, _) = event {
                hit = LiveMotion.Contact(foot: foot, time: ts, belt: false)
            }
        }
        guard let hit else { return }
        if let old = anchor, hit.time - old.time < 160 || (hit.foot == old.foot && hit.time - old.time < 360) { return }
        anchor = hit
    }

    func snapshot(_ now: Int64) -> LiveMotion? {
        guard let last = rows.last, let first = rows.first, (0...200).contains(now - last.t) else { return nil }
        let axes = last.axes.enumerated().map { i, x -> Int? in
            guard let x else { return nil }
            let values = rows.compactMap { last.t - $0.t <= 650 ? $0.axes[i] : nil }
            guard values.count >= 4, let lo = values.min(), let hi = values.max() else { return nil }
            let floor = i == 2 ? 0.08 : (i == 4 ? 0.35 : 0.16)
            let scaled = (x - (lo + hi) / 2) / max(floor, (hi - lo) / 2)
            return scaled.isFinite ? Int(100 * min(1, max(-1, scaled))) : nil
        }
        let hands = rows.compactMap { $0.wrists }
        var rail: Bool?
        if let anchor, (0...900).contains(last.t - anchor.time), last.wrists != nil, last.t - first.t >= 850, hands.count >= 8, hands.count * 5 >= rows.count * 4 {
            rail = (0...3).allSatisfy { j in
                let v = hands.map { $0[j] }
                return v.max()! - v.min()! < 0.22 * last.torso
            }
        }
        return LiveMotion(sampleMs: last.t, channels: axes, rail: rail,
            contact: anchor.flatMap { (0...600).contains(last.t - $0.time) ? $0 : nil })
    }
}
