import Foundation
import CipherCore

enum FileVaultError: Error {
    case noSpace
    case badName
    case notFound
}

enum FileVault {
    private static let folder = "kryptos-files"
    private static let partSuffix = ".part"
    private static let reserve: Int64 = 64 << 20

    private static let lock = NSLock()
    private nonisolated(unsafe) static var writing = Set<String>()
    private nonisolated(unsafe) static var readers: [String: [WeakSource]] = [:]

    private struct WeakSource {
        weak var source: FileSource?
    }

    struct Draft: Sendable {
        let profile: UUID
        let id: String
        let url: URL
    }

    static let changed = Notification.Name("kryptos.files.changed")

    private static var localRoot: URL? {
        (try? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true))?
            .appendingPathComponent(folder, isDirectory: true)
    }

    private static var root: URL { AppGroup.container.appendingPathComponent(folder, isDirectory: true) }

    private static func directory(_ profile: UUID) -> URL {
        root.appendingPathComponent(profile.uuidString, isDirectory: true)
    }

    private static func isValid(_ id: String) -> Bool {
        id.utf8.count == 2 * FileFormat.idSize && id.utf8.allSatisfy { (48 ... 57).contains($0) || (97 ... 102).contains($0) }
    }

    static func url(_ profile: UUID, _ id: String) throws -> URL {
        guard isValid(id) else { throw FileVaultError.badName }
        return directory(profile).appendingPathComponent(id)
    }

    static func has(_ profile: UUID, _ id: String) -> Bool {
        guard let url = try? url(profile, id) else { return false }
        return FileManager.default.fileExists(atPath: url.path)
    }

    static func ensureSpace(_ bytes: Int64) throws {
        guard let free = try? AppGroup.container.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
            .volumeAvailableCapacityForImportantUsage, free > 0 else { return }
        if free - reserve < bytes { throw FileVaultError.noSpace }
    }

    static func begin(_ profile: UUID, _ id: String) throws -> Draft? {
        let target = try url(profile, id)
        let part = URL(fileURLWithPath: target.path + partSuffix)
        guard lock.withLock({ writing.insert(part.lastPathComponent).inserted }) else { return nil }
        do {
            let dir = directory(profile)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true,
                                                    attributes: [.protectionKey: FileProtectionType.completeUnlessOpen])
            SharedStore.excludeFromBackup(root)
            try? FileManager.default.removeItem(at: part)
            guard FileManager.default.createFile(atPath: part.path, contents: nil,
                                                 attributes: [.protectionKey: FileProtectionType.completeUnlessOpen]) else {
                throw CocoaError(.fileWriteUnknown)
            }
        } catch {
            lock.withLock { _ = writing.remove(part.lastPathComponent) }
            throw error
        }
        return Draft(profile: profile, id: id, url: part)
    }

    static func commit(_ draft: Draft) throws {
        defer { lock.withLock { _ = writing.remove(draft.url.lastPathComponent) } }
        let target = try url(draft.profile, draft.id)
        guard rename(draft.url.path, target.path) == 0 else {
            let failure = errno
            try? FileManager.default.removeItem(at: draft.url)
            throw POSIXError(POSIXErrorCode(rawValue: failure) ?? .EIO)
        }
        NotificationCenter.default.post(name: changed, object: nil)
    }

    static func abort(_ draft: Draft) {
        lock.withLock { _ = writing.remove(draft.url.lastPathComponent) }
        try? FileManager.default.removeItem(at: draft.url)
    }

    static func open(_ profile: UUID, _ file: FileRef) throws -> FileSource {
        let source = try FileSource(url: url(profile, file.id), pointer: file.pointer())
        lock.withLock {
            readers[file.id, default: []].removeAll { $0.source == nil }
            readers[file.id, default: []].append(WeakSource(source: source))
        }
        return source
    }

    static func closeReaders() {
        let open = lock.withLock { () -> [WeakSource] in
            defer { readers = [:] }
            return readers.values.flatMap { $0 }
        }
        for reader in open { reader.source?.close() }
    }

    static func delete(_ profile: UUID, _ ids: some Sequence<String>) {
        for id in ids {
            guard let url = try? url(profile, id) else { continue }
            let open = lock.withLock { readers.removeValue(forKey: id) ?? [] }
            for reader in open { reader.source?.close() }
            try? FileManager.default.removeItem(at: url)
        }
        NotificationCenter.default.post(name: changed, object: nil)
    }

    static func deleteProfile(_ profile: UUID) {
        closeReaders()
        try? FileManager.default.removeItem(at: directory(profile))
        if let localRoot { try? FileManager.default.removeItem(at: localRoot.appendingPathComponent(profile.uuidString)) }
        NotificationCenter.default.post(name: changed, object: nil)
    }

    static func deleteAll() {
        closeReaders()
        for base in [root, localRoot].compactMap({ $0 }) { try? FileManager.default.removeItem(at: base) }
        NotificationCenter.default.post(name: changed, object: nil)
    }

    static func keepOnly(_ profile: UUID, _ ids: Set<String>) {
        let dir = directory(profile)
        guard let entries = try? FileManager.default.contentsOfDirectory(atPath: dir.path) else { return }
        let busy = lock.withLock { writing }
        for name in entries where !ids.contains(name) && !busy.contains(name) {
            try? FileManager.default.removeItem(at: dir.appendingPathComponent(name))
        }
    }

    static func adoptLocal(_ profile: UUID) {
        guard AppGroup.isShared, let localRoot else { return }
        let fm = FileManager.default
        let from = localRoot.appendingPathComponent(profile.uuidString, isDirectory: true)
        guard let entries = try? fm.contentsOfDirectory(atPath: from.path) else { return }
        let dir = directory(profile)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true,
                                attributes: [.protectionKey: FileProtectionType.completeUnlessOpen])
        SharedStore.excludeFromBackup(root)
        for name in entries where isValid(name) && !fm.fileExists(atPath: dir.appendingPathComponent(name).path) {
            try? fm.moveItem(at: from.appendingPathComponent(name), to: dir.appendingPathComponent(name))
        }
        try? fm.removeItem(at: from)
    }

    static func writeHeader(_ header: Data, to url: URL) throws {
        guard header.count == FileFormat.headerSize else { throw FileVaultError.badName }
        let handle = try FileHandle(forUpdating: url)
        defer { try? handle.close() }
        try handle.seek(toOffset: 0)
        try handle.write(contentsOf: header)
        try handle.synchronize()
    }

    static func rewriteHeader(_ profile: UUID, _ id: String, _ header: Data) throws {
        let target = try url(profile, id)
        guard FileManager.default.fileExists(atPath: target.path) else { throw FileVaultError.notFound }
        try writeHeader(header, to: target)
    }
}
