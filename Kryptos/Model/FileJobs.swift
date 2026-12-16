import Foundation
import UIKit
import CipherCore

@MainActor
final class FileJob: ObservableObject, Identifiable {
    let id = UUID()
    let name: String
    let profileID: UUID
    let contact: String?
    let reveals: Bool
    @Published private(set) var progress: Double?
    private(set) var token: FileToken!

    init(name: String, profileID: UUID, contact: String?, total: Int64?, reveals: Bool) {
        self.name = name
        self.profileID = profileID
        self.contact = contact
        self.reveals = reveals
        progress = total.map { $0 > 0 } == true ? 0 : nil
        token = FileToken(total: total) { [weak self] value in
            Task { @MainActor in self?.show(value) }
        }
    }

    private func show(_ value: Double) {
        if value > progress ?? 0 { progress = value }
    }

    func cancel() { token.cancel() }
}

@MainActor
final class FileJobs: ObservableObject {
    static let shared = FileJobs()

    @Published private(set) var active: [FileJob] = []
    private var backgroundTask = UIBackgroundTaskIdentifier.invalid
    private nonisolated static let queue = DispatchQueue(label: "kryptos.files", qos: .userInitiated, attributes: .concurrent)
    private static let retryDelay: Duration = .milliseconds(100)

    func cancelAll() {
        for job in active { job.cancel() }
    }

    func cancelReveals() {
        for job in active where job.reveals { job.cancel() }
    }

    func encrypt(_ origin: FileOrigin, profileID: UUID, contact: String, signal: SignalService) async throws -> SignalService.OpenedFile {
        let id = randomBytes(FileFormat.idSize)
        let key = randomBytes(FileFormat.keySize)
        guard let draft = try FileVault.begin(profileID, SignalFormat.hex(id)) else { throw FileError.unavailable }
        do {
            let total = await origin.size()
            return try await run(name: origin.name, profileID: profileID, contact: contact, total: total) { job in
                let token = job.token!
                let pointer = try await Self.offMain(token) {
                    try origin.withURL(token) { url in
                        let about = FileAbout(url)
                        if let expected = about.size {
                            guard expected <= FileFormat.maxSize else { throw FileFormatError.tooLarge }
                            try FileVault.ensureSpace(FileFormat.containerSize(expected))
                        }
                        let input = try FileInput(url)
                        let output = try FileOutput(draft.url)
                        try output.write(Data(count: FileFormat.headerSize))
                        let size = try FileFormat.encrypt(key: key, id: id, read: input.read, write: output.write,
                                                          progress: token.advance)
                        try output.synchronize()
                        return try FilePointer(id: id, key: key, size: size, name: about.name, mime: about.mime)
                    }
                }
                await Self.waitForProtectedData()
                try token.check()
                return try signal.sendFile(pointer, profileID: profileID, fingerprint: contact,
                                           write: { try FileVault.writeHeader($0, to: draft.url) },
                                           commit: { try FileVault.commit(draft) })
            }
        } catch {
            FileVault.abort(draft)
            FileVault.delete(profileID, [draft.id])
            throw error
        }
    }

    func isOurs(_ origin: FileOrigin, contact: String?, signal: SignalService) async throws -> Bool {
        guard !origin.isMedia else { return false }
        do {
            return try await run(name: origin.name, profileID: signal.currentID, contact: contact, total: nil) { job in
                let token = job.token!
                let header = try await Self.offMain(token) { try origin.withURL(token) { try Self.header($0) } }
                return signal.knowsFile(header)
            }
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            return false
        }
    }

    func receive(_ origin: FileOrigin, contact: String? = nil, signal: SignalService) async throws -> SignalService.OpenedFile {
        let total = await origin.size()
        return try await run(name: origin.name, profileID: signal.currentID, contact: contact, total: total) { job in
            let token = job.token!
            let header = try await Self.offMain(token) { try origin.withURL(token) { try Self.header($0) } }
            let opened = try signal.openFile(header)
            defer { signal.settleFile(opened) }
            let pointer = try opened.file.pointer()
            guard let draft = try await Self.draft(opened) else { return opened }
            do {
                try await Self.offMain(token) {
                    try origin.withURL(token) { url in
                        let largest = FileFormat.largestContainer(pointer.size)
                        try FileVault.ensureSpace(min(FileAbout(url).size ?? FileFormat.containerSize(pointer.size), largest))
                        let input = try FileInput(url)
                        guard try FileFormat.fill(FileFormat.headerSize, input.read) == header else { throw FileFormatError.damaged }
                        let output = try FileOutput(draft.url)
                        try output.write(header)
                        try FileFormat.verify(pointer, read: input.read, write: output.write, progress: token.advance)
                        try output.synchronize()
                    }
                }
                signal.settleFile(opened)
                try FileVault.commit(draft)
            } catch {
                FileVault.abort(draft)
                throw error
            }
            guard signal.hasFile(opened.file.id, profileID: opened.profileID, fingerprint: opened.chat) else {
                FileVault.delete(opened.profileID, [opened.file.id])
                throw FileError.forgotten
            }
            return opened
        }
    }

    func plainCopy(_ opened: SignalService.OpenedFile) async throws -> URL {
        let file = opened.file
        return try await run(name: file.name, profileID: opened.profileID, contact: nil, total: file.size, reveals: true) { job in
            let token = job.token!
            return try await Self.offMain(token) {
                try FileVault.ensureSpace(file.size)
                let source = try FileVault.open(opened.profileID, file)
                defer { source.close() }
                let target = try FileCopies.place(named: file.name, kind: .plain)
                do {
                    guard FileManager.default.createFile(atPath: target.path, contents: nil,
                                                         attributes: [.protectionKey: FileProtectionType.complete]) else {
                        throw CocoaError(.fileWriteUnknown)
                    }
                    let output = try FileOutput(target)
                    var at: Int64 = 0
                    while at < source.size {
                        let part = try source.read(at: at, count: FileFormat.chunkSize)
                        try output.write(part)
                        at += Int64(part.count)
                        try token.advance(at)
                    }
                } catch {
                    FileCopies.remove(target)
                    throw error
                }
                return target
            }
        }
    }

    func sealedCopies(_ files: [SignalService.OpenedFile]) async throws -> [URL] {
        try await Self.offMain(FileToken(total: nil) { _ in }) {
            FileCopies.removeOldShared()
            return try files.map {
                try FileCopies.clone(FileVault.url($0.profileID, $0.file.id), named: FileFormat.randomName(), kind: .shared)
            }
        }
    }

    private func run<T: Sendable>(name: String, profileID: UUID, contact: String?, total: Int64?, reveals: Bool = false,
                                  _ body: (FileJob) async throws -> T) async throws -> T {
        let job = FileJob(name: name, profileID: profileID, contact: contact, total: total, reveals: reveals)
        active.append(job)
        hold()
        defer {
            active.removeAll { $0 === job }
            hold()
        }
        do {
            return try await body(job)
        } catch {
            if job.token.isCancelled { throw CancellationError() }
            throw Self.isOutOfSpace(error) ? FileVaultError.noSpace : error
        }
    }

    private static func draft(_ opened: SignalService.OpenedFile) async throws -> FileVault.Draft? {
        while true {
            if FileVault.has(opened.profileID, opened.file.id) { return nil }
            if let draft = try FileVault.begin(opened.profileID, opened.file.id) { return draft }
            try await Task.sleep(for: retryDelay)
        }
    }

    private nonisolated static func header(_ url: URL) throws -> Data {
        let header = try FileFormat.fill(FileFormat.headerSize, FileInput(url).read)
        guard header.count == FileFormat.headerSize else { throw FileError.notForUs }
        return header
    }

    nonisolated static func offMain<T: Sendable>(_ token: FileToken, _ body: @escaping @Sendable () throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { continuation in
            queue.async {
                continuation.resume(with: Result {
                    try token.check()
                    return try body()
                })
            }
        }
    }

    private static func waitForProtectedData() async {
        guard !UIApplication.shared.isProtectedDataAvailable else { return }
        for await _ in NotificationCenter.default.notifications(named: UIApplication.protectedDataDidBecomeAvailableNotification).map({ _ in () }) {
            if UIApplication.shared.isProtectedDataAvailable { return }
        }
    }

    private nonisolated static func isOutOfSpace(_ error: Error) -> Bool {
        var next: NSError? = error as NSError
        for _ in 0 ..< 8 {
            guard let current = next else { return false }
            if current.domain == NSPOSIXErrorDomain, current.code == Int(ENOSPC) { return true }
            if current.domain == NSCocoaErrorDomain, current.code == CocoaError.fileWriteOutOfSpace.rawValue { return true }
            next = current.userInfo[NSUnderlyingErrorKey] as? NSError
        }
        return false
    }

    private func hold() {
        let busy = !active.isEmpty
        UIApplication.shared.isIdleTimerDisabled = busy
        if busy, backgroundTask == .invalid {
            backgroundTask = UIApplication.shared.beginBackgroundTask { [weak self] in
                MainActor.assumeIsolated { self?.release() }
            }
        } else if !busy {
            release()
        }
    }

    private func release() {
        guard backgroundTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(backgroundTask)
        backgroundTask = .invalid
    }
}

@MainActor
enum FileErrorText {
    static func of(_ error: Error, sending: Bool) -> String {
        switch error {
        case SignalServiceError.sessionLost, SignalServiceError.storageUnavailable:
            return (error as? SignalServiceError)?.errorDescription ?? ""
        case FileVaultError.noSpace:
            return String(localized: "Not enough space on the device.")
        case FileFormatError.tooLarge:
            return String(localized: "The file is larger than 64 GB.")
        case CipherError.unsupportedFormat:
            return String(localized: "This message was made by a newer version of Kryptos. Update the app to read it.")
        case FileError.forgotten:
            return String(localized: "The file is not on this device.")
        default:
            break
        }
        if sending { return String(localized: "Could not encrypt the file.") }
        if FileErrorText.isDamage(error) { return String(localized: "The file is damaged or not fully downloaded.") }
        return ChatView.decryptFailureMessage(for: error, encrypted: true)
    }

    private static func isDamage(_ error: Error) -> Bool {
        if error is FileFormatError || error is POSIXError || error is CocoaError { return true }
        let domain = (error as NSError).domain
        return domain == NSCocoaErrorDomain || domain == NSPOSIXErrorDomain
    }
}
