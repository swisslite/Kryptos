import Foundation
import CryptoKit
import LibSignalClient

final class PersistentSignalStore: InMemorySignalProtocolStore {
    enum PersistError: Error {
        case staleSnapshot
        case writeFailed
    }

    private let storageKey: String
    private let cryptKey: SymmetricKey

    private struct Snapshot: Codable {
        var generation: UInt64?
        var preKeys: [String: Data] = [:]
        var signedPreKeys: [String: Data] = [:]
        var kyberPreKeys: [String: Data] = [:]
        var sessions: [String: Data] = [:]
        var identities: [String: Data] = [:]
        // Optional so that snapshots written before this field existed still decode.
        var usedBaseKeys: Set<String>?
        var peerKeys: [String: PeerKey]?
        var shelves: [String: [ShelvedSession]]?
        var senderKeys: [String: Data]?
        var groups: [String: GroupRecord]?
        var pendingJoins: [PendingJoin]?
    }

    private struct GenerationProbe: Codable { var generation: UInt64? }

    struct Archive: Codable {
        var preKeys: [String: Data] = [:]
        var signedPreKeys: [String: Data] = [:]
        var kyberPreKeys: [String: Data] = [:]
        var sessions: [String: Data] = [:]
        var identities: [String: Data] = [:]
        var usedBaseKeys: [String] = []
        var peerKeys: [String: PeerKey] = [:]
        var shelves: [String: [ShelvedSession]] = [:]
        var groups = GroupArchive()
    }

    static func exportArchive(storageKey: String, cryptKey: SymmetricKey) -> Archive? {
        guard let enc = SharedStore.read(storageKey),
              let box = try? AES.GCM.SealedBox(combined: enc),
              let dec = try? AES.GCM.open(box, using: cryptKey),
              let s = try? JSONDecoder().decode(Snapshot.self, from: dec) else { return nil }
        return Archive(preKeys: s.preKeys, signedPreKeys: s.signedPreKeys, kyberPreKeys: s.kyberPreKeys,
                       sessions: s.sessions, identities: s.identities,
                       usedBaseKeys: Array(s.usedBaseKeys ?? []),
                       peerKeys: s.peerKeys ?? [:], shelves: s.shelves ?? [:],
                       groups: GroupArchive(groups: (s.groups ?? [:]).values.sorted { $0.id < $1.id }.map {
                           var record = $0
                           record.chains = []
                           return record
                       }, joins: s.pendingJoins ?? []))
    }

    @discardableResult
    static func writeArchive(_ archive: Archive, storageKey: String, cryptKey: SymmetricKey) -> Bool {
        var s = Snapshot()
        s.generation = 1
        s.preKeys = archive.preKeys
        s.signedPreKeys = archive.signedPreKeys
        s.kyberPreKeys = archive.kyberPreKeys
        s.sessions = archive.sessions
        s.identities = archive.identities
        s.usedBaseKeys = archive.usedBaseKeys.isEmpty ? nil : Set(archive.usedBaseKeys)
        s.peerKeys = archive.peerKeys
        s.shelves = archive.shelves
        if !archive.groups.groups.isEmpty {
            s.groups = Dictionary(archive.groups.groups.map {
                var record = $0
                record.chains = []
                record.restored = true
                return (record.id, record)
            }, uniquingKeysWith: { first, _ in first })
        }
        s.pendingJoins = archive.groups.joins.isEmpty ? nil : archive.groups.joins
        let now = Date()
        for (name, key) in archive.peerKeys where key.isFresh(at: now) {
            guard let record = s.sessions.removeValue(forKey: "\(name)|1") else { continue }
            s.shelves?[name] = PeerSessions.shelved(record, onto: archive.shelves[name] ?? [], now: now)
        }
        guard let json = try? JSONEncoder().encode(s),
              let box = try? AES.GCM.seal(json, using: cryptKey),
              let combined = box.combined else { return false }
        return SharedStore.write(storageKey, combined)
    }

    private var snap = Snapshot()
    private var expectedGeneration: UInt64 = 0
    private(set) var hadStaleConflict = false
    private(set) var loadFailed = false
    private var diskDigest: Data?

    static func digest(of blob: Data?) -> Data? {
        guard let blob else { return nil }
        return Data(SHA256.hash(data: blob))
    }

    static func currentDiskDigest(storageKey: String) -> Data? {
        digest(of: SharedStore.read(storageKey))
    }

    func matchesDisk(_ other: Data?) -> Bool {
        guard !loadFailed, !needsReload else { return false }
        return diskDigest == other
    }

    func clearStaleConflict() { hadStaleConflict = false }

    private var revokedSignedPreKeyIds = Set<UInt32>()
    private var revokedKyberPreKeyIds = Set<UInt32>()

    init(identity: IdentityKeyPair, registrationId: UInt32, storageKey: String, cryptKey: SymmetricKey) {
        self.storageKey = storageKey
        self.cryptKey = cryptKey
        super.init(identity: identity, registrationId: registrationId)
        load()
    }

    private func addrKey(_ a: ProtocolAddress) -> String { "\(a.name)|\(a.deviceId)" }
    private func parseAddr(_ s: String) -> ProtocolAddress? {
        let parts = s.split(separator: "|")
        guard parts.count == 2, let d = UInt32(parts[1]) else { return nil }
        return try? ProtocolAddress(name: String(parts[0]), deviceId: d)
    }

    private func load() {
        switch SharedStore.readStrict(storageKey) {
        case .absent:
            return
        case .unavailable:
            loadFailed = true
            return
        case .found(let enc):
            guard let box = try? AES.GCM.SealedBox(combined: enc),
                  let dec = try? AES.GCM.open(box, using: cryptKey),
                  let s = try? JSONDecoder().decode(Snapshot.self, from: dec) else {
                loadFailed = true
                return
            }
            diskDigest = PersistentSignalStore.digest(of: enc)
            restore(s)
        }
    }

    private func restore(_ s: Snapshot) {
        snap = s
        expectedGeneration = s.generation ?? 0
        let ctx = NullContext()
        for (k, v) in s.preKeys { if let id = UInt32(k), let r = try? PreKeyRecord(bytes: v) { try? super.storePreKey(r, id: id, context: ctx) } }
        for (k, v) in s.signedPreKeys { if let id = UInt32(k), let r = try? SignedPreKeyRecord(bytes: v) { try? super.storeSignedPreKey(r, id: id, context: ctx) } }
        for (k, v) in s.kyberPreKeys { if let id = UInt32(k), let r = try? KyberPreKeyRecord(bytes: v) { try? super.storeKyberPreKey(r, id: id, context: ctx) } }
        for (k, v) in s.identities { if let a = parseAddr(k), let ik = try? IdentityKey(bytes: v) { _ = try? super.saveIdentity(ik, for: a, context: ctx) } }
    }

    private var batchDepth = 0
    private var pendingWrite = false
    private(set) var needsReload = false

    func batch<T>(_ body: () throws -> T) throws -> T {
        batchDepth += 1
        let result: T
        do {
            result = try body()
        } catch {
            batchDepth -= 1
            if batchDepth == 0, pendingWrite {
                // The body changed the store and then failed. Drop the half-finished change
                // instead of writing it, and rebuild from the last written snapshot.
                pendingWrite = false
                needsReload = true
            }
            throw error
        }
        batchDepth -= 1
        if batchDepth == 0, pendingWrite {
            pendingWrite = false
            try writeSnapshot()
        }
        return result
    }

    private func persist() throws {
        if batchDepth > 0 {
            guard !loadFailed else { throw PersistError.staleSnapshot }
            pendingWrite = true
            return
        }
        try writeSnapshot()
    }

    private static let writeAttempts = 3

    private func writeSnapshot() throws {
        guard !loadFailed else { throw PersistError.staleSnapshot }
        for _ in 0 ..< PersistentSignalStore.writeAttempts {
            let onDisk = SharedStore.read(storageKey)
            if PersistentSignalStore.digest(of: onDisk) != diskDigest {
                let diskGeneration: UInt64 = {
                    guard let onDisk,
                          let box = try? AES.GCM.SealedBox(combined: onDisk),
                          let dec = try? AES.GCM.open(box, using: cryptKey) else { return 0 }
                    return (try? JSONDecoder().decode(GenerationProbe.self, from: dec))?.generation ?? 0
                }()
                guard diskGeneration == expectedGeneration else {
                    hadStaleConflict = true
                    throw PersistError.staleSnapshot
                }
            }
            let next = expectedGeneration &+ 1
            snap.generation = next
            guard let json = try? JSONEncoder().encode(snap),
                  let box = try? AES.GCM.seal(json, using: cryptKey),
                  let combined = box.combined else {
                throw PersistError.writeFailed
            }
            switch SharedStore.replace(storageKey, with: combined, expecting: onDisk) {
            case .done:
                expectedGeneration = next
                diskDigest = PersistentSignalStore.digest(of: combined)
                return
            case .conflict:
                continue
            case .failed:
                throw PersistError.writeFailed
            }
        }
        hadStaleConflict = true
        throw PersistError.staleSnapshot
    }

    override func storePreKey(_ record: PreKeyRecord, id: UInt32, context: StoreContext) throws {
        try super.storePreKey(record, id: id, context: context)
        snap.preKeys[String(id)] = record.serialize(); try persist()
    }

    override func removePreKey(id: UInt32, context: StoreContext) throws {
        try super.removePreKey(id: id, context: context)
        snap.preKeys[String(id)] = nil; try persist()
    }

    override func storeSignedPreKey(_ record: SignedPreKeyRecord, id: UInt32, context: StoreContext) throws {
        try super.storeSignedPreKey(record, id: id, context: context)
        snap.signedPreKeys[String(id)] = record.serialize(); try persist()
    }

    override func storeKyberPreKey(_ record: KyberPreKeyRecord, id: UInt32, context: StoreContext) throws {
        try super.storeKyberPreKey(record, id: id, context: context)
        snap.kyberPreKeys[String(id)] = record.serialize(); try persist()
    }

    override func loadSession(for address: ProtocolAddress, context: StoreContext) throws -> SessionRecord? {
        snap.sessions[addrKey(address)].flatMap { try? SessionRecord(bytes: $0) }
    }

    override func loadExistingSessions(for addresses: [ProtocolAddress], context: StoreContext) throws -> [SessionRecord] {
        try addresses.map { address in
            guard let record = try loadSession(for: address, context: context) else {
                throw SignalError.sessionNotFound("\(address)")
            }
            return record
        }
    }

    override func storeSession(_ record: SessionRecord, for address: ProtocolAddress, context: StoreContext) throws {
        snap.sessions[addrKey(address)] = record.serialize(); try persist()
    }

    func removeSession(for address: ProtocolAddress) throws {
        guard snap.sessions.removeValue(forKey: addrKey(address)) != nil else { return }
        try persist()
    }

    func peerKey(_ name: String) -> PeerKey? { snap.peerKeys?[name] }

    func storePeerKey(_ key: PeerKey, for name: String) throws {
        snap.peerKeys = snap.peerKeys ?? [:]
        snap.peerKeys?[name] = key
        try persist()
    }

    func shelf(_ name: String) -> [ShelvedSession] { snap.shelves?[name] ?? [] }

    func storeShelf(_ shelf: [ShelvedSession], for name: String) throws {
        snap.shelves = snap.shelves ?? [:]
        snap.shelves?[name] = shelf
        try persist()
    }

    func dropExpired(now: Date) throws {
        let keys = (snap.peerKeys ?? [:]).filter { $0.value.isFresh(at: now) }
        let shelves = (snap.shelves ?? [:])
            .mapValues { PeerSessions.kept($0, now: now) }
            .filter { !$0.value.isEmpty }
        let shelfCount = { (all: [String: [ShelvedSession]]) in all.values.reduce(0) { $0 + $1.count } }
        guard keys.count != snap.peerKeys?.count ?? 0
            || shelfCount(shelves) != shelfCount(snap.shelves ?? [:]) else { return }
        snap.peerKeys = keys
        snap.shelves = shelves
        try persist()
    }

    override func storeSenderKey(from sender: ProtocolAddress, distributionId: UUID, record: SenderKeyRecord,
                                 context: StoreContext) throws {
        snap.senderKeys = snap.senderKeys ?? [:]
        snap.senderKeys?[senderKeyName(sender, distributionId)] = record.serialize()
        try persist()
    }

    override func loadSenderKey(from sender: ProtocolAddress, distributionId: UUID,
                                context: StoreContext) throws -> SenderKeyRecord? {
        try snap.senderKeys?[senderKeyName(sender, distributionId)].map { try SenderKeyRecord(bytes: $0) }
    }

    func removeSenderKey(_ sender: ProtocolAddress, distributionId: UUID) throws {
        guard snap.senderKeys?.removeValue(forKey: senderKeyName(sender, distributionId)) != nil else { return }
        try persist()
    }

    func senderKeyBytes(_ sender: ProtocolAddress) -> Int {
        let prefix = "\(addrKey(sender))|"
        return (snap.senderKeys ?? [:]).reduce(0) { $0 + ($1.key.hasPrefix(prefix) ? $1.value.count : 0) }
    }

    func retainSenderKeys(_ keep: Set<UUID>) throws {
        guard let keys = snap.senderKeys, !keys.isEmpty else { return }
        let wanted = Set(keep.map { $0.uuidString.lowercased() })
        let kept = keys.filter { key, _ in key.split(separator: "|").last.map { wanted.contains(String($0)) } ?? false }
        guard kept.count != keys.count else { return }
        snap.senderKeys = kept.isEmpty ? nil : kept
        try persist()
    }

    private func senderKeyName(_ sender: ProtocolAddress, _ distributionId: UUID) -> String {
        "\(addrKey(sender))|\(distributionId.uuidString.lowercased())"
    }

    func groupRecords() -> [GroupRecord] { (snap.groups ?? [:]).values.sorted { $0.id < $1.id } }

    func groupRecord(_ id: String) -> GroupRecord? { snap.groups?[id] }

    func storeGroupRecord(_ record: GroupRecord) throws {
        snap.groups = snap.groups ?? [:]
        snap.groups?[record.id] = record
        try persist()
    }

    func removeGroupRecord(_ id: String) throws {
        guard snap.groups?.removeValue(forKey: id) != nil else { return }
        if snap.groups?.isEmpty == true { snap.groups = nil }
        try persist()
    }

    func pendingJoins() -> [PendingJoin] { snap.pendingJoins ?? [] }

    func storePendingJoins(_ joins: [PendingJoin]) throws {
        snap.pendingJoins = joins.isEmpty ? nil : joins
        try persist()
    }

    override func saveIdentity(_ identity: IdentityKey, for address: ProtocolAddress, context: StoreContext) throws -> IdentityChange {
        let change = try super.saveIdentity(identity, for: address, context: context)
        snap.identities[addrKey(address)] = identity.serialize(); try persist()
        return change
    }

    override func isTrustedIdentity(_ identity: IdentityKey, for address: ProtocolAddress, direction: Direction, context: StoreContext) throws -> Bool {
        if let stored = try self.identity(for: address, context: context) { return stored == identity }
        return SignalFormat.hex(identity.serialize()) == address.name
    }

    override func loadSignedPreKey(id: UInt32, context: StoreContext) throws -> SignedPreKeyRecord {
        if revokedSignedPreKeyIds.contains(id) { throw SignalError.invalidKeyIdentifier("signed prekey deleted") }
        return try super.loadSignedPreKey(id: id, context: context)
    }

    override func loadKyberPreKey(id: UInt32, context: StoreContext) throws -> KyberPreKeyRecord {
        if revokedKyberPreKeyIds.contains(id) { throw SignalError.invalidKeyIdentifier("kyber prekey deleted") }
        return try super.loadKyberPreKey(id: id, context: context)
    }

    override func markKyberPreKeyUsed(id: UInt32, signedPreKeyId: UInt32, baseKey: PublicKey,
                                      context: StoreContext) throws {
        let mark = Self.baseKeyMark(kyberId: id, signedPreKeyId: signedPreKeyId, baseKey: baseKey)
        guard snap.usedBaseKeys?.contains(mark) != true else {
            throw SignalError.invalidMessage("reused base key")
        }
        try super.markKyberPreKeyUsed(id: id, signedPreKeyId: signedPreKeyId, baseKey: baseKey, context: context)
        snap.usedBaseKeys = (snap.usedBaseKeys ?? []).union([mark])
        try persist()
    }

    private static func baseKeyMark(kyberId: UInt32, signedPreKeyId: UInt32, baseKey: PublicKey) -> String {
        "\(kyberId)|\(signedPreKeyId)|\(SignalFormat.hex(baseKey.serialize()))"
    }

    private enum MarkPart {
        static let kyber = 0
        static let signed = 1
    }

    private func forgetUsedBaseKeys(part: Int, id: UInt32) -> Bool {
        guard let marks = snap.usedBaseKeys, !marks.isEmpty else { return false }
        let wanted = String(id)
        let kept = marks.filter { $0.split(separator: "|", omittingEmptySubsequences: false)
            .dropFirst(part).first.map(String.init) != wanted }
        guard kept.count != marks.count else { return false }
        snap.usedBaseKeys = kept.isEmpty ? nil : kept
        return true
    }

    func removeSignedPreKey(id: UInt32) {
        revokedSignedPreKeyIds.insert(id)
        let dropped = snap.signedPreKeys.removeValue(forKey: String(id)) != nil
        let forgot = forgetUsedBaseKeys(part: MarkPart.signed, id: id)
        if dropped || forgot { try? persist() }
    }

    func removeKyberPreKey(id: UInt32) {
        revokedKyberPreKeyIds.insert(id)
        let dropped = snap.kyberPreKeys.removeValue(forKey: String(id)) != nil
        let forgot = forgetUsedBaseKeys(part: MarkPart.kyber, id: id)
        if dropped || forgot { try? persist() }
    }

    func removeAllSessionsAndPeerIdentities() throws {
        snap.sessions = [:]
        snap.identities = [:]
        snap.peerKeys = nil
        snap.shelves = nil
        snap.senderKeys = nil
        snap.groups = nil
        snap.pendingJoins = nil
        try persist()
    }

    func removeSessionAndIdentity(forName name: String) throws {
        let prefix = name + "|"
        snap.sessions = snap.sessions.filter { !$0.key.hasPrefix(prefix) }
        snap.identities = snap.identities.filter { !$0.key.hasPrefix(prefix) }
        snap.peerKeys?.removeValue(forKey: name)
        snap.shelves?.removeValue(forKey: name)
        try persist()
    }
}
