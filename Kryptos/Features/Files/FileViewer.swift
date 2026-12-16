import SwiftUI
import UIKit
import AVKit

struct FileViewerPage: View {
    let opened: SignalService.OpenedFile
    let onClose: () -> Void

    @EnvironmentObject private var signal: SignalService
    @EnvironmentObject private var lock: LockGate

    var body: some View {
        ZStack {
            ScreenBackground()
            FileViewer(opened: opened, onClose: onClose)
            if lock.isShielded { PrivacyShield() }
        }
        .onChange(of: isKept) { _, kept in
            if !kept { onClose() }
        }
    }

    private var isKept: Bool {
        signal.currentID == opened.profileID
            && signal.messages[opened.chat]?.contains { $0.id == opened.id } == true
    }
}

struct FileViewer: View {
    let opened: SignalService.OpenedFile
    let onClose: () -> Void

    @EnvironmentObject private var signal: SignalService
    @ObservedObject private var jobs = FileJobs.shared
    @StateObject private var presence: FilePresence
    @State private var error: String?
    @State private var saved = false
    @State private var working = false

    private static let savedMark: Duration = .seconds(2)

    private var present: Bool { presence.present }

    init(opened: SignalService.OpenedFile, onClose: @escaping () -> Void) {
        self.opened = opened
        self.onClose = onClose
        _presence = StateObject(wrappedValue: FilePresence(opened.profileID, opened.file))
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            ZStack {
                if present {
                    pane
                } else {
                    Text("The file is not on this device.")
                        .font(.kBody()).foregroundStyle(KTheme.textSecondary)
                        .multilineTextAlignment(.center)
                        .padding(28)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .clipped()
            if let job = jobs.active.last(where: { $0.name == opened.file.name && $0.profileID == opened.profileID }) {
                FileJobCard(job: job).padding(.horizontal, 16)
            }
            if let error {
                FileErrorBanner(text: error).padding(.horizontal, 16).padding(.vertical, 6)
            }
            if present { actions }
        }
    }

    private var header: some View {
        HStack(spacing: 12) {
            FileCircleButton(symbol: "xmark", label: "Cancel", size: 44, tint: KTheme.textPrimary, action: onClose)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: opened.file.name)
                    .font(.kHeadline()).foregroundStyle(KTheme.textPrimary)
                    .lineLimit(1).truncationMode(.middle)
                HStack(spacing: 10) {
                    Text(opened.message.mine ? String(localized: "You → \(opened.title)") : opened.title)
                        .font(.caption).lineLimit(1)
                    FileSizeText(file: opened.file).layoutPriority(1)
                }
                .foregroundStyle(KTheme.textSecondary)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 12).padding(.vertical, 8)
    }

    @ViewBuilder
    private var pane: some View {
        switch FileKind(opened.file) {
        case .image: FileImagePane(opened: opened)
        case .video, .audio: FileMediaPane(opened: opened)
        case .other: FilePlainPane(file: opened.file)
        }
    }

    private var actions: some View {
        HStack(spacing: 16) {
            FileCircleButton(symbol: "arrow.up.forward.app", label: "Open") { open() }
            FileCircleButton(symbol: saved ? "checkmark" : "square.and.arrow.down", label: "Save",
                             tint: saved ? Color(red: 0.2, green: 0.72, blue: 0.45) : KTheme.accent) { save() }
            if opened.message.mine {
                FileCircleButton(symbol: "square.and.arrow.up", label: "Share") { share() }
            }
        }
        .disabled(working)
        .padding(.horizontal, 16).padding(.vertical, 12)
    }

    private func perform(sending: Bool, failure: String? = nil, _ body: @escaping () async throws -> Void) {
        guard !working else { return }
        working = true
        error = nil
        Task {
            defer { working = false }
            do {
                try await body()
            } catch is CancellationError {
                return
            } catch FileVaultError.noSpace {
                error = FileErrorText.of(FileVaultError.noSpace, sending: sending)
            } catch let problem {
                error = failure ?? FileErrorText.of(problem, sending: sending)
            }
        }
    }

    private func open() {
        perform(sending: false) {
            await FilePresenter.preview(try await jobs.plainCopy(opened))
        }
    }

    private func save() {
        perform(sending: false, failure: String(localized: "Could not save the file. Try a different location.")) {
            let copy = try await jobs.plainCopy(opened)
            let moved = await FilePresenter.export(copy)
            FileCopies.remove(copy)
            guard moved else { return }
            saved = true
            Task {
                try? await Task.sleep(for: Self.savedMark)
                saved = false
            }
        }
    }

    private func share() {
        perform(sending: true) {
            try signal.resendFile(opened.file, profileID: opened.profileID, fingerprint: opened.chat) {
                try FileVault.rewriteHeader(opened.profileID, opened.file.id, $0)
            }
            await FilePresenter.share(try await jobs.sealedCopies([opened]))
        }
    }
}

struct FilePlainPane: View {
    let file: FileRef

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: FileKind(file).symbol)
                .font(.system(size: 64)).foregroundStyle(KTheme.accent)
                .accessibilityHidden(true)
            Text(verbatim: file.name)
                .font(.kHeadline()).foregroundStyle(KTheme.textPrimary)
                .multilineTextAlignment(.center)
        }
        .padding(28)
    }
}

private struct FileImagePane: View {
    let opened: SignalService.OpenedFile
    @State private var image: UIImage?
    @State private var failed = false

    private static let side = 4096

    var body: some View {
        ZStack {
            if let image {
                ZoomableImage(image: image).accessibilityLabel(Text(verbatim: opened.file.name))
            } else if failed {
                FilePlainPane(file: opened.file)
            } else {
                ProgressView().tint(KTheme.accent)
            }
        }
        .task {
            guard image == nil else { return }
            image = await FilePreviews.image(opened.profileID, opened.file, side: Self.side)
            failed = image == nil
        }
    }
}

private struct ZoomableImage: UIViewRepresentable {
    let image: UIImage

    func makeUIView(context: Context) -> ZoomView { ZoomView(image) }

    func updateUIView(_ view: ZoomView, context: Context) {}
}

private final class ZoomView: UIScrollView, UIScrollViewDelegate {
    private let picture: UIImageView
    private static let maxZoom: CGFloat = 6
    private static let tapZoom: CGFloat = 2.5

    init(_ image: UIImage) {
        picture = UIImageView(image: image)
        super.init(frame: .zero)
        delegate = self
        maximumZoomScale = Self.maxZoom
        showsVerticalScrollIndicator = false
        showsHorizontalScrollIndicator = false
        contentInsetAdjustmentBehavior = .never
        picture.contentMode = .scaleAspectFit
        addSubview(picture)
        let tap = UITapGestureRecognizer(target: self, action: #selector(doubleTapped))
        tap.numberOfTapsRequired = 2
        addGestureRecognizer(tap)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    private var laidOut = CGSize.zero

    override func layoutSubviews() {
        super.layoutSubviews()
        if bounds.size != laidOut {
            laidOut = bounds.size
            zoomScale = 1
            let size = picture.image?.size ?? .zero
            let scale = size.width > 0 && size.height > 0 ? min(bounds.width / size.width, bounds.height / size.height) : 0
            picture.frame = CGRect(x: 0, y: 0, width: size.width * scale, height: size.height * scale)
            contentSize = picture.frame.size
        }
        center()
    }

    private func center() {
        let horizontal = max(0, (bounds.width - contentSize.width) / 2)
        let vertical = max(0, (bounds.height - contentSize.height) / 2)
        contentInset = UIEdgeInsets(top: vertical, left: horizontal, bottom: vertical, right: horizontal)
    }

    func viewForZooming(in scrollView: UIScrollView) -> UIView? { picture }

    func scrollViewDidZoom(_ scrollView: UIScrollView) { center() }

    @objc private func doubleTapped(_ tap: UITapGestureRecognizer) {
        guard zoomScale == 1 else { return setZoomScale(1, animated: true) }
        let point = tap.location(in: picture)
        let size = CGSize(width: bounds.width / Self.tapZoom, height: bounds.height / Self.tapZoom)
        zoom(to: CGRect(x: point.x - size.width / 2, y: point.y - size.height / 2, width: size.width, height: size.height), animated: true)
    }
}

private struct FileMediaPane: View {
    let opened: SignalService.OpenedFile
    @State private var media: FileAsset?
    @State private var failed = false
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        ZStack {
            if let media {
                if FileKind(opened.file) == .audio {
                    FileAudioPane(file: opened.file, asset: media.asset)
                } else {
                    PlayerView(asset: media.asset, playing: scenePhase != .background)
                }
            } else if failed {
                FilePlainPane(file: opened.file)
            } else {
                ProgressView().tint(KTheme.accent)
            }
        }
        .task {
            guard media == nil, let source = try? FileVault.open(opened.profileID, opened.file),
                  let found = FileAsset(source, opened.file),
                  (try? await found.asset.load(.isPlayable)) == true else {
                failed = media == nil
                return
            }
            media = found
        }
        .onDisappear { media?.close() }
    }
}

private enum FileSound {
    static func begin() {
        try? AVAudioSession.sharedInstance().setCategory(.playback)
    }

    static func end() {
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        try? AVAudioSession.sharedInstance().setCategory(.soloAmbient)
    }
}

@MainActor
private final class AudioPlayback: ObservableObject {
    @Published private(set) var playing = false
    @Published private(set) var position = 0.0
    @Published private(set) var length = 0.0
    private let player: AVPlayer
    private var observer: Any?
    private var ending: (any NSObjectProtocol)?
    private var seeking = false

    init(_ asset: AVURLAsset) {
        let item = AVPlayerItem(asset: asset)
        player = AVPlayer(playerItem: item)
        player.allowsExternalPlayback = false
        observer = player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 4), queue: .main) { [weak self] time in
            MainActor.assumeIsolated { self?.tick(time) }
        }
        ending = NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: item, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.ended() }
        }
        Task { [weak self] in
            guard let length = try? await asset.load(.duration).seconds, length.isFinite else { return }
            self?.length = length
        }
    }

    private func tick(_ time: CMTime) {
        playing = player.timeControlStatus != .paused
        if !seeking, time.seconds.isFinite { position = time.seconds }
    }

    private func ended() {
        pause()
        seek(0)
    }

    func toggle() {
        if playing { return pause() }
        FileSound.begin()
        player.play()
        playing = true
    }

    func pause() {
        player.pause()
        playing = false
    }

    func seek(_ value: Double) {
        position = value
        seeking = true
        let target = CMTime(seconds: value, preferredTimescale: 600)
        player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
            Task { @MainActor in self?.seeking = false }
        }
    }

    func close() {
        pause()
        if let observer { player.removeTimeObserver(observer) }
        if let ending { NotificationCenter.default.removeObserver(ending) }
        observer = nil
        ending = nil
        player.replaceCurrentItem(with: nil)
        FileSound.end()
    }
}

private struct FileAudioPane: View {
    let file: FileRef
    @StateObject private var playback: AudioPlayback
    @Environment(\.scenePhase) private var scenePhase

    init(file: FileRef, asset: AVURLAsset) {
        self.file = file
        _playback = StateObject(wrappedValue: AudioPlayback(asset))
    }

    var body: some View {
        VStack(spacing: 8) {
            FilePlainPane(file: file)
            HStack(spacing: 14) {
                Button { playback.toggle() } label: {
                    Image(systemName: playback.playing ? "pause.fill" : "play.fill")
                        .font(.system(size: 20, weight: .semibold))
                        .foregroundStyle(KTheme.accent)
                        .frame(width: 52, height: 52)
                }
                .glassSurface(Circle(), interactive: true)
                .accessibilityLabel(Text(verbatim: file.name))
                Slider(value: Binding(get: { min(playback.position, playback.length) }, set: { playback.seek($0) }),
                       in: 0 ... max(playback.length, 0.1))
                    .tint(KTheme.accent)
                    .disabled(playback.length == 0)
                Text(Duration.seconds(playback.length - min(playback.position, playback.length)),
                     format: .time(pattern: .minuteSecond))
                    .font(.footnote.monospacedDigit())
                    .foregroundStyle(KTheme.textSecondary)
            }
            .padding(.horizontal, 20)
        }
        .onChange(of: scenePhase) { _, phase in if phase == .background { playback.pause() } }
        .onDisappear { playback.close() }
    }
}

private struct PlayerView: UIViewControllerRepresentable {
    let asset: AVURLAsset
    let playing: Bool

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        FileSound.begin()
        let player = AVPlayer(playerItem: AVPlayerItem(asset: asset))
        player.allowsExternalPlayback = false
        player.preventsDisplaySleepDuringVideoPlayback = true
        let controller = AVPlayerViewController()
        controller.player = player
        controller.allowsPictureInPicturePlayback = false
        controller.updatesNowPlayingInfoCenter = false
        controller.view.backgroundColor = .clear
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {
        if !playing { controller.player?.pause() }
    }

    static func dismantleUIViewController(_ controller: AVPlayerViewController, coordinator: ()) {
        controller.player?.pause()
        controller.player?.replaceCurrentItem(with: nil)
        controller.player = nil
        FileSound.end()
    }
}
