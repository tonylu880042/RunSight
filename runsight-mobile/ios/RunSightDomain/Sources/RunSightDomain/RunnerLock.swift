import Foundation

public enum RunnerLock: String, Sendable {
    case searching, locked, uncertain, lost
}

/// 相機可提供濾波前骨架與軀幹色樣。色樣僅在記憶體內比對，不傳送或持久化。
public struct RunnerObservation: Sendable {
    let x, y, length: Double
    let color: SIMD3<Double>?
    let inLane: Bool
    let camera: Bool
    let framing: Framing

    public init(_ frame: PoseFrame, width: Double = 0, height: Double = 0,
                ultraWide: Bool = false, color: SIMD3<Double>? = nil) {
        func center(_ i: Int, _ j: Int) -> SIMD2<Double> {
            let a = frame[i], b = frame[j]
            let p = SIMD2(a.x, a.y), q = SIMD2(b.x, b.y)
            if max(a.score, b.score) < 0.3 { return .init(repeating: .nan) }
            return a.score < 0.3 ? q : b.score < 0.3 ? p : (p + q) / 2
        }
        let hip = center(Halpe26.lHip, Halpe26.rHip)
        let delta = hip - center(Halpe26.lShoulder, Halpe26.rShoulder)
        x = hip.x
        y = hip.y
        length = hypot(delta.x, delta.y)
        self.color = color
        camera = width != 0 || height != 0
        framing = Framing.check(frame, width: width, height: height, hipX: x, torso: length, ultraWide: ultraWide)
        inLane = length.isFinite && length >= 1 && (!camera ||
            (width > 0 && height > 0 && (0.05...0.95).contains(x / width) &&
             (0.28...0.82).contains(y / height) && delta.y > length * 0.55 &&
             ((ultraWide ? 0.075 : 0.12)...0.48).contains(length / height)))
    }

    func matches(_ prior: Self) -> Bool {
        guard (0.72...1.38).contains(length / prior.length),
              hypot(x - prior.x, y - prior.y) <= prior.length * 0.50 else { return false }
        if let a = color, let b = prior.color {
            let diff = a - b
            if (diff * diff).sum() > 3 * 95 * 95 { return false }
        }
        return true
    }
}

/// 短暫遺失仍保留原目標，不讓路人接手。失去關聯超過 1.5 秒後重新找人。
struct RunnerGate {
    private(set) var state = RunnerLock.searching
    private var anchor: RunnerObservation?
    private var lastMatch: Int64?
    private var hits = 0
    private var separation: [Int: Double] = [:]
    private var moving = false

    // 左右腿的相對高度不受整幅影像上下平移影響。
    private mutating func observeLegs(_ frame: PoseFrame, length: Double) {
        for i in [Halpe26.lKnee, Halpe26.lAnkle, Halpe26.lHeel] {
            let a = frame[i], b = frame[i + 1]
            guard min(a.score, b.score) >= 0.4 else { continue }
            let displacement = (a.y - b.y) / length
            if let initial = separation[i] {
                if abs(displacement - initial) >= 0.14 { moving = true }
            } else {
                separation[i] = displacement
            }
        }
    }

    mutating func miss(_ ts: Int64) {
        hits = 0
        moving = false
        separation.removeAll()
        guard let lastMatch else { return }
        state = ts - lastMatch > 500 ? .lost : .uncertain
        if ts - lastMatch > 1500 { anchor = nil }
    }

    mutating func expire(_ now: Int64) {
        if let lastMatch, now - lastMatch > 500 { miss(now) }
    }

    mutating func accept(_ obs: RunnerObservation, frame: PoseFrame) -> Bool {
        let ts = frame.tsMs
        expire(ts)
        guard obs.inLane, anchor.map({ obs.matches($0) }) ?? true else {
            miss(ts)
            return false
        }
        let first = lastMatch == nil
        anchor = obs
        lastMatch = ts
        if state == .locked { return true }
        hits += 1
        if obs.camera { observeLegs(frame, length: obs.length) }
        // 無相機尺寸的舊版呼叫端由上游提供初始目標，之後仍檢查連續性。
        if (first && !obs.camera) || (hits >= 5 && (!obs.camera || moving)) { state = .locked }
        return state == .locked
    }
}
