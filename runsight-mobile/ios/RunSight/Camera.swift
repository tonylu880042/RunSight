import AVFoundation
import QuartzCore

/// 前或後鏡頭（支援 1x 廣角與 0.5x 超廣角），直式 720x1280、30 fps。
/// 同一個 session 同時掃 QR 與輸出影格；配對後關掉 QR 掃描。
/// 所有 AVCaptureSession 與硬體設定統一在 `queue` 上序列執行，避免阻塞主執行緒或發生競態。
final class Camera: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate, AVCaptureMetadataOutputObjectsDelegate {
    enum Lens: String, CaseIterable, Sendable {
        case ultraWide = "0.5x"
        case wide = "1x"

        var deviceType: AVCaptureDevice.DeviceType {
            switch self {
            case .ultraWide: .builtInUltraWideCamera
            case .wide: .builtInWideAngleCamera
            }
        }
    }

    enum Access: Equatable, Sendable {
        case pending
        case ready
        case denied
        case unavailable
    }

    struct State: Equatable, Sendable {
        var access: Access = .pending
        var position: AVCaptureDevice.Position = .back
        var lens: Lens = .wide
        var hasUltraWide = false
        /// 實際鎖定的硬體幀率（60 或 30）。
        var fps: Int = 30
    }

    let session = AVCaptureSession()
    let queue = DispatchQueue(label: "runsight.camera", qos: .userInteractive)
    /// 主執行緒。
    var onQR: ((String) -> Void)?
    /// 相機佇列。tsMs 為 epoch 毫秒。
    var onFrame: ((CVPixelBuffer, Int64) -> Void)?
    /// 與影格共用序列佇列，在新鏡頭的第一幀之前更新座標系。
    var onCaptureChange: ((Lens, Bool) -> Void)?

    private let metadata = AVCaptureMetadataOutput()
    private let video = AVCaptureVideoDataOutput()
    private var input: AVCaptureDeviceInput?
    private var outputsConfigured = false
    private var wantScanning = false
    private var currentPosition: AVCaptureDevice.Position = .back
    private var currentLens: Lens = .wide
    private var currentFps = 30
    /// 相機時間（host clock，秒）→ epoch 毫秒。
    private let epochOffsetMs = Date().timeIntervalSince1970 * 1000 - CACurrentMediaTime() * 1000

    var scanning: Bool {
        get { wantScanning }
        set {
            wantScanning = newValue
            queue.async { self.applyScanning() }
        }
    }

    /// 檢查／請求相機權限並在相機佇列啟動 session。結果回傳至主執行緒。
    func start(
        position: AVCaptureDevice.Position,
        lens: Lens,
        completion: @escaping @MainActor (State) -> Void
    ) {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            configureSession(position: position, lens: lens, completion: completion)
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { granted in
                if granted {
                    self.configureSession(position: position, lens: lens, completion: completion)
                } else {
                    Task { @MainActor in completion(State(access: .denied, position: position, lens: lens)) }
                }
            }
        case .denied, .restricted:
            Task { @MainActor in completion(State(access: .denied, position: position, lens: lens)) }
        @unknown default:
            Task { @MainActor in completion(State(access: .unavailable, position: position, lens: lens)) }
        }
    }

    /// 切換前／後鏡頭或 1x／0.5x 焦段。若目標組合不存在（例如前鏡頭無 0.5x），自動退回該方向的 1x。
    func switchCapture(
        position: AVCaptureDevice.Position,
        lens: Lens,
        completion: @escaping @MainActor (State) -> Void
    ) {
        queue.async {
            guard !(position == self.currentPosition && lens == self.currentLens && self.input != nil) else {
                let state = self.currentState(access: self.input == nil ? .unavailable : .ready)
                Task { @MainActor in completion(state) }
                return
            }
            guard let (newInput, actualPos, actualLens) = Self.resolveInput(position: position, lens: lens, allowFallbackPosition: false) else {
                let state = self.currentState(access: self.input == nil ? .unavailable : .ready)
                Task { @MainActor in completion(state) }
                return
            }

            let oldInput = self.input
            self.session.beginConfiguration()
            if let oldInput { self.session.removeInput(oldInput) }
            if self.session.canAddInput(newInput) {
                self.session.addInput(newInput)
                self.input = newInput
                self.currentPosition = actualPos
                self.currentLens = actualLens
                self.onCaptureChange?(actualLens, actualPos == .front)
                self.configure(newInput.device)
            } else if let oldInput, self.session.canAddInput(oldInput) {
                self.session.addInput(oldInput)
                self.configure(oldInput.device)
            }
            self.session.commitConfiguration()
            self.applyScanning()

            let state = self.currentState(access: .ready)
            Task { @MainActor in completion(state) }
        }
    }

    /// App 進背景時暫停、回前景時恢復（省電並避免背景佔用相機）。
    func setRunning(_ running: Bool) {
        queue.async {
            guard self.input != nil else { return }
            if running && !self.session.isRunning {
                self.session.startRunning()
            } else if !running && self.session.isRunning {
                self.session.stopRunning()
            }
        }
    }

    private func configureSession(
        position: AVCaptureDevice.Position,
        lens: Lens,
        completion: @escaping @MainActor (State) -> Void
    ) {
        queue.async {
            guard let (newInput, actualPos, actualLens) = Self.resolveInput(position: position, lens: lens, allowFallbackPosition: true) else {
                Task { @MainActor in completion(State(access: .unavailable, position: position, lens: lens)) }
                return
            }

            self.session.beginConfiguration()
            self.session.sessionPreset = .hd1280x720
            if let old = self.input { self.session.removeInput(old) }
            if self.session.canAddInput(newInput) {
                self.session.addInput(newInput)
                self.input = newInput
                self.currentPosition = actualPos
                self.currentLens = actualLens
                self.onCaptureChange?(actualLens, actualPos == .front)
            }

            if !self.outputsConfigured {
                self.video.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
                self.video.alwaysDiscardsLateVideoFrames = true
                self.video.setSampleBufferDelegate(self, queue: self.queue)
                if self.session.canAddOutput(self.video) { self.session.addOutput(self.video) }

                if self.session.canAddOutput(self.metadata) {
                    self.session.addOutput(self.metadata)
                    self.metadata.setMetadataObjectsDelegate(self, queue: .main)
                }
                self.outputsConfigured = true
            }

            self.configure(newInput.device)
            self.session.commitConfiguration()
            self.applyScanning()
            if !self.session.isRunning { self.session.startRunning() }

            let state = self.currentState(access: .ready)
            Task { @MainActor in completion(state) }
        }
    }

    private func currentState(access: Access) -> State {
        State(
            access: access,
            position: currentPosition,
            lens: currentLens,
            hasUltraWide: Self.device(currentPosition, .ultraWide) != nil,
            fps: currentFps
        )
    }

    private func applyScanning() {
        guard outputsConfigured else { return }
        let types: [AVMetadataObject.ObjectType] = wantScanning && metadata.availableMetadataObjectTypes.contains(.qr) ? [.qr] : []
        if metadata.metadataObjectTypes != types {
            metadata.metadataObjectTypes = types
        }
    }

    private static func device(_ position: AVCaptureDevice.Position, _ lens: Lens) -> AVCaptureDevice? {
        AVCaptureDevice.default(lens.deviceType, for: .video, position: position)
    }

    private static func resolveInput(
        position: AVCaptureDevice.Position,
        lens: Lens,
        allowFallbackPosition: Bool
    ) -> (AVCaptureDeviceInput, AVCaptureDevice.Position, Lens)? {
        var candidates: [(AVCaptureDevice.Position, Lens)] = [(position, lens)]
        if lens != .wide { candidates.append((position, .wide)) }
        if allowFallbackPosition {
            let other: AVCaptureDevice.Position = position == .front ? .back : .front
            candidates.append((other, .wide))
        }
        for (pos, l) in candidates {
            if let dev = device(pos, l), let input = try? AVCaptureDeviceInput(device: dev) {
                return (input, pos, l)
            }
        }
        return nil
    }

    /// 換輸入後連線會重建，旋轉與鏡像要重設；鎖定硬體幀率前必須確認成功取得 lock 與格式支援。
    private func configure(_ device: AVCaptureDevice) {
        if let c = video.connection(with: .video) {
            if c.isVideoRotationAngleSupported(90) { c.videoRotationAngle = 90 }
            // 前鏡頭也送不鏡像的畫面：鏡像會讓姿勢模型左右顛倒（左右腳、骨盆下沉、方位判別都會反）。
            if c.isVideoMirroringSupported {
                c.automaticallyAdjustsVideoMirroring = false
                c.isVideoMirrored = false
            }
        }
        // 優先 720p 60 fps（16.7 ms 時間解析度，觸地時間 GCT 量測所需）；不支援的鏡頭退回 30 fps。
        func supports(_ format: AVCaptureDevice.Format, _ fps: Double) -> Bool {
            format.videoSupportedFrameRateRanges.contains { $0.minFrameRate <= fps && fps <= $0.maxFrameRate }
        }
        func is720p(_ format: AVCaptureDevice.Format) -> Bool {
            let d = CMVideoFormatDescriptionGetDimensions(format.formatDescription)
            return d.width == 1280 && d.height == 720
        }
        guard (try? device.lockForConfiguration()) != nil else { return }
        defer { device.unlockForConfiguration() }
        if !supports(device.activeFormat, 60),
           let f60 = device.formats.first(where: { is720p($0) && supports($0, 60) }) {
            device.activeFormat = f60
        }
        let target: Int32 = supports(device.activeFormat, 60) ? 60 : 30
        guard supports(device.activeFormat, Double(target)) else { return }
        let duration = CMTime(value: 1, timescale: target)
        device.activeVideoMinFrameDuration = duration
        device.activeVideoMaxFrameDuration = duration
        currentFps = Int(target)
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sample: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard let buf = CMSampleBufferGetImageBuffer(sample) else { return }
        let ts = CMSampleBufferGetPresentationTimeStamp(sample).seconds * 1000 + epochOffsetMs
        onFrame?(buf, Int64(ts))
    }

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
        for case let o as AVMetadataMachineReadableCodeObject in objects {
            if let s = o.stringValue { onQR?(s) }
        }
    }

    /// 開發用：把影片檔當成相機（模擬器測試）。依影片時間戳推進，跟不上時不丟幀。
    func replay(_ url: URL) {
        queue.async {
            let asset = AVURLAsset(url: url)
            let sema = DispatchSemaphore(value: 0)
            var composition: AVVideoComposition?
            var track: AVAssetTrack?
            Task {
                track = try? await asset.loadTracks(withMediaType: .video).first
                composition = try? await AVVideoComposition.videoComposition(withPropertiesOf: asset)
                sema.signal()
            }
            sema.wait()
            guard let track, let reader = try? AVAssetReader(asset: asset) else { return }
            // 套用影片的旋轉資訊，輸出與手機直拍相同的直式畫面。
            let out = AVAssetReaderVideoCompositionOutput(
                videoTracks: [track], videoSettings: [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA])
            out.videoComposition = composition
            reader.add(out)
            reader.startReading()
            let startMs = Date().timeIntervalSince1970 * 1000
            while let sample = out.copyNextSampleBuffer(), let buf = CMSampleBufferGetImageBuffer(sample) {
                let ptsMs = CMSampleBufferGetPresentationTimeStamp(sample).seconds * 1000
                let wait = startMs + ptsMs - Date().timeIntervalSince1970 * 1000
                if wait > 0 { Thread.sleep(forTimeInterval: wait / 1000) }
                self.onFrame?(buf, Int64(startMs + ptsMs))
            }
            print("replay finished")
        }
    }
}
