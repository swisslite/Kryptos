import Foundation
import CryptoKit
import SQLite3
import CipherCore

struct StoredMessage {
    var contact: String
    var message: ChatMessage
}

enum HistoryError: Error {
    case sqlite(Int32)
    case damaged
    case sealing
    case schema
}

enum HistoryCodec {
    private static let magic = Data([0x4B, 0x53, 0x42, 0x02])
    private static let headerLength = 4 + 12 + 16
    private static let version: UInt8 = 1
    private static let fileVersion: UInt8 = 2
    private static let groupVersion: UInt8 = 3
    private static let groupFileVersion: UInt8 = 4
    private static let hasExpiry: UInt8 = 0x01
    private static let mine: UInt8 = 0x02

    private struct Reader {
        let raw: UnsafeRawBufferPointer
        var offset = 0

        var isAtEnd: Bool { offset == raw.count }

        mutating func take(_ count: Int) -> UnsafeRawBufferPointer? {
            guard count >= 0, count <= raw.count - offset else { return nil }
            defer { offset += count }
            return UnsafeRawBufferPointer(rebasing: raw[offset ..< offset + count])
        }

        mutating func integer<T: FixedWidthInteger>(_: T.Type) -> T? {
            take(MemoryLayout<T>.size)?.reduce(T(0)) { $0 << 8 | T($1) }
        }
    }

    private static func context(_ profile: String, _ seq: Int64) -> Data {
        magic + Data("kryptos/history/v1/\(profile)/\(seq)".utf8)
    }

    private static func append<T: FixedWidthInteger>(_ value: T, to data: inout Data) {
        withUnsafeBytes(of: value.bigEndian) { data.append(contentsOf: $0) }
    }

    static func encode(contact: String, message: ChatMessage) throws -> Data {
        let who = Data(contact.utf8)
        let textCount = message.text.utf8.count
        guard who.count <= Int(UInt16.max), textCount <= Int(Int32.max) else { throw HistoryError.sealing }
        let file = try message.file.map { try encode($0) }
        let extra = message.sender != nil || message.event != nil
            ? [Data((message.sender ?? "").utf8), Data((message.event ?? "").utf8)] : []
        guard extra.allSatisfy({ $0.count <= Int(UInt16.max) }) else { throw HistoryError.sealing }
        let size = 2 + 2 + who.count + 16 + 8 + (message.expiresAfter == nil ? 0 : 8) + 4 + textCount + (file?.count ?? 0)
            + extra.reduce(0) { $0 + 2 + $1.count }
        var out = Data(capacity: size)
        out.append(file != nil ? (extra.isEmpty ? fileVersion : groupFileVersion) : (extra.isEmpty ? version : groupVersion))
        out.append((message.expiresAfter == nil ? 0 : hasExpiry) | (message.mine ? mine : 0))
        append(UInt16(who.count), to: &out)
        out.append(who)
        withUnsafeBytes(of: message.id.uuid) { out.append(contentsOf: $0) }
        append(message.date.timeIntervalSinceReferenceDate.bitPattern, to: &out)
        if let expiresAfter = message.expiresAfter { append(expiresAfter.bitPattern, to: &out) }
        append(UInt32(textCount), to: &out)
        out.append(contentsOf: message.text.utf8)
        if let file { out.append(file) }
        for field in extra {
            append(UInt16(field.count), to: &out)
            out.append(field)
        }
        return out
    }

    private static func encode(_ file: FileRef) throws -> Data {
        let pointer = try file.pointer()
        var out = pointer.id + pointer.key
        append(pointer.size, to: &out)
        for text in [pointer.name, pointer.mime] {
            append(UInt16(text.utf8.count), to: &out)
            out.append(contentsOf: text.utf8)
        }
        return out
    }

    private static func file(_ reader: inout Reader) -> FileRef? {
        guard let id = reader.take(FileFormat.idSize),
              let key = reader.take(FileFormat.keySize),
              let size = reader.integer(UInt64.self),
              let nameCount = reader.integer(UInt16.self), let name = reader.take(Int(nameCount)),
              let mimeCount = reader.integer(UInt16.self), let mime = reader.take(Int(mimeCount)),
              let pointer = try? FilePointer(id: Data(id), key: Data(key), size: Int64(bitPattern: size),
                                             name: String(decoding: name, as: UTF8.self),
                                             mime: String(decoding: mime, as: UTF8.self)) else { return nil }
        return FileRef(pointer)
    }

    static func decode(_ plain: Data) -> StoredMessage? {
        plain.withUnsafeBytes { raw -> StoredMessage? in
            var reader = Reader(raw: raw)
            guard let found = reader.integer(UInt8.self),
                  [version, fileVersion, groupVersion, groupFileVersion].contains(found),
                  let flags = reader.integer(UInt8.self),
                  let whoCount = reader.integer(UInt16.self),
                  let who = reader.take(Int(whoCount)),
                  let id = reader.take(16),
                  let date = reader.integer(UInt64.self) else { return nil }
            var expiresAfter: TimeInterval?
            if flags & hasExpiry != 0 {
                guard let bits = reader.integer(UInt64.self) else { return nil }
                expiresAfter = TimeInterval(bitPattern: bits)
            }
            guard let textCount = reader.integer(UInt32.self),
                  let text = reader.take(Int(textCount)) else { return nil }
            let filed = found == fileVersion || found == groupFileVersion
            let attached = filed ? file(&reader) : nil
            var extra: [String?] = [nil, nil]
            if found == groupVersion || found == groupFileVersion {
                for index in extra.indices {
                    guard let count = reader.integer(UInt16.self), let field = reader.take(Int(count)) else { return nil }
                    extra[index] = field.isEmpty ? nil : String(decoding: field, as: UTF8.self)
                }
            }
            guard reader.isAtEnd, !filed || attached != nil else { return nil }
            let message = ChatMessage(id: UUID(uuid: id.loadUnaligned(as: uuid_t.self)),
                                      text: String(decoding: text, as: UTF8.self),
                                      mine: flags & mine != 0,
                                      date: Date(timeIntervalSinceReferenceDate: TimeInterval(bitPattern: date)),
                                      expiresAfter: expiresAfter, file: attached, sender: extra[0], event: extra[1])
            return StoredMessage(contact: String(decoding: who, as: UTF8.self), message: message)
        }
    }

    static func seal(_ key: SymmetricKey, profile: String, seq: Int64, contact: String,
                     message: ChatMessage) throws -> Data {
        var plain = try encode(contact: contact, message: message)
        defer { plain.resetBytes(in: plain.startIndex ..< plain.endIndex) }
        var framed = Padding.frame(plain)
        defer { framed.resetBytes(in: framed.startIndex ..< framed.endIndex) }
        guard let combined = try AES.GCM.seal(framed, using: key, authenticating: context(profile, seq)).combined else {
            throw HistoryError.sealing
        }
        return magic + combined
    }

    static func open(_ key: SymmetricKey, profile: String, seq: Int64, body: Data) -> StoredMessage? {
        guard body.count >= headerLength, body.prefix(4) == magic,
              let box = try? AES.GCM.SealedBox(combined: body.dropFirst(4)),
              var framed = try? AES.GCM.open(box, using: key, authenticating: context(profile, seq)) else { return nil }
        defer { framed.resetBytes(in: framed.startIndex ..< framed.endIndex) }
        guard var plain = Padding.unframe(framed) else { return nil }
        defer { plain.resetBytes(in: plain.startIndex ..< plain.endIndex) }
        return decode(plain)
    }
}

protocol HistoryRows: AnyObject {
    func forEach(after seq: Int64, _ body: (Int64, Data) -> Void) throws
    func apply(inserts: [(Int64) throws -> Data], updates: [(Int64, Data)], deletes: [Int64],
               clearThrough: Int64?) throws -> [Int64]
    func dataVersion() throws -> Int64
    func repair() throws
}

final class HistoryLog {
    private struct Entry {
        let seq: Int64
        let contact: String
        let message: ChatMessage
    }

    private let profile: String
    private let key: SymmetricKey
    private let rows: HistoryRows
    private var entries: [UUID: Entry] = [:]
    private var synced: [String: [ChatMessage]] = [:]
    private var scanned: Int64 = 0
    private var rowCount = 0
    private var version: Int64 = 0
    private var rewrite = false
    private(set) var complete = true

    init(profile: String, key: SymmetricKey, rows: HistoryRows) {
        self.profile = profile
        self.key = key
        self.rows = rows
    }

    func load() throws -> [String: [ChatMessage]] {
        do {
            return try scan()
        } catch HistoryError.damaged {
            try rows.repair()
            let loaded = try scan()
            complete = false
            return loaded
        }
    }

    private func scan() throws -> [String: [ChatMessage]] {
        let current = try rows.dataVersion()
        var found: [UUID: Entry] = [:]
        var lists: [String: [ChatMessage]] = [:]
        var last: Int64 = 0
        var count = 0
        var readable = true
        try rows.forEach(after: 0) { seq, body in
            count += 1
            if seq > last { last = seq }
            guard let stored = HistoryCodec.open(key, profile: profile, seq: seq, body: body) else {
                readable = false
                return
            }
            guard found[stored.message.id] == nil else { return }
            found[stored.message.id] = Entry(seq: seq, contact: stored.contact, message: stored.message)
            lists[stored.contact, default: []].append(stored.message)
        }
        entries = found
        synced = lists
        scanned = last
        rowCount = count
        version = current
        if !readable { complete = false }
        return lists
    }

    func refresh() throws -> [String: [ChatMessage]] {
        do {
            return try refreshOnce()
        } catch HistoryError.damaged {
            let known = Set(entries.keys)
            try rows.repair()
            let loaded = try scan()
            rewrite = true
            complete = false
            var added: [String: [ChatMessage]] = [:]
            for (contact, list) in loaded {
                let fresh = list.filter { !known.contains($0.id) }
                if !fresh.isEmpty { added[contact] = fresh }
            }
            return added
        }
    }

    private func refreshOnce() throws -> [String: [ChatMessage]] {
        let current = try rows.dataVersion()
        guard current != version else { return [:] }
        let own = Set(ownAboveScan())
        var found: [UUID: Entry] = [:]
        var added: [String: [ChatMessage]] = [:]
        var last = scanned
        var count = 0
        try rows.forEach(after: scanned) { seq, body in
            if seq > last { last = seq }
            guard !own.contains(seq) else { return }
            count += 1
            guard let stored = HistoryCodec.open(key, profile: profile, seq: seq, body: body) else {
                complete = false
                return
            }
            guard entries[stored.message.id] == nil, found[stored.message.id] == nil else { return }
            found[stored.message.id] = Entry(seq: seq, contact: stored.contact, message: stored.message)
            added[stored.contact, default: []].append(stored.message)
        }
        entries.merge(found) { _, new in new }
        scanned = last
        rowCount += count
        version = current
        if !added.isEmpty { synced = HistoryLog.merge(synced, added) }
        return added
    }

    func settle(_ stored: [String: [ChatMessage]], legacy: [String: [ChatMessage]],
                storage: String?) -> (messages: [String: [ChatMessage]], inDatabase: Bool) {
        let pending = HistoryLog.merge([:], legacy)
        if storage == Meta.historyInMeta { return rebuild(pending) }
        if pending.isEmpty { return (stored, true) }
        let merged = HistoryLog.merge(stored, pending)
        if storage == Meta.historyInDatabase { return (merged, (try? sync(merged)) != nil) }
        return rebuild(merged)
    }

    private func rebuild(_ target: [String: [ChatMessage]]) -> (messages: [String: [ChatMessage]], inDatabase: Bool) {
        guard (try? replace(target)) != nil else { return (target, false) }
        return (target, matches(target))
    }

    func replace(_ target: [String: [ChatMessage]]) throws {
        do {
            try replaceOnce(target)
        } catch HistoryError.damaged {
            try rewriteAfterRepair(target)
        }
    }

    private func rewriteAfterRepair(_ target: [String: [ChatMessage]]) throws {
        try rows.repair()
        _ = try scan()
        try replaceOnce(target)
    }

    private func replaceOnce(_ target: [String: [ChatMessage]]) throws {
        var fresh: [(String, ChatMessage)] = []
        for (contact, list) in target { for message in list { fresh.append((contact, message)) } }
        let seqs = try rows.apply(inserts: fresh.map { item in
            { [key, profile] seq in
                try HistoryCodec.seal(key, profile: profile, seq: seq, contact: item.0, message: item.1)
            }
        }, updates: [], deletes: ownAboveScan(), clearThrough: rowCount > 0 ? scanned : nil)
        var rebuilt: [UUID: Entry] = [:]
        for (index, item) in fresh.enumerated() {
            rebuilt[item.1.id] = Entry(seq: seqs[index], contact: item.0, message: item.1)
        }
        entries = rebuilt
        rowCount = seqs.count
        synced = target
        rewrite = false
    }

    private func ownAboveScan() -> [Int64] {
        entries.values.compactMap { $0.seq > scanned ? $0.seq : nil }
    }

    func sync(_ target: [String: [ChatMessage]]) throws {
        if rewrite { return try replace(target) }
        do {
            try syncOnce(target)
        } catch HistoryError.damaged {
            try rewriteAfterRepair(target)
        }
    }

    private func syncOnce(_ target: [String: [ChatMessage]]) throws {
        if target.values.allSatisfy(\.isEmpty) {
            if rowCount > 0 {
                _ = try rows.apply(inserts: [], updates: [], deletes: ownAboveScan(), clearThrough: scanned)
            }
            rowCount = 0
            entries = [:]
            synced = target
            return
        }
        var pending: [UUID: (String, ChatMessage)] = [:]
        var order: [UUID] = []
        var changed: [UUID: Entry] = [:]
        var wanted = Set<UUID>()
        var pruned: [String] = []
        let contacts = Set(synced.keys).union(target.keys)
        for contact in contacts {
            let before = synced[contact]
            let after = target[contact]
            var start = 0
            if let before, let after, after.count >= before.count,
               before.indices.allSatisfy({ before[$0] == after[$0] }) {
                if after.count == before.count { continue }
                start = before.count
            } else if before != nil {
                pruned.append(contact)
            }
            guard let after else { continue }
            for index in start ..< after.count { wanted.insert(after[index].id) }
            for index in start ..< after.count {
                let message = after[index]
                if pending[message.id] != nil {
                    pending[message.id] = (contact, message)
                    continue
                }
                if let known = changed[message.id] ?? entries[message.id] {
                    if known.contact == contact && known.message == message { continue }
                    changed[message.id] = Entry(seq: known.seq, contact: contact, message: message)
                } else {
                    pending[message.id] = (contact, message)
                    order.append(message.id)
                }
            }
        }
        var deletes: [Int64] = []
        var dropped = Set<UUID>()
        for contact in pruned {
            for message in synced[contact] ?? [] where !wanted.contains(message.id) {
                guard dropped.insert(message.id).inserted, let known = entries[message.id] else { continue }
                deletes.append(known.seq)
            }
        }
        if pending.isEmpty && changed.isEmpty && deletes.isEmpty {
            synced = target
            return
        }
        let fresh = order.compactMap { pending[$0] }
        let updates = try changed.values.map { entry in
            (entry.seq, try HistoryCodec.seal(key, profile: profile, seq: entry.seq,
                                              contact: entry.contact, message: entry.message))
        }
        let seqs = try rows.apply(inserts: fresh.map { item in
            { [key, profile] seq in
                try HistoryCodec.seal(key, profile: profile, seq: seq, contact: item.0, message: item.1)
            }
        }, updates: updates, deletes: deletes, clearThrough: nil)
        for id in dropped { entries[id] = nil }
        entries.merge(changed) { _, new in new }
        for (index, item) in fresh.enumerated() {
            entries[item.1.id] = Entry(seq: seqs[index], contact: item.0, message: item.1)
        }
        rowCount += seqs.count - deletes.count
        synced = target
    }

    func matches(_ target: [String: [ChatMessage]]) -> Bool {
        guard let fresh = try? HistoryLog(profile: profile, key: key, rows: rows).load() else { return false }
        return fresh.filter { !$0.value.isEmpty } == target.filter { !$0.value.isEmpty }
    }

    static func merge(_ stored: [String: [ChatMessage]], _ legacy: [String: [ChatMessage]]) -> [String: [ChatMessage]] {
        if legacy.values.allSatisfy(\.isEmpty) { return stored }
        var known = Set<UUID>()
        for list in stored.values { for message in list { known.insert(message.id) } }
        var out = stored
        for (contact, list) in legacy {
            let added = list.filter { known.insert($0.id).inserted }
            if added.isEmpty { continue }
            out[contact, default: []].append(contentsOf: added)
        }
        return out
    }
}

final class HistoryStore {
    let log: HistoryLog
    private let rows: SQLiteRows
    private let salvaged: Bool

    private init(rows: SQLiteRows, log: HistoryLog, salvaged: Bool) {
        self.rows = rows
        self.log = log
        self.salvaged = salvaged
    }

    var complete: Bool { !salvaged && log.complete }

    func close() {
        rows.close()
    }

    private static let salt = Data("kryptos/history/v1".utf8)
    private static let companions = ["-journal", "-wal", "-shm"]
    private static let repairSuffix = ".repair"
    private static let folder = "kryptos-history"

    static func key(for profile: UUID, fileKey: SymmetricKey) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: fileKey, salt: salt,
                               info: Data(profile.uuidString.utf8), outputByteCount: 32)
    }

    static var sharedGroup: String? { AppGroup.isShared ? AppGroup.identifier : nil }

    private static var localDirectory: URL {
        let base = (try? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                 appropriateFor: nil, create: true))
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent(folder, isDirectory: true)
    }

    private static var sharedDirectory: URL? {
        AppGroup.isShared ? AppGroup.container.appendingPathComponent(folder, isDirectory: true) : nil
    }

    private static var directory: URL { sharedDirectory ?? localDirectory }

    private static func file(_ profile: UUID, in directory: URL) -> URL {
        directory.appendingPathComponent(profile.uuidString + ".db")
    }

    static func exists(_ profile: UUID) -> Bool {
        let fm = FileManager.default
        if fm.fileExists(atPath: file(profile, in: directory).path) { return true }
        return sharedDirectory != nil && fm.fileExists(atPath: file(profile, in: localDirectory).path)
    }

    static func open(profile: UUID, fileKey: SymmetricKey) throws -> (HistoryStore, [String: [ChatMessage]]) {
        let dir = directory
        let fm = FileManager.default
        if !fm.fileExists(atPath: dir.path) {
            try fm.createDirectory(at: dir, withIntermediateDirectories: true,
                                   attributes: [.protectionKey: FileProtectionType.complete])
        }
        SharedStore.excludeFromBackup(dir)
        let target = file(profile, in: dir)
        if sharedDirectory != nil { try adoptLocal(profile, to: target) }
        let key = key(for: profile, fileKey: fileKey)
        let name = profile.uuidString
        removeFiles(target.path + repairSuffix)
        let rows: SQLiteRows
        var salvaged = false
        do {
            rows = try SQLiteRows(path: target.path, create: true, profile: name, key: key)
        } catch HistoryError.damaged {
            salvaged = true
            try salvage(name, target, key)
            rows = try SQLiteRows(path: target.path, create: true, profile: name, key: key)
        }
        SharedStore.excludeFromBackup(target)
        let log = HistoryLog(profile: name, key: key, rows: rows)
        do {
            return (HistoryStore(rows: rows, log: log, salvaged: salvaged), try log.load())
        } catch {
            rows.close()
            throw error
        }
    }

    private static func adoptLocal(_ profile: UUID, to target: URL) throws {
        let fm = FileManager.default
        let local = file(profile, in: localDirectory)
        guard fm.fileExists(atPath: local.path), !fm.fileExists(atPath: target.path) else { return }
        if fm.fileExists(atPath: local.path + "-journal") {
            try fm.moveItem(atPath: local.path + "-journal", toPath: target.path + "-journal")
        }
        try fm.moveItem(at: local, to: target)
    }

    fileprivate static func salvage(_ profile: String, _ url: URL, _ key: SymmetricKey) throws {
        var rescued: [Int64: Data] = [:]
        if let damaged = try? SQLiteRows(readOnly: url.path) {
            for descending in [false, true] {
                try? damaged.scan(descending: descending) { seq, body in
                    if HistoryCodec.open(key, profile: profile, seq: seq, body: body) != nil {
                        rescued[seq] = body
                    }
                }
            }
            damaged.close()
        }
        let repaired = url.path + repairSuffix
        removeFiles(repaired)
        let fresh = try SQLiteRows(path: repaired, create: true, profile: profile, key: key)
        do {
            try fresh.restore(rescued)
        } catch {
            fresh.close()
            removeFiles(repaired)
            throw error
        }
        fresh.close()
        for suffix in companions { try? FileManager.default.removeItem(atPath: url.path + suffix) }
        guard rename(repaired, url.path) == 0 else { throw HistoryError.sqlite(SQLITE_CANTOPEN) }
    }

    static func read(profile: UUID, fileKey: SymmetricKey) throws -> [String: [ChatMessage]] {
        guard exists(profile) else { return [:] }
        let (store, loaded) = try open(profile: profile, fileKey: fileKey)
        store.close()
        return loaded
    }

    private static func sharedRows(_ profile: UUID, _ fileKey: SymmetricKey) -> (SQLiteRows, SymmetricKey)? {
        guard let dir = sharedDirectory else { return nil }
        let path = file(profile, in: dir).path
        let key = key(for: profile, fileKey: fileKey)
        guard FileManager.default.fileExists(atPath: path),
              let rows = try? SQLiteRows(path: path, create: false, profile: profile.uuidString, key: key) else { return nil }
        return (rows, key)
    }

    static func appendFromKeyboard(profile: UUID, fileKey: SymmetricKey, contact: String, message: ChatMessage) -> Bool {
        guard case let (rows, key)? = sharedRows(profile, fileKey) else { return false }
        defer { rows.close() }
        let seal: (Int64) throws -> Data = { seq in
            try HistoryCodec.seal(key, profile: profile.uuidString, seq: seq, contact: contact, message: message)
        }
        return (try? rows.apply(inserts: [seal], updates: [], deletes: [], clearThrough: nil)) != nil
    }

    static func purgeExpired(profile: UUID, fileKey: SymmetricKey, now: Date) throws -> Date? {
        guard case let (rows, key)? = sharedRows(profile, fileKey) else { throw HistoryError.sqlite(SQLITE_CANTOPEN) }
        defer { rows.close() }
        var expired: [Int64] = []
        var files = Set<String>()
        var kept = Set<String>()
        var next: Date?
        try rows.forEach(after: 0) { seq, body in
            guard let message = HistoryCodec.open(key, profile: profile.uuidString, seq: seq, body: body)?.message else { return }
            if let due = message.expiryDate, due <= now {
                expired.append(seq)
                if let file = message.file { files.insert(file.id) }
                return
            }
            if let file = message.file { kept.insert(file.id) }
            if let due = message.expiryDate, next.map({ due < $0 }) ?? true { next = due }
        }
        if !expired.isEmpty {
            _ = try rows.apply(inserts: [], updates: [], deletes: expired, clearThrough: nil)
            FileVault.delete(profile, files.subtracting(kept))
        }
        return next
    }

    static func delete(_ profile: UUID) {
        var places = [localDirectory]
        if let shared = sharedDirectory { places.append(shared) }
        for dir in places {
            let path = file(profile, in: dir).path
            removeFiles(path)
            removeFiles(path + repairSuffix)
        }
    }

    static func deleteAll() {
        try? FileManager.default.removeItem(at: localDirectory)
        if let shared = sharedDirectory { try? FileManager.default.removeItem(at: shared) }
    }

    private static func removeFiles(_ path: String) {
        for suffix in companions + [""] { try? FileManager.default.removeItem(atPath: path + suffix) }
    }
}

private final class SQLiteRows: HistoryRows {
    private var db: OpaquePointer?
    private let path: String
    private let profile: String
    private let key: SymmetricKey?
    private static let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
    private static let schema: Int64 = 2
    private static let table = "(seq INTEGER PRIMARY KEY AUTOINCREMENT, body BLOB NOT NULL)"

    private static func failure(_ code: Int32) -> HistoryError {
        let primary = code & 0xFF
        return primary == SQLITE_CORRUPT || primary == SQLITE_NOTADB ? .damaged : .sqlite(code)
    }

    init(path: String, create: Bool, profile: String, key: SymmetricKey) throws {
        self.path = path
        self.profile = profile
        self.key = key
        try connect(create: create)
    }

    init(readOnly path: String) throws {
        self.path = path
        profile = ""
        key = nil
        try open(SQLITE_OPEN_READONLY | SQLITE_OPEN_FULLMUTEX)
    }

    deinit { close() }

    private func connect(create: Bool) throws {
        var flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_FULLMUTEX
        if create { flags |= SQLITE_OPEN_CREATE | SQLITE_OPEN_FILEPROTECTION_COMPLETE }
        try open(flags)
        do {
            sqlite3_busy_timeout(db, 2000)
            try exec("PRAGMA journal_mode = DELETE")
            try exec("PRAGMA secure_delete = ON")
            try exec("PRAGMA synchronous = FULL")
            switch try userVersion() {
            case 0 where create:
                try exec("PRAGMA auto_vacuum = FULL")
                try exec("CREATE TABLE IF NOT EXISTS message \(SQLiteRows.table)")
                try exec("PRAGMA user_version = \(SQLiteRows.schema)")
            case 1 where create:
                try upgrade()
            case SQLiteRows.schema:
                break
            default:
                throw HistoryError.schema
            }
            if create, try integer("PRAGMA auto_vacuum") == 0 {
                try? exec("PRAGMA auto_vacuum = FULL")
                try? exec("VACUUM")
            }
        } catch {
            close()
            throw error
        }
    }

    private func open(_ flags: Int32) throws {
        let opened = sqlite3_open_v2(path, &db, flags, nil)
        guard opened == SQLITE_OK else {
            let code = db.map { sqlite3_extended_errcode($0) } ?? opened
            close()
            throw SQLiteRows.failure(code == SQLITE_OK ? opened : code)
        }
    }

    func close() {
        if let db { sqlite3_close_v2(db) }
        db = nil
    }

    func repair() throws {
        guard let key else { throw HistoryError.damaged }
        close()
        do {
            try HistoryStore.salvage(profile, URL(fileURLWithPath: path), key)
        } catch {
            try? connect(create: true)
            throw error
        }
        try connect(create: true)
    }

    private func exec(_ sql: String) throws {
        let code = sqlite3_exec(db, sql, nil, nil, nil)
        guard code == SQLITE_OK else { throw SQLiteRows.failure(code) }
    }

    private func prepare(_ sql: String) throws -> OpaquePointer {
        var statement: OpaquePointer?
        let code = sqlite3_prepare_v2(db, sql, -1, &statement, nil)
        guard code == SQLITE_OK, let statement else { throw SQLiteRows.failure(code) }
        return statement
    }

    private func integer(_ sql: String) throws -> Int64 {
        let statement = try prepare(sql)
        defer { sqlite3_finalize(statement) }
        let code = sqlite3_step(statement)
        guard code == SQLITE_ROW else { throw SQLiteRows.failure(code == SQLITE_DONE ? SQLITE_ERROR : code) }
        return sqlite3_column_int64(statement, 0)
    }

    private func userVersion() throws -> Int64 {
        try integer("PRAGMA user_version")
    }

    private func upgrade() throws {
        try exec("BEGIN IMMEDIATE")
        do {
            try exec("CREATE TABLE message_v2 \(SQLiteRows.table)")
            try exec("INSERT INTO message_v2(seq, body) SELECT seq, body FROM message ORDER BY seq")
            try exec("DROP TABLE message")
            try exec("ALTER TABLE message_v2 RENAME TO message")
            try exec("PRAGMA user_version = \(SQLiteRows.schema)")
            try exec("COMMIT")
        } catch {
            try? exec("ROLLBACK")
            throw error
        }
    }

    func dataVersion() throws -> Int64 {
        try integer("PRAGMA data_version")
    }

    func forEach(after seq: Int64, _ body: (Int64, Data) -> Void) throws {
        let statement = try prepare("SELECT seq, body FROM message WHERE seq > ? ORDER BY seq")
        defer { sqlite3_finalize(statement) }
        sqlite3_bind_int64(statement, 1, seq)
        try read(statement, body)
    }

    func scan(descending: Bool, _ body: (Int64, Data) -> Void) throws {
        let statement = try prepare("SELECT seq, body FROM message ORDER BY seq " + (descending ? "DESC" : "ASC"))
        defer { sqlite3_finalize(statement) }
        try read(statement, body)
    }

    private func read(_ statement: OpaquePointer, _ body: (Int64, Data) -> Void) throws {
        while true {
            let code = sqlite3_step(statement)
            if code == SQLITE_DONE { return }
            guard code == SQLITE_ROW else { throw SQLiteRows.failure(sqlite3_extended_errcode(db)) }
            let seq = sqlite3_column_int64(statement, 0)
            let count = Int(sqlite3_column_bytes(statement, 1))
            if count > 0, let bytes = sqlite3_column_blob(statement, 1) {
                body(seq, Data(bytes: bytes, count: count))
            } else {
                body(seq, Data())
            }
        }
    }

    func apply(inserts: [(Int64) throws -> Data], updates: [(Int64, Data)], deletes: [Int64],
               clearThrough: Int64?) throws -> [Int64] {
        try exec("BEGIN IMMEDIATE")
        do {
            if let clearThrough {
                let statement = try prepare("DELETE FROM message WHERE seq <= ?")
                defer { sqlite3_finalize(statement) }
                sqlite3_bind_int64(statement, 1, clearThrough)
                try step(statement)
            }
            if !deletes.isEmpty {
                let statement = try prepare("DELETE FROM message WHERE seq = ?")
                defer { sqlite3_finalize(statement) }
                for seq in deletes {
                    sqlite3_bind_int64(statement, 1, seq)
                    try step(statement)
                }
            }
            if !updates.isEmpty {
                let statement = try prepare("UPDATE message SET body = ? WHERE seq = ?")
                defer { sqlite3_finalize(statement) }
                for (seq, body) in updates {
                    try bind(body, statement, 1)
                    sqlite3_bind_int64(statement, 2, seq)
                    try step(statement)
                }
            }
            var seqs: [Int64] = []
            if !inserts.isEmpty {
                var next = try integer("SELECT max(coalesce((SELECT seq FROM sqlite_sequence WHERE name = 'message'), 0), "
                    + "coalesce((SELECT max(seq) FROM message), 0)) + 1")
                let statement = try prepare("INSERT INTO message(seq, body) VALUES(?, ?)")
                defer { sqlite3_finalize(statement) }
                seqs.reserveCapacity(inserts.count)
                for seal in inserts {
                    let seq = next
                    next += 1
                    sqlite3_bind_int64(statement, 1, seq)
                    try bind(try seal(seq), statement, 2)
                    try step(statement)
                    seqs.append(seq)
                }
            }
            try exec("COMMIT")
            return seqs
        } catch {
            try? exec("ROLLBACK")
            throw error
        }
    }

    func restore(_ rescued: [Int64: Data]) throws {
        try exec("BEGIN IMMEDIATE")
        do {
            let statement = try prepare("INSERT INTO message(seq, body) VALUES(?, ?)")
            defer { sqlite3_finalize(statement) }
            for seq in rescued.keys.sorted() {
                sqlite3_bind_int64(statement, 1, seq)
                try bind(rescued[seq]!, statement, 2)
                try step(statement)
            }
            try exec("COMMIT")
        } catch {
            try? exec("ROLLBACK")
            throw error
        }
    }

    private func bind(_ data: Data, _ statement: OpaquePointer, _ index: Int32) throws {
        let code = data.withUnsafeBytes { raw in
            sqlite3_bind_blob(statement, index, raw.baseAddress, Int32(raw.count), SQLiteRows.transient)
        }
        guard code == SQLITE_OK else { throw SQLiteRows.failure(code) }
    }

    private func step(_ statement: OpaquePointer) throws {
        let code = sqlite3_step(statement)
        sqlite3_reset(statement)
        sqlite3_clear_bindings(statement)
        guard code == SQLITE_DONE else { throw SQLiteRows.failure(code) }
    }
}
