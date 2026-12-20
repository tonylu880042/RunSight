import Foundation

/// One Euro Filter（Casiez 2012），逐元素平滑整組關鍵點座標。
/// 參數與驗證用的 tools/pose_eval/extract_keypoints.py 相同。
public struct OneEuroFilter: Sendable {
    public var minCutoff = 1.0
    public var beta = 0.05
    public var dCutoff = 1.0

    private var t: Double?
    private var x: [Double] = []
    private var dx: [Double] = []

    public init() {}

    /// t：秒。第一次呼叫原樣回傳。
    public mutating func callAsFunction(_ t: Double, _ v: [Double]) -> [Double] {
        guard let last = self.t, v.count == x.count else {
            self.t = t; x = v; dx = Array(repeating: 0, count: v.count)
            return v
        }
        let dt = max(t - last, 1e-3)
        let aD = Self.alpha(dt, dCutoff)
        for i in v.indices {
            dx[i] = aD * (v[i] - x[i]) / dt + (1 - aD) * dx[i]
            let a = Self.alpha(dt, minCutoff + beta * abs(dx[i]))
            x[i] = a * v[i] + (1 - a) * x[i]
        }
        self.t = t
        return x
    }

    private static func alpha(_ dt: Double, _ cutoff: Double) -> Double {
        let tau = 1 / (2 * .pi * cutoff)
        return 1 / (1 + tau / dt)
    }
}
