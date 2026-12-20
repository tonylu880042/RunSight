import CoreMotion
import Foundation
import os
import RunSightDomain

/// 讀取 iPhone 陀螺儀＋加速度計融合的重力向量（`CMDeviceMotion.gravity`），
/// 供 `GaitTracker` 在相機佇列上無鎖讀取最新姿態，自動消除手機擺放歪斜（Roll）與仰俯角（Pitch）。
final class MotionMonitor: @unchecked Sendable {
    private let manager = CMMotionManager()
    private let queue: OperationQueue = {
        let q = OperationQueue()
        q.name = "runsight.motion"
        q.maxConcurrentOperationCount = 1
        q.qualityOfService = .userInitiated
        return q
    }()
    private let gravityLock = OSAllocatedUnfairLock(initialState: (gx: 0.0, gy: -1.0, gz: 0.0, valid: false))

    func start() {
        guard manager.isDeviceMotionAvailable, !manager.isDeviceMotionActive else { return }
        manager.deviceMotionUpdateInterval = 1.0 / 30.0
        let lock = gravityLock
        manager.startDeviceMotionUpdates(to: queue) { motion, _ in
            guard let g = motion?.gravity else { return }
            lock.withLock { $0 = (g.x, g.y, g.z, true) }
        }
    }

    func stop() {
        guard manager.isDeviceMotionActive else { return }
        manager.stopDeviceMotionUpdates()
    }

    func attitude(frontCamera: Bool) -> CameraAttitude {
        let g = gravityLock.withLock { $0 }
        guard g.valid else { return .level }
        return CameraAttitude.fromDeviceGravity(gx: g.gx, gy: g.gy, gz: g.gz, frontCamera: frontCamera)
    }
}
