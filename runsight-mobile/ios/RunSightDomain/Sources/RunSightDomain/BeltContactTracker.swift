import Foundation

/// 跑帶平面軌跡自標定 ＋ 3D 矢狀下肢運動學重建（不需貼任何實體標記）：
/// 1. 由連續支撐期足底軌跡自動擬合畫面中的跑帶直線 `y_belt(x) = slope * x + intercept`（克服斜角視角下跑帶傾斜問題）
/// 2. 結合「距跑帶高度 < 3.5 cm」與「隨跑帶向後移動速度 v_fwd < 0」雙重物理條件與亞幀線性內插，量測觸地時間（GCT）
/// 3. 於觸地瞬間（Initial Contact）比較腳跟與大拇指距跑帶高度差，判定 `heel` / `midfoot` / `forefoot` 著地型態
/// 4. 於觸地瞬間將（同側髖、膝、踝）經方位角還原至 3D 矢狀平面，計算著地跨步前伸（`overstrideCm`）與觸地膝屈曲角（`kneeFlexionDeg`）
struct BeltContactTracker: Sendable {
    struct StanceMetrics: Sendable {
        let endTs: Int64
        let gctMs: Double
        let overstrideCm: Double?
        let kneeFlexionDeg: Double?
    }

    private var leftFoot = FootAnalyzer(side: .left)
    private var rightFoot = FootAnalyzer(side: .right)

    mutating func observe(
        _ f: PoseFrame,
        cmPerPx: Double,
        sinYaw: Double?,
        heightCm: Double,
        minScore: Double,
        windowMs: Int64
    ) {
        guard let sinYaw else { return }
        leftFoot.observe(f, cmPerPx: cmPerPx, sinYaw: sinYaw, heightCm: heightCm, minScore: minScore, windowMs: windowMs)
        rightFoot.observe(f, cmPerPx: cmPerPx, sinYaw: sinYaw, heightCm: heightCm, minScore: minScore, windowMs: windowMs)
    }

    // Keep long walking stances separate from the reported running metrics.
    func modeSupport(_ now: Int64) -> Double? {
        guard let l = leftFoot.modeStance, let r = rightFoot.modeStance,
              (0...1800).contains(now - l.0), (0...1800).contains(now - r.0),
              max(l.1, r.1) <= min(l.1, r.1) * 1.5 else { return nil }
        return (l.1 + r.1) / 2
    }

    var latestContact: LiveMotion.Contact? {
        [leftFoot.hit, rightFoot.hit].compactMap { $0 }.max { $0.time < $1.time }
    }

    func latestStrikePattern(for foot: Side) -> StrikePattern? {
        foot == .left ? leftFoot.lastStrike : rightFoot.lastStrike
    }

    func snapshot(nowMs: Int64, windowMs: Int64) -> (gct: Sided<Double>?, overstrideCm: Double?, kneeFlexionDeg: Double?) {
        let from = nowMs - windowMs
        let lStances = leftFoot.stances.filter { $0.endTs >= from }
        let rStances = rightFoot.stances.filter { $0.endTs >= from }
        let gct: Sided<Double>? = (!lStances.isEmpty && !rStances.isEmpty)
            ? Sided(
                left: lStances.map(\.gctMs).reduce(0, +) / Double(lStances.count),
                right: rStances.map(\.gctMs).reduce(0, +) / Double(rStances.count)
            )
            : nil
        let all = lStances + rStances
        let overstrides = all.compactMap(\.overstrideCm)
        let knees = all.compactMap(\.kneeFlexionDeg)
        return (
            gct,
            overstrides.isEmpty ? nil : overstrides.reduce(0, +) / Double(overstrides.count),
            knees.isEmpty ? nil : knees.reduce(0, +) / Double(knees.count)
        )
    }
}

private struct FootAnalyzer: Sendable {
    private struct FootPoint: Sendable {
        let ts: Int64
        let fx: Double
        let fy: Double
        let heightCm: Double?
    }

    let side: Side
    private(set) var stances: [BeltContactTracker.StanceMetrics] = []
    private(set) var lastStrike: StrikePattern?

    private var history: [FootPoint] = []
    private var beltLine: (slope: Double, intercept: Double)?
    private var framesSinceFit = 0

    private var previousFrame: PoseFrame?
    private var inStance = false
    private(set) var hit: LiveMotion.Contact?
    private(set) var modeStance: (Int64, Double)?
    private var continuous = false
    private var touchdownMs: Double = 0
    private var icOverstrideCm: Double?
    private var icKneeFlexionDeg: Double?

    private static let contactThresholdCm = 3.5

    mutating func observe(
        _ f: PoseFrame,
        cmPerPx: Double,
        sinYaw: Double,
        heightCm: Double,
        minScore: Double,
        windowMs: Int64
    ) {
        let heelIdx = side == .left ? Halpe26.lHeel : Halpe26.rHeel
        let toeIdx = side == .left ? Halpe26.lBigToe : Halpe26.rBigToe
        let heel = f[heelIdx], toe = f[toeIdx]
        guard heel.score >= minScore, toe.score >= minScore else { return }

        let prior = previousFrame
        previousFrame = f
        let adjacent = prior.map { (1...150).contains(f.tsMs - $0.tsMs) } ?? false
        if !adjacent { continuous = false; modeStance = nil }
        let fx = (heel.x + toe.x) / 2
        let fy = max(heel.y, toe.y)

        // 每 10 幀重擬合一次跑帶平面下包絡線（保留最近 6 秒足底點）。
        framesSinceFit += 1
        if framesSinceFit >= 10 {
            framesSinceFit = 0
            if let fitted = fitBeltLine(cmPerPx: cmPerPx, absSinYaw: abs(sinYaw)) {
                beltLine = fitted
            }
        }

        let heightAboveBeltCm = beltLine.map { (($0.slope * fx + $0.intercept) - fy) * cmPerPx }
        let point = FootPoint(ts: f.tsMs, fx: fx, fy: fy, heightCm: heightAboveBeltCm)
        history.append(point)
        history.removeAll { $0.ts < f.tsMs - max(windowMs, 6_000) }
        stances.removeAll { $0.endTs < f.tsMs - windowMs }

        guard let line = beltLine, let hNow = heightAboveBeltCm else { return }
        // 取 ~30–60 ms 前的點計算平滑前後速度（正 = 往前擺腿，負 = 踩在跑帶上被往後帶）。
        guard let prev = history.dropLast().last(where: { f.tsMs - $0.ts >= 25 }) ?? history.dropLast().last else { return }
        let dt = Double(f.tsMs - prev.ts) / 1000.0
        guard dt > 1e-3, dt < 0.25 else { return }
        let vFwdCmPerS = ((fx - prev.fx) / dt) * cmPerPx / sinYaw

        let immediatePrev = history[history.count - 2]
        let onGround = hNow <= Self.contactThresholdCm && vFwdCmPerS < -20.0

        if !inStance && onGround {
            inStance = true
            continuous = adjacent
            touchdownMs = Self.interpolateCrossing(
                t0: Double(immediatePrev.ts), h0: immediatePrev.heightCm ?? (hNow + 2.0),
                t1: Double(f.tsMs), h1: hNow, threshold: Self.contactThresholdCm
            )
            // 觸地瞬間判定著地型態：大拇指離地高度 − 腳跟離地高度。
            if touchdownMs.isFinite { hit = LiveMotion.Contact(foot: side, time: Int64(touchdownMs), belt: true) }
            let heelH = ((line.slope * heel.x + line.intercept) - heel.y) * cmPerPx
            let toeH = ((line.slope * toe.x + line.intercept) - toe.y) * cmPerPx
            let diff = toeH - heelH
            lastStrike = diff > 1.5 ? .heel : (diff < -1.5 ? .forefoot : .midfoot)

            // 速度反向需等下一幀才確定。若前一幀已貼近跑帶，以反向前的腳位估算觸地。
            let contactFrame: PoseFrame
            if let prior, f.tsMs - prior.tsMs <= 50,
               let h = immediatePrev.heightCm, abs(h) <= Self.contactThresholdCm,
               (fx - immediatePrev.fx) / sinYaw < 0 {
                contactFrame = prior
            } else {
                contactFrame = f
            }
            let lifted = lift3DSagittalAtIC(contactFrame, cmPerPx: cmPerPx, sinYaw: sinYaw, heightCm: heightCm, minScore: minScore)
            icOverstrideCm = lifted.overstrideCm
            icKneeFlexionDeg = lifted.kneeFlexionDeg
        } else if inStance && !onGround {
            inStance = false
            let toeOffMs = Self.interpolateCrossing(
                t0: Double(immediatePrev.ts), h0: immediatePrev.heightCm ?? hNow,
                t1: Double(f.tsMs), h1: max(hNow, Self.contactThresholdCm + 0.5), threshold: Self.contactThresholdCm
            )
            let gct = toeOffMs - touchdownMs
            modeStance = continuous && (110.0...950.0).contains(gct) ? (f.tsMs, gct) : nil
            if (110.0...420.0).contains(gct) {
                stances.append(.init(
                    endTs: f.tsMs,
                    gctMs: gct,
                    overstrideCm: icOverstrideCm,
                    kneeFlexionDeg: icKneeFlexionDeg
                ))
            }
            icOverstrideCm = nil
            icKneeFlexionDeg = nil
        }
    }

    /// 3D 矢狀下肢重建：還原同側（髖、膝、踝）在跑者矢狀面（Z_前後, Y_上下）的真實公分座標。
    private func lift3DSagittalAtIC(
        _ f: PoseFrame,
        cmPerPx: Double,
        sinYaw: Double,
        heightCm: Double,
        minScore: Double
    ) -> (overstrideCm: Double?, kneeFlexionDeg: Double?) {
        let hip = f[side == .left ? Halpe26.lHip : Halpe26.rHip]
        let knee = f[side == .left ? Halpe26.lKnee : Halpe26.rKnee]
        let ankle = f[side == .left ? Halpe26.lAnkle : Halpe26.rAnkle]
        guard hip.score >= minScore, knee.score >= minScore, ankle.score >= minScore else { return (nil, nil) }

        let kneeZ = (knee.x - hip.x) * cmPerPx / sinYaw
        let kneeY = (knee.y - hip.y) * cmPerPx
        let ankZ = (ankle.x - hip.x) * cmPerPx / sinYaw
        let ankY = (ankle.y - hip.y) * cmPerPx

        // Winter (2009) 肢段長度合理性檢查（大腿 ≈ 0.245H、小腿 ≈ 0.246H），排除遮擋誤檢點。
        let thighLen = hypot(kneeZ, kneeY)
        let shankLen = hypot(ankZ - kneeZ, ankY - kneeY)
        let minSeg = 0.12 * heightCm, maxOverstride = 0.45 * heightCm
        guard thighLen >= minSeg, shankLen >= minSeg, abs(ankZ) <= maxOverstride else { return (nil, nil) }

        let dot = kneeZ * (ankZ - kneeZ) + kneeY * (ankY - kneeY)
        let cosAngle = min(max(dot / (thighLen * shankLen), -1.0), 1.0)
        let flexionDeg = acos(cosAngle) * 180 / .pi
        return (ankZ, flexionDeg)
    }

    /// 將足底 x 分箱取 92% 分位下包絡點，最小平方法擬合跑帶平面直線。
    private func fitBeltLine(cmPerPx: Double, absSinYaw: Double) -> (slope: Double, intercept: Double)? {
        guard history.count >= 40 else { return nil }
        let xs = history.map(\.fx).sorted()
        let x10 = xs[xs.count / 10], x90 = xs[xs.count * 9 / 10]
        // 腳必須有真實的前後擺動跨距（≥ 15 cm），站立不動時不擬合跑帶。
        guard (x90 - x10) * cmPerPx / max(absSinYaw, 0.3) >= 15.0 else { return nil }

        let bins = 6
        let step = (x90 - x10) / Double(bins)
        guard step > 0.5 else { return nil }
        var bx: [Double] = [], by: [Double] = []
        for b in 0..<bins {
            let lo = x10 + Double(b) * step
            let hi = b == bins - 1 ? x90 + 0.01 : lo + step
            let pts = history.filter { $0.fx >= lo && $0.fx <= hi }
            if pts.count >= 4 {
                let px = pts.map(\.fx).sorted()
                let py = pts.map(\.fy).sorted()
                bx.append(px[px.count / 2])
                by.append(py[min(py.count - 1, Int(Double(py.count - 1) * 0.92))])
            }
        }
        guard bx.count >= 3 else { return nil }
        let mx = bx.reduce(0, +) / Double(bx.count)
        let my = by.reduce(0, +) / Double(by.count)
        var num = 0.0, den = 0.0
        for i in bx.indices {
            num += (bx[i] - mx) * (by[i] - my)
            den += (bx[i] - mx) * (bx[i] - mx)
        }
        guard den > 1e-3 else { return nil }
        let slope = min(max(num / den, -0.8), 0.8)
        return (slope, my - slope * mx)
    }

    private static func interpolateCrossing(t0: Double, h0: Double, t1: Double, h1: Double, threshold: Double) -> Double {
        let dh = h1 - h0
        guard abs(dh) > 1e-6 else { return (t0 + t1) / 2 }
        let frac = min(max((threshold - h0) / dh, 0.0), 1.0)
        return t0 + frac * (t1 - t0)
    }
}
