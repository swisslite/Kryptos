import Foundation
import LibSignalClient

struct PeerKey: Codable {
    var bundle: Data
    var addedAt: Date
    var spent: Bool

    func isFresh(at now: Date) -> Bool { now.timeIntervalSince(addedAt) < PeerSessions.keyLifetime }
}

struct ShelvedSession: Codable {
    var record: Data
    var shelvedAt: Date
}

extension BundlePayload {
    var oneTimeKey: PublicKey? { oneTimePreKey.flatMap { try? PublicKey($0) } }
}

enum PeerSessions {
    static let keyLifetime: TimeInterval = 28 * 24 * 3600
    static let shelfLifetime: TimeInterval = 30 * 24 * 3600
    static let shelfLimit = 8

    private static let ctx = NullContext()

    static func verify(_ bundle: BundlePayload, peer: ProtocolAddress, me: ProtocolAddress,
                       identity: IdentityKeyPair) throws {
        let store = InMemorySignalProtocolStore(identity: identity, registrationId: 1)
        try processPreKeyBundle(preKeyBundle(bundle, oneTime: true), for: peer, ourAddress: me,
                                sessionStore: store, identityStore: store, context: ctx)
    }

    static func accept(_ bundle: Data, peer: ProtocolAddress, spent: Bool, store: PersistentSignalStore,
                       now: Date = Date()) throws {
        let saved = store.peerKey(peer.name)
        if !spent, saved?.bundle != bundle {
            try store.storePeerKey(PeerKey(bundle: bundle, addedAt: now, spent: false), for: peer.name)
            try shelve(peer, store: store, now: now)
        } else if saved?.isFresh(at: now) != true, !isUsable(peer, store: store, now: now) {
            try store.storePeerKey(PeerKey(bundle: bundle, addedAt: now, spent: true), for: peer.name)
        }
    }

    static func ensure(peer: ProtocolAddress, me: ProtocolAddress, store: PersistentSignalStore,
                       now: Date = Date()) throws {
        if isUsable(peer, store: store, now: now) { return }
        guard var key = store.peerKey(peer.name), key.isFresh(at: now) else { throw SignalServiceError.sessionLost }
        try shelve(peer, store: store, now: now)
        try processPreKeyBundle(preKeyBundle(BundlePayload(encoded: key.bundle), oneTime: !key.spent),
                                for: peer, ourAddress: me, sessionStore: store, identityStore: store,
                                now: now, context: ctx)
        key.spent = true
        try store.storePeerKey(key, for: peer.name)
    }

    static func trialEncrypt(_ message: Data, peer: ProtocolAddress, me: ProtocolAddress, store: PersistentSignalStore,
                             now: Date = Date()) throws -> CiphertextMessage {
        let trial = InMemorySignalProtocolStore(identity: try store.identityKeyPair(context: ctx),
                                                registrationId: try store.localRegistrationId(context: ctx))
        if let identity = try store.identity(for: peer, context: ctx) {
            _ = try trial.saveIdentity(identity, for: peer, context: ctx)
        }
        if isUsable(peer, store: store, now: now), let record = try store.loadSession(for: peer, context: ctx) {
            try trial.storeSession(record, for: peer, context: ctx)
        } else {
            guard let key = store.peerKey(peer.name), key.isFresh(at: now) else { throw SignalServiceError.sessionLost }
            try processPreKeyBundle(preKeyBundle(BundlePayload(encoded: key.bundle), oneTime: !key.spent),
                                    for: peer, ourAddress: me, sessionStore: trial, identityStore: trial,
                                    now: now, context: ctx)
        }
        return try signalEncrypt(message: message, for: peer, localAddress: me, sessionStore: trial,
                                 identityStore: trial, context: ctx)
    }

    static func open<T>(type: UInt8, body: Data, peer: ProtocolAddress, me: ProtocolAddress,
                        store: PersistentSignalStore, accepted: (Data) throws -> T) throws -> T {
        do {
            return try store.batch {
                try accepted(decrypt(type: type, body: body, peer: peer, me: me, sessions: store, store: store))
            }
        } catch {
            guard isMiss(error, store) else { throw error }
            var failure = error
            for index in store.shelf(peer.name).indices {
                do {
                    let sessions = Shelf(store: store, index: index)
                    return try store.batch {
                        try accepted(decrypt(type: type, body: body, peer: peer, me: me, sessions: sessions, store: store))
                    }
                } catch {
                    guard isMiss(error, store) else { throw error }
                    failure = error
                }
            }
            throw failure
        }
    }

    static func shelved(_ record: Data, onto shelf: [ShelvedSession], now: Date) -> [ShelvedSession] {
        Array(([ShelvedSession(record: record, shelvedAt: now)] + kept(shelf, now: now)).prefix(shelfLimit))
    }

    static func kept(_ shelf: [ShelvedSession], now: Date) -> [ShelvedSession] {
        shelf.filter { now.timeIntervalSince($0.shelvedAt) < shelfLifetime }
    }

    private static func isUsable(_ peer: ProtocolAddress, store: PersistentSignalStore, now: Date) -> Bool {
        let record = (try? store.loadSession(for: peer, context: ctx)) ?? nil
        return record?.hasCurrentState(now: now) == true
    }

    private static func shelve(_ peer: ProtocolAddress, store: PersistentSignalStore, now: Date) throws {
        if let record = (try? store.loadSession(for: peer, context: ctx)) ?? nil {
            try store.storeShelf(shelved(record.serialize(), onto: store.shelf(peer.name), now: now), for: peer.name)
        }
        try store.removeSession(for: peer)
    }

    private static func isMiss(_ error: Error, _ store: PersistentSignalStore) -> Bool {
        guard !store.needsReload, !store.hadStaleConflict else { return false }
        switch error {
        case SignalError.invalidMessage, SignalError.invalidKeyIdentifier, SignalError.sessionNotFound:
            return true
        default:
            return false
        }
    }

    private static func decrypt(type: UInt8, body: Data, peer: ProtocolAddress, me: ProtocolAddress,
                                sessions: SessionStore, store: PersistentSignalStore) throws -> Data {
        if type == CiphertextMessage.MessageType.preKey.rawValue {
            return try signalDecryptPreKey(message: PreKeySignalMessage(bytes: body),
                                           from: peer, localAddress: me,
                                           sessionStore: sessions, identityStore: store,
                                           preKeyStore: store, signedPreKeyStore: store, kyberPreKeyStore: store, context: ctx)
        }
        return try signalDecrypt(message: SignalMessage(bytes: body), from: peer, to: me,
                                 sessionStore: sessions, identityStore: store, context: ctx)
    }

    private static func preKeyBundle(_ bundle: BundlePayload, oneTime: Bool) throws -> PreKeyBundle {
        let signedPreKey = try PublicKey(bundle.signedPreKey)
        let identity = try IdentityKey(bytes: bundle.identityKey)
        let kyberPreKey = try KEMPublicKey(bundle.kyberPreKey)
        if oneTime, let id = bundle.oneTimePreKeyId, let key = bundle.oneTimeKey {
            return try PreKeyBundle(
                registrationId: bundle.registrationId, deviceId: bundle.deviceId, prekeyId: id, prekey: key,
                signedPrekeyId: bundle.signedPreKeyId, signedPrekey: signedPreKey,
                signedPrekeySignature: bundle.signedPreKeySignature, identity: identity,
                kyberPrekeyId: bundle.kyberPreKeyId, kyberPrekey: kyberPreKey,
                kyberPrekeySignature: bundle.kyberPreKeySignature)
        }
        return try PreKeyBundle(
            registrationId: bundle.registrationId, deviceId: bundle.deviceId,
            signedPrekeyId: bundle.signedPreKeyId, signedPrekey: signedPreKey,
            signedPrekeySignature: bundle.signedPreKeySignature, identity: identity,
            kyberPrekeyId: bundle.kyberPreKeyId, kyberPrekey: kyberPreKey,
            kyberPrekeySignature: bundle.kyberPreKeySignature)
    }

    private final class Shelf: SessionStore {
        private let store: PersistentSignalStore
        private let index: Int

        init(store: PersistentSignalStore, index: Int) {
            self.store = store
            self.index = index
        }

        func loadSession(for address: ProtocolAddress, context: StoreContext) throws -> SessionRecord? {
            try? SessionRecord(bytes: store.shelf(address.name)[index].record)
        }

        func loadExistingSessions(for addresses: [ProtocolAddress], context: StoreContext) throws -> [SessionRecord] {
            try addresses.compactMap { try loadSession(for: $0, context: context) }
        }

        func storeSession(_ record: SessionRecord, for address: ProtocolAddress, context: StoreContext) throws {
            var shelf = store.shelf(address.name)
            shelf[index].record = record.serialize()
            try store.storeShelf(shelf, for: address.name)
        }
    }
}
