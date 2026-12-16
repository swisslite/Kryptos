import SwiftUI
import UIKit
import PhotosUI
import QuickLook
import UniformTypeIdentifiers

@MainActor
enum FilePresenter {
    static let maxSources = 100
    static var isOpen = false
    private static var shown: [Weak] = []
    private static var epoch = 0
    private static let pause: Duration = .milliseconds(50)

    private struct Weak {
        weak var controller: UIViewController?
    }

    private static func top() -> UIViewController? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let scene = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
        guard let window = scene?.windows.first(where: \.isKeyWindow) ?? scene?.windows.first,
              var controller = window.rootViewController else { return nil }
        while let next = controller.presentedViewController, !next.isBeingDismissed { controller = next }
        return controller
    }

    private static func settle() async {
        await wait {
            guard let host = top() else { return true }
            return !host.isBeingPresented && !host.isBeingDismissed && host.presentedViewController == nil
        }
    }

    static func present(_ controller: UIViewController) async -> Bool {
        let started = epoch
        guard isOpen else { return false }
        await settle()
        guard started == epoch, isOpen, var host = top() else { return false }
        if host is UIAlertController, let below = host.presentingViewController {
            await withCheckedContinuation { continuation in
                host.dismiss(animated: false) { continuation.resume() }
            }
            host = below
        }
        guard started == epoch, isOpen else { return false }
        shown.removeAll { $0.controller == nil }
        shown.append(Weak(controller: controller))
        host.present(controller, animated: true) { ScreenCover.raise() }
        await wait(1200) { started != epoch || controller.presentingViewController != nil }
        guard started == epoch else {
            Task {
                await wait(1200) { controller.presentingViewController != nil }
                controller.presentingViewController?.dismiss(animated: false)
            }
            return false
        }
        return controller.presentingViewController != nil
    }

    private static func wait(_ pauses: Int = 200, _ done: () -> Bool) async {
        for _ in 0 ..< pauses {
            if done() { return }
            try? await Task.sleep(for: pause)
        }
    }

    static func dismiss(_ controller: UIViewController?) async {
        guard let controller else { return }
        await settle()
        controller.presentingViewController?.dismiss(animated: true)
    }

    static func leave(_ controller: UIViewController) async {
        await wait { controller.presentingViewController == nil }
    }

    static func dismissAll() {
        epoch += 1
        let open = shown.compactMap(\.controller)
        shown = []
        for controller in open where controller.presentingViewController != nil {
            controller.presentingViewController?.dismiss(animated: false)
        }
        Picking.cancelAll()
        Waiting.cancelAll()
    }

    static func media() async -> [FileOrigin] {
        var configuration = PHPickerConfiguration()
        configuration.filter = .any(of: [.images, .videos])
        configuration.selectionLimit = maxSources
        configuration.selection = .ordered
        configuration.preferredAssetRepresentationMode = .current
        let picker = PHPickerViewController(configuration: configuration)
        return await Picking.run(picker) { picker.delegate = $0 }
    }

    static func documents() async -> [FileOrigin] {
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.data])
        picker.allowsMultipleSelection = true
        return await Picking.run(picker) { picker.delegate = $0 }
    }

    static func export(_ copy: URL) async -> Bool {
        let picker = UIDocumentPickerViewController(forExporting: [copy], asCopy: false)
        return await !Picking.run(picker) { picker.delegate = $0 }.isEmpty
    }

    static func share(_ copies: [URL]) async {
        let sheet = ShareController(activityItems: copies, applicationActivities: nil)
        let delivered = await Waiting.run(sheet, cancelled: true) { waiting in
            sheet.completionWithItemsHandler = { activity, completed, _, _ in
                if activity == nil || completed { waiting.finish(completed) }
            }
            sheet.closed = {
                Task {
                    try? await Task.sleep(for: .seconds(2))
                    waiting.finish(true)
                }
            }
        }
        if !delivered { for copy in copies { FileCopies.remove(copy) } }
        await leave(sheet)
    }

    static func preview(_ copy: URL) async {
        if !(await present(PreviewController(copy))) { FileCopies.remove(copy) }
    }
}

@MainActor
private final class Waiting {
    private static var active: [Waiting] = []
    private let cancelled: Bool
    private var continuation: CheckedContinuation<Bool, Never>?

    private init(_ cancelled: Bool) { self.cancelled = cancelled }

    static func run(_ controller: UIViewController, cancelled: Bool, _ attach: (Waiting) -> Void) async -> Bool {
        let waiting = Waiting(cancelled)
        attach(waiting)
        return await withCheckedContinuation { continuation in
            waiting.continuation = continuation
            active.append(waiting)
            Task {
                if !(await FilePresenter.present(controller)) { waiting.finish(false) }
            }
        }
    }

    static func cancelAll() {
        for waiting in active { waiting.finish(waiting.cancelled) }
    }

    func finish(_ value: Bool) {
        Waiting.active.removeAll { $0 === self }
        let pending = continuation
        continuation = nil
        pending?.resume(returning: value)
    }
}

private final class ShareController: UIActivityViewController {
    var closed: (() -> Void)?

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        if presentingViewController == nil || isBeingDismissed { closed?() }
    }
}

@MainActor
private final class Picking: NSObject, PHPickerViewControllerDelegate, UIDocumentPickerDelegate, UIAdaptivePresentationControllerDelegate {
    private static var active: [Picking] = []
    private var continuation: CheckedContinuation<[FileOrigin], Never>?

    static func run(_ controller: UIViewController, _ attach: (Picking) -> Void) async -> [FileOrigin] {
        let picking = Picking()
        attach(picking)
        controller.presentationController?.delegate = picking
        let origins = await withCheckedContinuation { continuation in
            picking.continuation = continuation
            active.append(picking)
            Task {
                if !(await FilePresenter.present(controller)) { picking.finish([]) }
            }
        }
        await FilePresenter.leave(controller)
        return origins
    }

    static func cancelAll() {
        for picking in active { picking.finish([]) }
    }

    private func finish(_ origins: [FileOrigin]) {
        Picking.active.removeAll { $0 === self }
        let pending = continuation
        continuation = nil
        pending?.resume(returning: origins)
    }

    func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
        picker.dismiss(animated: true)
        finish(results.prefix(FilePresenter.maxSources).map { FileOrigin(media: $0.itemProvider) })
    }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        finish(urls.prefix(FilePresenter.maxSources).map { FileOrigin($0) })
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { finish([]) }

    func presentationControllerDidDismiss(_ presentationController: UIPresentationController) { finish([]) }
}

private final class PreviewController: QLPreviewController, QLPreviewControllerDataSource {
    private let copy: URL

    init(_ copy: URL) {
        self.copy = copy
        super.init(nibName: nil, bundle: nil)
        dataSource = self
        modalPresentationStyle = .overFullScreen
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        if presentingViewController == nil || isBeingDismissed { FileCopies.remove(copy) }
    }

    func numberOfPreviewItems(in controller: QLPreviewController) -> Int { 1 }

    func previewController(_ controller: QLPreviewController, previewItemAt index: Int) -> any QLPreviewItem { copy as NSURL }
}
