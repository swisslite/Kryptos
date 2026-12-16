import Foundation
import CryptoKit
import LibSignalClient
import CipherCore

enum SignalPaths {
    static func meta(_ id: UUID) -> URL { AppGroup.container.appendingPathComponent("signal-meta-\(id.uuidString).enc") }
    static func store(_ id: UUID) -> URL { AppGroup.container.appendingPathComponent("signal-store-\(id.uuidString).enc") }
    static func lock(_ id: UUID) -> URL { AppGroup.container.appendingPathComponent("signal-store-\(id.uuidString).lock") }

    static func legacyFileKey(_ id: UUID) -> URL { AppGroup.container.appendingPathComponent("signal-filekey-\(id.uuidString).bin") }
    static func legacyIdentity(_ id: UUID) -> URL { AppGroup.container.appendingPathComponent("signal-identity-\(id.uuidString).enc") }

    static func purgeLegacyMirror(_ id: UUID) {
        for url in [legacyFileKey(id), legacyIdentity(id)] { try? FileManager.default.removeItem(at: url) }
    }
}

enum KeyboardSelection {
    private static let profileKey = "kb.profile"
    private static func contactKey(_ id: UUID) -> String { "kb.contact.\(id.uuidString)" }

    static func profileID() -> UUID? {
        guard let d = SharedStore.read(profileKey), let s = String(data: d, encoding: .utf8) else { return nil }
        return UUID(uuidString: s)
    }

    static func rememberProfile(_ id: UUID) {
        SharedStore.write(profileKey, Data(id.uuidString.utf8))
    }

    static func forgetProfile(_ id: UUID) {
        guard profileID() == id else { return }
        SharedStore.delete(profileKey)
    }

    static func contactFingerprint(profileID: UUID) -> String? {
        guard let d = SharedStore.read(contactKey(profileID)) else { return nil }
        return String(data: d, encoding: .utf8)
    }

    static func rememberContact(_ fingerprint: String, profileID: UUID) {
        SharedStore.write(contactKey(profileID), Data(fingerprint.utf8))
    }

    static func forgetContact(profileID: UUID) {
        SharedStore.delete(contactKey(profileID))
    }

    static func forgetContact(_ fingerprint: String, profileID: UUID) {
        guard contactFingerprint(profileID: profileID) == fingerprint else { return }
        SharedStore.delete(contactKey(profileID))
    }
}

final class SharedSignalStore {
    struct Recipient: Identifiable, Equatable {
        let chat: String
        let name: String
        let group: Bool

        var id: String { chat }
    }

    enum Opened {
        case text(chat: String, title: String, text: String, mine: Bool)
        case event
    }

    private struct GroupSummary {
        let chat: String
        let name: String
        let active: Bool
        let names: [String: String]
    }

    let profile: Profile
    let myFingerprint: String
    let contacts: [Contact]

    private let identity: IdentityKeyPair
    private let registrationId: UInt32
    private let cryptKey: SymmetricKey
    private let storeKey: String
    private let metaKey: String
    private let lock = NSRecursiveLock()
    private var groupCache: [GroupSummary]?
    private var groupsMaintained = false
    private static let history = DispatchQueue(label: "kryptos.shared.history", qos: .userInitiated)

    static func index() -> ProfilesIndex? {
        guard let d = SharedStore.read("index") else { return nil }
        return try? JSONDecoder().decode(ProfilesIndex.self, from: d)
    }

    static func profiles() -> [Profile] { index()?.profiles ?? [] }

    convenience init?() {
        guard let idx = SharedSignalStore.index(),
              let p = idx.profiles.first(where: { $0.id == idx.currentID }) ?? idx.profiles.first else { return nil }
        self.init(profile: p)
    }

    init?(profile: Profile) {
        self.profile = profile
        let id = profile.id

        guard let kd = SharedStore.read("filekey.\(id.uuidString)"), kd.count == 32,
              let idData = SharedStore.read("identity.\(id.uuidString)"),
              let identity = try? IdentityKeyPair(bytes: idData) else { return nil }
        let key = SymmetricKey(data: kd)
        self.identity = identity
        self.cryptKey = key
        self.storeKey = "store.\(id.uuidString)"
        self.metaKey = "meta.\(id.uuidString)"
        myFingerprint = SignalFormat.hex(identity.identityKey.serialize())

        guard let enc = SharedStore.read(metaKey),
              let box = try? AES.GCM.SealedBox(combined: enc),
              let dec = try? AES.GCM.open(box, using: key),
              let meta = try? JSONDecoder().decode(Meta.self, from: dec) else { return nil }
        contacts = meta.contacts
        registrationId = meta.registrationId
    }

    func purgeExpired() {
        withLock {
            SharedLock.withLock(metaKey) {
                guard let initial = loadMeta() else { return }
                let history = purgeHistory(initial)
                for _ in 0 ..< Self.metaWriteAttempts {
                    guard let enc = SharedStore.read(metaKey),
                          let box = try? AES.GCM.SealedBox(combined: enc),
                          let dec = try? AES.GCM.open(box, using: cryptKey),
                          var meta = try? JSONDecoder().decode(Meta.self, from: dec) else { return }
                    var changed = meta.purgeExpired()
                    if case .success(let next)? = history, meta.historyExpiry != next {
                        meta.historyExpiry = next
                        changed = true
                    }
                    guard changed else { return }
                    guard let json = try? Self.metaEncoder.encode(meta),
                          let sealed = try? AES.GCM.seal(json, using: cryptKey),
                          let combined = sealed.combined else { return }
                    guard SharedStore.read(metaKey) == enc else { continue }
                    SharedStore.write(metaKey, combined)
                    DecryptPurgeMarker.bump()
                    return
                }
            }
        }
    }

    private func purgeHistory(_ meta: Meta) -> Result<Date?, Error>? {
        guard meta.historyStorage == Meta.historyInDatabase, meta.historyGroup != nil,
              meta.historyGroup == HistoryStore.sharedGroup,
              let due = meta.historyExpiry, due <= Date() else { return nil }
        return Result { try HistoryStore.purgeExpired(profile: profile.id, fileKey: cryptKey, now: Date()) }
    }

    private func freshStore() -> PersistentSignalStore {
        PersistentSignalStore(identity: identity, registrationId: registrationId, storageKey: storeKey, cryptKey: cryptKey)
    }

    private var groups: [GroupSummary] {
        withLock {
            if let groupCache { return groupCache }
            let loaded = freshStore().groupRecords().compactMap { record -> GroupSummary? in
                guard let state = GroupWire.currentState(record) else { return nil }
                return GroupSummary(chat: ChatID.group(record.id), name: GroupFormat.cleanName(state.name),
                                    active: record.status == GroupRecord.active, names: record.names)
            }.sorted { $0.name.lowercased() < $1.name.lowercased() }
            groupCache = loaded
            return loaded
        }
    }

    var recipients: [Recipient] {
        groups.filter(\.active).map { Recipient(chat: $0.chat, name: $0.name, group: true) }
            + contacts.map { Recipient(chat: $0.fingerprint, name: $0.displayName, group: false) }
    }

    func title(of chat: String, sender: String? = nil, mine: Bool = false) -> String {
        guard ChatID.groupOf(chat) != nil else {
            return contacts.first { $0.fingerprint == chat }?.displayName ?? String(chat.prefix(8))
        }
        let group = groups.first { $0.chat == chat }
        let name = group?.name ?? ""
        guard let sender, !mine else { return name }
        return "\(GroupWire.memberLabel(sender, contacts: contacts, names: group?.names ?? [:])) \u{00B7} \(name)"
    }

    private func groupMe() throws -> GroupWire.Me { try GroupWire.Me(identity) }

    private func maintainGroups(_ me: GroupWire.Me) {
        guard !groupsMaintained else { return }
        let now = GroupWire.nowMillis()
        if (try? withConflictRetry({ store in try store.batch { try GroupWire.maintain(store, me: me, now: now) } })) != nil {
            groupsMaintained = true
        }
    }

    func encrypt(_ text: String, to fingerprint: String) throws -> String {
        if let id = ChatID.groupOf(fingerprint) { return try encryptGroup(text, id: id) }
        let cover = ChatStego.resolvedCover()
        let pad = PrivacyConfig.lengthPadding
        let cipher = try withLock {
            try withConflictRetry { store in
                try SignalWire.encrypt(text, toFingerprint: fingerprint, myFingerprint: myFingerprint,
                                       store: store, stego: cover.language, mode: cover.mode, pad: pad)
            }
        }
        OwnCipherMarker.mark(cipher)
        recordInBackground { $0.appendMessage(text, mine: true, to: fingerprint) }
        return cipher
    }

    private func encryptGroup(_ text: String, id: String) throws -> String {
        guard text.utf8.count <= SignalWire.maxMessageBytes else { throw CipherError.invalidInput }
        let cover = ChatStego.resolvedCover()
        let pad = PrivacyConfig.lengthPadding
        let body = Deflate.body(text)
        let chat = ChatID.group(id)
        let sent = try withLock { () -> (cipher: String, update: GroupWire.Update?, requests: [GroupRequest]) in
            let me = try groupMe()
            maintainGroups(me)
            let now = GroupWire.nowMillis()
            var store = freshStore()
            for attempt in 0 ..< 2 {
                do {
                    let requests = store.groupRecord(id)?.requests ?? []
                    let result = try GroupWire.send(
                        store, me: me, id: id, plain: body.bytes, deflate: body.deflated, now: now,
                        reload: { [self] in
                            store = freshStore()
                            return store
                        },
                        armor: { sealing in
                            try SignalWire.cover(SignalWire.Sealed(ciphertext: sealing.body, type: WireFormat.groupType, deflate: false,
                                                                   pad: pad, secret: sealing.mask, prefix: sealing.prefix),
                                                 stego: cover.language, mode: cover.mode).text
                        },
                        fits: { $0.utf16.count <= GroupFormat.maxTokenChars })
                    return (result.value, result.update, requests)
                } catch where attempt == 0 && store.hadStaleConflict {
                    store = freshStore()
                }
            }
            throw PersistentSignalStore.PersistError.staleSnapshot
        }
        OwnCipherMarker.mark(sent.cipher)
        let events = sent.update.map { GroupEvents.of($0.change) } ?? []
        let adopted = sent.update.map { GroupWire.adopted(sent.requests, $0.change, contacts: contacts) } ?? []
        if sent.update != nil { withLock { groupCache = nil } }
        recordInBackground { store in
            store.adoptContacts(adopted)
            for event in events { store.appendMessage("", mine: false, to: chat, event: event) }
            store.appendMessage(text, mine: true, to: chat, decryptedFrom: sent.cipher)
        }
        if sent.update != nil { RosterMarker.bump() }
        return sent.cipher
    }

    func open(_ armored: String, probe: SignalWire.Probe? = nil) -> Opened? {
        let probe = probe ?? SignalWire.Probe(armored)
        if let meta = loadMeta(), let hit = meta.cachedDecrypt(for: armored, stego: .some(probe.cacheStego)) {
            let mine = hit.mine == true
            return .text(chat: hit.fingerprint, title: title(of: hit.fingerprint, sender: hit.sender, mine: mine),
                         text: hit.text, mine: mine)
        }
        if let found = decryptFromAnyContact(armored, probe: probe) {
            return .text(chat: found.contact.fingerprint, title: found.contact.displayName, text: found.text, mine: false)
        }
        guard !probe.candidates.isEmpty, let me = try? groupMe() else { return nil }
        let seen = loadMeta()
        let opened: (outcome: GroupWire.Outcome, raw: Data)? = withLock {
            maintainGroups(me)
            let now = GroupWire.nowMillis()
            var store = freshStore()
            let peers = peerFingerprints(store)
            let owners = slotOwners(store)
            let mine = myFingerprint
            var secrets: [String: Data?] = [:]
            for raw in probe.candidates where seen?.hasSeenIncoming(DecryptCacheKey.key(payload: raw)) != true {
                for _ in 0 ..< 2 {
                    let current = store
                    let secret: (String) -> Data? = { fingerprint in
                        if let known = secrets[fingerprint] { return known }
                        let value = try? SignalWire.pairSecret(store: current, myFingerprint: mine, peerFingerprint: fingerprint)
                        secrets[fingerprint] = value
                        return value
                    }
                    do {
                        if let outcome = try GroupWire.open(raw, me: me, peers: peers, owners: owners, secret: secret, now: now,
                                                            store: current, reload: { [self] in
                                                                store = freshStore()
                                                                return store
                                                            }) {
                            return (outcome, raw)
                        }
                        break
                    } catch {
                        store = freshStore()
                        guard current.hadStaleConflict else { break }
                    }
                }
            }
            return nil
        }
        guard let opened else { return nil }
        withLock { groupCache = nil }
        let chat = ChatID.group(opened.outcome.group)
        guard case .text(_, let sender, _, let text, let change) = opened.outcome else {
            let events: [String]
            switch opened.outcome {
            case .epoch(let change): events = GroupEvents.of(change)
            case .left(_, let fingerprint, true): events = [GroupEvents.left + fingerprint]
            default: events = []
            }
            if !events.isEmpty {
                recordInBackground { store in
                    for event in events { store.appendMessage("", mine: false, to: chat, event: event) }
                }
            }
            RosterMarker.bump()
            return .event
        }
        let cacheStego = probe.cacheStego
        let incoming = DecryptCacheKey.key(payload: opened.raw)
        let events = change.map(GroupEvents.of) ?? []
        recordInBackground { store in
            for event in events { store.appendMessage("", mine: false, to: chat, event: event) }
            store.appendMessage(text, mine: false, to: chat, decryptedFrom: armored, stego: cacheStego, incoming: incoming,
                                sender: sender)
        }
        if change != nil { RosterMarker.bump() }
        return .text(chat: chat, title: title(of: chat, sender: sender), text: text, mine: false)
    }

    private func peerFingerprints(_ store: PersistentSignalStore) -> [String] {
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

    private func slotOwners(_ store: PersistentSignalStore) -> [String] {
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

    private func recordInBackground(_ body: @escaping @Sendable (SharedSignalStore) -> Void) {
        let profile = self.profile
        Self.history.async {
            guard let store = SharedSignalStore(profile: profile) else { return }
            store.withLock { body(store) }
        }
    }

    private func withConflictRetry<T>(_ body: (PersistentSignalStore) throws -> T) throws -> T {
        let store = freshStore()
        do { return try body(store) }
        catch where store.hadStaleConflict { return try body(freshStore()) }
    }

    private static let metaWriteAttempts = 4

    private static let metaEncoder: JSONEncoder = {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return encoder
    }()

    private func appendMessage(_ text: String, mine: Bool, to fingerprint: String,
                               decryptedFrom armored: String? = nil, stego: Data? = nil, incoming: String? = nil,
                               sender: String? = nil, event: String? = nil) {
        // The app writes the same history from its own process.
        SharedLock.withLock(metaKey) {
            guard let current = loadMeta() else { return }
            let message = ChatMessage(text: text, mine: mine, expiresAfter: current.expiry(for: fingerprint), sender: sender,
                                      event: event)
            let stored = current.historyStorage == Meta.historyInDatabase
                && current.historyGroup != nil && current.historyGroup == HistoryStore.sharedGroup
                && HistoryStore.appendFromKeyboard(profile: profile.id, fileKey: cryptKey,
                                                   contact: fingerprint, message: message)
            for _ in 0 ..< Self.metaWriteAttempts {
                guard let enc = SharedStore.read(metaKey),
                      let box = try? AES.GCM.SealedBox(combined: enc),
                      let dec = try? AES.GCM.open(box, using: cryptKey),
                      var meta = try? JSONDecoder().decode(Meta.self, from: dec) else { return }
                let expired = meta.purgeExpired()
                if !stored { meta.messages[fingerprint, default: []].append(message) }
                if let armored {
                    meta.rememberDecrypt(armored: armored, fingerprint: fingerprint, text: text,
                                         stego: mine ? nil : .some(stego), mine: mine, sender: sender)
                    if let incoming { meta.rememberIncoming(incoming) }
                }
                var sooner = false
                if stored, let due = message.expiryDate, meta.historyExpiry.map({ due < $0 }) ?? true {
                    meta.historyExpiry = due
                    sooner = true
                }
                guard expired || !stored || armored != nil || sooner else { return }
                guard let json = try? Self.metaEncoder.encode(meta),
                      let sealed = try? AES.GCM.seal(json, using: cryptKey),
                      let combined = sealed.combined else { return }
                guard SharedStore.read(metaKey) == enc else { continue }
                SharedStore.write(metaKey, combined)
                if expired { DecryptPurgeMarker.bump() }
                return
            }
        }
    }

    private func adoptContacts(_ added: [Contact]) {
        guard !added.isEmpty else { return }
        SharedLock.withLock(metaKey) {
            for _ in 0 ..< Self.metaWriteAttempts {
                guard let enc = SharedStore.read(metaKey),
                      let box = try? AES.GCM.SealedBox(combined: enc),
                      let dec = try? AES.GCM.open(box, using: cryptKey),
                      var meta = try? JSONDecoder().decode(Meta.self, from: dec) else { return }
                let fresh = added.filter { contact in !meta.contacts.contains { $0.fingerprint == contact.fingerprint } }
                guard !fresh.isEmpty else { return }
                meta.contacts.append(contentsOf: fresh)
                guard let json = try? Self.metaEncoder.encode(meta),
                      let sealed = try? AES.GCM.seal(json, using: cryptKey),
                      let combined = sealed.combined else { return }
                guard SharedStore.read(metaKey) == enc else { continue }
                SharedStore.write(metaKey, combined)
                return
            }
        }
    }

    private func withLock<T>(_ body: () throws -> T) rethrows -> T {
        lock.lock(); defer { lock.unlock() }
        return try body()
    }

    private func loadMeta() -> Meta? {
        guard let enc = SharedStore.read(metaKey),
              let box = try? AES.GCM.SealedBox(combined: enc),
              let dec = try? AES.GCM.open(box, using: cryptKey) else { return nil }
        return try? JSONDecoder().decode(Meta.self, from: dec)
    }

    func cachedDecrypt(_ armored: String, stego: Data?? = nil) -> (contact: Contact, text: String)? {
        guard let meta = loadMeta(),
              let hit = meta.cachedDecrypt(for: armored, stego: stego) else { return nil }
        if ChatID.groupOf(hit.fingerprint) != nil {
            return (Contact(fingerprint: hit.fingerprint,
                            displayName: title(of: hit.fingerprint, sender: hit.sender, mine: hit.mine == true)), hit.text)
        }
        let contact = contacts.first { $0.fingerprint == hit.fingerprint }
            ?? Contact(fingerprint: hit.fingerprint, displayName: String(hit.fingerprint.prefix(8)))
        return (contact, hit.text)
    }

    func decryptFromAnyContact(_ armored: String, probe: SignalWire.Probe? = nil) -> (contact: Contact, text: String)? {
        let probe = probe ?? SignalWire.Probe(armored)
        let cacheStego = probe.cacheStego
        if let hit = cachedDecrypt(armored, stego: .some(cacheStego)) { return hit }
        guard !probe.candidates.isEmpty else { return nil }
        let seen = loadMeta()
        return withLock {
            var store = freshStore()
            for contact in contacts {
                do {
                    let result = try SignalWire.decrypt(probe.candidates, fromFingerprint: contact.fingerprint,
                                                        myFingerprint: myFingerprint, store: store) {
                        seen?.hasSeenIncoming(DecryptCacheKey.key(payload: $0)) == true
                    }
                    let fingerprint = contact.fingerprint
                    let text = result.text
                    let incoming = DecryptCacheKey.key(payload: result.payload)
                    recordInBackground {
                        $0.appendMessage(text, mine: false, to: fingerprint,
                                         decryptedFrom: armored, stego: cacheStego, incoming: incoming)
                    }
                    return (contact, text)
                } catch {
                    if store.hadStaleConflict || store.needsReload { store = freshStore() }
                }
            }
            return nil
        }
    }
}
