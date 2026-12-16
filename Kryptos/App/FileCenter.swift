import SwiftUI
import UIKit
import CipherCore

@MainActor
final class FileCenter: ObservableObject {
    enum Stage {
        case working
        case received([SignalService.OpenedFile], String?)
        case choose([FileOrigin], String?)
    }

    @Published private(set) var stage: Stage?

    private let jobs = FileJobs.shared
    private var arrived: [Arrival] = []
    private var asked = false
    private var held: [Arrival] = []
    private var busy = false {
        didSet {
            if oldValue, !busy, !arrived.isEmpty { Task { proceed() } }
        }
    }
    private var ready = false
    private static let sweepDelay: Duration = .seconds(10)
    private var sealed: [SignalService.OpenedFile] = []
    private weak var signal: SignalService?
    private weak var settings: AppSettings?
    private weak var lock: LockGate?
    private weak var page: UIViewController?

    private final class Arrival {
        let origin: FileOrigin
        let source: URL
        private let url: URL
        private let secured: Bool

        init(_ url: URL) {
            self.url = url
            secured = url.startAccessingSecurityScopedResource()
            let delivered = FileCopies.isDelivered(url)
            source = delivered ? FileCopies.adopt(url) ?? url : url
            origin = FileOrigin(source, disposable: delivered)
        }

        deinit { if secured { url.stopAccessingSecurityScopedResource() } }
    }

    func attach(signal: SignalService, settings: AppSettings, lock: LockGate) {
        self.signal = signal
        self.settings = settings
        self.lock = lock
        Task {
            try? await Task.sleep(for: Self.sweepDelay)
            FileCopies.removeDelivered(except: (arrived + held).map(\.source))
        }
    }

    func open(_ url: URL) {
        if url.isFileURL {
            guard arrived.count < FilePresenter.maxSources else { return }
            arrived.append(Arrival(url))
        } else if url.scheme == FileRequest.scheme, url.host == FileRequest.host {
            asked = true
        } else {
            return
        }
        proceed()
    }

    func setReady(_ value: Bool) {
        ready = value
        FilePresenter.isOpen = value
        proceed()
    }

    func locked() {
        FilePresenter.isOpen = false
        jobs.cancelReveals()
        FilePresenter.dismissAll()
        FileCopies.removeAll(.plain)
        FilePreviews.forgetAll()
        page = nil
        if !busy { close() }
    }

    func wiped() {
        arrived = []
        held = []
        sealed = []
        asked = false
        stage = nil
        page = nil
        jobs.cancelAll()
        FilePresenter.dismissAll()
        FileVault.closeReaders()
        FilePreviews.forgetAll()
    }

    private func proceed() {
        guard ready, let signal, signal.hasBooted else { return }
        if asked {
            asked = false
            if let request = FileRequest.take() { Task { await answer(request, signal) } }
        }
        if !arrived.isEmpty, !busy {
            Task { await receive(signal) }
        } else if busy || stage != nil {
            showPage()
        }
        if !sealed.isEmpty { Task { await shareSealed() } }
    }

    private func receive(_ signal: SignalService) async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        stage = .working
        showPage()
        var kept: [Arrival] = []
        var files: [SignalService.OpenedFile] = []
        var plain: [FileOrigin] = []
        var failure: String?
        while !arrived.isEmpty {
            let arrival = arrived.removeFirst()
            kept.append(arrival)
            do {
                let container = arrival.origin.isContainer
                if !container, !(try await jobs.isOurs(arrival.origin, contact: nil, signal: signal)) {
                    plain.append(arrival.origin)
                    continue
                }
                files.append(try await jobs.receive(arrival.origin, signal: signal))
            } catch is CancellationError {
                arrival.origin.discard()
                if files.isEmpty, plain.isEmpty, arrived.isEmpty { return close() }
                continue
            } catch {
                failure = FileErrorText.of(error, sending: false)
            }
            arrival.origin.discard()
        }
        guard stage != nil else { return }
        if files.isEmpty, failure == nil, !plain.isEmpty {
            held = kept
            stage = .choose(plain, nil)
        } else {
            for origin in plain { origin.discard() }
            stage = .received(files, failure)
        }
        showPage()
    }

    func seal(for chat: String) {
        guard case .choose(let origins, _) = stage, let signal, !busy else { return }
        let profileID = signal.currentID
        Task {
            busy = true
            stage = .working
            let outcome = await sealAll(origins, profileID: profileID, contact: chat, signal: signal)
            busy = false
            guard stage != nil else { return }
            if outcome.sealed.isEmpty {
                if outcome.cancelled { close() } else { stage = .choose(origins, outcome.error) }
                return
            }
            for origin in origins { origin.discard() }
            await deliver(outcome.sealed)
            close()
        }
    }

    private func answer(_ request: FileRequest, _ signal: SignalService) async {
        guard signal.profiles.contains(where: { $0.id == request.profileID }),
              signal.currentID == request.profileID || signal.switchTo(request.profileID),
              signal.canWrite(request.contact) else { return }
        FilePresenter.dismissAll()
        let origins = request.gallery ? await FilePresenter.media() : await FilePresenter.documents()
        guard !origins.isEmpty, !busy else { return }
        busy = true
        stage = .working
        showPage()
        let outcome = await exchange(origins, profileID: request.profileID, contact: request.contact, signal: signal)
        busy = false
        guard stage != nil else { return }
        if let error = outcome.error {
            stage = .received([], error)
            showPage()
            await deliver(outcome.sealed)
        } else {
            await deliver(outcome.sealed)
            close()
        }
    }

    struct Outcome {
        var sealed: [SignalService.OpenedFile] = []
        var error: String?
        var cancelled = false
    }

    func exchange(_ origins: [FileOrigin], profileID: UUID, contact: String, signal: SignalService) async -> Outcome {
        var plain: [FileOrigin] = []
        var failure: String?
        for origin in origins {
            do {
                guard try await jobs.isOurs(origin, contact: contact, signal: signal) else {
                    plain.append(origin)
                    continue
                }
                _ = try await jobs.receive(origin, contact: contact, signal: signal)
            } catch is CancellationError {
                return Outcome(error: failure, cancelled: true)
            } catch {
                failure = FileErrorText.of(error, sending: false)
            }
        }
        var outcome = await sealAll(plain, profileID: profileID, contact: contact, signal: signal)
        outcome.error = outcome.error ?? failure
        return outcome
    }

    private func sealAll(_ origins: [FileOrigin], profileID: UUID, contact: String, signal: SignalService) async -> Outcome {
        var outcome = Outcome()
        for origin in origins {
            do {
                outcome.sealed.append(try await jobs.encrypt(origin, profileID: profileID, contact: contact, signal: signal))
            } catch is CancellationError {
                return Outcome(error: outcome.error, cancelled: true)
            } catch {
                outcome.error = FileErrorText.of(error, sending: true)
            }
        }
        return outcome
    }

    func deliver(_ files: [SignalService.OpenedFile]) async {
        guard !files.isEmpty else { return }
        sealed += files
        await shareSealed()
    }

    private func shareSealed() async {
        guard ready, !sealed.isEmpty, let signal else { return }
        let files = sealed.filter {
            signal.hasFile($0.file.id, profileID: $0.profileID, fingerprint: $0.chat)
        }
        sealed = []
        guard !files.isEmpty, let copies = try? await jobs.sealedCopies(files) else { return }
        await FilePresenter.share(copies)
    }

    private func showPage() {
        guard ready, stage != nil, page == nil, let signal, let settings, let lock else { return }
        let controller = makePage(FileInboxView(), signal, settings, lock)
        controller.closed = { [weak self, weak controller] in
            guard let self, let controller, page === controller else { return }
            page = nil
            if !busy { close() }
        }
        page = controller
        FilePresenter.dismissAll()
        Task {
            if !(await FilePresenter.present(controller)), page === controller { page = nil }
        }
    }

    func show(_ opened: SignalService.OpenedFile) {
        guard ready, let signal, let settings, let lock else { return }
        let reference = PageReference()
        let controller = makePage(FileViewerPage(opened: opened) {
            Task { await FilePresenter.dismiss(reference.page) }
        }, signal, settings, lock)
        reference.page = controller
        Task { _ = await FilePresenter.present(controller) }
    }

    private final class PageReference {
        weak var page: UIViewController?
    }

    private func makePage(_ content: some View, _ signal: SignalService, _ settings: AppSettings, _ lock: LockGate) -> FilePage {
        let root = content
            .environmentObject(self)
            .environmentObject(signal)
            .environmentObject(lock)
            .preferredColorScheme(settings.colorScheme)
            .tint(KTheme.accent)
        let controller = FilePage(rootView: AnyView(root))
        controller.modalPresentationStyle = .overFullScreen
        return controller
    }

    func close() {
        stage = nil
        for arrival in held { arrival.origin.discard() }
        held = []
        let shown = page
        page = nil
        Task { await FilePresenter.dismiss(shown) }
    }
}

private final class FilePage: UIHostingController<AnyView> {
    var closed: (() -> Void)?

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        if presentingViewController == nil || isBeingDismissed { closed?() }
    }
}
