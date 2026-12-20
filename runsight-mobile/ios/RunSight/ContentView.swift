import AVFoundation
import RunSightDomain
import SwiftUI

struct ContentView: View {
    let model: AppModel
    @State private var showingSetup = false

    private var lang: AppLanguage { model.language }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if model.cameraAccess == .ready {
                CameraPreview(session: model.camera.session, front: model.frontCamera, lens: model.lens)
                    .ignoresSafeArea()
            }
            SkeletonOverlay(points: model.skeleton, imageSize: model.imageSize, mirrored: model.frontCamera)
                .ignoresSafeArea()

            VStack(spacing: 12) {
                statusCard
                if let suggested = model.suggestedPosition, suggested != model.cameraPosition {
                    mismatchBanner(suggested)
                }
                Spacer()
                controlsRow
                if let relay = model.relay, relay.state == .linked { liveCard(relay) }
            }
            .padding()

            if model.showPositionPicker {
                Color.black.opacity(0.45)
                    .ignoresSafeArea()
                    .onTapGesture { model.showPositionPicker = false }
                PositionPickerCard(
                    selected: model.cameraPosition,
                    language: lang,
                    heightCm: model.runnerHeightCm,
                    onHeight: { model.setRunnerHeight($0) },
                    onSelectLanguage: { model.selectLanguage($0) },
                    onSelect: { model.selectPosition($0) },
                    onClose: { model.showPositionPicker = false }
                )
                .padding(.horizontal, 20)
                .transition(.scale(scale: 0.95).combined(with: .opacity))
            }
        }
        .animation(.easeOut(duration: 0.18), value: model.showPositionPicker)
        .animation(.easeOut(duration: 0.18), value: model.suggestedPosition)
        .sheet(isPresented: $showingSetup) {
            SetupSheet(model: model)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
        .preferredColorScheme(.dark)
    }

    @ViewBuilder private var statusCard: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let relay = model.relay {
                switch relay.state {
                case .linked:
                    HStack {
                        Label(relay.consoleName, systemImage: "link").font(.headline).foregroundStyle(.green)
                        Spacer()
                        Text(model.cameraPosition.shortTitle(lang))
                            .font(.caption.weight(.semibold))
                            .padding(.horizontal, 8)
                            .padding(.vertical, 3)
                            .background(.white.opacity(0.12), in: Capsule())
                    }
                    if let m = model.lastMetrics {
                        Text(lang.tr(setupMessage(m.setupHint))).font(.subheadline)
                            .foregroundStyle(m.setupHint == "clear" ? Color.green : Color.primary)
                        if !m.availableCoaching.isEmpty {
                            Text(lang.tr("Available now") + " · " + m.availableCoaching.map { lang.tr($0.title) }.joined(separator: " · "))
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    } else {
                        Text(lang.tr("Waiting for camera data…")).font(.subheadline)
                    }
                case .consoleOffline:
                    Label(lang.tr("Waiting for the treadmill…"), systemImage: "hourglass").font(.headline).foregroundStyle(.orange)
                    Text(lang.tr("Make sure RunSight is open on the treadmill screen.")).font(.subheadline).foregroundStyle(.secondary)
                case .connecting, .ended:
                    Label(lang.tr("Connecting…"), systemImage: "antenna.radiowaves.left.and.right").font(.headline).foregroundStyle(.orange)
                }
                Button(lang.tr("Disconnect"), role: .destructive) { model.disconnect() }.font(.subheadline)
            } else {
                Label(lang.tr("Scan the QR code on the treadmill"), systemImage: "qrcode.viewfinder").font(.headline)
                Text(lang.tr("Point the camera at the treadmill screen.")).font(.subheadline).foregroundStyle(.secondary)
                cameraStatusNotice
            }
            Button { showingSetup = true } label: {
                Label(lang.tr("Camera setup") + " · " + lang.tr("Recommended · Back-left 40–45°"), systemImage: "viewfinder")
                    .font(.caption.weight(.semibold)).padding(.vertical, 5)
            }.tint(.cyan)
            if let notice = model.notice { Text(notice).font(.subheadline).foregroundStyle(.red) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16))
    }

    @ViewBuilder private var cameraStatusNotice: some View {
        switch model.cameraAccess {
        case .denied:
            Text(lang.tr("Camera access is turned off. Enable it in Settings."))
                .font(.subheadline)
                .foregroundStyle(.orange)
            Button(lang.tr("Open Settings")) { model.openSettings() }
                .font(.subheadline.weight(.semibold))
        case .unavailable:
            Text(lang.tr("Camera not available.")).font(.subheadline).foregroundStyle(.red)
        case .pending, .ready:
            EmptyView()
        }
    }

    private func mismatchBanner(_ suggested: CameraPosition) -> some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(.orange)
            Text(String(format: lang.tr("Coaching paused. Switch to %@?"), suggested.shortTitle(lang)))
                .font(.subheadline)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button(lang.tr("Switch")) { model.selectPosition(suggested) }
                .font(.subheadline.weight(.semibold))
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .background(.orange.opacity(0.22), in: Capsule())
                .foregroundStyle(.orange)
            Button { model.dismissMismatch() } label: {
                Image(systemName: "xmark")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(.secondary)
                    .padding(6)
            }
            .accessibilityLabel(lang.tr("Dismiss"))
        }
        .padding(12)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).strokeBorder(.orange.opacity(0.45), lineWidth: 1))
    }

    private var controlsRow: some View {
        HStack(spacing: 10) {
            Button { model.showPositionPicker = true } label: {
                HStack(spacing: 6) {
                    Image(systemName: "viewfinder")
                    Text(model.cameraPosition.shortTitle(lang)).fontWeight(.semibold)
                    Image(systemName: "chevron.up")
                        .font(.caption2.weight(.bold))
                        .foregroundStyle(.secondary)
                }
                .font(.subheadline)
                .padding(.horizontal, 14)
                .padding(.vertical, 12)
                .background(.ultraThinMaterial, in: Capsule())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(lang.tr("Camera position"))

            Spacer()

            if model.cameraAccess == .ready && model.hasUltraWide {
                HStack(spacing: 2) {
                    ForEach(Camera.Lens.allCases, id: \.self) { lens in
                        let active = model.lens == lens
                        Button { model.selectLens(lens) } label: {
                            Text(lens.rawValue)
                                .font(.caption.monospacedDigit().weight(active ? .bold : .medium))
                                .foregroundStyle(active ? .yellow : .primary)
                                .frame(minWidth: 36, minHeight: 36)
                                .background(active ? .white.opacity(0.16) : .clear, in: Circle())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(4)
                .background(.ultraThinMaterial, in: Capsule())
            }

            if model.cameraAccess == .ready {
                Button { model.toggleCamera() } label: {
                    Image(systemName: "arrow.triangle.2.circlepath.camera")
                        .font(.title3)
                        .padding(12)
                        .background(.ultraThinMaterial, in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(lang.tr(model.frontCamera ? "Use back camera" : "Use front camera"))
            }
        }
    }

    private func liveCard(_ relay: RelayClient) -> some View {
        HStack {
            stat(lang.tr("Speed"), String(format: "%.1f", relay.treadmill.speedKmh), "km/h")
            stat(lang.tr("Cadence"), model.cadence.map { String(format: "%.0f", $0) } ?? "--", "spm")
            stat(lang.tr("Camera"), String(format: "%.0f", model.fps), "/ \(model.cameraFps) fps")
        }
        .padding()
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16))
    }

    private func stat(_ title: String, _ value: String, _ unit: String) -> some View {
        VStack(spacing: 2) {
            Text(title).font(.caption).foregroundStyle(.secondary)
            Text(value).font(.title2.monospacedDigit().bold())
            Text(unit).font(.caption2).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
    }
}

/// 俯視跑步機 3×3 八方位選擇卡：跑者面向正上方螢幕（▲），點選手機實際架設的角落或方位。
private struct PositionPickerCard: View {
    let selected: CameraPosition
    let language: AppLanguage
    let heightCm: Double
    let onHeight: (Double) -> Void
    let onSelectLanguage: (AppLanguage) -> Void
    let onSelect: (CameraPosition) -> Void
    let onClose: () -> Void

    private static let rows: [[CameraPosition?]] = [
        [.frontLeft, .front, .frontRight],
        [.left, nil, .right],
        [.backLeft, .back, .backRight],
    ]

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(language.tr("Camera Position")).font(.headline)
                    Text(language.tr("Runner faces the treadmill screen (▲)")).font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                HStack(spacing: 2) {
                    ForEach(AppLanguage.allCases, id: \.self) { lang in
                        let active = language == lang
                        Button { onSelectLanguage(lang) } label: {
                            Text(lang.badge)
                                .font(.caption2.weight(active ? .bold : .medium))
                                .padding(.horizontal, 8)
                                .padding(.vertical, 5)
                                .background(active ? .white.opacity(0.2) : .clear, in: Capsule())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(2)
                .background(.white.opacity(0.08), in: Capsule())

                Button(action: onClose) {
                    Image(systemName: "xmark")
                        .font(.subheadline.weight(.semibold))
                        .padding(8)
                        .background(.white.opacity(0.1), in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(language.tr("Close"))
            }

            VStack(spacing: 8) {
                ForEach(0..<Self.rows.count, id: \.self) { r in
                    HStack(spacing: 8) {
                        ForEach(0..<3, id: \.self) { c in
                            if let pos = Self.rows[r][c] {
                                positionCell(pos)
                            } else {
                                treadmillDiagram
                            }
                        }
                    }
                }
            }

            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    Circle()
                        .fill(selected.isFullMetrics ? Color.green : Color.blue)
                        .frame(width: 7, height: 7)
                    Text(selected.metricsNote(language))
                        .font(.caption.weight(.semibold))
                }
                Text(selected.placementHint(language))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            .padding(10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 10))

            heightRow
        }
        .padding(18)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20))
        .overlay(RoundedRectangle(cornerRadius: 20).strokeBorder(.white.opacity(0.14), lineWidth: 1))
    }

    /// 跑者身高：像素 → 公分比例尺的依據（英制 ft′in″ 與公制並列，方便美國客戶直接輸入）。
    private var heightRow: some View {
        let totalInches = Int((heightCm / 2.54).rounded())
        return HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(language.tr("Runner Height")).font(.subheadline.weight(.semibold))
                Text(language.tr("Used to convert pixels to centimeters")).font(.caption2).foregroundStyle(.secondary)
            }
            Spacer()
            Text("\(totalInches / 12)′\(totalInches % 12)″ · \(Int(heightCm)) cm")
                .font(.subheadline.monospacedDigit().weight(.semibold))
            Stepper("", value: Binding(get: { heightCm }, set: { onHeight($0) }), in: 120...220, step: 1)
                .labelsHidden()
        }
        .padding(10)
        .background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 10))
    }

    private func positionCell(_ pos: CameraPosition) -> some View {
        let active = pos == selected
        return Button { onSelect(pos) } label: {
            VStack(spacing: 4) {
                HStack(spacing: 3) {
                    Image(systemName: "camera.fill")
                        .font(.caption2)
                    if pos == .backLeft {
                        Image(systemName: "star.fill")
                            .font(.system(size: 8))
                            .foregroundStyle(.yellow)
                    }
                }
                .foregroundStyle(active ? .white : .secondary)

                Text(pos.shortTitle(language))
                    .font(.footnote.weight(active ? .bold : .medium))
                    .multilineTextAlignment(.center)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .frame(maxWidth: .infinity, minHeight: 62)
            .padding(.horizontal, 6)
            .background(
                active ? Color.accentColor.opacity(0.85) : Color.white.opacity(0.08),
                in: RoundedRectangle(cornerRadius: 12)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 12)
                    .strokeBorder(active ? Color.white.opacity(0.7) : Color.white.opacity(0.1), lineWidth: active ? 1.5 : 1)
            )
        }
        .buttonStyle(.plain)
    }

    private var treadmillDiagram: some View {
        VStack(spacing: 4) {
            RoundedRectangle(cornerRadius: 3)
                .fill(Color.cyan.opacity(0.8))
                .frame(width: 44, height: 6)
            Text("▲")
                .font(.caption2.bold())
                .foregroundStyle(.cyan)
            Image(systemName: "figure.run")
                .font(.title3)
                .foregroundStyle(.primary)
        }
        .frame(maxWidth: .infinity, minHeight: 62)
        .background(.black.opacity(0.35), in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(.white.opacity(0.15), style: StrokeStyle(lineWidth: 1, dash: [4, 3])))
        .accessibilityHidden(true)
    }
}

private extension CameraPosition {
    func shortTitle(_ lang: AppLanguage) -> String {
        switch self {
        case .front: lang.tr("Front")
        case .frontRight: lang.tr("Front-Right")
        case .right: lang.tr("Right Side")
        case .backRight: lang.tr("Back-Right")
        case .back: lang.tr("Back")
        case .backLeft: lang.tr("Back-Left")
        case .left: lang.tr("Left Side")
        case .frontLeft: lang.tr("Front-Left")
        }
    }

    func placementHint(_ lang: AppLanguage) -> String {
        switch self {
        case .backLeft:
            lang.tr("Place the phone behind you, to the left (40–45°), with your whole body in frame.")
        case .backRight:
            lang.tr("Place the phone behind you, to the right (40–45°), with your whole body in frame.")
        case .frontLeft:
            lang.tr("Place the phone in front of you, to the left (40–45°), with your whole body in frame.")
        case .frontRight:
            lang.tr("Place the phone in front of you, to the right (40–45°), with your whole body in frame.")
        case .back:
            lang.tr("Place the phone directly behind you, with your whole body in frame.")
        case .front:
            lang.tr("Place the phone directly in front of you, keeping your whole body and feet visible.")
        case .left:
            lang.tr("Place the phone directly to your left (90°), with your whole body in frame.")
        case .right:
            lang.tr("Place the phone directly to your right (90°), with your whole body in frame.")
        }
    }

    func metricsNote(_ lang: AppLanguage) -> String {
        if isFullMetrics {
            return lang.tr("Oblique view · Check trunk lean from the side")
        } else if measuresLateral {
            return lang.tr("Pelvis & foot placement view · Trunk lean & belt position unavailable")
        } else {
            return lang.tr("Side profile view · Pelvic drop & foot crossover unavailable")
        }
    }
}

/// 相機預覽：直式、等比縮放（與骨架疊圖同一套對應）。
struct CameraPreview: UIViewRepresentable {
    let session: AVCaptureSession
    /// 換鏡頭或換焦段時觸發 updateUIView，重設新連線的旋轉與鏡像。
    let front: Bool
    let lens: Camera.Lens

    final class PreviewView: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var preview: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }

    func makeUIView(context: Context) -> PreviewView {
        let v = PreviewView()
        v.preview.session = session
        v.preview.videoGravity = .resizeAspect
        updateUIView(v, context: context)
        return v
    }

    func updateUIView(_ v: PreviewView, context: Context) {
        _ = lens
        guard let c = v.preview.connection else { return }
        if c.isVideoRotationAngleSupported(90) { c.videoRotationAngle = 90 }
        // 前鏡頭照鏡子般顯示；骨架疊圖跟著翻（SkeletonOverlay.mirrored）。分析用的影格不鏡像（Camera.configure）。
        if c.isVideoMirroringSupported {
            c.automaticallyAdjustsVideoMirroring = false
            c.isVideoMirrored = front
        }
    }
}

/// Halpe-26 骨架疊在預覽上（等比縮放置中）。
struct SkeletonOverlay: View {
    let points: [Keypoint]
    let imageSize: CGSize
    /// 前鏡頭預覽是鏡像的，骨架也要左右翻才對得上。
    let mirrored: Bool

    private static let bones: [(Int, Int)] = [
        (5, 6), (5, 7), (7, 9), (6, 8), (8, 10), (5, 11), (6, 12), (11, 12),
        (11, 13), (13, 15), (12, 14), (14, 16), (15, 24), (15, 20), (16, 25), (16, 21), (0, 17), (17, 18),
    ]

    var body: some View {
        Canvas { ctx, size in
            guard points.count == Halpe26.count, imageSize.width > 0, imageSize.height > 0 else { return }
            let s = min(size.width / imageSize.width, size.height / imageSize.height)
            let dx = (size.width - imageSize.width * s) / 2, dy = (size.height - imageSize.height * s) / 2
            func pt(_ i: Int) -> CGPoint? {
                guard points[i].score >= 0.3 else { return nil }
                let x = points[i].x * s + dx
                return CGPoint(x: mirrored ? size.width - x : x, y: points[i].y * s + dy)
            }
            var path = Path()
            for (a, b) in Self.bones { if let p = pt(a), let q = pt(b) { path.move(to: p); path.addLine(to: q) } }
            ctx.stroke(path, with: .color(Color(red: 0.35, green: 0.63, blue: 0.91)), lineWidth: 3)
            for i in points.indices { if let p = pt(i) { ctx.fill(Path(ellipseIn: CGRect(x: p.x - 3, y: p.y - 3, width: 6, height: 6)), with: .color(.white)) } }
        }
        .allowsHitTesting(false)
    }
}


private func setupMessage(_ code: String) -> String {
    switch code {
    case "searching": "Center one runner and take a few steps to lock on."
    case "relock": "Tracking interrupted. Keep the runner in view."
    case "position": "Check the selected camera position."
    case "center": "Aim at the runner’s hips to center the frame."
    case "closer": "Move the phone closer or use 1x."
    case "wider": "Move the phone back to fit head and feet."
    case "head": "Check headroom and lighting above the shoulders."
    case "feet": "Keep both shoes visible throughout the stride."
    case "toward_back": "When stopped, move toward the rear and center the runner (40–45°)."
    case "toward_front": "When stopped, move toward the front and center the runner (40–45°)."
    case "toward_side": "Move farther to the side for a stronger diagonal view."
    case "hips": "Pelvic data limited. Check both hips and feet."
    case "unstable": "Steady the phone and improve lighting."
    case "checking": "Checking the view. Keep moving in frame."
    case "clear": "Framing looks good. Keep the phone still."
    default: "Waiting for camera data…"
    }
}

private extension CoachingMetric {
    var title: String {
        switch self {
        case .cadence: "Cadence"
        case .bounce: "Bounce"
        case .pelvis: "Pelvic drop"
        case .balance: "Balance"
        case .stride: "Overstride"
        case .lean: "Trunk lean"
        case .belt: "Belt position"
        }
    }
}

private struct SetupSheet: View {
    let model: AppModel
    @Environment(\.dismiss) private var dismiss
    private var lang: AppLanguage { model.language }

    var body: some View {
        let linked = model.relay?.state == .linked
        let m = linked ? model.lastMetrics : nil
        let view = model.cameraPosition
        NavigationStack {
            List {
                Section {
                    Label(lang.tr("Recommended · Back-left 40–45°"), systemImage: "star.fill")
                        .foregroundStyle(.cyan)
                    Text(lang.tr("Start behind the runner, then move 40–45° to their left. Mount vertically near hip height. Use 1x first, or 0.5x if space is tight."))
                    if view != .backLeft {
                        Button(lang.tr("Use Back-Left")) { model.selectPosition(.backLeft) }
                    }
                    Text(lang.tr("Adjust the phone only when stopped.")).font(.footnote).foregroundStyle(.secondary)
                }
                Section(view.shortTitle(lang) + " · " + model.lens.rawValue) {
                    Text(view.placementHint(lang))
                    if let m {
                        Label(lang.tr(m.runnerLock == .locked ? "Runner locked" : "Waiting for lock"),
                              systemImage: m.runnerLock == .locked ? "lock.fill" : "scope")
                        if view.isFullMetrics && !m.cameraMismatch && m.runnerLock == .locked {
                            LabeledContent(lang.tr("View estimate"), value: m.estimatedObliqueDeg.map { String(format: "%.0f°", $0) } ?? lang.tr("Measuring…"))
                        }
                        if m.framing != .unknown {
                            Text(lang.tr(m.framing == .clear ? "Both feet and head detected" : setupMessage(m.framing.rawValue)))
                        }
                        if m.setupHint != m.framing.rawValue {
                            Text(lang.tr(setupMessage(m.setupHint))).foregroundStyle(.cyan)
                        }
                    } else {
                        Text(lang.tr(linked ? "Check the selected view and take a few steps." : "Pair first for live checks."))
                    }
                }
                Section {
                    ForEach(CoachingMetric.allCases, id: \.self) { metric in
                        let ready = m?.availableCoaching.contains(metric) == true
                        let reason = metric.supported(view) ? "Gathering data" : (metric == .lean ? "Side view needed" : "Other view needed")
                        LabeledContent(lang.tr(metric.title)) {
                            Text(lang.tr(ready ? "Available now" : reason))
                                .foregroundStyle(ready ? Color.green : Color.secondary)
                        }
                    }
                } header: { Text(lang.tr("Live measurements")) }
                  footer: { Text(lang.tr("Available measurements depend on the selected view and signal quality. Fatigue coaching also needs a personal baseline.")) }
            }
            .navigationTitle(lang.tr("Camera setup"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button(lang.tr("Done")) { dismiss() } }
        }
    }
}
