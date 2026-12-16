import Foundation
import CryptoKit
import CipherCore

struct Profile: Codable, Identifiable, Hashable {
    var id: UUID
    var name: String
}

struct Contact: Codable, Identifiable, Hashable {
    var fingerprint: String
    var displayName: String
    var id: String { fingerprint }
}

struct ChatMessage: Codable, Identifiable, Hashable {
    var id = UUID()
    var text: String
    var mine: Bool
    var date = Date()
    var expiresAfter: TimeInterval?
    var file: FileRef?
    var sender: String?
    var event: String?

    var expiryDate: Date? {
        guard let expiresAfter, expiresAfter > 0 else { return nil }
        return date.addingTimeInterval(expiresAfter)
    }
}

struct FileRef: Codable, Hashable, Sendable {
    let id: String
    let key: String
    let size: Int64
    let name: String
    let mime: String

    init(_ pointer: FilePointer) {
        id = SignalFormat.hex(pointer.id)
        key = SignalFormat.hex(pointer.key)
        size = pointer.size
        name = pointer.name
        mime = pointer.mime
    }

    init?(id: String, key: String, size: Int64, name: String, mime: String) {
        guard let idBytes = SignalFormat.bytes(id), SignalFormat.hex(idBytes) == id,
              let keyBytes = SignalFormat.bytes(key),
              let pointer = try? FilePointer(id: idBytes, key: keyBytes, size: size, name: name, mime: mime) else { return nil }
        self.init(pointer)
    }

    func pointer() throws -> FilePointer {
        guard let idBytes = SignalFormat.bytes(id), let keyBytes = SignalFormat.bytes(key) else { throw CipherError.malformed }
        return try FilePointer(id: idBytes, key: keyBytes, size: size, name: name, mime: mime)
    }
}

enum SignalFormat {
    static func hex(_ d: Data) -> String { d.map { String(format: "%02x", $0) }.joined() }

    static func bytes(_ hex: String) -> Data? {
        guard hex.count % 2 == 0, hex.allSatisfy({ $0.isASCII && $0.isHexDigit }) else { return nil }
        var out = Data(capacity: hex.count / 2)
        var index = hex.startIndex
        while index < hex.endIndex {
            let next = hex.index(index, offsetBy: 2)
            guard let byte = UInt8(hex[index ..< next], radix: 16) else { return nil }
            out.append(byte)
            index = next
        }
        return out
    }
}

struct BundlePayload: Codable {
    var registrationId: UInt32
    var deviceId: UInt32
    var identityKey: Data
    var signedPreKeyId: UInt32
    var signedPreKey: Data
    var signedPreKeySignature: Data
    var kyberPreKeyId: UInt32
    var kyberPreKey: Data
    var kyberPreKeySignature: Data
    var oneTimePreKeyId: UInt32?
    var oneTimePreKey: Data?

    static let formatByte: UInt8 = 0x01

    var encoded: Data {
        var w = BinaryWriter()
        w.writeByte(BundlePayload.formatByte)
        w.writeUInt32(registrationId)
        w.writeUInt32(deviceId)
        w.writeUInt32(signedPreKeyId)
        w.writeUInt32(kyberPreKeyId)
        w.writeVar(identityKey)
        w.writeVar(signedPreKey)
        w.writeVar(signedPreKeySignature)
        w.writeVar(kyberPreKey)
        w.writeVar(kyberPreKeySignature)
        if let oneTimePreKeyId, let oneTimePreKey {
            w.writeByte(1); w.writeUInt32(oneTimePreKeyId); w.writeVar(oneTimePreKey)
        } else {
            w.writeByte(0)
        }
        return w.data
    }
}

extension BundlePayload {
    init(encoded data: Data) throws {
        var r = BinaryReader(data)
        guard try r.readByte() == BundlePayload.formatByte else { throw SignalServiceError.badKeyString }
        let reg = try r.readUInt32(), dev = try r.readUInt32()
        let spkId = try r.readUInt32(), kyId = try r.readUInt32()
        let ik = try r.readVar(), spk = try r.readVar(), spkSig = try r.readVar()
        let ky = try r.readVar(), kySig = try r.readVar()
        var otpId: UInt32?; var otp: Data?
        if try r.readByte() == 1 { otpId = try r.readUInt32(); otp = try r.readVar() }
        self.init(registrationId: reg, deviceId: dev, identityKey: ik,
                  signedPreKeyId: spkId, signedPreKey: spk, signedPreKeySignature: spkSig,
                  kyberPreKeyId: kyId, kyberPreKey: ky, kyberPreKeySignature: kySig,
                  oneTimePreKeyId: otpId, oneTimePreKey: otp)
    }
}

struct RetiredPreKeyGen: Codable {
    var signedPreKeyId: UInt32
    var kyberPreKeyId: UInt32
    var retiredAt: Date
}

struct CachedDecrypt: Codable {
    var fingerprint: String
    var text: String
    var date: Date
    var mine: Bool?
    var sender: String?
}

enum DecryptCacheKey {
    static let stegoChars = 40 ... 64_000

    static func key(for armored: String) -> String {
        key(for: armored, stego: stegoPayload(armored))
    }

    static func key(for armored: String, stego: Data?) -> String {
        key(payload: stego
            ?? tokenPayload(armored)
            ?? Data(armored.trimmingCharacters(in: .whitespacesAndNewlines).utf8))
    }

    static func key(payload: Data) -> String {
        SHA256.hash(data: payload).map { String(format: "%02x", $0) }.joined()
    }

    static func stegoPayload(_ armored: String) -> Data? {
        guard stegoChars.contains(armored.utf16.count) else { return nil }
        return StegoChain.first(armored)
    }

    private static func tokenPayload(_ armored: String) -> Data? {
        guard let run = WireFormat.extractToken(armored) else { return nil }
        return WireFormat.tokenBytes(run)
    }
}

enum OwnCipherMarker {
    private static let storeKey = "clip.own.hash"
    private static let markLock = NSLock()
    private nonisolated(unsafe) static var lastMarked: String?

    static func mark(_ text: String) {
        markLock.lock()
        let alreadyMarked = lastMarked == text
        markLock.unlock()
        guard !alreadyMarked else { return }
        SharedStore.write(storeKey, Data(DecryptCacheKey.key(for: text).utf8))
        markLock.lock()
        lastMarked = text
        markLock.unlock()
    }

    static func forget() {
        markLock.lock()
        lastMarked = nil
        markLock.unlock()
    }

    static func clear() {
        forget()
        SharedStore.delete(storeKey)
    }

    static func storedKey() -> String? {
        guard let d = SharedStore.read(storeKey) else { return nil }
        return String(data: d, encoding: .utf8)
    }

    static func matches(_ text: String) -> Bool {
        guard let stored = storedKey() else { return false }
        return stored == DecryptCacheKey.key(for: text)
    }
}

enum DecryptPurgeMarker {
    private static let storeKey = "decrypt.purge"

    static func bump() {
        SharedStore.write(storeKey, Data(UUID().uuidString.utf8))
    }

    static func token() -> String? {
        guard let data = SharedStore.read(storeKey) else { return nil }
        return String(data: data, encoding: .utf8)
    }
}

enum StoreMarker {
    static func bump(_ key: String) {
        SharedStore.write(key, Data(UUID().uuidString.utf8))
    }

    static func token(_ key: String) -> String? {
        guard let data = SharedStore.read(key) else { return nil }
        return String(data: data, encoding: .utf8)
    }
}

enum TypingRollbackMarker {
    private static let storeKey = "typing.rollback"

    static func bump() { StoreMarker.bump(storeKey) }
    static func token() -> String? { StoreMarker.token(storeKey) }
}

enum LockMarker {
    private static let storeKey = "lock.generation"

    static func bump() { StoreMarker.bump(storeKey) }
    static func token() -> String? { StoreMarker.token(storeKey) }
}

enum RosterMarker {
    private static let storeKey = "roster.generation"

    static func bump() { StoreMarker.bump(storeKey) }
    static func token() -> String? { StoreMarker.token(storeKey) }
}

enum WipeMarker {
    private static let storeKey = "wipe.generation"

    static func bump() { StoreMarker.bump(storeKey) }
    static func token() -> String? { StoreMarker.token(storeKey) }
}

enum ForegroundMarker {
    private static let storeKey = "app.foreground"
    private static let staleAfter: TimeInterval = 12 * 3600

    static func open() {
        let stamp = UInt64(max(0, Date().timeIntervalSince1970)).bigEndian
        SharedStore.write(storeKey, withUnsafeBytes(of: stamp) { Data($0) })
    }

    static func close() { SharedStore.delete(storeKey) }

    static var isOpen: Bool {
        guard let data = SharedStore.read(storeKey), data.count == 8 else { return false }
        let stamp = data.withUnsafeBytes { UInt64(bigEndian: $0.loadUnaligned(as: UInt64.self)) }
        let age = Date().timeIntervalSince1970 - TimeInterval(stamp)
        return age >= 0 && age <= staleAfter
    }
}

struct FileRequest: Codable {
    static let scheme = "kryptos"
    static let host = "files"
    static var url: URL? { URL(string: "\(scheme)://\(host)") }
    private static let storeKey = "kbfiles"
    private static let lifetime: TimeInterval = 5 * 60

    let profileID: UUID
    let contact: String
    let gallery: Bool
    let date: Date

    func store() -> Bool {
        guard let data = try? JSONEncoder().encode(self) else { return false }
        return SecureBlob.write(FileRequest.storeKey, data)
    }

    static func take(now: Date = Date()) -> FileRequest? {
        guard let data = SecureBlob.read(storeKey) else { return nil }
        SharedStore.delete(storeKey)
        guard let request = try? JSONDecoder().decode(FileRequest.self, from: data),
              abs(now.timeIntervalSince(request.date)) < lifetime else { return nil }
        return request
    }
}

enum TypingMemory {
    static let wordsKey = "kbdict"
    static let pinyinKey = "kbpinyin"
    static let emojiKey = "kbemoji"
    static let touchKey = "kbtouch"

    static func forgetAll() {
        for key in [wordsKey, pinyinKey, emojiKey, touchKey] { SharedStore.delete(key) }
        TypingRollbackMarker.bump()
    }
}

enum ClipProbe: Sendable {
    struct Verdict: Sendable {
        let worthDecrypting: Bool
        let probe: SignalWire.Probe?
    }

    static func inspect(_ text: String, ownMarker: String?) -> Verdict {
        let token = WireFormat.isToken(text)
        guard token || DecryptCacheKey.stegoChars.contains(text.utf16.count) else {
            return Verdict(worthDecrypting: false, probe: nil)
        }
        let probe = SignalWire.Probe(text, stegoLimit: DecryptCacheKey.stegoChars.upperBound)
        guard probe.hasStego || token else { return Verdict(worthDecrypting: false, probe: nil) }
        guard let ownMarker else { return Verdict(worthDecrypting: true, probe: probe) }
        let mine = ownMarker == DecryptCacheKey.key(for: text, stego: probe.cacheStego)
        return Verdict(worthDecrypting: !mine, probe: probe)
    }
}

struct Meta: Codable {
    var registrationId: UInt32
    var signedPreKeyId: UInt32
    var signedPreKeyPub: Data
    var signedPreKeySig: Data
    var kyberPreKeyId: UInt32
    var kyberPreKeyPub: Data
    var kyberPreKeySig: Data
    var contacts: [Contact] = []
    var messages: [String: [ChatMessage]] = [:]

    var decryptCache: [String: CachedDecrypt]?

    var prekeyCreatedAt: Date?
    var retiredPreKeyGens: [RetiredPreKeyGen]?
    var nextSignedPreKeyId: UInt32?
    var nextKyberPreKeyId: UInt32?
    var nextOneTimePreKeyId: UInt32?
    var oneTimePreKeyIds: [UInt32]?

    var autoDelete: [String: Double]?
    var pinned: [String]?
    var verified: [String]?
    var usedPreKeys: [String]?
    var seenIncoming: [String]?
    var expiryStamped: Bool?
    var historyStorage: String?
    var historyGroup: String?
    var historyExpiry: Date?

    static let historyInDatabase = "database"
    static let historyInMeta = "meta"

    func expiry(for fingerprint: String) -> TimeInterval? {
        guard let seconds = autoDelete?[fingerprint], seconds > 0 else { return nil }
        return seconds
    }

    mutating func rememberUsedPreKey(_ mark: String) {
        var marks = usedPreKeys ?? []
        guard !marks.contains(mark) else { return }
        marks.append(mark)
        let cap = 512
        if marks.count > cap { marks.removeFirst(marks.count - cap) }
        usedPreKeys = marks
    }

    static let incomingMarkLength = 32

    static func incomingMark(_ cacheKey: String) -> String {
        String(cacheKey.prefix(incomingMarkLength))
    }

    mutating func rememberIncoming(_ cacheKey: String) {
        let mark = Meta.incomingMark(cacheKey)
        var marks = seenIncoming ?? []
        guard !marks.contains(mark) else { return }
        marks.append(mark)
        let cap = 512
        if marks.count > cap { marks.removeFirst(marks.count - cap) }
        seenIncoming = marks
    }

    func hasSeenIncoming(_ cacheKey: String) -> Bool {
        seenIncoming?.contains(Meta.incomingMark(cacheKey)) == true
    }

    mutating func rememberDecrypt(armored: String, fingerprint: String, text: String, stego: Data?? = nil,
                                  mine: Bool = false, sender: String? = nil) {
        var cache = decryptCache ?? [:]
        let key = DecryptCacheKey.key(for: armored, stego: stego ?? DecryptCacheKey.stegoPayload(armored))
        cache[key] = CachedDecrypt(fingerprint: fingerprint, text: text, date: Date(), mine: mine ? true : nil,
                                   sender: sender)
        let cap = 300
        if cache.count > cap {
            for (key, _) in cache.sorted(by: { $0.value.date < $1.value.date }).prefix(cache.count - cap) {
                cache.removeValue(forKey: key)
            }
        }
        decryptCache = cache
    }

    func cachedDecrypt(for armored: String, stego: Data?? = nil) -> CachedDecrypt? {
        guard let decryptCache, !decryptCache.isEmpty else { return nil }
        return decryptCache[DecryptCacheKey.key(for: armored, stego: stego ?? DecryptCacheKey.stegoPayload(armored))]
    }

    mutating func purgeDecrypted(fingerprint: String, text: String) {
        guard var cache = decryptCache, !cache.isEmpty else { return }
        cache = cache.filter { !($0.value.fingerprint == fingerprint && $0.value.text == text) }
        decryptCache = cache.isEmpty ? nil : cache
    }

    mutating func purgeDecryptCache(fingerprint: String? = nil, olderThan age: TimeInterval? = nil) {
        guard var cache = decryptCache, !cache.isEmpty else { return }
        let now = Date()
        let hasDoomedEntry = cache.contains { _, entry in
            if let fingerprint, entry.fingerprint != fingerprint { return false }
            if let age { return now.timeIntervalSince(entry.date) >= age }
            return true
        }
        guard hasDoomedEntry else { return }
        cache = cache.filter { _, entry in
            if let fingerprint, entry.fingerprint != fingerprint { return true }
            if let age { return now.timeIntervalSince(entry.date) < age }
            return false
        }
        decryptCache = cache.isEmpty ? nil : cache
    }

    mutating func stampCarriedOverMessages() -> Bool {
        guard expiryStamped != true else { return false }
        expiryStamped = true
        for (fingerprint, list) in messages {
            guard let seconds = expiry(for: fingerprint) else { continue }
            var updated = list
            var touched = false
            for index in updated.indices where updated[index].expiresAfter == nil {
                updated[index].expiresAfter = seconds
                touched = true
            }
            if touched { messages[fingerprint] = updated }
        }
        return true
    }

    mutating func purgeExpired() -> Bool {
        var changed = stampCarriedOverMessages()
        let now = Date()
        let cacheBefore = decryptCache?.count ?? 0
        for (fingerprint, seconds) in autoDelete ?? [:] where seconds > 0 {
            purgeDecryptCache(fingerprint: fingerprint, olderThan: seconds)
        }
        for (fingerprint, list) in messages {
            guard list.contains(where: { ($0.expiryDate.map { $0 <= now }) ?? false }) else { continue }
            let kept = list.filter { message in
                guard let due = message.expiryDate else { return true }
                return due > now
            }
            messages[fingerprint] = kept.isEmpty ? nil : kept
            changed = true
        }
        return changed || (decryptCache?.count ?? 0) != cacheBefore
    }
}

enum AutoDeletePreset: CaseIterable, Identifiable {
    case off, s30, m5, h1, h8, d1, w1

    var id: String { title }

    var seconds: TimeInterval? {
        switch self {
        case .off: return nil
        case .s30: return 30
        case .m5: return 5 * 60
        case .h1: return 60 * 60
        case .h8: return 8 * 60 * 60
        case .d1: return 24 * 60 * 60
        case .w1: return 7 * 24 * 60 * 60
        }
    }

    var title: String {
        switch self {
        case .off: return String(localized: "Off")
        case .s30: return String(localized: "30 seconds")
        case .m5: return String(localized: "5 minutes")
        case .h1: return String(localized: "1 hour")
        case .h8: return String(localized: "8 hours")
        case .d1: return String(localized: "1 day")
        case .w1: return String(localized: "1 week")
        }
    }

    static func matching(_ seconds: TimeInterval?) -> AutoDeletePreset {
        guard let seconds, seconds > 0 else { return .off }
        return allCases.first { $0.seconds == seconds } ?? .off
    }
}

struct ProfilesIndex: Codable {
    var profiles: [Profile]
    var currentID: UUID
}

enum PreKeyMark {
    static let length = 32

    static func of(identityKey: Data, oneTimePreKey: Data) -> String {
        let bound = Data(SHA256.hash(data: identityKey)) + oneTimePreKey
        let hex = SHA256.hash(data: bound).map { String(format: "%02x", $0) }.joined()
        return String(hex.prefix(length))
    }
}

enum FileError: Error {
    case notForUs
    case forgotten
    case unavailable
}

enum SignalServiceError: LocalizedError {
    case badKeyString
    case ownKey
    case unreadableScan
    case sessionLost
    case decryptedForOtherContact(String)
    case storageUnavailable

    var errorDescription: String? {
        switch self {
        case .badKeyString:
            return String(localized: "This is not a valid Kryptos key.")
        case .ownKey:
            return String(localized: "This is your own key — add your contact’s key instead.")
        case .unreadableScan:
            return String(localized: "This QR code was not recognised. It may have been made by a different Kryptos version — ask your contact to send the key as text instead.")
        case .sessionLost:
            return String(localized: "The secure session with this contact is gone. Exchange keys with the other person again.")
        case .decryptedForOtherContact(let name):
            return String(localized: "This message is from another contact: \(name).")
        case .storageUnavailable:
            return String(localized: "Secure storage is unavailable right now. Try again in a moment.")
        }
    }
}
