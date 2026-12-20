import CoreImage
import CoreML
import RunSightDomain
import Vision

/// Two-stage 骨架推論，與 tools/pose_eval/extract_keypoints.py 相同流程：
///   Stage 1：Vision 人體框（取代 YOLOX），跑步機中央 ROI 內取最大框、外擴 15%
///   Stage 2：RTMPose-s Halpe-26（CoreML FP32，與 ONNX 輸出一致），rtmlib 的前後處理
/// 只在相機佇列上呼叫，不是執行緒安全。
final class PoseEstimator {
    enum PoseError: LocalizedError {
        case modelNotFound
        case pixelBufferAllocationFailed
        case invalidModelOutput

        var errorDescription: String? {
            switch self {
            case .modelNotFound: "RTMPoseHalpe26.mlmodelc not found in app bundle."
            case .pixelBufferAllocationFailed: "Failed to allocate CoreML input pixel buffer."
            case .invalidModelOutput: "Invalid SimCC tensor output from pose model."
            }
        }
    }

    static let inputW = 192, inputH = 256

    private let model: MLModel
    private let ci = CIContext(options: [.cacheIntermediates: false, .workingColorSpace: NSNull()])
    private var input: CVPixelBuffer
    private let detect = VNDetectHumanRectanglesRequest()
    private let roi = 0.15...0.85

    init() throws {
        guard let url = Bundle.main.url(forResource: "RTMPoseHalpe26", withExtension: "mlmodelc") else {
            throw PoseError.modelNotFound
        }
        model = try MLModel(contentsOf: url)
        var buf: CVPixelBuffer?
        let status = CVPixelBufferCreate(
            nil, Self.inputW, Self.inputH, kCVPixelFormatType_32BGRA,
            [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &buf
        )
        guard status == kCVReturnSuccess, let buf else {
            throw PoseError.pixelBufferAllocationFailed
        }
        input = buf
        detect.upperBodyOnly = false
        #if targetEnvironment(simulator)
        // 模擬器沒有 Neural Engine，Vision 預設裝置建不出推論環境：指定 CPU。
        if let stages = try? detect.supportedComputeStageDevices {
            for (stage, devices) in stages {
                if let cpu = devices.first(where: { if case .cpu = $0 { true } else { false } }) { detect.setComputeDevice(cpu, for: stage) }
            }
        }
        #endif
    }

    /// 人框（影像像素、左上原點），已外擴 15%。沒人 → nil。
    /// `tracking`：上一次鎖定的人框。有值時優先延續同一位跑者（IoU ＋ 中心距離評分），
    /// 避免並排跑步機上更高大或靠近鏡頭的路人短暫入鏡時「跳框」；只有原跑者消失時才重新取 ROI 內最大框。
    func person(in frame: CVPixelBuffer, tracking previous: CGRect? = nil) -> CGRect? {
        let w = Double(CVPixelBufferGetWidth(frame)), h = Double(CVPixelBufferGetHeight(frame))
        do { try VNImageRequestHandler(cvPixelBuffer: frame, orientation: .up).perform([detect]) } catch {
            #if DEBUG
            print("person detection failed: \(error)")
            #endif
        }
        let boxes = (detect.results ?? []).map { o in
            // Vision 是正規化座標、左下原點。
            CGRect(x: o.boundingBox.minX * w, y: (1 - o.boundingBox.maxY) * h,
                   width: o.boundingBox.width * w, height: o.boundingBox.height * h)
        }
        let picked: CGRect?
        if let previous, !previous.isEmpty {
            // 外擴前的舊框（還原 15% padding）用來和新偵測比對。
            let prevCore = previous.insetBy(dx: previous.width * 0.065, dy: previous.height * 0.065)
            let diag = hypot(prevCore.width, prevCore.height)
            let scored = boxes.map { b -> (CGRect, Double) in
                let inter = b.intersection(prevCore)
                let iou = inter.isNull ? 0 : Double(inter.width * inter.height) / Double(b.width * b.height + prevCore.width * prevCore.height - inter.width * inter.height)
                let dist = hypot(b.midX - prevCore.midX, b.midY - prevCore.midY) / max(diag, 1)
                return (b, iou - 0.5 * dist)
            }
            if let best = scored.max(by: { $0.1 < $1.1 }), best.1 > 0.05 {
                picked = best.0
            } else {
                picked = Self.largestInROI(boxes, width: w, roi: roi)
            }
        } else {
            picked = Self.largestInROI(boxes, width: w, roi: roi)
        }
        guard let best = picked else { return nil }
        return best.insetBy(dx: -best.width * 0.075, dy: -best.height * 0.075)
            .intersection(CGRect(x: 0, y: 0, width: w, height: h))
    }

    private static func largestInROI(_ boxes: [CGRect], width w: Double, roi: ClosedRange<Double>) -> CGRect? {
        boxes.filter { roi.contains($0.midX / w) }.max(by: { $0.width * $0.height < $1.width * $1.height })
    }

    /// 26 個關鍵點（影像像素、左上原點）。
    func keypoints(in frame: CVPixelBuffer, box: CGRect) throws -> [Keypoint] {
        // rtmlib bbox_xyxy2cs(padding=1.25) + top_down_affine：固定 192:256 比例、無旋轉。
        var sw = box.width * 1.25, sh = box.height * 1.25
        let aspect = Double(Self.inputW) / Double(Self.inputH)
        if sw > sh * aspect { sh = sw / aspect } else { sw = sh * aspect }
        let x0 = box.midX - sw / 2, y0 = box.midY - sh / 2

        // CIImage 是左下原點；框外補黑，與 cv2.warpAffine 的預設邊界相同。
        let fh = Double(CVPixelBufferGetHeight(frame))
        let sx = Double(Self.inputW) / sw, sy = Double(Self.inputH) / sh
        let crop = CIImage(cvPixelBuffer: frame)
            .transformed(by: CGAffineTransform(translationX: -x0, y: -(fh - y0 - sh)).concatenating(.init(scaleX: sx, y: sy)))
            .composited(over: CIImage(color: .black))
            .cropped(to: CGRect(x: 0, y: 0, width: Self.inputW, height: Self.inputH))
        ci.render(crop, to: input)

        let out = try model.prediction(from: MLDictionaryFeatureProvider(dictionary: ["image": MLFeatureValue(pixelBuffer: input)]))
        guard let simX = out.featureValue(for: "simcc_x")?.multiArrayValue,
              let simY = out.featureValue(for: "simcc_y")?.multiArrayValue,
              simX.dataType == .float32, simY.dataType == .float32,
              simX.shape.count >= 3, simY.shape.count >= 3
        else {
            throw PoseError.invalidModelOutput
        }
        return (0..<Halpe26.count).map { k in
            let (lx, vx) = argmax(simX, k), (ly, vy) = argmax(simY, k)
            // SimCC split ratio 2；locs / 2 / input_size * scale + (center - scale / 2)
            return Keypoint(x: Double(lx) / 2 / sx + x0, y: Double(ly) / 2 / sy + y0, score: Double(vx + vy) / 2)
        }
    }

    private func argmax(_ a: MLMultiArray, _ k: Int) -> (Int, Float) {
        let n = a.shape[2].intValue, stride = a.strides[1].intValue
        return a.withUnsafeBufferPointer(ofType: Float.self) { p in
            var best = 0, v = -Float.infinity
            for i in 0..<n where p[k * stride + i] > v { v = p[k * stride + i]; best = i }
            return (best, v)
        }
    }
}
