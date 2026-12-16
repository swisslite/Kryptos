import Foundation
import SwiftUI
import CryptoKit
import LibSignalClient
import CipherCore

@MainActor
final class SignalService: ObservableObject {
    @Published private(set) var profiles: [Profile] = [] {
        didSet { if profiles != oldValue { RosterMarker.bump() } }
    }
    @Published private(set) var currentID = UUID()
    private var receiving = Set<String>()
    @Published private(set) var contacts: [Contact] = [] {
        didSet { if contacts != oldValue { RosterMarker.bump() } }
    }
    @Published private(set) var messages: [String: [ChatMessage]] = [:]
    @Published private(set) var groups: [GroupView] = [] {
        didSet { if groups != oldValue { RosterMarker.bump() } }
    }
    @Published private(set) var pendingJoins: [PendingJoinView] = []
    @Published private(set) var autoDelete: [String: TimeInterval] = [:]
    @Published private(set) var pinned: Set<String> = []
    @Published private(set) var verified: Set<String> = []
    @Published private(set) var myFingerprint = ""
    @Published private(set) var mySafetyNumber = ""
    @Published private(set) var isLoaded = false
    @Published private(set) var keyMaterialLost = false
    @Published private(set) var hasBooted = false

    private var identity: IdentityKeyPair!
    private var groupMe: GroupWire.Me?
    private var maintainedDay = Int64.min
    private var safetyCodes: [String: String] = [:]
    private var store: PersistentSignalStore!
    private var meta: Meta!
    private var history: HistoryStore?
    private var metaLockHeld = false
    private var lastWrittenMessageIDs = Set<UUID>()
    private var lastWrittenCacheKeys = Set<String>()
    private var cryptKey: SymmetricKey!
    private var metaStorageKey: String!
    private let storeLock = NSRecursiveLock()
    private let ctx = NullContext()

    private static let rotationInterval: TimeInterval = 2 * 24 * 3600
    private static let retention: TimeInterval = 30 * 24 * 3600

    var currentProfile: Profile? { profiles.first { $0.id == currentID } }

    private var indexUnavailable = false

    init() {}

    func start() {
        guard !hasBooted else { return }
        bootstrapFromIndex()
        hasBooted = true
    }

    private func bootstrapFromIndex() {
        guard var index = SignalService.loadIndexStrict() else {
            indexUnavailable = true
            isLoaded = false
            return
        }
        indexUnavailable = false
        if index.profiles.isEmpty {
            let p = Profile(id: UUID(), name: SignalService.defaultProfileName(1))
            index = ProfilesIndex(profiles: [p], currentID: p.id)
            SignalService.saveIndex(index)
        }
        profiles = index.profiles.map(SignalService.relocalizedDefaultName)
        let preferred = profiles.contains { $0.id == index.currentID } ? index.currentID : profiles[0].id
        var lost = false
        for id in [preferred] + profiles.map(\.id).filter({ $0 != preferred }) {
            switch load(profileID: id) {
            case .ok:
                if id == preferred { persistIndex() }
                return
            case .keyMaterialLost:
                lost = true
            case .unavailable:
                break
            }
        }
        resetLoadedState()
        currentID = preferred
        keyMaterialLost = lost
    }

    private static func defaultProfileName(_ n: Int) -> String { String(localized: "Profile \(n)") }

    private static func relocalizedDefaultName(_ p: Profile) -> Profile {
        for prefix in ["Profile ", "Профиль ", "Profil ", "Perfil ", "个人资料 ", "نمایه "] where p.name.hasPrefix(prefix) {
            if let n = decimalSuffix(p.name.dropFirst(prefix.count)) {
                var q = p
                q.name = defaultProfileName(n)
                return q
            }
        }
        return p
    }

    private static func decimalSuffix(_ text: Substring) -> Int? {
        guard !text.isEmpty, text.count <= 18 else { return nil }
        var value = 0
        for char in text {
            guard let digit = char.wholeNumberValue, (0 ... 9).contains(digit) else { return nil }
            value = value * 10 + digit
        }
        return value
    }

    private static func loadIndexStrict() -> ProfilesIndex? {
        switch SharedStore.readStrict(StoreKey.index) {
        case .absent:
            return ProfilesIndex(profiles: [], currentID: UUID())
        case .unavailable:
            return nil
        case .found(let data):
            return try? JSONDecoder().decode(ProfilesIndex.self, from: data)
        }
    }

    private static func saveIndex(_ index: ProfilesIndex) {
        if let data = try? JSONEncoder().encode(index) { SharedStore.write(StoreKey.index, data) }
    }

    private func persistIndex() {
        guard !indexUnavailable else { return }
        SignalService.saveIndex(ProfilesIndex(profiles: profiles, currentID: currentID))
    }

    @discardableResult
    func switchTo(_ id: UUID) -> Bool {
        guard profiles.contains(where: { $0.id == id }) else { return false }
        if isLoaded, currentID == id { return true }
        guard load(profileID: id) == .ok else { return false }
        persistIndex()
        return true
    }

    @discardableResult
    func createProfile(name: String) -> Profile? {
        if indexUnavailable { bootstrapFromIndex() }
        guard !indexUnavailable else { return nil }
        let trimmed = name.trimmingCharacters(in: .whitespaces)
        let profile = Profile(id: UUID(), name: trimmed.isEmpty ? SignalService.defaultProfileName(profiles.count + 1) : trimmed)
        profiles.append(profile)
        guard load(profileID: profile.id) == .ok else {
            profiles.removeAll { $0.id == profile.id }
            wipeStorage(for: profile.id)
            return nil
        }
        persistIndex()
        return profile
    }

    func renameProfile(_ id: UUID, to name: String) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let idx = profiles.firstIndex(where: { $0.id == id }) else { return }
        guard profiles[idx].name != trimmed else { return }
        profiles[idx].name = trimmed
        persistIndex()
    }

    @discardableResult
    func deleteProfile(_ id: UUID) -> Bool {
        wipeStorage(for: id)
        KeyboardSelection.forgetProfile(id)
        profiles.removeAll { $0.id == id }
        if profiles.isEmpty {
            profiles = [Profile(id: UUID(), name: SignalService.defaultProfileName(1))]
        }
        let target = profiles.contains { $0.id == currentID } ? currentID : profiles[0].id
        for next in [target] + profiles.map(\.id).filter({ $0 != target }) {
            guard load(profileID: next) == .ok else { continue }
            persistIndex()
            return true
        }
        resetLoadedState()
        currentID = profiles[0].id
        persistIndex()
        return false
    }

    @discardableResult
    func regenerateCurrentIdentity() -> Bool {
        let id = currentID
        wipeStorage(for: id)
        guard load(profileID: id) == .ok else {
            resetLoadedState()
            currentID = id
            return false
        }
        return true
    }

    private func wipeStorage(for id: UUID) {
        if id == currentID { closeHistory() }
        HistoryStore.delete(id)
        FileVault.deleteProfile(id)
        OwnCipherMarker.clear()
        for key in [StoreKey.identity(id), StoreKey.fileKey(id), StoreKey.meta(id), StoreKey.store(id)] {
            SharedStore.delete(key)
        }
        Keychain.delete(account: StoreKey.legacyIdentity(id))
        Keychain.delete(account: StoreKey.legacyFileKey(id))
        KeyboardSelection.forgetContact(profileID: id)
        for url in [SignalPaths.meta(id), SignalPaths.store(id), SignalPaths.lock(id)] {
            try? FileManager.default.removeItem(at: url)
        }
        SignalPaths.purgeLegacyMirror(id)
    }

    private enum StoreKey {
        static let index = "index"
        static func identity(_ id: UUID) -> String { "identity.\(id.uuidString)" }
        static func fileKey(_ id: UUID) -> String { "filekey.\(id.uuidString)" }
        static func meta(_ id: UUID) -> String { "meta.\(id.uuidString)" }
        static func store(_ id: UUID) -> String { "store.\(id.uuidString)" }
        static func legacyIdentity(_ id: UUID) -> String { "signal.identity.\(id.uuidString)" }
        static func legacyFileKey(_ id: UUID) -> String { "signal.filekey.\(id.uuidString)" }
    }

    private func closeHistory() {
        history?.close()
        history = nil
    }

    private func resetLoadedState() {
        closeHistory()
        isLoaded = false
        keyMaterialLost = false
        lastMetaFingerprint = nil
        lastMetaDigest = nil
        lastWrittenMessageIDs = []
        lastWrittenCacheKeys = []
        contacts = []
        messages = [:]
        groups = []
        pendingJoins = []
        autoDelete = [:]
        pinned = []
        verified = []
        myFingerprint = ""
        mySafetyNumber = ""
        safetyCodes = [:]
        store = nil
        meta = nil
        identity = nil
        groupMe = nil
        maintainedDay = .min
        cryptKey = nil
        metaStorageKey = nil
    }

    private struct Loaded {
        let key: SymmetricKey
        let identity: IdentityKeyPair
        let fingerprint: String
        let safetyNumber: String
        let store: PersistentSignalStore
        let meta: Meta
        let metaStorageKey: String
        let metaDigest: Data?
        let history: HistoryStore?
        let messages: [String: [ChatMessage]]
    }

    private enum OpenedHistory {
        case ready(HistoryStore?, [String: [ChatMessage]])
        case unavailable
    }

    private func openHistory(_ id: UUID, key: SymmetricKey, legacy: [String: [ChatMessage]],
                             storage: String?) -> OpenedHistory {
        withMetaLock(StoreKey.meta(id)) {
            let existed = HistoryStore.exists(id)
            let opened: (HistoryStore, [String: [ChatMessage]])
            do {
                opened = try HistoryStore.open(profile: id, fileKey: key)
            } catch {
                if existed && storage != Meta.historyInMeta { return .unavailable }
                return .ready(nil, HistoryLog.merge([:], legacy))
            }
            let (store, stored) = opened
            let settled = store.log.settle(stored, legacy: legacy, storage: storage)
            if settled.inDatabase { return .ready(store, settled.messages) }
            store.close()
            return .ready(nil, settled.messages)
        }
    }

    private enum LoadResult {
        case ok
        case unavailable
        case keyMaterialLost
    }

    private func readProfile(_ id: UUID) -> (result: LoadResult, loaded: Loaded?) {
        let key: SymmetricKey
        var keyIsNew = false
        switch SharedStore.readStrict(StoreKey.fileKey(id)) {
        case .found(let data):
            key = SymmetricKey(data: data)
        case .unavailable:
            return (.unavailable, nil)
        case .absent:
            switch Keychain.loadStrict(account: StoreKey.legacyFileKey(id)) {
            case .found(let legacy):
                key = SymmetricKey(data: legacy)
            case .unavailable:
                return (.unavailable, nil)
            case .absent:
                key = SymmetricKey(size: .bits256)
            }
            keyIsNew = true
        }

        let identity: IdentityKeyPair
        var identityIsNew = false
        switch SharedStore.readStrict(StoreKey.identity(id)) {
        case .found(let data):
            guard let restored = try? IdentityKeyPair(bytes: data) else { return (.keyMaterialLost, nil) }
            identity = restored
        case .unavailable:
            return (.unavailable, nil)
        case .absent:
            switch Keychain.loadStrict(account: StoreKey.legacyIdentity(id)) {
            case .found(let legacy):
                guard let restored = try? IdentityKeyPair(bytes: legacy) else { return (.keyMaterialLost, nil) }
                identity = restored
            case .unavailable:
                return (.unavailable, nil)
            case .absent:
                identity = IdentityKeyPair.generate()
            }
            identityIsNew = true
        }

        var loadedMeta: Meta?
        var metaDigest: Data?
        switch SharedStore.readStrict(StoreKey.meta(id)) {
        case .found(let enc):
            guard let box = try? AES.GCM.SealedBox(combined: enc),
                  let dec = try? AES.GCM.open(box, using: key),
                  let m = try? JSONDecoder().decode(Meta.self, from: dec) else {
                return (.keyMaterialLost, nil)
            }
            loadedMeta = m
            metaDigest = Data(SHA256.hash(data: dec))
        case .unavailable:
            return (.unavailable, nil)
        case .absent:
            break
        }

        if keyIsNew, !SharedStore.write(StoreKey.fileKey(id), key.withUnsafeBytes { Data($0) }) {
            return (.unavailable, nil)
        }
        if identityIsNew, !SharedStore.write(StoreKey.identity(id), identity.serialize()) {
            return (.unavailable, nil)
        }
        SignalPaths.purgeLegacyMirror(id)

        if id == currentID { closeHistory() }
        guard case .ready(let history, let messages) = openHistory(id, key: key, legacy: loadedMeta?.messages ?? [:],
                                                                    storage: loadedMeta?.historyStorage) else {
            return (.unavailable, nil)
        }

        let regId = loadedMeta?.registrationId ?? UInt32.random(in: 1 ... 0x3FFF)
        let store = PersistentSignalStore(identity: identity, registrationId: regId,
                                          storageKey: StoreKey.store(id), cryptKey: key)
        guard !store.loadFailed else {
            history?.close()
            return (.unavailable, nil)
        }

        let meta: Meta
        do {
            meta = try store.batch { () -> Meta in
                var m = loadedMeta ?? provisionInitial(registrationId: regId, identity: identity, store: store)
                maintainPreKeys(&m, identity: identity, store: store)
                try GroupWire.maintain(store, me: GroupWire.Me(identity), now: GroupWire.nowMillis())
                return m
            }
        } catch {
            history?.close()
            return (.unavailable, nil)
        }

        let fingerprint = SignalFormat.hex(identity.identityKey.serialize())
        return (.ok, Loaded(key: key, identity: identity, fingerprint: fingerprint,
                            safetyNumber: (try? SafetyCode.own(identity.identityKey)) ?? "",
                            store: store, meta: meta, metaStorageKey: StoreKey.meta(id),
                            metaDigest: metaDigest, history: history, messages: messages))
    }

    private func adopt(_ id: UUID, _ loaded: Loaded) {
        if history !== loaded.history { closeHistory() }
        history = loaded.history
        lastWrittenMessageIDs = loaded.history == nil ? Set(loaded.meta.messages.values.flatMap { $0.map(\.id) }) : []
        lastWrittenCacheKeys = Set(loaded.meta.decryptCache?.keys.map { $0 } ?? [])
        cryptKey = loaded.key
        identity = loaded.identity
        groupMe = try? GroupWire.Me(loaded.identity)
        maintainedDay = GroupFormat.dayOf(GroupWire.nowMillis())
        store = loaded.store
        meta = loaded.meta
        metaStorageKey = loaded.metaStorageKey
        lastMetaDigest = loaded.metaDigest
        lastMetaFingerprint = nil
        currentID = id
        safetyCodes = [:]
        myFingerprint = loaded.fingerprint
        mySafetyNumber = loaded.safetyNumber
        autoDelete = loaded.meta.autoDelete ?? [:]
        pinned = Set(loaded.meta.pinned ?? [])
        verified = Set(loaded.meta.verified ?? [])
        contacts = loaded.meta.contacts
        messages = loaded.messages
        publishGroups()
        keyMaterialLost = false
        isLoaded = true
        FileVault.adoptLocal(id)
        if loaded.history?.complete == true { FileVault.keepOnly(id, SignalService.fileIDs(messages)) }
        withStoreLock { _ = saveMeta() }
        purgeExpiredMessages()
    }

    private static func fileIDs(_ chats: [String: [ChatMessage]]) -> Set<String> {
        Set(chats.values.lazy.joined().compactMap { $0.file?.id })
    }

    private func dropFiles(_ gone: [ChatMessage]) {
        let ids = Set(gone.compactMap { $0.file?.id })
        guard !ids.isEmpty else { return }
        FileVault.delete(currentID, ids.subtracting(SignalService.fileIDs(messages)))
    }

    private static func texts(_ list: [ChatMessage]) -> [String] {
        list.compactMap { $0.file == nil ? $0.text : nil }
    }

    @discardableResult
    private func load(profileID id: UUID) -> LoadResult {
        let read = withStoreLock { readProfile(id) }
        guard read.result == .ok, let loaded = read.loaded else { return read.result }
        adopt(id, loaded)
        return .ok
    }

    private static func b64(_ map: [String: Data]) -> [String: String] {
        map.mapValues { $0.base64EncodedString() }
    }

    private static func unb64(_ map: [String: String]) -> [String: Data] {
        var out = [String: Data](minimumCapacity: map.count)
        for (k, v) in map { if let d = Data(base64Encoded: v) { out[k] = d } }
        return out
    }

    func archivedProfiles(includeChats: Bool) -> [KeyArchive.ArchivedProfile]? {
        if isLoaded { withStoreLock { _ = saveMeta() } }
        var out: [KeyArchive.ArchivedProfile] = []
        for profile in profiles {
            guard case .found(let identityData) = SharedStore.readStrict(StoreKey.identity(profile.id)),
                  case .found(let keyData) = SharedStore.readStrict(StoreKey.fileKey(profile.id)),
                  keyData.count == 32 else { return nil }
            let key = SymmetricKey(data: keyData)
            guard case .found(let enc) = SharedStore.readStrict(StoreKey.meta(profile.id)),
                  let box = try? AES.GCM.SealedBox(combined: enc),
                  let dec = try? AES.GCM.open(box, using: key),
                  let m = try? JSONDecoder().decode(Meta.self, from: dec) else { return nil }
            var chats: [String: [ChatMessage]] = [:]
            if includeChats {
                if isLoaded, profile.id == currentID {
                    chats = messages
                } else if m.historyStorage == Meta.historyInMeta {
                    chats = HistoryLog.merge([:], m.messages)
                } else {
                    guard let stored = try? HistoryStore.read(profile: profile.id, fileKey: key) else { return nil }
                    chats = HistoryLog.merge(stored, m.messages)
                }
            }
            let snap: PersistentSignalStore.Archive
            switch SharedStore.readStrict(StoreKey.store(profile.id)) {
            case .absent:
                snap = PersistentSignalStore.Archive()
            case .unavailable:
                return nil
            case .found:
                guard let read = PersistentSignalStore.exportArchive(storageKey: StoreKey.store(profile.id),
                                                                     cryptKey: key) else { return nil }
                snap = read
            }
            guard let groupsJSON = try? snap.groups.json() else { return nil }
            out.append(KeyArchive.ArchivedProfile(
                id: profile.id.uuidString,
                name: profile.name,
                identity: identityData.base64EncodedString(),
                registrationId: Int64(m.registrationId),
                signedPreKeyId: Int64(m.signedPreKeyId),
                signedPreKeyPub: m.signedPreKeyPub.base64EncodedString(),
                signedPreKeySig: m.signedPreKeySig.base64EncodedString(),
                kyberPreKeyId: Int64(m.kyberPreKeyId),
                kyberPreKeyPub: m.kyberPreKeyPub.base64EncodedString(),
                kyberPreKeySig: m.kyberPreKeySig.base64EncodedString(),
                prekeyCreatedAt: m.prekeyCreatedAt.map { Int64($0.timeIntervalSince1970 * 1000) },
                nextSignedPreKeyId: Int64(m.nextSignedPreKeyId ?? m.signedPreKeyId + 2),
                nextKyberPreKeyId: Int64(m.nextKyberPreKeyId ?? m.kyberPreKeyId + 2),
                nextOneTimePreKeyId: Int64(m.nextOneTimePreKeyId ?? 1),
                oneTimePreKeyIds: (m.oneTimePreKeyIds ?? []).map(Int64.init),
                retired: (m.retiredPreKeyGens ?? []).map {
                    KeyArchive.ArchivedRetired(signedPreKeyId: Int64($0.signedPreKeyId),
                                               kyberPreKeyId: Int64($0.kyberPreKeyId),
                                               retiredAt: Int64($0.retiredAt.timeIntervalSince1970 * 1000))
                },
                autoDelete: m.autoDelete ?? [:],
                pinned: m.pinned,
                verified: m.verified,
                usedPreKeys: m.usedPreKeys,
                seenIncoming: m.seenIncoming,
                contacts: m.contacts.map {
                    KeyArchive.ArchivedContact(fingerprint: $0.fingerprint, displayName: $0.displayName)
                },
                preKeys: SignalService.b64(snap.preKeys),
                signedPreKeys: SignalService.b64(snap.signedPreKeys),
                kyberPreKeys: SignalService.b64(snap.kyberPreKeys),
                sessions: SignalService.b64(snap.sessions),
                identities: SignalService.b64(snap.identities),
                usedBaseKeys: snap.usedBaseKeys,
                peerKeys: snap.peerKeys.mapValues {
                    KeyArchive.ArchivedPeerKey(bundle: $0.bundle.base64EncodedString(),
                                               addedAt: Int64($0.addedAt.timeIntervalSince1970 * 1000))
                },
                shelves: snap.shelves.mapValues { shelf in
                    shelf.map {
                        KeyArchive.ArchivedSession(record: $0.record.base64EncodedString(),
                                                   shelvedAt: Int64($0.shelvedAt.timeIntervalSince1970 * 1000))
                    }
                },
                chats: includeChats
                    ? SignalService.archivedChats(m.contacts.map(\.fingerprint)
                        + snap.groups.groups.map { ChatID.group($0.id) }, chats)
                    : nil,
                groups: groupsJSON))
        }
        return out
    }

    private static func archivedChats(_ keys: [String],
                                      _ chats: [String: [ChatMessage]]) -> [String: [KeyArchive.ArchivedMessage]]? {
        let now = Date()
        var out: [String: [KeyArchive.ArchivedMessage]] = [:]
        for key in keys {
            guard let list = chats[key] else { continue }
            let kept = list.compactMap { message -> KeyArchive.ArchivedMessage? in
                if let expiry = message.expiryDate, expiry <= now { return nil }
                let file = message.file.map {
                    KeyArchive.ArchivedFile(id: $0.id, key: $0.key, size: $0.size, name: $0.name, mime: $0.mime)
                }
                return KeyArchive.ArchivedMessage(id: message.id.uuidString,
                                                  text: file?.name ?? message.text,
                                                  mine: message.mine,
                                                  date: Int64(message.date.timeIntervalSince1970 * 1000),
                                                  expiresAfter: message.expiresAfter,
                                                  file: file,
                                                  sender: message.sender,
                                                  event: message.event)
            }
            if !kept.isEmpty { out[key] = kept }
        }
        return out.isEmpty ? nil : out
    }

    static func restorableChats(_ chats: [String: [KeyArchive.ArchivedMessage]]?,
                                contacts: [Contact], groupChats: Set<String> = []) -> [String: [ChatMessage]] {
        guard let chats, !chats.isEmpty else { return [:] }
        let known = Set(contacts.map(\.fingerprint)).union(groupChats)
        let now = Date()
        var out: [String: [ChatMessage]] = [:]
        for (fingerprint, list) in chats where known.contains(fingerprint) {
            let restored = list.compactMap { entry -> ChatMessage? in
                let date = Date(timeIntervalSince1970: Double(entry.date) / 1000)
                let seconds = entry.expiresAfter.flatMap { $0 > 0 ? $0 : nil }
                if let seconds, date.addingTimeInterval(seconds) <= now { return nil }
                let file = entry.file.flatMap {
                    FileRef(id: $0.id, key: $0.key, size: $0.size, name: $0.name, mime: $0.mime)
                }
                return ChatMessage(id: UUID(uuidString: entry.id) ?? UUID(),
                                   text: file == nil ? entry.text : "", mine: entry.mine, date: date,
                                   expiresAfter: seconds, file: file, sender: entry.sender, event: entry.event)
            }
            if !restored.isEmpty { out[fingerprint] = restored }
        }
        return out
    }

    static func isRestorableFingerprint(_ fingerprint: String) -> Bool {
        guard !fingerprint.isEmpty, fingerprint.count % 2 == 0 else { return false }
        return fingerprint.allSatisfy { $0.isASCII && ($0.isNumber || ("a" ... "f").contains($0)) }
    }

    static func restorableContacts(_ list: [KeyArchive.ArchivedContact]) -> [Contact] {
        var seen = Set<String>()
        return list.compactMap { entry in
            guard isRestorableFingerprint(entry.fingerprint),
                  seen.insert(entry.fingerprint).inserted else { return nil }
            return Contact(fingerprint: entry.fingerprint, displayName: entry.displayName)
        }
    }

    private static func replayStateOnDevice(_ id: UUID) -> (seen: [String], marks: [String]) {
        guard let keyData = SharedStore.read(StoreKey.fileKey(id)) else { return ([], []) }
        let key = SymmetricKey(data: keyData)
        var seen: [String] = []
        if let enc = SharedStore.read(StoreKey.meta(id)),
           let box = try? AES.GCM.SealedBox(combined: enc),
           let dec = try? AES.GCM.open(box, using: key),
           let meta = try? JSONDecoder().decode(Meta.self, from: dec) {
            seen = meta.seenIncoming ?? []
        }
        let marks = PersistentSignalStore.exportArchive(storageKey: StoreKey.store(id), cryptKey: key)?.usedBaseKeys
        return (seen, marks ?? [])
    }

    private static func storedBlobs(_ id: UUID) -> [(key: String, data: Data?)]? {
        var blobs: [(key: String, data: Data?)] = []
        for key in [StoreKey.fileKey(id), StoreKey.identity(id), StoreKey.meta(id), StoreKey.store(id)] {
            switch SharedStore.readStrict(key) {
            case .found(let data): blobs.append((key, data))
            case .absent: blobs.append((key, nil))
            case .unavailable: return nil
            }
        }
        return blobs
    }

    private static func putBack(_ blobs: [(key: String, data: Data?)]) {
        for blob in blobs {
            if let data = blob.data {
                SharedStore.write(blob.key, data)
            } else {
                SharedStore.delete(blob.key)
            }
        }
    }

    private static func merged(_ archived: [String], _ onDevice: [String], cap: Int? = nil) -> [String] {
        var out = archived
        for mark in onDevice where !out.contains(mark) { out.append(mark) }
        if let cap, out.count > cap { out.removeFirst(out.count - cap) }
        return out
    }

    func restoreProfiles(_ list: [KeyArchive.ArchivedProfile]) -> Bool {
        let previous = profiles
        var restored: [Profile] = []
        var seen = Set<String>()
        for entry in list {
            guard seen.insert(entry.id).inserted,
                  let id = UUID(uuidString: entry.id),
                  let identityData = Data(base64Encoded: entry.identity),
                  (try? IdentityKeyPair(bytes: identityData)) != nil,
                  let signedPub = Data(base64Encoded: entry.signedPreKeyPub),
                  let signedSig = Data(base64Encoded: entry.signedPreKeySig),
                  let kyberPub = Data(base64Encoded: entry.kyberPreKeyPub),
                  let kyberSig = Data(base64Encoded: entry.kyberPreKeySig) else { continue }
            let restoredGroups: GroupArchive
            if let json = entry.groups {
                guard let parsed = try? GroupArchive(json: json) else { continue }
                restoredGroups = parsed
            } else {
                restoredGroups = GroupArchive()
            }
            let groupChats = Set(restoredGroups.groups.map { ChatID.group($0.id) })

            var meta = Meta(registrationId: UInt32(truncatingIfNeeded: entry.registrationId),
                            signedPreKeyId: UInt32(truncatingIfNeeded: entry.signedPreKeyId),
                            signedPreKeyPub: signedPub, signedPreKeySig: signedSig,
                            kyberPreKeyId: UInt32(truncatingIfNeeded: entry.kyberPreKeyId),
                            kyberPreKeyPub: kyberPub, kyberPreKeySig: kyberSig)
            meta.contacts = SignalService.restorableContacts(entry.contacts)
            meta.messages = SignalService.restorableChats(entry.chats, contacts: meta.contacts, groupChats: groupChats)
            meta.historyStorage = Meta.historyInMeta
            meta.decryptCache = nil
            meta.prekeyCreatedAt = entry.prekeyCreatedAt.map { Date(timeIntervalSince1970: Double($0) / 1000) }
            meta.retiredPreKeyGens = entry.retired.map {
                RetiredPreKeyGen(signedPreKeyId: UInt32(truncatingIfNeeded: $0.signedPreKeyId),
                                 kyberPreKeyId: UInt32(truncatingIfNeeded: $0.kyberPreKeyId),
                                 retiredAt: Date(timeIntervalSince1970: Double($0.retiredAt) / 1000))
            }
            meta.nextSignedPreKeyId = UInt32(truncatingIfNeeded: entry.nextSignedPreKeyId)
            meta.nextKyberPreKeyId = UInt32(truncatingIfNeeded: entry.nextKyberPreKeyId)
            meta.nextOneTimePreKeyId = UInt32(truncatingIfNeeded: entry.nextOneTimePreKeyId)
            meta.oneTimePreKeyIds = entry.oneTimePreKeyIds.map { UInt32(truncatingIfNeeded: $0) }
            meta.autoDelete = entry.autoDelete.isEmpty ? nil : entry.autoDelete
            let keptPins = (entry.pinned ?? []).filter { fp in
                groupChats.contains(fp) || meta.contacts.contains { $0.fingerprint == fp }
            }
            meta.pinned = keptPins.isEmpty ? nil : keptPins
            let keptVerified = (entry.verified ?? []).filter { fp in meta.contacts.contains { $0.fingerprint == fp } }
            meta.verified = keptVerified.isEmpty ? nil : keptVerified
            meta.usedPreKeys = entry.usedPreKeys
            let onDevice = SignalService.replayStateOnDevice(id)
            let seen = SignalService.merged(entry.seenIncoming ?? [], onDevice.seen, cap: 512)
            meta.seenIncoming = seen.isEmpty ? nil : seen

            let key = SymmetricKey(size: .bits256)
            guard let json = try? JSONEncoder().encode(meta),
                  let box = try? AES.GCM.seal(json, using: key),
                  let combined = box.combined,
                  let replaced = SignalService.storedBlobs(id) else { continue }

            let archive = PersistentSignalStore.Archive(
                preKeys: SignalService.unb64(entry.preKeys),
                signedPreKeys: SignalService.unb64(entry.signedPreKeys),
                kyberPreKeys: SignalService.unb64(entry.kyberPreKeys),
                sessions: SignalService.unb64(entry.sessions),
                identities: SignalService.unb64(entry.identities),
                usedBaseKeys: SignalService.merged(entry.usedBaseKeys ?? [], onDevice.marks),
                peerKeys: (entry.peerKeys ?? [:]).compactMapValues { key in
                    Data(base64Encoded: key.bundle).map {
                        PeerKey(bundle: $0, addedAt: Date(timeIntervalSince1970: Double(key.addedAt) / 1000), spent: true)
                    }
                },
                shelves: (entry.shelves ?? [:]).mapValues { shelf in
                    shelf.compactMap { session in
                        Data(base64Encoded: session.record).map {
                            ShelvedSession(record: $0, shelvedAt: Date(timeIntervalSince1970: Double(session.shelvedAt) / 1000))
                        }
                    }
                },
                groups: restoredGroups)
            guard SharedStore.write(StoreKey.fileKey(id), key.withUnsafeBytes { Data($0) }),
                  SharedStore.write(StoreKey.identity(id), identityData),
                  SharedStore.write(StoreKey.meta(id), combined),
                  PersistentSignalStore.writeArchive(archive, storageKey: StoreKey.store(id), cryptKey: key) else {
                SignalService.putBack(replaced)
                continue
            }
            if id == currentID { closeHistory() }
            HistoryStore.delete(id)
            FileVault.closeReaders()
            FileVault.keepOnly(id, SignalService.fileIDs(meta.messages))
            restored.append(SignalService.relocalizedDefaultName(Profile(id: id, name: entry.name)))
        }

        guard !restored.isEmpty else { return false }
        let restoredIDs = Set(restored.map(\.id))
        for old in previous where !restoredIDs.contains(old.id) { wipeStorage(for: old.id) }
        KeyboardSelection.forgetProfile(currentID)
        profiles = restored
        indexUnavailable = false
        guard load(profileID: restored[0].id) == .ok else {
            resetLoadedState()
            currentID = restored[0].id
            persistIndex()
            return false
        }
        persistIndex()
        return true
    }

    func resetAfterWipe() {
        withStoreLock { resetLoadedState() }
        profiles = []
        indexUnavailable = false
        currentID = UUID()
        bootstrapFromIndex()
    }

    @discardableResult
    private func ensureLoaded() -> Bool {
        if !hasBooted { start(); return isLoaded }
        if indexUnavailable {
            bootstrapFromIndex()
            return isLoaded
        }
        if !isLoaded, load(profileID: currentID) != .ok { bootstrapFromIndex() }
        return isLoaded
    }

    private func provisionInitial(registrationId regId: UInt32, identity: IdentityKeyPair,
                                  store: PersistentSignalStore) -> Meta {
        let gen = generateSignedAndKyber(signedId: 1, kyberId: 2, identity: identity, store: store)
        var m = Meta(registrationId: regId,
                     signedPreKeyId: gen.signedId, signedPreKeyPub: gen.signedPub, signedPreKeySig: gen.signedSig,
                     kyberPreKeyId: gen.kyberId, kyberPreKeyPub: gen.kyberPub, kyberPreKeySig: gen.kyberSig)
        m.prekeyCreatedAt = Date()
        m.retiredPreKeyGens = []
        m.nextSignedPreKeyId = 3
        m.nextKyberPreKeyId = 4
        m.nextOneTimePreKeyId = 1
        m.oneTimePreKeyIds = []
        return m
    }

    private func maintainPreKeys(_ meta: inout Meta, identity: IdentityKeyPair, store: PersistentSignalStore) {
        if meta.prekeyCreatedAt == nil {
            meta.prekeyCreatedAt = Date()
            meta.retiredPreKeyGens = meta.retiredPreKeyGens ?? []
            let maxId = max(meta.signedPreKeyId, meta.kyberPreKeyId)
            meta.nextSignedPreKeyId = maxId + 1
            meta.nextKyberPreKeyId = maxId + 2
            meta.nextOneTimePreKeyId = 1
            meta.oneTimePreKeyIds = []
        }

        if let created = meta.prekeyCreatedAt, Date().timeIntervalSince(created) > SignalService.rotationInterval {
            rotateSignedAndKyber(&meta, identity: identity, store: store)
        }

        let cutoff = Date().addingTimeInterval(-SignalService.retention)
        var kept: [RetiredPreKeyGen] = []
        for g in meta.retiredPreKeyGens ?? [] {
            if g.retiredAt < cutoff {
                store.removeSignedPreKey(id: g.signedPreKeyId)
                store.removeKyberPreKey(id: g.kyberPreKeyId)
            } else {
                kept.append(g)
            }
        }
        meta.retiredPreKeyGens = kept
        try? store.dropExpired(now: Date())
    }

    private func rotateSignedAndKyber(_ meta: inout Meta, identity: IdentityKeyPair,
                                      store: PersistentSignalStore) {
        var retired = meta.retiredPreKeyGens ?? []
        retired.append(RetiredPreKeyGen(signedPreKeyId: meta.signedPreKeyId, kyberPreKeyId: meta.kyberPreKeyId, retiredAt: Date()))
        meta.retiredPreKeyGens = retired

        let signedId = meta.nextSignedPreKeyId ?? (meta.signedPreKeyId + 2)
        let kyberId = meta.nextKyberPreKeyId ?? (meta.kyberPreKeyId + 2)
        let gen = generateSignedAndKyber(signedId: signedId, kyberId: kyberId, identity: identity, store: store)
        meta.signedPreKeyId = gen.signedId; meta.signedPreKeyPub = gen.signedPub; meta.signedPreKeySig = gen.signedSig
        meta.kyberPreKeyId = gen.kyberId; meta.kyberPreKeyPub = gen.kyberPub; meta.kyberPreKeySig = gen.kyberSig
        meta.prekeyCreatedAt = Date()
        meta.nextSignedPreKeyId = signedId + 2
        meta.nextKyberPreKeyId = kyberId + 2
    }

    private struct GenKeys {
        var signedId: UInt32, signedPub: Data, signedSig: Data
        var kyberId: UInt32, kyberPub: Data, kyberSig: Data
    }

    private func generateSignedAndKyber(signedId: UInt32, kyberId: UInt32, identity: IdentityKeyPair,
                                        store: PersistentSignalStore) -> GenKeys {
        let now = UInt64(Date().timeIntervalSince1970 * 1000)
        let signed = PrivateKey.generate()
        let signedSig = identity.privateKey.generateSignature(message: signed.publicKey.serialize())
        try? store.storeSignedPreKey(SignedPreKeyRecord(id: signedId, timestamp: now, privateKey: signed, signature: signedSig), id: signedId, context: ctx)
        let kyber = KEMKeyPair.generate()
        let kyberSig = identity.privateKey.generateSignature(message: kyber.publicKey.serialize())
        try? store.storeKyberPreKey(KyberPreKeyRecord(id: kyberId, timestamp: now, keyPair: kyber, signature: kyberSig), id: kyberId, context: ctx)
        return GenKeys(signedId: signedId, signedPub: signed.publicKey.serialize(), signedSig: signedSig,
                       kyberId: kyberId, kyberPub: kyber.publicKey.serialize(), kyberSig: kyberSig)
    }

    private static let oneTimePreKeyPoolLimit = 100

    private func nextOneTimePreKeyForBundle() -> (id: UInt32, pub: Data)? {
        var pool = (meta.oneTimePreKeyIds ?? []).filter { (try? store.loadPreKey(id: $0, context: ctx)) != nil }

        let id = meta.nextOneTimePreKeyId ?? 1
        let priv = PrivateKey.generate()
        guard (try? store.storePreKey(PreKeyRecord(id: id, privateKey: priv), id: id, context: ctx)) != nil else {
            meta.oneTimePreKeyIds = pool
            return nil
        }
        pool.append(id)
        var next = id &+ 1; if next == 0 { next = 1 }
        meta.nextOneTimePreKeyId = next

        if pool.count > SignalService.oneTimePreKeyPoolLimit {
            for old in pool.prefix(pool.count - SignalService.oneTimePreKeyPoolLimit) {
                try? store.removePreKey(id: old, context: ctx)
            }
            pool = Array(pool.suffix(SignalService.oneTimePreKeyPoolLimit))
        }
        meta.oneTimePreKeyIds = pool
        return (id, priv.publicKey.serialize())
    }

    @discardableResult
    private func saveMeta() -> Bool {
        guard meta != nil, let metaStorageKey else { return false }
        return withMetaLock(metaStorageKey) { commitMeta() }
    }

    private func withMetaLock<T>(_ name: String, _ body: () throws -> T) rethrows -> T {
        if metaLockHeld { return try body() }
        return try SharedLock.withLock(name) {
            metaLockHeld = true
            defer { metaLockHeld = false }
            return try body()
        }
    }

    private func absorbKeyboardChanges() -> Bool {
        guard let cryptKey, let metaStorageKey, let enc = SharedStore.read(metaStorageKey) else { return false }
        let fingerprint = Data(SHA256.hash(data: enc))
        guard fingerprint != lastMetaFingerprint,
              let box = try? AES.GCM.SealedBox(combined: enc),
              let dec = try? AES.GCM.open(box, using: cryptKey),
              let disk = try? JSONDecoder().decode(Meta.self, from: dec) else { return false }
        lastMetaFingerprint = fingerprint
        var added: [String: [ChatMessage]] = [:]
        for (contact, list) in disk.messages {
            let fresh = list.filter { !lastWrittenMessageIDs.contains($0.id) }
            if !fresh.isEmpty { added[contact] = fresh }
        }
        if !added.isEmpty { messages = HistoryLog.merge(messages, added) }
        if let cache = disk.decryptCache {
            var mine = meta.decryptCache ?? [:]
            for (key, entry) in cache where !lastWrittenCacheKeys.contains(key) && mine[key] == nil { mine[key] = entry }
            if mine.count > 300 {
                for (key, _) in mine.sorted(by: { $0.value.date < $1.value.date }).prefix(mine.count - 300) {
                    mine.removeValue(forKey: key)
                }
            }
            meta.decryptCache = mine.isEmpty ? nil : mine
        }
        if let marks = disk.seenIncoming {
            var seen = meta.seenIncoming ?? []
            let known = Set(seen)
            for mark in marks where !known.contains(mark) { seen.append(mark) }
            if seen.count > 512 { seen.removeFirst(seen.count - 512) }
            meta.seenIncoming = seen.isEmpty ? nil : seen
        }
        return true
    }

    private static func earliestExpiry(_ chats: [String: [ChatMessage]]) -> Date? {
        var soonest: Date?
        for list in chats.values {
            for message in list {
                guard let due = message.expiryDate else { continue }
                if soonest.map({ due < $0 }) ?? true { soonest = due }
            }
        }
        return soonest
    }

    private func catchUpHistory() {
        guard let history, let added = try? history.log.refresh(), !added.isEmpty else { return }
        messages = HistoryLog.merge(messages, added)
    }

    private func commitMeta() -> Bool {
        guard meta != nil, let cryptKey, let metaStorageKey else { return false }
        let diskChanged = absorbKeyboardChanges()
        catchUpHistory()
        meta.contacts = contacts
        let inDatabase: Bool
        if let history, (try? history.log.sync(messages)) != nil {
            inDatabase = true
        } else {
            inDatabase = false
        }
        meta.messages = inDatabase ? [:] : messages
        meta.historyStorage = inDatabase ? Meta.historyInDatabase : Meta.historyInMeta
        meta.historyGroup = inDatabase ? HistoryStore.sharedGroup : nil
        meta.historyExpiry = inDatabase ? SignalService.earliestExpiry(messages) : nil
        guard let json = try? SignalService.metaEncoder.encode(meta) else { return false }
        let plainDigest = Data(SHA256.hash(data: json))
        guard diskChanged || plainDigest != lastMetaDigest else { return true }
        guard let box = try? AES.GCM.seal(json, using: cryptKey),
              let combined = box.combined else { return false }
        guard SharedStore.write(metaStorageKey, combined) else { return false }
        lastMetaDigest = plainDigest
        lastMetaFingerprint = Data(SHA256.hash(data: combined))
        lastWrittenMessageIDs = Set(meta.messages.values.flatMap { $0.map(\.id) })
        lastWrittenCacheKeys = Set(meta.decryptCache?.keys.map { $0 } ?? [])
        return true
    }

    struct KeyShare {
        let payload: Data
        var text: String { KeyText.prefix + payload.base64EncodedString() }
    }

    func cachedSafetyCode(for fingerprint: String) -> String? {
        safetyCodes["\(myFingerprint):\(fingerprint)"]
    }

    func safetyCode(for fingerprint: String) async -> String? {
        let mine = myFingerprint
        guard !mine.isEmpty else { return nil }
        let key = "\(mine):\(fingerprint)"
        if let code = safetyCodes[key] { return code }
        let code = await Task.detached(priority: .userInitiated) { () -> String? in
            guard let localBytes = SignalFormat.bytes(mine),
                  let remoteBytes = SignalFormat.bytes(fingerprint),
                  let local = try? IdentityKey(bytes: localBytes),
                  let remote = try? IdentityKey(bytes: remoteBytes) else { return nil }
            return try? SafetyCode.of(local: local, remote: remote)
        }.value
        if let code, myFingerprint == mine { safetyCodes[key] = code }
        return code
    }

    func myKeyShare() -> KeyShare? {
        guard ensureLoaded() else { return nil }
        return withStoreLock {
            reloadStoreFromDisk()
            let opk = (try? store.batch { nextOneTimePreKeyForBundle() }) ?? nil
            saveMeta()
            let payload = BundlePayload(
                registrationId: meta.registrationId, deviceId: 1,
                identityKey: identity.identityKey.serialize(),
                signedPreKeyId: meta.signedPreKeyId, signedPreKey: meta.signedPreKeyPub, signedPreKeySignature: meta.signedPreKeySig,
                kyberPreKeyId: meta.kyberPreKeyId, kyberPreKey: meta.kyberPreKeyPub, kyberPreKeySignature: meta.kyberPreKeySig,
                oneTimePreKeyId: opk?.id, oneTimePreKey: opk?.pub
            )
            return KeyShare(payload: payload.encoded)
        }
    }

    private static func parseKeyPayload(_ blob: Data) -> BundlePayload? {
        if blob.first == BundlePayload.formatByte { return try? BundlePayload(encoded: blob) }
        return try? JSONDecoder().decode(BundlePayload.self, from: blob)
    }

    private static func parseKeyText(_ raw: String) -> BundlePayload? {
        for blob in KeyText.blobs(in: raw) {
            if let peer = parseKeyPayload(blob) { return peer }
        }
        return nil
    }

    @discardableResult
    func addContact(fromKeyString raw: String, displayName: String) throws -> Contact {
        guard let peer = SignalService.parseKeyText(raw) else { throw SignalServiceError.badKeyString }
        return try addPeer(peer, displayName: displayName)
    }

    @discardableResult
    func addContact(scanned raw: Data, displayName: String) throws -> Contact {
        let legacy = String(data: raw, encoding: .isoLatin1) ?? String(decoding: raw, as: UTF8.self)
        let peer = SignalService.parseKeyPayload(raw) ?? SignalService.parseKeyText(legacy)
        guard let peer else { throw SignalServiceError.unreadableScan }
        return try addPeer(peer, displayName: displayName)
    }

    @discardableResult
    private func addPeer(_ peer: BundlePayload, displayName: String) throws -> Contact {
        guard ensureLoaded() else { throw SignalServiceError.storageUnavailable }
        let fp = SignalFormat.hex(peer.identityKey)
        guard fp != myFingerprint else { throw SignalServiceError.ownKey }

        let addr = try ProtocolAddress(name: fp, deviceId: 1)
        let myAddr = try ProtocolAddress(name: myFingerprint, deviceId: 1)
        try PeerSessions.verify(peer, peer: addr, me: myAddr, identity: identity)

        var mark: String?
        if let otp = peer.oneTimePreKey, peer.oneTimePreKeyId != nil, peer.oneTimeKey != nil {
            mark = PreKeyMark.of(identityKey: peer.identityKey, oneTimePreKey: otp)
        }
        let spent = mark.map { (meta.usedPreKeys ?? []).contains($0) } ?? false
        if let mark, !spent {
            meta.rememberUsedPreKey(mark)
            saveMeta()
        }
        try withStoreLock {
            try withConflictRetry {
                try store.batch { try PeerSessions.accept(peer.encoded, peer: addr, spent: spent, store: store) }
            }
        }

        let name = displayName.isEmpty ? String(fp.prefix(8)) : displayName
        if let idx = contacts.firstIndex(where: { $0.fingerprint == fp }) {
            contacts[idx].displayName = name
        } else {
            contacts.append(Contact(fingerprint: fp, displayName: name))
        }
        saveMeta()
        return Contact(fingerprint: fp, displayName: name)
    }

    func renameContact(_ contact: Contact, to name: String) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isLoaded, !trimmed.isEmpty,
              let idx = contacts.firstIndex(where: { $0.fingerprint == contact.fingerprint }) else { return }
        guard contacts[idx].displayName != trimmed else { return }
        contacts[idx].displayName = trimmed
        saveMeta()
    }

    @discardableResult
    func removeContact(_ contact: Contact) -> Bool {
        guard isLoaded else { return false }
        return withCaughtUpHistory { forgetContact(contact) }
    }

    private func forgetContact(_ contact: Contact) -> Bool {
        let erased: Bool = withStoreLock {
            do {
                try withConflictRetry {
                    if !neededByGroups(contact.fingerprint) { try store.removeSessionAndIdentity(forName: contact.fingerprint) }
                }
                rebuildStore()
                return true
            } catch {
                rebuildStore()
                return false
            }
        }
        guard erased else { return false }
        let dropped = messages[contact.fingerprint] ?? []
        contacts.removeAll { $0.fingerprint == contact.fingerprint }
        messages[contact.fingerprint] = nil
        meta.autoDelete?.removeValue(forKey: contact.fingerprint)
        autoDelete = meta.autoDelete ?? [:]
        meta.pinned?.removeAll { $0 == contact.fingerprint }
        if meta.pinned?.isEmpty == true { meta.pinned = nil }
        pinned = Set(meta.pinned ?? [])
        meta.verified?.removeAll { $0 == contact.fingerprint }
        if meta.verified?.isEmpty == true { meta.verified = nil }
        verified = Set(meta.verified ?? [])
        meta.purgeDecryptCache(fingerprint: contact.fingerprint)
        saveMeta()
        dropFiles(dropped)
        KeyboardSelection.forgetContact(contact.fingerprint, profileID: currentID)
        OwnCipherMarker.clear()
        DecryptPurgeMarker.bump()
        Clipboard.clearIfHolds(SignalService.texts(dropped))
        return true
    }

    private var lastMetaFingerprint: Data?
    private var lastMetaDigest: Data?

    private static let metaEncoder: JSONEncoder = {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return encoder
    }()

    func reloadCurrentFromDisk() {
        guard ensureLoaded() else { return }
        refreshGroups()
        withStoreLock {
            withMetaLock(metaStorageKey) { catchUpHistory() }
            guard let enc = SharedStore.read(metaStorageKey) else { return }
            let fingerprint = Data(SHA256.hash(data: enc))
            guard fingerprint != lastMetaFingerprint else { return }
            guard let box = try? AES.GCM.SealedBox(combined: enc),
                  let dec = try? AES.GCM.open(box, using: cryptKey),
                  let m = try? JSONDecoder().decode(Meta.self, from: dec) else { return }
            lastMetaFingerprint = fingerprint
            lastMetaDigest = Data(SHA256.hash(data: dec))
            var inbox: [String: [ChatMessage]] = [:]
            if history != nil {
                for (contact, list) in m.messages {
                    let fresh = list.filter { !lastWrittenMessageIDs.contains($0.id) }
                    if !fresh.isEmpty { inbox[contact] = fresh }
                }
            }
            meta = m
            autoDelete = meta.autoDelete ?? [:]
            pinned = Set(m.pinned ?? [])
            verified = Set(m.verified ?? [])
            contacts = m.contacts
            if history != nil {
                if !inbox.isEmpty { messages = HistoryLog.merge(messages, inbox) }
            } else {
                messages = m.messages
            }
            lastWrittenMessageIDs = Set(m.messages.values.flatMap { $0.map(\.id) })
            lastWrittenCacheKeys = Set(m.decryptCache?.keys.map { $0 } ?? [])
            if history != nil && !m.messages.isEmpty { saveMeta() }
        }
        purgeExpiredMessages()
    }

    private func rebuildStore() {
        store = PersistentSignalStore(identity: identity, registrationId: meta.registrationId,
                                      storageKey: StoreKey.store(currentID), cryptKey: cryptKey)
    }

    private func reloadStoreFromDisk() {
        let storageKey = StoreKey.store(currentID)
        let onDisk = PersistentSignalStore.currentDiskDigest(storageKey: storageKey)
        if let store, store.matchesDisk(onDisk) {
            store.clearStaleConflict()
            return
        }
        store = PersistentSignalStore(identity: identity, registrationId: meta.registrationId, storageKey: storageKey, cryptKey: cryptKey)
    }

    private func withStoreLock<T>(_ body: () throws -> T) rethrows -> T {
        storeLock.lock()
        defer { storeLock.unlock() }
        return try body()
    }

    private func withConflictRetry<T>(_ body: () throws -> T) throws -> T {
        reloadStoreFromDisk()
        do { return try body() }
        catch where store.hadStaleConflict {
            reloadStoreFromDisk()
            return try body()
        }
    }

    struct SentMessage: Sendable {
        let cipher: String
        let hidden: Bool
    }

    func encrypt(_ text: String, to contact: Contact) async throws -> SentMessage {
        guard ensureLoaded() else { throw SignalServiceError.storageUnavailable }
        let cover = ChatStego.resolvedCover()
        let pad = PrivacyConfig.lengthPadding
        let sealed = try withStoreLock {
            try withConflictRetry {
                try store.batch {
                    try SignalWire.seal(text, toFingerprint: contact.fingerprint,
                                        myFingerprint: myFingerprint, store: store, pad: pad)
                }
            }
        }
        let language = cover.language
        let mode = cover.mode
        let produced = try await Task.detached(priority: .userInitiated) { () -> SignalWire.Cover in
            let cover = try SignalWire.cover(sealed, stego: language, mode: mode)
            OwnCipherMarker.mark(cover.text)
            return cover
        }.value
        TypingRollbackMarker.bump()
        append(ChatMessage(text: text, mine: true), to: contact.fingerprint)
        return SentMessage(cipher: produced.text, hidden: produced.hidden)
    }

    func decrypt(_ armored: String, from contact: Contact, refreshOnFailure: Bool = true,
                 probe: SignalWire.Probe? = nil) throws -> String {
        guard ensureLoaded() else { throw SignalServiceError.storageUnavailable }
        let probe = probe ?? SignalWire.Probe(armored)
        if let hit = cachedDecrypt(armored, stego: .some(probe.cacheStego)) {
            guard hit.contact.fingerprint == contact.fingerprint else {
                throw SignalServiceError.decryptedForOtherContact(hit.contact.displayName)
            }
            return hit.text
        }
        do {
            let result = try withStoreLock {
                try withConflictRetry {
                    try SignalWire.decrypt(probe.candidates, fromFingerprint: contact.fingerprint,
                                           myFingerprint: myFingerprint, store: store) {
                        meta.hasSeenIncoming(DecryptCacheKey.key(payload: $0))
                    }
                }
            }
            append(ChatMessage(text: result.text, mine: false), to: contact.fingerprint) { [self] in
                meta.rememberDecrypt(armored: armored, fingerprint: contact.fingerprint,
                                     text: result.text, stego: .some(probe.cacheStego))
                meta.rememberIncoming(DecryptCacheKey.key(payload: result.payload))
            }
            return result.text
        } catch {
            guard refreshOnFailure else { throw error }
            reloadCurrentFromDisk()
            if let hit = cachedDecrypt(armored, stego: .some(probe.cacheStego)) {
                guard hit.contact.fingerprint == contact.fingerprint else {
                    throw SignalServiceError.decryptedForOtherContact(hit.contact.displayName)
                }
                return hit.text
            }
            throw error
        }
    }

    func decryptFromAnyContact(_ armored: String, probe: SignalWire.Probe? = nil) -> (contact: Contact, text: String)? {
        guard ensureLoaded() else { return nil }
        let probe = probe ?? SignalWire.Probe(armored)
        if let hit = cachedDecrypt(armored, stego: .some(probe.cacheStego)) { return hit }
        guard !probe.candidates.isEmpty else { return nil }
        let people = contacts
        let found: (contact: Contact, result: SignalWire.Decrypted)? = withStoreLock {
            reloadStoreFromDisk()
            for contact in people {
                do {
                    let result = try SignalWire.decrypt(probe.candidates, fromFingerprint: contact.fingerprint,
                                                        myFingerprint: myFingerprint, store: store) {
                        meta.hasSeenIncoming(DecryptCacheKey.key(payload: $0))
                    }
                    return (contact, result)
                } catch {
                    if store.hadStaleConflict || store.needsReload { reloadStoreFromDisk() }
                }
            }
            return nil
        }
        guard let found else { return nil }
        append(ChatMessage(text: found.result.text, mine: false), to: found.contact.fingerprint) { [self] in
            meta.rememberDecrypt(armored: armored, fingerprint: found.contact.fingerprint,
                                 text: found.result.text, stego: .some(probe.cacheStego))
            meta.rememberIncoming(DecryptCacheKey.key(payload: found.result.payload))
        }
        return (found.contact, found.result.text)
    }

    func cachedDecrypt(_ armored: String, stego: Data?? = nil) -> (contact: Contact, text: String)? {
        guard isLoaded, let hit = meta?.cachedDecrypt(for: armored, stego: stego) else { return nil }
        if ChatID.groupOf(hit.fingerprint) != nil {
            return (Contact(fingerprint: hit.fingerprint,
                            displayName: title(of: hit.fingerprint, sender: hit.sender, mine: hit.mine == true)), hit.text)
        }
        let contact = contacts.first { $0.fingerprint == hit.fingerprint }
            ?? Contact(fingerprint: hit.fingerprint, displayName: String(hit.fingerprint.prefix(8)))
        return (contact, hit.text)
    }

    private func append(_ message: ChatMessage, to fingerprint: String,
                        remember: (() -> Void)? = nil) {
        // The keyboard writes the same history from its own process.
        withMetaLock(StoreKey.meta(currentID)) {
            reloadCurrentFromDisk()
            remember?()
            var stamped = message
            stamped.expiresAfter = meta.expiry(for: fingerprint)
            messages[fingerprint, default: []].append(stamped)
            if !purgeExpiredMessages() { saveMeta() }
        }
    }

    struct OpenedFile: Identifiable, Sendable {
        let profileID: UUID
        let chat: String
        let title: String
        let message: ChatMessage
        let file: FileRef

        var id: UUID { message.id }
    }

    private func findFile(_ chat: String, _ id: String) -> ChatMessage? {
        messages[chat]?.first { $0.file?.id == id }
    }

    private func addFile(_ file: FileRef, to chat: String, incoming: String? = nil, sender: String? = nil) throws -> ChatMessage {
        try withMetaLock(StoreKey.meta(currentID)) {
            catchUpHistory()
            if let known = findFile(chat, file.id) { return known }
            let seen = meta.seenIncoming
            let message = ChatMessage(text: "", mine: incoming == nil,
                                      expiresAfter: incoming == nil ? meta.expiry(for: chat) : nil, file: file, sender: sender)
            if let incoming { meta.rememberIncoming(incoming) }
            messages[chat, default: []].append(message)
            guard commitMeta() else {
                messages[chat]?.removeAll { $0.id == message.id }
                if messages[chat]?.isEmpty == true { messages[chat] = nil }
                meta.seenIncoming = seen
                throw SignalServiceError.storageUnavailable
            }
            return message
        }
    }

    private func fileTarget(_ profileID: UUID, _ chat: String) throws -> String {
        guard ensureLoaded() else { throw SignalServiceError.storageUnavailable }
        guard currentID == profileID else { throw FileError.unavailable }
        if ChatID.groupOf(chat) != nil {
            guard canWrite(chat) else { throw GroupError.notMember }
        } else {
            guard contacts.contains(where: { $0.fingerprint == chat }) else { throw FileError.unavailable }
        }
        return title(of: chat, mine: true)
    }

    private func sealFile(_ pointer: FilePointer, to chat: String, write: (Data) throws -> Void) throws {
        guard let group = ChatID.groupOf(chat) else {
            try withStoreLock {
                try withConflictRetry {
                    try store.batch {
                        try write(SignalWire.sealFile(pointer, toFingerprint: chat, myFingerprint: myFingerprint, store: store))
                    }
                }
            }
            return
        }
        let me = try readyGroups()
        try withStoreLock {
            reloadStoreFromDisk()
            maintainGroups()
            let now = GroupWire.nowMillis()
            try withConflictRetry {
                try store.batch { try write(GroupWire.sealFile(store, me: me, id: group, pointer: pointer, now: now)) }
            }
        }
    }

    func sendFile(_ pointer: FilePointer, profileID: UUID, fingerprint chat: String,
                  write: (Data) throws -> Void, commit: () throws -> Void) throws -> OpenedFile {
        let title = try fileTarget(profileID, chat)
        try sealFile(pointer, to: chat, write: write)
        try commit()
        let file = FileRef(pointer)
        let message = try addFile(file, to: chat)
        purgeExpiredMessages()
        return OpenedFile(profileID: profileID, chat: chat, title: title, message: message, file: file)
    }

    func resendFile(_ file: FileRef, profileID: UUID, fingerprint chat: String, write: (Data) throws -> Void) throws {
        _ = try fileTarget(profileID, chat)
        try sealFile(file.pointer(), to: chat, write: write)
    }

    func openFile(_ header: Data) throws -> OpenedFile {
        guard ensureLoaded() else { throw SignalServiceError.storageUnavailable }
        reloadCurrentFromDisk()
        for contact in contacts {
            let fingerprint = contact.fingerprint
            guard let match = try? SignalWire.matchFile(header, peerFingerprint: fingerprint,
                                                        myFingerprint: myFingerprint, store: store) else { continue }
            guard case .found(let found) = match.opened else { throw CipherError.unsupportedFormat }
            if let known = findFile(fingerprint, SignalFormat.hex(found.id)), let file = known.file {
                return OpenedFile(profileID: currentID, chat: fingerprint, title: contact.displayName, message: known, file: file)
            }
            let mark = DecryptCacheKey.key(payload: found.message)
            if match.mine || meta.hasSeenIncoming(mark) { throw FileError.forgotten }
            let id = SignalFormat.hex(found.id)
            receiving.insert(id)
            let message: ChatMessage
            do {
                message = try withStoreLock {
                    try withConflictRetry {
                        try SignalWire.openFile(found, fromFingerprint: fingerprint, myFingerprint: myFingerprint, store: store) {
                            try addFile(FileRef($0), to: fingerprint, incoming: mark)
                        }
                    }
                }
            } catch {
                receiving.remove(id)
                throw error
            }
            guard let file = message.file else { throw FileError.unavailable }
            purgeExpiredMessages()
            return OpenedFile(profileID: currentID, chat: fingerprint, title: contact.displayName, message: message, file: file)
        }
        return try openGroupFile(header)
    }

    private func openGroupFile(_ header: Data) throws -> OpenedFile {
        let me = try readyGroups()
        let match: GroupWire.FileMatch = try withStoreLock {
            reloadStoreFromDisk()
            maintainGroups()
            guard let match = try GroupWire.matchFile(store, header: header, now: GroupWire.nowMillis()) else {
                throw FileError.notForUs
            }
            return match
        }
        let chat = ChatID.group(match.group)
        let id = SignalFormat.hex(match.id)
        if let known = findFile(chat, id), let file = known.file {
            return OpenedFile(profileID: currentID, chat: chat, title: title(of: chat, sender: known.sender, mine: known.mine),
                              message: known, file: file)
        }
        let mark = DecryptCacheKey.key(payload: match.message)
        if match.sender == myFingerprint || meta.hasSeenIncoming(mark) { throw FileError.forgotten }
        receiving.insert(id)
        let message: ChatMessage
        do {
            message = try withStoreLock {
                try withConflictRetry {
                    try GroupWire.openFile(store, me: me, match: match) {
                        try addFile(FileRef($0), to: chat, incoming: mark, sender: match.sender)
                    }
                }
            }
        } catch {
            receiving.remove(id)
            throw error
        }
        guard let file = message.file else { throw FileError.unavailable }
        purgeExpiredMessages()
        publishGroups()
        return OpenedFile(profileID: currentID, chat: chat, title: title(of: chat, sender: match.sender), message: message,
                          file: file)
    }

    func settleFile(_ opened: OpenedFile) {
        guard receiving.remove(opened.file.id) != nil, isLoaded, currentID == opened.profileID else { return }
        withCaughtUpHistory {
            if startTimers({ message, _ in message.id == opened.message.id }) { saveMeta() }
        }
    }

    private func startTimers(_ due: (ChatMessage, FileRef) -> Bool) -> Bool {
        let now = Date()
        var changed = false
        for (fingerprint, list) in messages {
            guard let seconds = meta.expiry(for: fingerprint) else { continue }
            var updated = list
            var touched = false
            for index in updated.indices {
                let message = updated[index]
                guard !message.mine, message.expiresAfter == nil, let file = message.file, due(message, file) else { continue }
                updated[index].expiresAfter = seconds + max(0, now.timeIntervalSince(message.date))
                touched = true
            }
            if touched {
                messages[fingerprint] = updated
                changed = true
            }
        }
        return changed
    }

    func knowsFile(_ header: Data) -> Bool {
        guard ensureLoaded() else { return false }
        if contacts.contains(where: {
            (try? SignalWire.matchFile(header, peerFingerprint: $0.fingerprint, myFingerprint: myFingerprint, store: store)) != nil
        }) { return true }
        return withStoreLock {
            reloadStoreFromDisk()
            return GroupWire.knowsFile(store, header: header, now: GroupWire.nowMillis())
        }
    }

    func hasFile(_ id: String, profileID: UUID, fingerprint chat: String) -> Bool {
        currentID == profileID && findFile(chat, id) != nil
    }

    func autoDeleteInterval(for fingerprint: String) -> TimeInterval? {
        guard let s = autoDelete[fingerprint], s > 0 else { return nil }
        return s
    }

    func setPinned(_ value: Bool, for contact: Contact) {
        setPinned(value, chat: contact.fingerprint)
    }

    func setPinned(_ value: Bool, chat: String) {
        guard isLoaded, meta != nil else { return }
        var list = meta.pinned ?? []
        if value {
            guard !list.contains(chat) else { return }
            list.append(chat)
        } else {
            let before = list.count
            list.removeAll { $0 == chat }
            guard list.count != before else { return }
        }
        meta.pinned = list.isEmpty ? nil : list
        pinned = Set(list)
        saveMeta()
    }

    func setVerified(_ value: Bool, for contact: Contact) {
        guard isLoaded, meta != nil, contacts.contains(where: { $0.fingerprint == contact.fingerprint }) else { return }
        var list = meta.verified ?? []
        if value {
            guard !list.contains(contact.fingerprint) else { return }
            list.append(contact.fingerprint)
        } else {
            let before = list.count
            list.removeAll { $0 == contact.fingerprint }
            guard list.count != before else { return }
        }
        meta.verified = list.isEmpty ? nil : list
        verified = Set(list)
        saveMeta()
    }

    func setAutoDelete(_ seconds: TimeInterval?, for contact: Contact) {
        setAutoDelete(seconds, chat: contact.fingerprint)
    }

    func setAutoDelete(_ seconds: TimeInterval?, chat: String) {
        guard isLoaded else { return }
        var map = meta.autoDelete ?? [:]
        if let seconds, seconds > 0 { map[chat] = seconds } else { map.removeValue(forKey: chat) }
        meta.autoDelete = map
        autoDelete = map
        purgeExpiredMessages()
        saveMeta()
    }

    @discardableResult
    func purgeExpiredMessages() -> Bool {
        guard isLoaded, meta != nil else { return false }
        let profile = currentID
        let stalled = startTimers { _, file in !receiving.contains(file.id) && !FileVault.has(profile, file.id) }
        let before = messages
        meta.messages = before
        guard meta.purgeExpired() else {
            if stalled { saveMeta() }
            return stalled
        }
        messages = meta.messages
        saveMeta()
        DecryptPurgeMarker.bump()
        let gone = SignalService.vanished(from: before, to: messages)
        dropFiles(gone)
        Clipboard.clearIfHolds(SignalService.texts(gone))
        return true
    }

    private static func vanished(from before: [String: [ChatMessage]],
                                 to after: [String: [ChatMessage]]) -> [ChatMessage] {
        var gone: [ChatMessage] = []
        for (fingerprint, list) in before {
            let kept = Set((after[fingerprint] ?? []).map(\.id))
            for message in list where !kept.contains(message.id) { gone.append(message) }
        }
        return gone
    }

    private func withCaughtUpHistory<T>(_ body: () -> T) -> T {
        withMetaLock(StoreKey.meta(currentID)) {
            catchUpHistory()
            return body()
        }
    }

    func deleteMessage(_ message: ChatMessage, from contact: Contact) {
        deleteMessage(message, chat: contact.fingerprint)
    }

    func deleteMessage(_ message: ChatMessage, chat: String) {
        guard isLoaded else { return }
        withCaughtUpHistory {
            guard var list = messages[chat] else { return }
            let before = list.count
            list.removeAll { $0.id == message.id }
            guard list.count != before else { return }
            messages[chat] = list.isEmpty ? nil : list
            if message.file == nil { meta.purgeDecrypted(fingerprint: chat, text: message.text) }
            saveMeta()
            dropFiles([message])
            DecryptPurgeMarker.bump()
            Clipboard.clearIfHolds(SignalService.texts([message]))
        }
    }

    func clearChat(_ contact: Contact) {
        clearChat(chat: contact.fingerprint)
    }

    func clearChat(chat: String) {
        guard isLoaded else { return }
        withCaughtUpHistory {
            let erased = messages[chat] ?? []
            messages[chat] = nil
            meta.purgeDecryptCache(fingerprint: chat)
            saveMeta()
            dropFiles(erased)
            DecryptPurgeMarker.bump()
            Clipboard.clearIfHolds(SignalService.texts(erased))
        }
    }

    func wipeAllChats() {
        guard isLoaded else { return }
        withCaughtUpHistory {
            let erased = messages.values.flatMap { $0 }
            messages = [:]
            meta.purgeDecryptCache()
            saveMeta()
            dropFiles(erased)
            OwnCipherMarker.clear()
            DecryptPurgeMarker.bump()
            Clipboard.clearIfHolds(SignalService.texts(erased))
        }
    }

    @discardableResult
    func wipeContactsAndChats() -> Bool {
        guard isLoaded else { return false }
        return withCaughtUpHistory { withStoreLock {
            do {
                try withConflictRetry { try store.removeAllSessionsAndPeerIdentities() }
            } catch {
                rebuildStore()
                return false
            }
            rebuildStore()
            publishGroups()
            OwnCipherMarker.clear()
            let dropped = messages.values.flatMap { $0 }
            contacts = []
            messages = [:]
            meta.autoDelete = nil
            autoDelete = [:]
            meta.pinned = nil
            pinned = []
            meta.verified = nil
            verified = []
            meta.purgeDecryptCache()
            saveMeta()
            dropFiles(dropped)
            KeyboardSelection.forgetContact(profileID: currentID)
            DecryptPurgeMarker.bump()
            Clipboard.clearIfHolds(SignalService.texts(dropped))
            return true
        } }
    }

    enum Opened {
        case text(chat: String, title: String, text: String, mine: Bool, sender: String?)
        case event(chat: String, title: String)

        var chat: String {
            switch self {
            case .text(let chat, _, _, _, _), .event(let chat, _): return chat
            }
        }
    }

    struct CreatedGroup {
        let id: String
        let invite: String
    }

    nonisolated static func isGroupInvite(_ text: String) -> Bool { GroupFormat.decodeInvite(text) != nil }

    nonisolated static func groupInvite(scanned: Data) -> String? {
        GroupFormat.decodeInviteQR(scanned).flatMap { try? GroupFormat.encodeInvite(code: $0.code, bundle: $0.bundle) }
    }

    nonisolated static func groupInviteQR(_ text: String) -> Data? { GroupFormat.inviteQR(text) }

    private func memberName(_ group: GroupView?, _ fingerprint: String) -> String {
        GroupWire.memberLabel(fingerprint, contacts: contacts, names: group?.names ?? [:])
    }

    func title(of chat: String, sender: String? = nil, mine: Bool = false) -> String {
        guard let id = ChatID.groupOf(chat) else {
            return contacts.first { $0.fingerprint == chat }?.displayName ?? String(chat.prefix(8))
        }
        let group = groups.first { $0.id == id }
        let name = group?.name ?? ""
        guard let sender, !mine else { return name }
        return "\(memberName(group, sender)) \u{00B7} \(name)"
    }

    func canWrite(_ chat: String) -> Bool {
        guard let id = ChatID.groupOf(chat) else { return contacts.contains { $0.fingerprint == chat } }
        return groups.first { $0.id == id }.map { $0.active && $0.members.contains { $0.me } } ?? false
    }

    private func publishGroups() {
        guard let store else {
            if !groups.isEmpty { groups = [] }
            if !pendingJoins.isEmpty { pendingJoins = [] }
            return
        }
        let today = GroupFormat.dayOf(GroupWire.nowMillis())
        let me = myFingerprint
        let published: [GroupView] = store.groupRecords().compactMap { record in
            guard let state = GroupWire.currentState(record) else { return nil }
            let owner = GroupWire.fingerprintOf(state.owner)
            let isOwner = owner == me
            var names = record.names
            names[me] = record.myName
            return GroupView(
                id: record.id, name: GroupFormat.cleanName(state.name), owner: owner, isOwner: isOwner,
                status: record.status,
                members: state.members.map { key in
                    let fingerprint = GroupWire.fingerprintOf(key)
                    return GroupMemberView(fingerprint: fingerprint, me: fingerprint == me, owner: fingerprint == owner)
                },
                names: names, requests: record.requests, removals: record.removals, departures: record.departures,
                updatePending: isOwner && record.status == GroupRecord.active && GroupWire.pending(record),
                canResend: isOwner && !record.updates.isEmpty,
                keysAgeDays: today - state.startDay)
        }.sorted { $0.name.lowercased() < $1.name.lowercased() }
        if published != groups { groups = published }
        let joins = store.pendingJoins().map { PendingJoinView(owner: $0.owner, code: $0.code, at: $0.at) }
        if joins != pendingJoins { pendingJoins = joins }
    }

    private func refreshGroups() {
        withStoreLock {
            reloadStoreFromDisk()
            publishGroups()
        }
    }

    private func maintainGroups() {
        guard let groupMe else { return }
        let now = GroupWire.nowMillis()
        let today = GroupFormat.dayOf(now)
        guard today != maintainedDay else { return }
        if (try? withConflictRetry({ try store.batch { try GroupWire.maintain(store, me: groupMe, now: now) } })) != nil {
            maintainedDay = today
        }
        publishGroups()
    }

    private func neededByGroups(_ fingerprint: String, except: String? = nil) -> Bool {
        guard let store else { return false }
        if store.pendingJoins().contains(where: { $0.owner == fingerprint }) { return true }
        return store.groupRecords().contains { record in
            guard record.id != except, record.status != GroupRecord.left,
                  let state = GroupWire.currentState(record) else { return false }
            let owner = GroupWire.fingerprintOf(state.owner)
            return owner == fingerprint || (owner == myFingerprint
                && (state.members.contains { GroupWire.fingerprintOf($0) == fingerprint }
                    || record.requests.contains { $0.fingerprint == fingerprint }))
        }
    }

    private func peerFingerprints() -> [String] {
        var out: [String] = []
        var seen = Set<String>()
        func add(_ fingerprint: String) {
            if fingerprint != myFingerprint, seen.insert(fingerprint).inserted { out.append(fingerprint) }
        }
        contacts.forEach { add($0.fingerprint) }
        for record in store.groupRecords() {
            guard let state = GroupWire.currentState(record) else { continue }
            let owner = GroupWire.fingerprintOf(state.owner)
            if owner == myFingerprint {
                state.members.forEach { add(GroupWire.fingerprintOf($0)) }
                record.requests.forEach { add($0.fingerprint) }
            } else {
                add(owner)
            }
        }
        store.pendingJoins().forEach { add($0.owner) }
        return out
    }

    private func slotOwners() -> [String] {
        var out: [String] = []
        var seen = Set<String>()
        func add(_ fingerprint: String) {
            if fingerprint != myFingerprint, seen.insert(fingerprint).inserted { out.append(fingerprint) }
        }
        store.pendingJoins().forEach { add($0.owner) }
        for record in store.groupRecords() where record.status != GroupRecord.left {
            if let state = GroupWire.currentState(record) { add(GroupWire.fingerprintOf(state.owner)) }
        }
        return out
    }

    private func groupBundle() -> Data {
        BundlePayload(registrationId: meta.registrationId, deviceId: 1,
                      identityKey: identity.identityKey.serialize(),
                      signedPreKeyId: meta.signedPreKeyId, signedPreKey: meta.signedPreKeyPub,
                      signedPreKeySignature: meta.signedPreKeySig,
                      kyberPreKeyId: meta.kyberPreKeyId, kyberPreKey: meta.kyberPreKeyPub,
                      kyberPreKeySignature: meta.kyberPreKeySig,
                      oneTimePreKeyId: nil, oneTimePreKey: nil).encoded
    }

    private func readyGroups() throws -> GroupWire.Me {
        guard ensureLoaded(), let groupMe else { throw SignalServiceError.storageUnavailable }
        return groupMe
    }

    private func changeGroups<T>(_ body: (GroupWire.Me) throws -> T) throws -> T {
        let me = try readyGroups()
        let result = try withStoreLock {
            try withConflictRetry { try store.batch { try body(me) } }
        }
        publishGroups()
        return result
    }

    private func addEvents(_ chat: String, _ events: [String]) {
        guard !events.isEmpty else { return }
        withMetaLock(StoreKey.meta(currentID)) {
            reloadCurrentFromDisk()
            let expiry = meta.expiry(for: chat)
            messages[chat, default: []].append(contentsOf: events.map {
                ChatMessage(text: "", mine: false, expiresAfter: expiry, event: $0)
            })
            if !purgeExpiredMessages() { saveMeta() }
        }
    }

    func open(_ armored: String, probe: SignalWire.Probe? = nil) throws -> Opened {
        guard ensureLoaded() else { throw SignalServiceError.storageUnavailable }
        let probe = probe ?? SignalWire.Probe(armored)
        if let hit = meta.cachedDecrypt(for: armored, stego: .some(probe.cacheStego)) {
            let mine = hit.mine == true
            return .text(chat: hit.fingerprint, title: title(of: hit.fingerprint, sender: hit.sender, mine: mine),
                         text: hit.text, mine: mine, sender: hit.sender)
        }
        if let found = decryptFromAnyContact(armored, probe: probe) {
            return .text(chat: found.contact.fingerprint, title: found.contact.displayName, text: found.text,
                         mine: false, sender: nil)
        }
        return try openGroupMessage(armored, probe: probe)
    }

    func openGroupMessage(_ armored: String, probe: SignalWire.Probe? = nil) throws -> Opened {
        let me = try readyGroups()
        let probe = probe ?? SignalWire.Probe(armored)
        guard !probe.candidates.isEmpty else { throw CipherError.notAKryptosMessage }
        let opened: (outcome: GroupWire.Outcome, raw: Data) = try withStoreLock {
            reloadStoreFromDisk()
            maintainGroups()
            let now = GroupWire.nowMillis()
            let peers = peerFingerprints()
            let owners = slotOwners()
            let mine = myFingerprint
            var secrets: [String: Data?] = [:]
            let secret: (String) -> Data? = { [self] fingerprint in
                if let known = secrets[fingerprint] { return known }
                let value = try? SignalWire.pairSecret(store: store, myFingerprint: mine, peerFingerprint: fingerprint)
                secrets[fingerprint] = value
                return value
            }
            var failure: Error?
            var unsupported = false
            for raw in probe.candidates where !meta.hasSeenIncoming(DecryptCacheKey.key(payload: raw)) {
                do {
                    let outcome = try withConflictRetry {
                        try GroupWire.open(raw, me: me, peers: peers, owners: owners, secret: secret, now: now,
                                           store: store, reload: { [self] in
                                               reloadStoreFromDisk()
                                               return store
                                           })
                    }
                    if let outcome { return (outcome, raw) }
                } catch CipherError.unsupportedFormat {
                    unsupported = true
                } catch {
                    if failure == nil { failure = error }
                }
            }
            if let failure { throw failure }
            throw unsupported ? CipherError.unsupportedFormat : CipherError.notAKryptosMessage
        }
        return applied(opened.outcome, armored: armored, raw: opened.raw, probe: probe)
    }

    private func applied(_ outcome: GroupWire.Outcome, armored: String, raw: Data, probe: SignalWire.Probe) -> Opened {
        let chat = ChatID.group(outcome.group)
        switch outcome {
        case .text(_, let sender, _, let text, let change):
            publishGroups()
            if let change { addEvents(chat, GroupEvents.of(change)) }
            append(ChatMessage(text: text, mine: false, sender: sender), to: chat) { [self] in
                meta.rememberDecrypt(armored: armored, fingerprint: chat, text: text, stego: .some(probe.cacheStego),
                                     sender: sender)
                meta.rememberIncoming(DecryptCacheKey.key(payload: raw))
            }
            return .text(chat: chat, title: title(of: chat, sender: sender), text: text, mine: false, sender: sender)
        case .epoch(let change):
            addEvents(chat, GroupEvents.of(change))
        case .left(_, let fingerprint, let fresh):
            if fresh { addEvents(chat, [GroupEvents.left + fingerprint]) }
        case .request:
            break
        }
        publishGroups()
        return .event(chat: chat, title: title(of: chat))
    }

    func createGroup(name: String, myName: String, invitees: [String]) throws -> CreatedGroup {
        let now = GroupWire.nowMillis()
        let created = try changeGroups { me in
            let record = try GroupWire.create(store, me: me, name: name, myName: myName, now: now)
            return CreatedGroup(id: record.id, invite: try GroupWire.invite(store, me: me, id: record.id, approved: invitees,
                                                                            bundle: groupBundle(), now: now))
        }
        addEvents(ChatID.group(created.id), [GroupEvents.created])
        return created
    }

    func groupInvite(_ id: String, invitees: [String]) throws -> String {
        try changeGroups { me in
            try GroupWire.invite(store, me: me, id: id, approved: invitees, bundle: groupBundle(),
                                 now: GroupWire.nowMillis())
        }
    }

    func joinGroup(_ text: String, ownerName: String, myName: String) throws -> String {
        let me = try readyGroups()
        guard let invite = GroupFormat.decodeInvite(text), let bundle = try? BundlePayload(encoded: invite.bundle) else {
            throw SignalServiceError.badKeyString
        }
        let owner = SignalFormat.hex(bundle.identityKey)
        guard owner != myFingerprint else { throw GroupError.ownInvite }
        let ownerAddress = try ProtocolAddress(name: owner, deviceId: 1)
        try PeerSessions.verify(bundle, peer: ownerAddress, me: me.address, identity: identity)
        let now = GroupWire.nowMillis()
        let raw = try changeGroups { me in
            let usable = ((try? store.loadSession(for: ownerAddress, context: ctx)) ?? nil)?.hasCurrentState(now: Date()) == true
            if !usable { try PeerSessions.accept(bundle.encoded, peer: ownerAddress, spent: false, store: store) }
            return try GroupWire.join(store, me: me, invite: invite, owner: owner, myName: myName, now: now)
        }
        if !contacts.contains(where: { $0.fingerprint == owner }) {
            let name = GroupFormat.cleanName(ownerName)
            contacts.append(Contact(fingerprint: owner, displayName: name.isEmpty ? String(owner.prefix(8)) : name))
            saveMeta()
        }
        return WireFormat.token(raw)
    }

    func cancelJoin(owner: String, code: String) throws {
        try changeGroups { _ in try GroupWire.cancelJoin(store, owner: owner, code: code) }
    }

    func answerJoin(_ id: String, fingerprint: String, approved: Bool) throws {
        let discard = !approved && !contacts.contains { $0.fingerprint == fingerprint }
            && !neededByGroups(fingerprint, except: id)
        try changeGroups { me in
            try GroupWire.approve(store, me: me, id: id, fingerprint: fingerprint, approved: approved)
            if discard { try store.removeSessionAndIdentity(forName: fingerprint) }
        }
    }

    func setGroupRemoval(_ id: String, fingerprint: String, removed: Bool) throws {
        try changeGroups { me in try GroupWire.markRemoval(store, me: me, id: id, fingerprint: fingerprint, removed: removed) }
    }

    func renameGroup(_ id: String, to name: String) throws {
        try changeGroups { me in try GroupWire.plan(store, me: me, id: id, rename: name) }
    }

    func refreshGroupKeys(_ id: String) throws {
        try changeGroups { me in try GroupWire.plan(store, me: me, id: id, rekey: true) }
    }

    func closeGroup(_ id: String) throws {
        try changeGroups { me in try GroupWire.plan(store, me: me, id: id, closing: true) }
    }

    func sendGroupUpdate(_ id: String) throws -> [String] {
        let me = try readyGroups()
        let update: GroupWire.Update = try withStoreLock {
            try withConflictRetry {
                guard let record = store.groupRecord(id) else { throw GroupError.notMember }
                let update = try GroupWire.update(store, me: me, id: id, now: GroupWire.nowMillis())
                adopt(record.requests, update.change)
                return update
            }
        }
        publishGroups()
        addEvents(ChatID.group(id), GroupEvents.of(update.change))
        return update.tokens.map(WireFormat.token)
    }

    private func adopt(_ requests: [GroupRequest], _ change: GroupWire.Change) {
        let added = GroupWire.adopted(requests, change, contacts: contacts)
        guard !added.isEmpty else { return }
        contacts.append(contentsOf: added)
        saveMeta()
    }

    func groupUpdateTokens(_ id: String) -> [String] {
        guard isLoaded else { return [] }
        return withStoreLock {
            reloadStoreFromDisk()
            return store.groupRecord(id)?.updates ?? []
        }
    }

    private func groupSealed(_ sealing: GroupWire.Sealing, pad: Bool) -> SignalWire.Sealed {
        SignalWire.Sealed(ciphertext: sealing.body, type: WireFormat.groupType, deflate: false, pad: pad, secret: sealing.mask,
                          prefix: sealing.prefix)
    }

    func leaveGroup(_ id: String) async throws -> String? {
        let cover = ChatStego.resolvedCover()
        let pad = PrivacyConfig.lengthPadding
        let now = GroupWire.nowMillis()
        let sealed = try changeGroups { me -> SignalWire.Sealed? in
            let sealing = try GroupWire.leave(store, me: me, id: id, now: now)
            try GroupWire.maintain(store, me: me, now: now)
            return sealing.map { groupSealed($0, pad: pad) }
        }
        var armored: String?
        if let sealed {
            let language = cover.language
            let mode = cover.mode
            armored = try await Task.detached(priority: .userInitiated) { () -> String in
                let produced = try SignalWire.cover(sealed, stego: language, mode: mode).text
                OwnCipherMarker.mark(produced)
                return produced
            }.value
        }
        addEvents(ChatID.group(id), [GroupEvents.left + myFingerprint])
        return armored
    }

    func deleteGroup(_ id: String) throws {
        let chat = ChatID.group(id)
        let others: [String] = withStoreLock {
            reloadStoreFromDisk()
            guard let record = store.groupRecord(id) else { return [] }
            let members = GroupWire.currentState(record)?.members.map(GroupWire.fingerprintOf) ?? []
            var unique: [String] = []
            for fingerprint in members + record.requests.map(\.fingerprint) where !unique.contains(fingerprint) {
                unique.append(fingerprint)
            }
            return unique
        }
        let now = GroupWire.nowMillis()
        try changeGroups { me in
            try GroupWire.forget(store, me: me, id: id)
            try GroupWire.maintain(store, me: me, now: now)
            for fingerprint in others where fingerprint != myFingerprint
                && !contacts.contains(where: { $0.fingerprint == fingerprint }) && !neededByGroups(fingerprint) {
                try store.removeSessionAndIdentity(forName: fingerprint)
            }
        }
        withCaughtUpHistory {
            let erased = messages[chat] ?? []
            messages[chat] = nil
            meta.autoDelete?.removeValue(forKey: chat)
            autoDelete = meta.autoDelete ?? [:]
            meta.pinned?.removeAll { $0 == chat }
            if meta.pinned?.isEmpty == true { meta.pinned = nil }
            pinned = Set(meta.pinned ?? [])
            meta.purgeDecryptCache(fingerprint: chat)
            saveMeta()
            dropFiles(erased)
            KeyboardSelection.forgetContact(chat, profileID: currentID)
            OwnCipherMarker.clear()
            DecryptPurgeMarker.bump()
            Clipboard.clearIfHolds(SignalService.texts(erased))
        }
    }

    func encryptGroup(_ text: String, id: String) async throws -> SentMessage {
        let me = try readyGroups()
        guard text.utf8.count <= SignalWire.maxMessageBytes else { throw CipherError.invalidInput }
        let cover = ChatStego.resolvedCover()
        let pad = PrivacyConfig.lengthPadding
        let body = Deflate.body(text)
        let language = cover.language
        let mode = cover.mode
        let sent: (value: (sealed: SignalWire.Sealed, cover: SignalWire.Cover?), update: GroupWire.Update?) = try withStoreLock {
            reloadStoreFromDisk()
            maintainGroups()
            let now = GroupWire.nowMillis()
            return try withConflictRetry {
                let requests = store.groupRecord(id)?.requests ?? []
                let result = try GroupWire.send(
                    store, me: me, id: id, plain: body.bytes, deflate: body.deflated, now: now,
                    reload: { [self] in
                        reloadStoreFromDisk()
                        return store
                    },
                    armor: { sealing -> (sealed: SignalWire.Sealed, cover: SignalWire.Cover?) in
                        let sealed = groupSealed(sealing, pad: pad)
                        return (sealed, sealing.prefix.isEmpty ? nil : try SignalWire.cover(sealed, stego: language, mode: mode))
                    },
                    fits: { $0.cover.map { $0.text.utf16.count <= GroupFormat.maxTokenChars } ?? true })
                if let update = result.update { adopt(requests, update.change) }
                return result
            }
        }
        let chat = ChatID.group(id)
        if let update = sent.update {
            publishGroups()
            addEvents(chat, GroupEvents.of(update.change))
        }
        let produced: SignalWire.Cover
        if let ready = sent.value.cover {
            OwnCipherMarker.mark(ready.text)
            produced = ready
        } else {
            let sealed = sent.value.sealed
            produced = try await Task.detached(priority: .userInitiated) { () -> SignalWire.Cover in
                let cover = try SignalWire.cover(sealed, stego: language, mode: mode)
                OwnCipherMarker.mark(cover.text)
                return cover
            }.value
        }
        TypingRollbackMarker.bump()
        append(ChatMessage(text: text, mine: true), to: chat) { [self] in
            meta.rememberDecrypt(armored: produced.text, fingerprint: chat, text: text, mine: true)
        }
        return SentMessage(cipher: produced.text, hidden: produced.hidden)
    }
}
