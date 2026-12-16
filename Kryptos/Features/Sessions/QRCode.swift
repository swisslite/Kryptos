import SwiftUI
@preconcurrency import AVFoundation
import CoreImage.CIFilterBuiltins
import UIKit

struct QRWidthKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) }
}

enum QRCode {
    private static let context = CIContext()
    private static let quietZone = 4

    @MainActor
    static func exactSide(modules: Int, available: CGFloat) -> CGFloat {
        let density = max(1, UIScreen.main.scale)
        guard modules > 0, available > 0 else { return 0 }
        let availablePixels = Int((available * density).rounded(.down))
        let scale = max(1, availablePixels / modules)
        return CGFloat(modules * scale) / density
    }

    static func image(from payload: Data, correction: String = "L") -> UIImage? {
        guard !payload.isEmpty else { return nil }
        let filter = CIFilter.qrCodeGenerator()
        filter.message = payload
        filter.correctionLevel = correction
        guard let output = filter.outputImage,
              let code = context.createCGImage(output, from: output.extent) else { return nil }
        let width = code.width + quietZone * 2
        let height = code.height + quietZone * 2
        guard let ctx = CGContext(data: nil, width: width, height: height,
                                  bitsPerComponent: 8, bytesPerRow: 0,
                                  space: CGColorSpaceCreateDeviceGray(),
                                  bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return nil }
        ctx.interpolationQuality = .none
        ctx.setFillColor(gray: 1, alpha: 1)
        ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
        ctx.draw(code, in: CGRect(x: quietZone, y: quietZone, width: code.width, height: code.height))
        guard let framed = ctx.makeImage() else { return nil }
        return UIImage(cgImage: framed)
    }

    static func payload(from descriptor: CIQRCodeDescriptor) -> Data? {
        let bytes = [UInt8](descriptor.errorCorrectedPayload)
        let total = bytes.count * 8
        var index = 0
        func read(_ count: Int) -> Int? {
            guard index + count <= total else { return nil }
            var value = 0
            for _ in 0 ..< count {
                let bit = (bytes[index >> 3] >> (7 - UInt8(index & 7))) & 1
                value = (value << 1) | Int(bit)
                index += 1
            }
            return value
        }
        let version = descriptor.symbolVersion
        func countBits(_ small: Int, _ medium: Int, _ large: Int) -> Int {
            version < 10 ? small : version < 27 ? medium : large
        }
        var out = Data()
        while index + 4 <= total {
            guard let mode = read(4) else { return nil }
            switch mode {
            case 0:
                return out.isEmpty ? nil : out
            case 7:
                guard let first = read(8) else { return nil }
                if first & 0x80 != 0 {
                    guard read((first & 0xC0) == 0x80 ? 8 : 16) != nil else { return nil }
                }
            case 1:
                guard var left = read(countBits(10, 12, 14)) else { return nil }
                while left > 0 {
                    let digits = min(left, 3)
                    guard let value = read(digits * 3 + 1), value < [10, 100, 1000][digits - 1] else { return nil }
                    out.append(contentsOf: String(format: "%0\(digits)d", value).utf8)
                    left -= digits
                }
            case 2:
                guard var left = read(countBits(9, 11, 13)) else { return nil }
                while left > 0 {
                    let pair = left >= 2
                    guard let value = read(pair ? 11 : 6), value < (pair ? 45 * 45 : 45) else { return nil }
                    if pair { out.append(alphanumeric[value / 45]) }
                    out.append(alphanumeric[value % 45])
                    left -= pair ? 2 : 1
                }
            case 4:
                guard let length = read(countBits(8, 16, 16)), index + length * 8 <= total else { return nil }
                for _ in 0 ..< length {
                    guard let byte = read(8) else { return nil }
                    out.append(UInt8(byte))
                }
            default:
                return nil
            }
        }
        return out.isEmpty ? nil : out
    }

    private static let alphanumeric = Array("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:".utf8)
}

struct QRPanel: View {
    let payload: Data?
    var hint: LocalizedStringKey?
    var unavailable: LocalizedStringKey?

    @Environment(\.scenePhase) private var scenePhase
    @State private var showQR = false
    @State private var qrImage: UIImage?
    @State private var qrTried = false
    @State private var savedBrightness: CGFloat?
    @State private var width: CGFloat = 0

    private static let platePadding: CGFloat = 6

    var body: some View {
        section
            .frame(maxWidth: .infinity)
            .background {
                GeometryReader { proxy in
                    Color.clear.preference(key: QRWidthKey.self, value: proxy.size.width)
                }
            }
            .onPreferenceChange(QRWidthKey.self) { width = $0 }
            .task(id: "\(showQR)|\(payload == nil)") {
                guard showQR, qrImage == nil, !qrTried, let payload else { return }
                let rendered = await Task.detached(priority: .userInitiated) { QRCode.image(from: payload) }.value
                qrTried = true
                qrImage = rendered
            }
            .onChange(of: showQR) { _, on in setBright(on) }
            .onChange(of: scenePhase) { _, phase in setBright(phase == .active && showQR) }
            .onDisappear { setBright(false) }
    }

    private func setBright(_ on: Bool) {
        if on {
            if savedBrightness == nil { savedBrightness = UIScreen.main.brightness }
            UIScreen.main.brightness = 1
        } else if let level = savedBrightness {
            UIScreen.main.brightness = level
            savedBrightness = nil
        }
    }

    @ViewBuilder private var section: some View {
        if showQR {
            VStack(spacing: 14) {
                card
                Button {
                    withAnimation(.spring(response: 0.4, dampingFraction: 0.85)) { showQR = false }
                } label: {
                    Label("Hide QR code", systemImage: "eye.slash").font(.kBody()).foregroundStyle(KTheme.accent)
                }
            }
            .transition(.scale(scale: 0.92).combined(with: .opacity))
        } else {
            Button {
                withAnimation(.spring(response: 0.45, dampingFraction: 0.82)) { showQR = true }
            } label: {
                VStack(spacing: 12) {
                    Image(systemName: "qrcode").font(.system(size: 46, weight: .regular)).foregroundStyle(KTheme.accent)
                    Text("Show QR code").font(.kHeadline()).foregroundStyle(KTheme.textPrimary)
                    if let hint {
                        Text(hint)
                            .font(.kBody()).foregroundStyle(KTheme.textSecondary).multilineTextAlignment(.center)
                    }
                }
                .frame(maxWidth: .infinity).padding(.vertical, 32)
                .glassCard()
            }
            .buttonStyle(.plain)
        }
    }

    @ViewBuilder private var card: some View {
        Group {
            if let qrImage {
                let side = QRCode.exactSide(modules: Int(qrImage.size.width), available: width - QRPanel.platePadding * 2)
                Image(uiImage: qrImage)
                    .interpolation(.none)
                    .resizable()
                    .frame(width: side, height: side)
                    .padding(QRPanel.platePadding)
            } else if !qrTried {
                Color.clear.aspectRatio(1, contentMode: .fit).overlay { ProgressView() }
            } else {
                Color.clear.aspectRatio(1, contentMode: .fit).overlay {
                    VStack(spacing: 10) {
                        Image(systemName: "qrcode").font(.system(size: 40)).foregroundStyle(.black.opacity(0.35))
                        if let unavailable {
                            Text(unavailable)
                                .font(.kBody()).foregroundStyle(.black.opacity(0.55))
                                .multilineTextAlignment(.center).padding(.horizontal, 16)
                        }
                    }
                }
            }
        }
        .background(Color.white)
        .clipShape(RoundedRectangle(cornerRadius: KTheme.cornerSmall, style: .continuous))
        .shadow(color: .black.opacity(0.18), radius: 16, y: 6)
    }
}

@MainActor
enum CameraAccess {
    static func request(_ done: @escaping @MainActor (Bool) -> Void) {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            done(true)
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { granted in
                Task { @MainActor in done(granted) }
            }
        default:
            done(false)
        }
    }
}

struct CameraDeniedNote: View {
    var body: some View {
        Text("Camera access is off, so the QR scanner cannot open. Allow the camera in Settings, or paste the key as text.")
            .font(.kBody()).foregroundStyle(KTheme.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
        Button(action: openAppSettings) {
            Label("Open app settings", systemImage: "arrow.up.forward.app")
        }
        .buttonStyle(SecondaryButtonStyle(accent: true))
    }

    private func openAppSettings() {
        guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
        UIApplication.shared.open(url)
    }
}

extension View {
    func qrScanner(isPresented: Binding<Bool>, onFound: @escaping (Data) -> Void) -> some View {
        fullScreenCover(isPresented: isPresented) {
            ZStack(alignment: .topTrailing) {
                QRScannerView { value in
                    onFound(value)
                    isPresented.wrappedValue = false
                }
                .ignoresSafeArea()
                Button { isPresented.wrappedValue = false } label: {
                    Image(systemName: "xmark.circle.fill").font(.largeTitle).foregroundStyle(.white).padding()
                }
            }
        }
    }
}

struct QRScannerView: UIViewControllerRepresentable {
    var onFound: (Data) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onFound: onFound) }
    func makeUIViewController(context: Context) -> ScannerViewController {
        let vc = ScannerViewController()
        vc.onFound = context.coordinator.handle
        return vc
    }
    func updateUIViewController(_ vc: ScannerViewController, context: Context) {}

    final class Coordinator {
        private let onFound: (Data) -> Void
        private var delivered = false
        init(onFound: @escaping (Data) -> Void) { self.onFound = onFound }
        func handle(_ value: Data) {
            guard !delivered else { return }
            delivered = true
            onFound(value)
        }
    }
}

final class ScannerViewController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    var onFound: ((Data) -> Void)?
    private nonisolated(unsafe) let session = AVCaptureSession()
    private var preview: AVCaptureVideoPreviewLayer?
    private let sessionQueue = DispatchQueue(label: "kryptos.qr.session", qos: .userInitiated)

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        let layer = AVCaptureVideoPreviewLayer(session: session)
        layer.videoGravity = .resizeAspectFill
        layer.frame = view.bounds
        view.layer.addSublayer(layer)
        preview = layer
        sessionQueue.async { [session, weak self] in
            session.beginConfiguration()
            if session.canSetSessionPreset(.hd1920x1080) {
                session.sessionPreset = .hd1920x1080
            } else {
                session.sessionPreset = .high
            }
            guard let device = AVCaptureDevice.default(for: .video),
                  let input = try? AVCaptureDeviceInput(device: device),
                  session.canAddInput(input) else {
                session.commitConfiguration()
                return
            }
            session.addInput(input)
            ScannerViewController.tuneForDenseCodes(device)
            let output = AVCaptureMetadataOutput()
            guard session.canAddOutput(output) else {
                session.commitConfiguration()
                return
            }
            session.addOutput(output)
            output.setMetadataObjectsDelegate(self, queue: .main)
            output.metadataObjectTypes = [.qr]
            session.commitConfiguration()
            if !session.isRunning { session.startRunning() }
        }
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        preview?.frame = view.bounds
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        stop()
    }

    private nonisolated func stop() {
        sessionQueue.async { [session] in
            if session.isRunning { session.stopRunning() }
        }
    }

    private nonisolated static func tuneForDenseCodes(_ device: AVCaptureDevice) {
        guard (try? device.lockForConfiguration()) != nil else { return }
        if device.isFocusModeSupported(.continuousAutoFocus) { device.focusMode = .continuousAutoFocus }
        if device.isSmoothAutoFocusSupported { device.isSmoothAutoFocusEnabled = true }
        if device.isAutoFocusRangeRestrictionSupported { device.autoFocusRangeRestriction = .near }
        if device.isExposureModeSupported(.continuousAutoExposure) { device.exposureMode = .continuousAutoExposure }
        device.unlockForConfiguration()
    }

    nonisolated func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
        guard let obj = objects.first as? AVMetadataMachineReadableCodeObject else { return }
        let decoded: Data?
        if let descriptor = obj.descriptor as? CIQRCodeDescriptor {
            decoded = QRCode.payload(from: descriptor)
        } else {
            decoded = nil
        }
        guard let value = decoded ?? obj.stringValue.flatMap({ $0.data(using: .isoLatin1) }) else { return }
        stop()
        MainActor.assumeIsolated { onFound?(value) }
    }
}
