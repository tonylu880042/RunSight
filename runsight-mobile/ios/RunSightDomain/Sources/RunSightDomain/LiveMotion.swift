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
    public let leftRail: Bool?
    public let rightRail: Bool?
    public let contact: Contact?

    public var payload: [String: Any] {
        var result: [String: Any] = ["v": 1, "sample_ms": sampleMs,
            "joints": channels.map { $0 as Any? ?? NSNull() }, "rail": rail as Any? ?? NSNull(), "rail_filtered": true,
            "rail_left": leftRail as Any? ?? NSNull(), "rail_right": rightRail as Any? ?? NSNull(),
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
        let wrists: [Double?]
        let torso: Double
    }
    private var left = RailFilter()
    private var right = RailFilter()
    private var yaw = 0.0
    private var rows: [Row] = []
    private var anchor: LiveMotion.Contact?

    mutating func observe(_ f: PoseFrame, torso: Double, sinYaw: Double?, events: [GaitEvent], belt: LiveMotion.Contact?) {
        guard torso.isFinite, torso >= 1 else { return }
        let now = f.tsMs
        if let last = rows.last {
            guard now > last.t else { return }
            if now - last.t > 250 { rows.removeAll(); anchor = nil; left = RailFilter(); right = RailFilter() }
        }
        while let first = rows.first, now - first.t > 1000 || rows.count >= 90 { rows.removeFirst() }
        func usable(_ i: Int) -> Bool { f[i].score >= 0.43 && f[i].x.isFinite && f[i].y.isFinite }
        func axis(_ i: Int, vertical: Bool = false) -> Double? {
            guard usable(i), usable(i+1) else { return nil }
            if vertical { return (f[i].y - f[i+1].y) / torso }
            guard let yaw = sinYaw else { return nil }
            return (f[i].x - f[i+1].x) / torso * (yaw < 0 ? 1 : -1)
        }
        yaw = abs(sinYaw ?? 0)
        func visible(_ i: Int) -> Bool {
            yaw >= 0.3 && usable(i) && f[i].score >= 0.55 && usable(i-4) && f[i].y - f[i-4].y > 0.45 * torso
        }
        let l = visible(9), r = visible(10)
        let wrists: [Double?] = [l ? f[9].x : nil, l ? f[9].y : nil, r ? f[10].x : nil, r ? f[10].y : nil]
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

    mutating func snapshot(_ now: Int64) -> LiveMotion? {
        guard let last = rows.last, let first = rows.first, (0...200).contains(now - last.t) else { return nil }
        let axes = last.axes.enumerated().map { i, x -> Int? in
            guard let x else { return nil }
            let values = rows.compactMap { last.t - $0.t <= 650 ? $0.axes[i] : nil }
            guard values.count >= 4, let lo = values.min(), let hi = values.max() else { return nil }
            let floor = i == 2 ? 0.08 : (i == 4 ? 0.35 : 0.16)
            let scaled = (x - (lo + hi) / 2) / max(floor, (hi - lo) / 2)
            return scaled.isFinite ? Int(100 * min(1, max(-1, scaled))) : nil
        }
        func quiet(_ i: Int) -> Bool? {
            guard let anchor, (0...900).contains(last.t - anchor.time),
                  last.wrists[i] != nil, last.t - first.t >= 850 else { return nil }
            let xs = rows.compactMap { $0.wrists[i] }
            guard xs.count >= 8, xs.count * 5 >= rows.count * 4 else { return nil }
            let ys = rows.compactMap { $0.wrists[i+1] }
            return xs.max()! - xs.min()! < 0.22 * last.torso * min(1, max(0.8, yaw)) &&
                ys.max()! - ys.min()! < 0.22 * last.torso
        }
        let le = quiet(0), re = quiet(2)
        let l = left.update(last.t, le), r = right.update(last.t, re)
        let rail: Bool? = (l == false || r == false) ? false : (l == true && r == true ? true : nil)
        return LiveMotion(sampleMs: last.t, channels: axes, rail: rail, leftRail: l, rightRail: r,
            contact: anchor.flatMap { (0...600).contains(last.t - $0.time) ? $0 : nil })
    }
}

// Capture time only. An occluded wrist cannot complete a pending transition.
struct RailFilter {
    private var last: Int64 = -1
    private var known: Int64 = -1
    private var since: Int64 = -1
    private var stable: Bool?

    mutating func update(_ t: Int64, _ evidence: Bool?) -> Bool? {
        guard t > last else { return stable }
        if (last >= 0 && t - last > 250) || (known >= 0 && t - known > 350) { self = RailFilter() }
        last = t
        guard let evidence else { since = -1; return stable }
        known = t
        if !evidence && stable == nil { stable = false }
        if stable == evidence { since = -1 }
        else {
            if since < 0 { since = t }
            if t - since >= (evidence ? 1200 : 600) {
                stable = evidence
                since = -1
            }
        }
        return stable
    }
}
