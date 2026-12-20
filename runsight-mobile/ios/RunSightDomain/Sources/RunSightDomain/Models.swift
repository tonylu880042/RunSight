import Foundation

public enum Side: Equatable, Sendable { case left, right }

/// 觸地瞬間的足部著地型態（由腳跟與大拇指相對跑帶平面的高度差判定）。
public enum StrikePattern: String, Equatable, Sendable {
    case heel = "heel"
    case midfoot = "midfoot"
    case forefoot = "forefoot"
}

/// 手機相對跑者的架設方位（跑者面向正前方）。
/// 方位角 `azimuthDeg` 定義：正後 0°、正右 +90°、正前 180°、正左 −90°。
public enum CameraPosition: String, CaseIterable, Sendable {
    case front = "front"
    case frontRight = "front_right"
    case right = "right"
    case backRight = "back_right"
    case back = "back"
    case backLeft = "back_left"
    case left = "left"
    case frontLeft = "front_left"

    /// 水平方位角（度）。斜角位置以 `obliqueDeg`（預設 40°，偏離正前／正後）計算。
    public func azimuthDeg(obliqueDeg: Double = 40.0) -> Double {
        switch self {
        case .back: 0
        case .backRight: obliqueDeg
        case .right: 90
        case .frontRight: 180 - obliqueDeg
        case .front: 180
        case .frontLeft: -(180 - obliqueDeg)
        case .left: -90
        case .backLeft: -obliqueDeg
        }
    }

    /// 是否能觀測左右橫向指標（骨盆傾斜／下沉、落點橫向偏移）。正左／正右側面無橫向分量。
    public var measuresLateral: Bool { self != .left && self != .right }

    /// 是否能觀測前後縱向指標（軀幹前傾、跑帶前後位置）。正面／背面無前後分量。
    public var measuresSagittal: Bool { self != .front && self != .back }

    /// 四個斜角黃金位置：可同時觀測全部跑姿指標。
    public var isFullMetrics: Bool { measuresLateral && measuresSagittal }
}

public struct Sided<T: Sendable>: Sendable {
    public let left: T
    public let right: T
    public init(left: T, right: T) { self.left = left; self.right = right }
}

public struct Keypoint: Sendable {
    public let x: Double
    public let y: Double
    public let score: Double
    public init(x: Double, y: Double, score: Double) { self.x = x; self.y = y; self.score = score }
}

/// 相機重力姿態（由 iOS `CoreMotion` 或 Android `SensorManager` 提供），
/// 用於在步態分析前消除手機左右歪斜（Roll）與仰俯拍（Pitch）造成的角度偏移與垂直比例尺壓縮。
public struct CameraAttitude: Equatable, Sendable {
    /// 未鏡像影像平面內的重力歪斜角（弧度）：`roll = atan2(gcx, gcy)`。
    public let rollRad: Double
    /// 相機光軸仰俯角（弧度）：正值為往上仰拍，負值為往下俯拍。
    public let pitchRad: Double

    public static let level = CameraAttitude(rollRad: 0, pitchRad: 0)

    public init(rollRad: Double = 0, pitchRad: Double = 0) {
        self.rollRad = rollRad
        self.pitchRad = pitchRad
    }

    /// 由裝置重力向量（指向地心，單位 G；直立時 `gx ≈ 0, gy ≈ -1, gz ≈ 0`）換算至未鏡像直式影像座標系。
    public static func fromDeviceGravity(gx: Double, gy: Double, gz: Double, frontCamera: Bool) -> CameraAttitude {
        let gcx = frontCamera ? -gx : gx
        let gcy = -gy
        let gcz = frontCamera ? gz : -gz
        let planar = hypot(gcx, gcy)
        guard planar >= 0.35 else { return .level }
        return CameraAttitude(rollRad: atan2(gcx, gcy), pitchRad: atan2(-gcz, planar))
    }
}

/// 影像座標（px，y 向下），Halpe-26 順序，已經過 One Euro Filter。
public struct PoseFrame: Sendable {
    public let tsMs: Int64
    public let keypoints: [Keypoint]
    public init(tsMs: Int64, keypoints: [Keypoint]) { self.tsMs = tsMs; self.keypoints = keypoints }
    public subscript(i: Int) -> Keypoint { keypoints[i] }

    /// 依重力姿態將關鍵點旋轉回真實世界水平／垂直線，並還原仰俯拍（Pitch）造成的垂直投影縮短。
    public func leveled(by attitude: CameraAttitude, centerX: Double = 360, centerY: Double = 640) -> PoseFrame {
        if abs(attitude.rollRad) < 1e-4 && abs(attitude.pitchRad) < 1e-4 { return self }
        let dxg = sin(attitude.rollRad), dyg = cos(attitude.rollRad)
        let cosPitch = max(cos(attitude.pitchRad), 0.5)
        let corrected = keypoints.map { k -> Keypoint in
            guard k.score > 0 else { return k }
            let dx = k.x - centerX, dy = k.y - centerY
            let rx = centerX + dx * dyg - dy * dxg
            let ry = centerY + (dx * dxg + dy * dyg) / cosPitch
            return Keypoint(x: rx, y: ry, score: k.score)
        }
        return PoseFrame(tsMs: tsMs, keypoints: corrected)
    }
}

public enum Halpe26 {
    public static let nose = 0
    public static let lShoulder = 5, rShoulder = 6
    public static let lElbow = 7, rElbow = 8
    public static let lWrist = 9, rWrist = 10
    public static let lHip = 11, rHip = 12
    public static let lKnee = 13, rKnee = 14
    public static let lAnkle = 15, rAnkle = 16
    public static let lBigToe = 20, rBigToe = 21
    public static let lHeel = 24, rHeel = 25
    public static let count = 26
}

/// 對應協議 `gait.metrics`。
public struct GaitMetrics: Sendable {
    public let windowMs: Int64
    public let stepCount: Int
    public let cadenceSpm: Double?
    public let verticalOscillationCm: Double?
    public let pelvicTiltDeg: Double?
    public let pelvicDropMaxDeg: Sided<Double>?
    public let groundContactMs: Sided<Double>?
    public let stepTimeMs: Sided<Double>?
    /// 軀幹前傾（+ = 前傾）。
    public let trunkLeanDeg: Double?
    /// 骨盆前後位置（+ = 往前），原點任意，只看與基準的差。
    public let beltPositionCm: Double?
    /// 觸地瞬間支撐腳踝落在同側髖關節前方的水平距離（cm，+ = 在髖前方；過大代表 Overstriding 煞車步）。
    public let overstrideCm: Double?
    /// 觸地瞬間支撐腿的 3D 矢狀膝關節屈曲角（度，0° = 完全打直鎖死，15°–25° = 微彎吸震）。
    public let kneeFlexionDeg: Double?
    public let confidence: Double
    public let cameraPosition: CameraPosition
    public let cameraYawDeg: Double
    public let cameraEpoch: String
    public let runnerLock: RunnerLock
    public let cameraMismatch: Bool
    let pelvisLimited: Bool
    public let framing: Framing
    public let estimatedObliqueDeg: Double?
    public let motion: LiveMotion?
    public let gaitMode: GaitMode
    public let metricConfidence: [String: Double]

    public init(
        windowMs: Int64,
        stepCount: Int,
        cadenceSpm: Double?,
        verticalOscillationCm: Double?,
        pelvicTiltDeg: Double?,
        pelvicDropMaxDeg: Sided<Double>?,
        groundContactMs: Sided<Double>? = nil,
        stepTimeMs: Sided<Double>?,
        trunkLeanDeg: Double?,
        beltPositionCm: Double?,
        overstrideCm: Double? = nil,
        kneeFlexionDeg: Double? = nil,
        confidence: Double,
        cameraPosition: CameraPosition,
        cameraYawDeg: Double,
        cameraEpoch: String,
        runnerLock: RunnerLock = .locked,
        cameraMismatch: Bool,
        pelvisLimited: Bool = false, framing: Framing = .unknown, estimatedObliqueDeg: Double? = nil,
        metricConfidence: [String: Double], motion: LiveMotion? = nil, gaitMode: GaitMode = .unknown
    ) {
        self.windowMs = windowMs
        self.stepCount = stepCount
        self.cadenceSpm = cadenceSpm
        self.verticalOscillationCm = verticalOscillationCm
        self.pelvicTiltDeg = pelvicTiltDeg
        self.pelvicDropMaxDeg = pelvicDropMaxDeg
        self.groundContactMs = groundContactMs
        self.stepTimeMs = stepTimeMs
        self.trunkLeanDeg = trunkLeanDeg
        self.beltPositionCm = beltPositionCm
        self.overstrideCm = overstrideCm
        self.kneeFlexionDeg = kneeFlexionDeg
        self.confidence = confidence
        self.cameraPosition = cameraPosition
        self.cameraYawDeg = cameraYawDeg
        self.cameraEpoch = cameraEpoch
        self.runnerLock = runnerLock
        self.cameraMismatch = cameraMismatch
        self.pelvisLimited = pelvisLimited
        self.framing = framing
        self.estimatedObliqueDeg = estimatedObliqueDeg
        self.motion = motion
        self.gaitMode = gaitMode
        self.metricConfidence = metricConfidence
    }
}

public enum GaitEvent: Sendable {
    /// 對應協議 `gait.step`。
    case step(foot: Side, strikeTs: Int64, lateralOffsetCm: Double?, strikePattern: StrikePattern? = nil)
    /// 對應協議 `gesture`（hand_raise）。
    case gesture(hand: Side, holdMs: Int64)
}

/// 實作：AVFoundation + CoreML 推論，以及 Mock 產生器。
public protocol PoseSource: Sendable {
    var frames: AsyncStream<PoseFrame> { get }
}
