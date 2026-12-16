import Foundation
import UniformTypeIdentifiers
import CipherCore

final class FileToken: @unchecked Sendable {
    private let lock = NSLock()
    private var cancelled = false
    private var handlers: [UUID: () -> Void] = [:]
    private var shown = 0.0
    private let total: Int64
    private let report: @Sendable (Double) -> Void
    private static let step = 0.01

    init(total: Int64?, report: @escaping @Sendable (Double) -> Void) {
        self.total = total ?? 0
        self.report = report
    }

    var isCancelled: Bool { lock.withLock { cancelled } }

    func check() throws {
        if isCancelled { throw CancellationError() }
    }

    func advance(_ done: Int64) throws {
        try check()
        guard total > 0 else { return }
        let next = min(1, Double(done) / Double(total))
        let due = lock.withLock { () -> Bool in
            guard next - shown >= Self.step || (next == 1 && shown < 1) else { return false }
            shown = next
            return true
        }
        if due { report(next) }
    }

    func cancel() {
        let pending = lock.withLock { () -> [() -> Void] in
            cancelled = true
            defer { handlers = [:] }
            return Array(handlers.values)
        }
        for handler in pending { handler() }
    }

    func whileCancellable<T>(_ handler: @escaping () -> Void, _ body: () throws -> T) throws -> T {
        let id = UUID()
        let stopped = lock.withLock { () -> Bool in
            if !cancelled { handlers[id] = handler }
            return cancelled
        }
        if stopped { throw CancellationError() }
        defer { lock.withLock { handlers[id] = nil } }
        return try body()
    }
}

final class FileInput {
    private let descriptor: Int32

    init(_ url: URL) throws {
        descriptor = Darwin.open(url.path, O_RDONLY | O_CLOEXEC)
        guard descriptor >= 0 else { throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
        _ = fcntl(descriptor, F_RDAHEAD, 1)
    }

    deinit { Darwin.close(descriptor) }

    func read(_ count: Int) throws -> Data {
        var data = Data(count: count)
        while true {
            let n = data.withUnsafeMutableBytes { Darwin.read(descriptor, $0.baseAddress, count) }
            if n < 0, errno == EINTR { continue }
            guard n >= 0 else { throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
            return n == count ? data : data.prefix(n)
        }
    }
}

final class FileOutput {
    private let descriptor: Int32

    init(_ url: URL) throws {
        descriptor = Darwin.open(url.path, O_WRONLY | O_TRUNC | O_CLOEXEC)
        guard descriptor >= 0 else { throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
    }

    deinit { Darwin.close(descriptor) }

    func write(_ data: Data) throws {
        try data.withUnsafeBytes { buffer in
            var done = 0
            while done < buffer.count {
                let n = Darwin.write(descriptor, buffer.baseAddress! + done, buffer.count - done)
                if n < 0, errno == EINTR { continue }
                guard n > 0 else { throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
                done += n
            }
        }
    }

    func synchronize() throws {
        guard fsync(descriptor) == 0 else { throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
    }
}

struct FileAbout: Sendable {
    let name: String
    let mime: String
    let size: Int64?

    init(_ url: URL) {
        let label = FilePointer.cleanName(url.lastPathComponent)
        let ending = (label as NSString).pathExtension.lowercased()
        let values = try? url.resourceValues(forKeys: [.fileSizeKey, .contentTypeKey])
        let type = ending.isEmpty ? values?.contentType : UTType(filenameExtension: ending)
        let known = type == UTType(filenameExtension: "bin") ? nil : type?.preferredMIMEType
        mime = FilePointer.cleanMime(known)
        if ending.isEmpty, let missing = type?.preferredFilenameExtension {
            name = FilePointer.cleanName("\(label).\(missing)")
        } else {
            name = label
        }
        size = values?.fileSize.map(Int64.init)
    }
}

struct FileOrigin: @unchecked Sendable {
    private enum Place {
        case url(URL, disposable: Bool)
        case media(NSItemProvider)
    }

    private let place: Place

    init(_ url: URL, disposable: Bool = false) { place = .url(url, disposable: disposable) }

    init(media: NSItemProvider) { place = .media(media) }

    var name: String {
        switch place {
        case .url(let url, _): FilePointer.cleanName(url.lastPathComponent)
        case .media(let provider): FilePointer.cleanName(provider.suggestedName)
        }
    }

    var isContainer: Bool {
        guard case .url(let url, _) = place else { return false }
        return url.pathExtension.lowercased() == "bin"
    }

    var isMedia: Bool {
        if case .media = place { return true }
        return false
    }

    func size() async -> Int64? {
        guard case .url(let url, _) = place else { return nil }
        return await Task.detached {
            let secured = url.startAccessingSecurityScopedResource()
            defer { if secured { url.stopAccessingSecurityScopedResource() } }
            return FileAbout(url).size
        }.value
    }

    func discard() {
        guard case .url(let url, disposable: true) = place else { return }
        try? FileManager.default.removeItem(at: url)
    }

    func withURL<T>(_ token: FileToken, _ body: (URL) throws -> T) throws -> T {
        switch place {
        case .url(let url, _):
            return try Self.coordinated(url, token, body)
        case .media(let provider):
            let copy = try Self.copy(of: provider, token)
            defer { FileCopies.remove(copy) }
            return try body(copy)
        }
    }

    private static func coordinated<T>(_ url: URL, _ token: FileToken, _ body: (URL) throws -> T) throws -> T {
        let secured = url.startAccessingSecurityScopedResource()
        defer { if secured { url.stopAccessingSecurityScopedResource() } }
        let coordinator = NSFileCoordinator()
        var failure: NSError?
        var outcome: Result<T, Error>?
        try token.whileCancellable({ coordinator.cancel() }) {
            coordinator.coordinate(readingItemAt: url, options: .withoutChanges, error: &failure) { target in
                outcome = Result { try body(target) }
            }
        }
        if let outcome { return try outcome.get() }
        try token.check()
        throw failure ?? CocoaError(.fileReadUnknown)
    }

    private static func copy(of provider: NSItemProvider, _ token: FileToken) throws -> URL {
        let types = provider.registeredTypeIdentifiers
        let wanted = types.first { identifier in
            UTType(identifier).map { $0.conforms(to: .movie) || $0.conforms(to: .image) } ?? false
        }
        guard let identifier = wanted ?? types.first else { throw CocoaError(.fileReadUnknown) }
        let done = DispatchSemaphore(value: 0)
        let outcome = Outcome()
        let progress = provider.loadFileRepresentation(forTypeIdentifier: identifier) { url, error in
            outcome.result = Result {
                guard let url else { throw error ?? CocoaError(.fileReadUnknown) }
                return try FileCopies.clone(url, named: FilePointer.cleanName(url.lastPathComponent), kind: .picked)
            }
            done.signal()
        }
        do {
            try token.whileCancellable({ progress.cancel() }) { done.wait() }
        } catch {
            progress.cancel()
            throw error
        }
        let copy = try outcome.result?.get()
        guard let copy else { throw CocoaError(.fileReadUnknown) }
        do {
            try token.check()
        } catch {
            FileCopies.remove(copy)
            throw error
        }
        return copy
    }

    private final class Outcome: @unchecked Sendable {
        var result: Result<URL, Error>?
    }
}

enum FileCopies {
    enum Kind: String, CaseIterable {
        case picked, plain, shared
    }

    private static let sharedLifetime: TimeInterval = 3600

    private static var root: URL { FileManager.default.temporaryDirectory.appendingPathComponent("kryptos-copies", isDirectory: true) }

    private static func directory(_ kind: Kind) -> URL { root.appendingPathComponent(kind.rawValue, isDirectory: true) }

    static func place(named name: String, kind: Kind) throws -> URL {
        let dir = directory(kind).appendingPathComponent(UUID().uuidString, isDirectory: true)
        let protection: FileProtectionType = kind == .shared ? .completeUntilFirstUserAuthentication : .complete
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true, attributes: [.protectionKey: protection])
        return dir.appendingPathComponent(name)
    }

    static func clone(_ source: URL, named name: String, kind: Kind) throws -> URL {
        let target = try place(named: name, kind: kind)
        do {
            try FileManager.default.copyItem(at: source, to: target)
            let protection: FileProtectionType = kind == .shared ? .completeUntilFirstUserAuthentication : .completeUnlessOpen
            try FileManager.default.setAttributes([.protectionKey: protection], ofItemAtPath: target.path)
        } catch {
            remove(target)
            throw error
        }
        return target
    }

    static func remove(_ copy: URL) { try? FileManager.default.removeItem(at: copy.deletingLastPathComponent()) }

    static func adopt(_ delivered: URL) -> URL? {
        guard let target = try? place(named: delivered.lastPathComponent, kind: .picked) else { return nil }
        do {
            try FileManager.default.moveItem(at: delivered, to: target)
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUnlessOpen], ofItemAtPath: target.path)
            return target
        } catch {
            if !FileManager.default.fileExists(atPath: delivered.path) { return target }
            remove(target)
            return nil
        }
    }

    static func removeDelivered(except kept: [URL]) {
        let fm = FileManager.default
        var places: [URL] = []
        if let documents = try? fm.url(for: .documentDirectory, in: .userDomainMask, appropriateFor: nil, create: false) {
            places.append(documents.appendingPathComponent("Inbox", isDirectory: true))
        }
        if let entries = try? fm.contentsOfDirectory(at: fm.temporaryDirectory, includingPropertiesForKeys: nil) {
            places += entries.filter { $0.lastPathComponent.hasSuffix("-Inbox") }
        }
        let busy = Set(kept.map { $0.resolvingSymlinksInPath().path })
        for place in places {
            for entry in (try? fm.contentsOfDirectory(at: place, includingPropertiesForKeys: nil)) ?? []
            where !busy.contains(entry.resolvingSymlinksInPath().path) {
                try? fm.removeItem(at: entry)
            }
        }
    }

    static func removeAll(_ kind: Kind) { try? FileManager.default.removeItem(at: directory(kind)) }

    static func removeOldShared(now: Date = Date()) {
        let fm = FileManager.default
        guard let entries = try? fm.contentsOfDirectory(at: directory(.shared), includingPropertiesForKeys: [.creationDateKey]) else { return }
        for entry in entries {
            let made = (try? entry.resourceValues(forKeys: [.creationDateKey]))?.creationDate ?? .distantPast
            if abs(now.timeIntervalSince(made)) > sharedLifetime { try? fm.removeItem(at: entry) }
        }
    }

    static func isDelivered(_ url: URL) -> Bool {
        let fm = FileManager.default
        let path = url.resolvingSymlinksInPath().path
        var places = [fm.temporaryDirectory]
        if let documents = try? fm.url(for: .documentDirectory, in: .userDomainMask, appropriateFor: nil, create: false) {
            places.append(documents.appendingPathComponent("Inbox", isDirectory: true))
        }
        return places.contains { path.hasPrefix($0.resolvingSymlinksInPath().path + "/") }
            && !path.hasPrefix(root.resolvingSymlinksInPath().path + "/")
    }
}
