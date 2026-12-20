import Foundation

/// 都是校正旋鈕：上線後依實測資料調整。
public struct GaitConfig: Sendable {
    /// 來自 hello.ack 的 runner.height_cm；未提供時 170。
    public var heightCm = 170.0
    /// 肩中點到髖中點 ≈ 身高 × 0.288（成人約 45–50 cm），作為像素 → 公分的比例尺。
    public var torsoRatio = 0.288
    /// 手機相對跑者的架設方位（8 方位）。
    public var cameraPosition: CameraPosition = .backLeft
    /// 四個斜角方位（左後／右後／左前／右前）偏離正前／正後軸的初始水平角度（預設 40°）。
    public var obliqueDeg = 40.0
    /// 是否在斜角方位自動由雙髖寬度與腳掌投影比反推真實水平架設角（收斂範圍 20°–70°）。
    public var autoCalibrateYaw = true
    public var windowMs: Int64 = 4_000
    /// 骨盆上下移動超過此距離才算轉折點，濾掉殘餘抖動。
    public var extremumHysteresisCm = 1.0
    /// 兩腳在最近 footTravelWindowMs 內都要有這麼大的上下移動，骨盆低點才算一步。
    /// 站著揮手時骨盆也會晃出低點，但腳不動。實測跑步時每 1.5 s 最少 4.8 cm（中位 12 cm）。
    public var stepMinFootTravelCm = 3.0
    public var footTravelWindowMs: Int64 = 1_500
    /// 估計落點前後偏差用的最近步數（左右合計）。
    public var footBiasSteps = 8
    /// 軀幹像素比例尺平滑視窗（幀數）：以移動中位數抑制跑步時軀幹俯仰造成的比例尺呼吸雜訊。
    public var scaleWindowFrames = 30
    public var minScore = 0.3
    public var gestureHoldMs: Int64 = 1_000

    public init(
        heightCm: Double = 170.0,
        cameraPosition: CameraPosition = .backLeft,
        obliqueDeg: Double = 40.0,
        autoCalibrateYaw: Bool = true
    ) {
        self.heightCm = heightCm
        self.cameraPosition = cameraPosition
        self.obliqueDeg = obliqueDeg
        self.autoCalibrateYaw = autoCalibrateYaw
    }
}

/// 步態引擎，與 Android `AnalyzeGaitUseCase.kt` 逐行對應；演算法說明見該檔。
/// 每一幀呼叫 `process`，以 10 Hz 呼叫 `snapshot` 取得彙總值。
///
/// 統一水平投影模型（未鏡像畫面，α = `cameraPosition.azimuthDeg`）：
///   Δx_img ∝ ΔX_左右 · cos(α) + ΔZ_前後 · sin(α)
/// - `|cos(α)| < 0.3`（正左／正右 90°）：不輸出骨盆傾斜／下沉與落點橫向偏移；允許遠側肩髖被近側身體遮擋
/// - `|sin(α)| < 0.3`（正面／背面）：不輸出軀幹前傾與跑帶前後位置
public final class AnalyzeGaitUseCase {
    private struct Sample {
        let ts: Int64
        let pelvisY: Double
        let hipMidX: Double
        let tiltDeg: Double?
        let cmPerPx: Double
        let score: Double
        let hipScore: Double
        let footScore: Double
        let legSupport: Side?
        let ankleScore: Double
        let ankleY: (left: Double?, right: Double?)
        let contactScore: Double
        let legScore: Double
        let leanDeg: Double?
        let beltCm: Double?
        let footY: (left: Double?, right: Double?)
        let heelX: (left: Double?, right: Double?)
    }

    private final class StepRecord {
        let foot: Side?
        let valley: Sample
        var voCm: Double?
        var dropFoot: Side?
        var dropDeg: Double?
        init(foot: Side?, valley: Sample) { self.foot = foot; self.valley = valley }
    }

    private let config: GaitConfig
    private var activeObliqueDeg: Double
    private var cosYaw: Double?
    private var sinYaw: Double?
    private var yawCalibrator = YawCalibrator()
    private var modes = GaitModeTracker()
    private var motion = MotionTracker()
    private var beltContact = BeltContactTracker()
    private var beltOriginX: Double?
    public private(set) var cameraEpoch = UUID().uuidString
    private var detector = PositionMismatchDetector()
    public private(set) var suggestedPosition: CameraPosition?

    private var missingPelvisSince: Int64?
    private var framing = FramingWindow()
    private var gate = RunnerGate()
    public var runnerLock: RunnerLock { gate.state }

    public func missingFrame(at ts: Int64) {
        framing = FramingWindow()
        gate.miss(ts)
        discardWindow()
    }

    // 追蹤中斷後不可跨空窗拼接步伐、手勢或座標系。
    private func expire(_ now: Int64) {
        guard let last = samples.last, now - last.ts > 500 else { return }
        missingFrame(at: now)
    }

    private func discardWindow(keepView: Bool = false) {
        modes = GaitModeTracker()
        motion = MotionTracker()
        missingPelvisSince = nil
        guard !samples.isEmpty else { return }
        stepCount = 0
        samples.removeAll()
        steps.removeAll()
        rawOffsets.removeAll()
        recentScales.removeAll()
        lookingForValley = true
        candidate = nil
        lastPeak = nil
        pendingStep = nil
        raisedSince.removeAll()
        gestureFired.removeAll()
        beltContact = BeltContactTracker()
        beltOriginX = nil
        cameraEpoch = UUID().uuidString
        if !keepView {
            detector.reset()
            suggestedPosition = nil
        }
        yawCalibrator = YawCalibrator()
        activeObliqueDeg = config.obliqueDeg
        let rad = currentAzimuthDeg * .pi / 180
        cosYaw = abs(cos(rad)) >= 0.3 ? cos(rad) : nil
        sinYaw = abs(sin(rad)) >= 0.3 ? sin(rad) : nil
    }
    private var samples: [Sample] = []
    private var steps: [StepRecord] = []
    private var stepCount = 0
    private var rawOffsets: [(foot: Side, cm: Double)] = []
    private var recentScales: [Double] = []

    private var lookingForValley = true
    private var candidate: Sample?
    private var lastPeak: Sample?
    private var pendingStep: StepRecord?

    private var raisedSince: [Side: Int64] = [:]
    private var gestureFired: Set<Side> = []

    public init(config: GaitConfig = GaitConfig()) {
        self.config = config
        self.activeObliqueDeg = config.obliqueDeg
        let rad = config.cameraPosition.azimuthDeg(obliqueDeg: config.obliqueDeg) * .pi / 180
        let cy = cos(rad), sy = sin(rad)
        cosYaw = abs(cy) >= 0.3 ? cy : nil
        sinYaw = abs(sy) >= 0.3 ? sy : nil
    }

    /// 目前生效的水平方位角（度）；斜角自動校正後會反映收斂出的真實角度。
    public var currentAzimuthDeg: Double {
        config.cameraPosition.azimuthDeg(obliqueDeg: activeObliqueDeg)
    }

    public func process(_ f: PoseFrame, capture: RunnerObservation? = nil) -> [GaitEvent] {
        precondition(f.keypoints.count == Halpe26.count, "需要 Halpe-26 的 26 個關鍵點")
        expire(f.tsMs)
        let ls = f[Halpe26.lShoulder], rs = f[Halpe26.rShoulder]
        let lh = f[Halpe26.lHip], rh = f[Halpe26.rHip]

        let shoulders = [ls, rs].compactMap(visible)
        let hips = [lh, rh].compactMap(visible)
        guard !shoulders.isEmpty, !hips.isEmpty,
              cosYaw == nil || (shoulders.count == 2 && hips.count == 2) else {
            missingFrame(at: f.tsMs)
            return []
        }
        let observation = capture ?? RunnerObservation(f)
        framing.observe(observation.framing, at: f.tsMs)
        guard gate.accept(observation, frame: f) else {
            discardWindow()
            return []
        }
        let wasConflicted = suggestedPosition != nil
        suggestedPosition = detector.observe(f, selected: config.cameraPosition, obliqueDeg: config.obliqueDeg)
        // 方位重新一致時，不能把衝突期間的投影帶入新基準。
        if wasConflicted && suggestedPosition == nil { discardWindow(keepView: true) }
        if config.autoCalibrateYaw && config.cameraPosition.isFullMetrics {
            if let calibrated = yawCalibrator.observe(f) {
                activeObliqueDeg = calibrated
                let rad = config.cameraPosition.azimuthDeg(obliqueDeg: calibrated) * .pi / 180
                cosYaw = cos(rad)
                sinYaw = sin(rad)
            }
        }
        let hipMidX = hips.map(\.x).reduce(0, +) / Double(hips.count)
        let pelvisY = hips.map(\.y).reduce(0, +) / Double(hips.count)
        let shMidX = shoulders.map(\.x).reduce(0, +) / Double(shoulders.count)
        let shMidY = shoulders.map(\.y).reduce(0, +) / Double(shoulders.count)
        let torsoPx = hypot(shMidX - hipMidX, shMidY - pelvisY)
        if torsoPx < 1 { return [] }
        let rawCmPerPx = config.heightCm * config.torsoRatio / torsoPx
        recentScales.append(rawCmPerPx)
        if recentScales.count > max(1, config.scaleWindowFrames) { recentScales.removeFirst() }
        let sortedScales = recentScales.sorted()
        let cmPerPx = sortedScales[sortedScales.count / 2]

        // 斜角視角下水平距離被壓縮 |cos(α)|，垂直距離不受影響；純側面 cosYaw == nil 不輸出。
        let tiltDeg = abs(rh.x - lh.x) < 0.15 * torsoPx ? nil : cosYaw.map { atan2(rh.y - lh.y, abs(rh.x - lh.x) / abs($0)) * 180 / .pi }
        let visibleTorso = shoulders + hips

        if beltOriginX == nil { beltOriginX = hipMidX }
        let left = min(f[Halpe26.lHeel].score, f[Halpe26.lBigToe].score)
        let right = min(f[Halpe26.rHeel].score, f[Halpe26.rBigToe].score)
        let s = Sample(
            ts: f.tsMs, pelvisY: pelvisY, hipMidX: hipMidX, tiltDeg: tiltDeg, cmPerPx: cmPerPx,
            score: visibleTorso.map(\.score).reduce(0, +) / Double(visibleTorso.count),
            hipScore: hips.map(\.score).min() ?? 0,
            footScore: min(max(f[Halpe26.lHeel].score, f[Halpe26.lBigToe].score),
                           max(f[Halpe26.rHeel].score, f[Halpe26.rBigToe].score)),
            legSupport: legSupport(f, scale: cmPerPx),
            ankleScore: min(f[Halpe26.lAnkle].score, f[Halpe26.rAnkle].score),
            ankleY: (visible(f[Halpe26.lAnkle])?.y, visible(f[Halpe26.rAnkle])?.y),
            contactScore: min(left, right),
            legScore: max(min(left, lh.score, f[Halpe26.lKnee].score, f[Halpe26.lAnkle].score),
                          min(right, rh.score, f[Halpe26.rKnee].score, f[Halpe26.rAnkle].score)),
            // 前後方向投影係數為帶號 sin(α)（右側 +、左側 −），自動還原壓縮與左右象限正負號。
            leanDeg: sinYaw.map { atan2((shMidX - hipMidX) / $0, pelvisY - shMidY) * 180 / .pi },
            beltCm: sinYaw.map { (hipMidX - (beltOriginX ?? hipMidX)) * cmPerPx / $0 },
            footY: (footY(f, Halpe26.lHeel, Halpe26.lBigToe), footY(f, Halpe26.rHeel, Halpe26.rBigToe)),
            heelX: (visible(f[Halpe26.lHeel])?.x, visible(f[Halpe26.rHeel])?.x)
        )
        samples.append(s)
        samples.removeAll { $0.ts < s.ts - config.windowMs }
        beltContact.observe(
            f,
            cmPerPx: cmPerPx,
            sinYaw: sinYaw,
            heightCm: config.heightCm,
            minScore: config.minScore,
            windowMs: config.windowMs
        )

        var events: [GaitEvent] = []
        detectExtremum(s, &events)
        detectGesture(f, .left, Halpe26.lWrist, ls, &events)
        detectGesture(f, .right, Halpe26.rWrist, rs, &events)
        if suggestedPosition == nil {
            motion.observe(f, torso: torsoPx, sinYaw: sinYaw, events: events, belt: beltContact.latestContact)
        } else { motion = MotionTracker() }
        return events
    }

    public func snapshot(nowMs: Int64) -> GaitMetrics {
        gate.expire(nowMs)
        expire(nowMs)
        let from = nowMs - config.windowMs
        steps.removeAll { $0.valley.ts < from }
        let window = samples.filter { $0.ts >= from }

        let cadence = Self.estimateCadence(steps.map { ($0.valley.ts, $0.foot) })

        func perSide(_ values: [(Side, Double)], _ agg: ([Double]) -> Double) -> Sided<Double>? {
            let l = values.filter { $0.0 == .left }.map(\.1)
            let r = values.filter { $0.0 == .right }.map(\.1)
            return l.isEmpty || r.isEmpty ? nil : Sided(left: agg(l), right: agg(r))
        }
        let average: ([Double]) -> Double = { $0.reduce(0, +) / Double($0.count) }

        let vos = steps.compactMap(\.voCm)
        let drops = steps.compactMap { r in r.dropFoot.flatMap { f in r.dropDeg.map { (f, $0) } } }
        let stepTimes = zip(steps, steps.dropFirst()).compactMap { a, b in
            b.foot.map { ($0, Double(b.valley.ts - a.valley.ts)) }
        }

        let contact = beltContact.snapshot(nowMs: nowMs, windowMs: config.windowMs)

        let fresh = window.filter { nowMs - $0.ts <= 500 }
        func quality(_ key: KeyPath<Sample, Double>) -> Double {
            fresh.isEmpty ? 0 : min(1, max(0, average(fresh.map { $0[keyPath: key] })))
        }
        let torso = quality(\.score), hip = quality(\.hipScore)
        let feet = min(hip, quality(\.footScore)), leg = quality(\.legScore)
        // 腳趾出框時可用雙踝佐證節奏，不為落點、觸地或左右時序補值。
        let cadenceQuality = max(feet, min(hip, quality(\.ankleScore)))
        let confirmed = drops.filter { $0.0 == .left }.count >= 2 && drops.filter { $0.0 == .right }.count >= 2
        let freshSupport = feet >= 0.50 || (feet >= 0.40 && quality(\.ankleScore) >= 0.50)
        let freshLegs = fresh.filter { $0.legSupport != nil }.count >= 2 &&
            steps.contains { nowMs - $0.valley.ts <= 600 && $0.dropDeg != nil }
        let drop = confirmed && (freshSupport || freshLegs) ? perSide(drops) { $0.max()! } : nil
        let times = perSide(stepTimes, average)
        let scores: [String: Double] = [
            "cadence_spm": cadence == nil ? 0 : cadenceQuality,
            "vertical_oscillation_cm": vos.isEmpty ? 0 : min(feet, torso),
            "pelvic_tilt_deg": window.last?.tiltDeg == nil ? 0 : hip,
            "pelvic_drop_max_deg": drop == nil ? 0 : hip,
            "step_time_ms": times == nil ? 0 : feet,
            "trunk_lean_deg": sinYaw == nil ? 0 : min(hip, torso),
            "belt_position_cm": sinYaw == nil ? 0 : hip,
            "ground_contact_ms": contact.gct == nil ? 0 : quality(\.contactScore),
            "overstride_cm": contact.overstrideCm == nil ? 0 : leg,
            "knee_flexion_deg": contact.kneeFlexionDeg == nil ? 0 : leg,
        ]
        // Keep availability instantaneous, but do not ask for repositioning on a single weak stride.
        let hipThreshold = config.cameraPosition.isFullMetrics ? 65.0 : 50.0
        if config.cameraPosition.measuresLateral && stepCount >= 6 && suggestedPosition == nil &&
            (drop == nil || (hip * 100).rounded() < hipThreshold) {
            missingPelvisSince = missingPelvisSince ?? nowMs
        } else {
            missingPelvisSince = nil
        }
        let trusted = runnerLock == .locked && suggestedPosition == nil && min(torso, cadenceQuality) >= 0.5 &&
            fresh.last.map { (0...200).contains(nowMs - $0.ts) } == true
        let mode = modes.update(now: nowMs, steps: steps.suffix(4).map { $0.valley.ts },
            spm: trusted ? cadence : nil, bounce: !vos.isEmpty ? average(vos) : nil,
            supportMs: quality(\.contactScore) >= 0.5 ? beltContact.modeSupport(nowMs) : nil)
        return GaitMetrics(
            windowMs: config.windowMs,
            stepCount: stepCount,
            cadenceSpm: cadence,
            verticalOscillationCm: vos.isEmpty ? nil : average(vos),
            pelvicTiltDeg: window.last?.tiltDeg,
            pelvicDropMaxDeg: drop,
            groundContactMs: contact.gct,
            stepTimeMs: times,
            // 前傾隨步伐擺動，取視窗平均。
            trunkLeanDeg: window.compactMap(\.leanDeg).nonEmpty.map(average),
            beltPositionCm: window.compactMap(\.beltCm).nonEmpty.map(average),
            overstrideCm: contact.overstrideCm,
            kneeFlexionDeg: contact.kneeFlexionDeg,
            confidence: torso,
            cameraPosition: config.cameraPosition, cameraYawDeg: currentAzimuthDeg,
            cameraEpoch: cameraEpoch, runnerLock: runnerLock, cameraMismatch: suggestedPosition != nil,
            pelvisLimited: nowMs - (missingPelvisSince ?? nowMs) >= 600,
            framing: framing.result(at: nowMs), estimatedObliqueDeg: yawCalibrator.estimate(at: nowMs),
            metricConfidence: scores,
            motion: runnerLock == .locked && suggestedPosition == nil ? motion.snapshot(nowMs) : nil, gaitMode: mode
        )
    }

    // 只校正節奏：穩定步距中同腳相隔約兩步，可能漏了一次低點。不可補造落地事件。
    static func estimateCadence(_ events: [(Int64, Side?)]) -> Double? {
        guard events.count >= 3 else { return nil }
        let intervals = zip(events, events.dropFirst()).map { $1.0 - $0.0 }
        let span = intervals.reduce(0, +)
        guard span > 0 else { return nil }
        let typical = Double(intervals.sorted()[intervals.count / 2])
        var count = intervals.count
        if typical > 0 && intervals.filter({ abs(Double($0) / typical - 1) <= 0.25 }).count >= 5 {
            for (i, dt) in intervals.enumerated() where (1.7...2.3).contains(Double(dt) / typical) {
                if let foot = events[i].1, events[i + 1].1 == foot { count += 1 }
            }
        }
        return Double(count) * 60_000 / Double(span)
    }

    private func visible(_ k: Keypoint) -> Keypoint? { k.score >= config.minScore ? k : nil }

    /// 腳的最低點 = 腳跟與大拇指中較低者（y 較大）。
    private func footY(_ f: PoseFrame, _ heel: Int, _ toe: Int) -> Double? {
        [f[heel], f[toe]].compactMap(visible).map(\.y).max()
    }

    /// 遲滯式極值偵測：骨盆反向移動超過門檻，才確認上一個候選點是最低／最高點。
    private func detectExtremum(_ s: Sample, _ events: inout [GaitEvent]) {
        let hystPx = config.extremumHysteresisCm / s.cmPerPx
        guard let c = candidate else { candidate = s; return }
        if lookingForValley { // y 向下：最低點 = y 最大
            if s.pelvisY >= c.pelvisY { candidate = s }
            else if c.pelvisY - s.pelvisY >= hystPx { onValley(c, &events); lookingForValley = false; candidate = s }
        } else {
            if s.pelvisY <= c.pelvisY { candidate = s }
            else if s.pelvisY - c.pelvisY >= hystPx { onPeak(c); lookingForValley = true; candidate = s }
        }
    }

    private func onValley(_ v: Sample, _ events: inout [GaitEvent]) {
        guard feetMoving(until: v) else { return }
        var foot: Side?
        if let l = v.footY.left, let r = v.footY.right { foot = l > r ? .left : .right }
        stepCount += 1
        let record = StepRecord(foot: foot, valley: v)
        steps.append(record)
        pendingStep = record
        guard let foot else { return }

        events.append(.step(
            foot: foot,
            strikeTs: v.ts,
            lateralOffsetCm: lateralOffset(foot, v),
            strikePattern: beltContact.latestStrikePattern(for: foot)
        ))
    }

    /// 落點相對身體中線的橫向距離，向外為正、跨過中線為負。
    /// 帶號 `cosYaw`（後視 +、前視 −）直接統一前後視角的解剖左右方向；純側面 `cosYaw == nil` 回傳 nil。
    /// 斜角視角下腳的前後位置投影在畫面 x 上，對左右腳方向相反（右腳 +b、左腳 −b），
    /// 用最近幾步左右腳平均的差估計 b 再扣掉。
    private func lateralOffset(_ foot: Side, _ v: Sample) -> Double? {
        guard let cosYaw, let heelX = foot == .left ? v.heelX.left : v.heelX.right else { return nil }
        let q = (heelX - v.hipMidX) / cosYaw * v.cmPerPx
        let raw = foot == .right ? q : -q
        rawOffsets.append((foot, raw))
        if rawOffsets.count > config.footBiasSteps { rawOffsets.removeFirst() }
        let l = rawOffsets.filter { $0.foot == .left }.map(\.cm), r = rawOffsets.filter { $0.foot == .right }.map(\.cm)
        guard !l.isEmpty, !r.isEmpty else { return nil }
        let bias = (l.reduce(0, +) / Double(l.count) - r.reduce(0, +) / Double(r.count)) / 2
        return foot == .left ? raw - bias : raw + bias
    }

    /// 足部或雙踝須各自有足夠位移，不混合兩種不同高度的關鍵點。
    private func feetMoving(until v: Sample) -> Bool {
        let recent = samples.filter { $0.ts >= v.ts - config.footTravelWindowMs && $0.ts <= v.ts }
        func travel(_ ys: [Double]) -> Double { ys.count < 2 ? 0 : (ys.max()! - ys.min()!) * v.cmPerPx }
        func moving(_ l: [Double], _ r: [Double]) -> Bool {
            min(travel(l), travel(r)) >= config.stepMinFootTravelCm
        }
        return moving(recent.compactMap(\.footY.left), recent.compactMap(\.footY.right)) ||
            moving(recent.compactMap(\.ankleY.left), recent.compactMap(\.ankleY.right))
    }

    // 膝踝只佐證骨盆下沉的支撐側，不產生落地事件或改變原始步時。
    private func legSupport(_ f: PoseFrame, scale: Double) -> Side? {
        let lk = f[Halpe26.lKnee], rk = f[Halpe26.rKnee]
        let la = f[Halpe26.lAnkle], ra = f[Halpe26.rAnkle]
        guard min(lk.score, rk.score) >= max(0.50, config.minScore),
              min(la.score, ra.score) >= max(0.40, config.minScore),
              la.y > lk.y, ra.y > rk.y else { return nil }
        let knee = (lk.y - rk.y) * scale, ankle = (la.y - ra.y) * scale
        if knee >= 2 && ankle >= 4 { return .left }
        if knee <= -2 && ankle <= -4 { return .right }
        return nil
    }

    private func supportSide(_ stance: [Sample], valley: Sample, foot: Side?) -> Side? {
        let near = stance.filter { abs($0.ts - valley.ts) <= 70 }
        let votes = near.compactMap(\.legSupport)
        if let foot, votes.filter({ $0 != foot }).count < 2 {
            let support = stance.filter { s in
                guard let l = s.footY.left, let r = s.footY.right,
                      (foot == .left ? l - r : r - l) * s.cmPerPx >= 4 else { return false }
                if s.footScore >= 0.50 { return true }
                guard s.footScore >= 0.40, s.ankleScore >= 0.50,
                      let a = s.ankleY.left, let b = s.ankleY.right else { return false }
                return (foot == .left ? a - b : b - a) * s.cmPerPx >= 4
            }
            if support.count >= 2 { return foot }
        }
        guard let side = votes.first, votes.count >= 2, votes.allSatisfy({ $0 == side }) else { return nil }
        for s in near where s.footScore >= 0.50 {
            if let l = s.footY.left, let r = s.footY.right,
               (side == .left ? r - l : l - r) * s.cmPerPx >= 4 { return nil }
        }
        return side
    }

    private func onPeak(_ p: Sample) {
        if let step = pendingStep, let prev = lastPeak {
            step.voCm = (step.valley.pelvisY - (prev.pelvisY + p.pelvisY) / 2) * step.valley.cmPerPx
            let stance = samples.filter { abs($0.ts - step.valley.ts) <= 100 && (prev.ts...p.ts).contains($0.ts) }
            step.dropFoot = supportSide(stance, valley: step.valley, foot: step.foot)
            step.dropDeg = step.dropFoot.flatMap { foot in
                let minimum = config.cameraPosition.isFullMetrics ? 0.65 : 0.50
                let angles = stance.compactMap { s -> Double? in
                    guard s.hipScore >= minimum, let tilt = s.tiltDeg else { return nil }
                    return max(0, foot == .left ? tilt : -tilt)
                }
                return angles.sorted(by: >).dropFirst().first
            }
        }
        lastPeak = p
        pendingStep = nil
    }

    /// 手腕高過同側肩膀維持 gestureHoldMs 觸發一次；放下才重新上膛。
    private func detectGesture(_ f: PoseFrame, _ side: Side, _ wristIdx: Int, _ shoulder: Keypoint, _ events: inout [GaitEvent]) {
        let wrist = f[wristIdx]
        if shoulder.score >= config.minScore && wrist.score >= config.minScore && wrist.y < shoulder.y {
            let since = raisedSince[side] ?? f.tsMs
            raisedSince[side] = since
            if !gestureFired.contains(side) && f.tsMs - since >= config.gestureHoldMs {
                gestureFired.insert(side)
                events.append(.gesture(hand: side, holdMs: f.tsMs - since))
            }
        } else {
            raisedSince[side] = nil
            gestureFired.remove(side)
        }
    }
}

/// 依未鏡像關鍵點交叉檢查「跑者實際朝向」是否與使用者選的 `CameraPosition` 矛盾（例如左右擺反或前後選反）。
/// 只有連續 `windowSize` 幀高信心資料出現明確矛盾時才回傳建議方位，避免臨界角度誤報。
public struct PositionMismatchDetector: Sendable {
    public var minScore = 0.5
    public var windowSize = 45
    private var lastMismatch: CameraPosition?
    private var agreementFrames = 0
    private var pending: CameraPosition?
    private var pendingFrames = 0

    private var hipNorms: [Double] = []
    private var shoulderNorms: [Double?] = []
    private var footNorms: [Double] = []

    public init(minScore: Double = 0.5, windowSize: Int = 45) {
        self.minScore = minScore
        self.windowSize = windowSize
    }

    public mutating func reset() {
        lastMismatch = nil
        agreementFrames = 0
        pending = nil
        pendingFrames = 0
        hipNorms.removeAll()
        shoulderNorms.removeAll()
        footNorms.removeAll()
    }

    public mutating func observe(_ f: PoseFrame, selected: CameraPosition, obliqueDeg: Double = 40.0) -> CameraPosition? {
        guard f.keypoints.count == Halpe26.count else { return lastMismatch }
        let shoulders = [f[Halpe26.lShoulder], f[Halpe26.rShoulder]].filter { $0.score >= minScore }
        let hips = [f[Halpe26.lHip], f[Halpe26.rHip]].filter { $0.score >= minScore }
        guard !shoulders.isEmpty, !hips.isEmpty else { return lastMismatch }

        let shMidX = shoulders.map(\.x).reduce(0, +) / Double(shoulders.count)
        let shMidY = shoulders.map(\.y).reduce(0, +) / Double(shoulders.count)
        let hipMidX = hips.map(\.x).reduce(0, +) / Double(hips.count)
        let hipMidY = hips.map(\.y).reduce(0, +) / Double(hips.count)
        let torsoPx = hypot(shMidX - hipMidX, shMidY - hipMidY)
        guard torsoPx >= 20 else { return lastMismatch }

        var footDxs: [Double] = []
        if f[Halpe26.lHeel].score >= minScore && f[Halpe26.lBigToe].score >= minScore {
            footDxs.append((f[Halpe26.lBigToe].x - f[Halpe26.lHeel].x) / torsoPx)
        }
        if f[Halpe26.rHeel].score >= minScore && f[Halpe26.rBigToe].score >= minScore {
            footDxs.append((f[Halpe26.rBigToe].x - f[Halpe26.rHeel].x) / torsoPx)
        }
        guard !footDxs.isEmpty else { return lastMismatch }

        let hipNorm: Double = (f[Halpe26.lHip].score >= minScore && f[Halpe26.rHip].score >= minScore)
            ? (f[Halpe26.rHip].x - f[Halpe26.lHip].x) / torsoPx
            : 0
        let footNorm = footDxs.reduce(0, +) / Double(footDxs.count)

        shoulderNorms.append(shoulders.count == 2 && hips.count == 2
            ? (shoulders[1].x - shoulders[0].x) / torsoPx : nil)
        hipNorms.append(hipNorm)
        footNorms.append(footNorm)
        if hipNorms.count > windowSize { hipNorms.removeFirst(); shoulderNorms.removeFirst(); footNorms.removeFirst() }
        guard hipNorms.count >= windowSize else { return lastMismatch }

        let h = Self.median(hipNorms)
        let ft = Self.median(footNorms)
        let rad = selected.azimuthDeg(obliqueDeg: obliqueDeg) * .pi / 180
        let cosA = cos(rad), sinA = sin(rad)

        let frontBackFlip = (cosA > 0.3 && h < -0.14) || (cosA < -0.3 && h > 0.14)
        let leftRightFlip = (sinA > 0.3 && ft < -0.14) || (sinA < -0.3 && ft > 0.14)
        let widths = shoulderNorms.compactMap { $0 }.sorted()
        // 側面偏轉時仍可見少量髖寬。足部側向投影強，且肩髖都窄時保留側面。
        let nearSide = abs(ft) >= 0.25 && abs(h) < 0.28 && widths.count > windowSize / 2 &&
            abs(widths[widths.count / 2]) < 0.35
        let centerVsSide = (abs(sinA) < 0.3 && abs(ft) > 0.22) || (abs(cosA) < 0.3 && abs(h) > 0.22 && !nearSide)
        let straightView = selected.isFullMetrics && abs(h) > 0.35 && abs(ft) < 0.08
        // 接近側面時髖投影會縮短。雙肩仍支持所選前後方向時，不能只靠窄髖判純側。
        let sideView = selected.isFullMetrics && widths.count > windowSize / 2
            && widths[widths.count / 2] * (cosA > 0 ? 1.0 : -1.0) <= 0.10
            && abs(h) < 0.08 && abs(ft) > 0.32
        guard frontBackFlip || leftRightFlip || centerVsSide || straightView || sideView else {
            // 邊界視角短暫恢復時，避免反覆解除衝突並重建基準。
            pending = nil
            pendingFrames = 0
            if lastMismatch != nil {
                agreementFrames += 1
                // 已偵測到轉向時，邊界角度需持續更久，避免反覆重建基準。
                let required = abs(cosA) < 0.3 && abs(h) > 0.22 && nearSide ? 20 : 8
                if agreementFrames >= required { lastMismatch = nil }
            }
            return lastMismatch
        }
        agreementFrames = 0

        let fb = h > 0.12 ? 1 : (h < -0.12 ? -1 : 0)
        let lr = ft > 0.12 ? 1 : (ft < -0.12 ? -1 : 0)
        let inferred: CameraPosition? = switch (fb, lr) {
        case (1, 0): .back
        case (1, 1): .backRight
        case (0, 1): .right
        case (-1, 1): .frontRight
        case (-1, 0): .front
        case (-1, -1): .frontLeft
        case (0, -1): .left
        case (1, -1): .backLeft
        default: nil
        }
        // 矛盾立即暫停，移動中需連續六次支持同一新方位才替換畫面上的建議。
        guard let inferred, inferred != selected else { return lastMismatch }
        pendingFrames = pending == inferred ? pendingFrames + 1 : 1
        pending = inferred
        if lastMismatch == nil || pendingFrames >= 6 { lastMismatch = inferred }
        return lastMismatch
    }

    private static func median(_ xs: [Double]) -> Double {
        let s = xs.sorted()
        return s[s.count / 2]
    }
}

/// 連續水平角自動校正（Auto-Yaw Calibration）：
/// 在四個斜角方位下，利用雙髖橫向投影寬度（∝ |cos θ|）與腳掌前後投影長度（∝ |sin θ|）的無因次比值，
/// 自動收斂真實水平偏角 θ ∈ [20°, 70°]，消除使用者實際架設在 25° 或 60° 時與預設 40° 的比例誤差。
struct YawCalibrator: Sendable {
    /// 人體計測常數：腳跟至大拇指長度（≈ 0.13H）與雙髖關節間距（≈ 0.175H）之比 ≈ 0.74。
    private static let footToHipAnatomicalRatio = 0.74
    private var hipWidths: [Double] = []
    private var footLengths: [Double] = []
    private var smoothedDeg: Double?
    private var lastEstimate: Int64?
    func estimate(at now: Int64) -> Double? {
        guard let lastEstimate, now - lastEstimate <= 1000 else { return nil }
        return smoothedDeg
    }

    mutating func observe(_ f: PoseFrame) -> Double? {
        let lh = f[Halpe26.lHip], rh = f[Halpe26.rHip]
        guard lh.score >= 0.5, rh.score >= 0.5 else { return smoothedDeg }
        var feet: [Double] = []
        if f[Halpe26.lHeel].score >= 0.5 && f[Halpe26.lBigToe].score >= 0.5 {
            feet.append(abs(f[Halpe26.lBigToe].x - f[Halpe26.lHeel].x))
        }
        if f[Halpe26.rHeel].score >= 0.5 && f[Halpe26.rBigToe].score >= 0.5 {
            feet.append(abs(f[Halpe26.rBigToe].x - f[Halpe26.rHeel].x))
        }
        guard let footPx = feet.max(), footPx > 2 else { return smoothedDeg }
        let hipPx = abs(rh.x - lh.x)
        guard hipPx > 2 else { return smoothedDeg }

        hipWidths.append(hipPx)
        footLengths.append(footPx)
        if hipWidths.count > 120 { hipWidths.removeFirst(); footLengths.removeFirst() }
        guard hipWidths.count >= 20 else { return smoothedDeg }

        lastEstimate = f.tsMs
        let hipRef = Self.percentile70(hipWidths)
        let footRef = Self.percentile70(footLengths)
        let rawDeg = min(max(atan2(footRef / Self.footToHipAnatomicalRatio, hipRef) * 180 / .pi, 20.0), 70.0)
        if let prev = smoothedDeg {
            smoothedDeg = prev * 0.85 + rawDeg * 0.15
        } else {
            smoothedDeg = rawDeg
        }
        return smoothedDeg
    }

    private static func percentile70(_ xs: [Double]) -> Double {
        let s = xs.sorted()
        let idx = min(s.count - 1, Int(Double(s.count - 1) * 0.70))
        return s[idx]
    }
}

private extension Array {
    var nonEmpty: Self? { isEmpty ? nil : self }
}
