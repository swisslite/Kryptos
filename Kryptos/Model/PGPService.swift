import Foundation
import SwiftUI
import CipherCore
import ObjectivePGP

struct PGPIdentity: Codable, Identifiable, Hashable {
    var id: UUID
    var name: String
    var email: String
    var fingerprint: String
    var algo: String
    var createdAt: Date
    var publicKey: String = ""

    var userID: String {
        let n = name.trimmingCharacters(in: .whitespaces).isEmpty ? "Kryptos" : name
        let e = email.trimmingCharacters(in: .whitespaces)
        return e.isEmpty ? n : "\(n) <\(e)>"
    }
}

struct PGPRecipient: Codable, Identifiable, Hashable {
    var id = UUID()
    var name: String
    var publicKey: String
    var fingerprint: String = ""
}

enum PGPAlgo: String, Codable, CaseIterable, Identifiable {
    case curve25519, rsa3072, rsa4096
    var id: String { rawValue }

    var token: String {
        switch self {
        case .curve25519: return "Curve25519"
        case .rsa3072: return "RSA 3072"
        case .rsa4096: return "RSA 4096"
        }
    }

    private var legacyLabel: String {
        switch self {
        case .curve25519: return "Curve25519 (fast, recommended)"
        case .rsa3072: return "RSA 3072 (compatible)"
        case .rsa4096: return "RSA 4096 (strongest)"
        }
    }

    static func matching(label: String) -> PGPAlgo? {
        allCases.first { $0.token == label || $0.rawValue == label || $0.legacyLabel == label }
    }
}

enum PGPVerification: Sendable { case verified(signer: String), unverified }

enum PGPError: LocalizedError {
    case notReady, badKey, badMessage, notEncrypted, tooLarge, generationFailed, storageUnavailable
    var errorDescription: String? {
        switch self {
        case .notReady: return String(localized: "No PGP key is selected.")
        case .badKey: return String(localized: "This is not a valid PGP public key.")
        case .badMessage: return String(localized: "No PGP message found.")
        case .notEncrypted: return String(localized: "This text is not an encrypted PGP message — it carries no encrypted layer.")
        case .tooLarge: return String(localized: "This message is too large to open.")
        case .generationFailed: return String(localized: "Could not generate the key.")
        case .storageUnavailable: return String(localized: "Secure storage is unavailable right now. Try again in a moment.")
        }
    }
}

private struct PGPIndex: Codable {
    var identities: [PGPIdentity]
    var currentID: UUID
}

@MainActor
final class PGPService: ObservableObject {
    @Published private(set) var identities: [PGPIdentity] = []
    @Published private(set) var currentID = UUID()
    @Published private(set) var recipients: [PGPRecipient] = [] {
        didSet { cachedRecipientKeys = nil }
    }
    @Published private(set) var myPublicKey = ""
    @Published private(set) var ready = false
    @Published private(set) var busy = false
    @Published private(set) var failure: String?

    private var currentKey: Key?

    private struct KeySet: @unchecked Sendable {
        let signing: Key
        let signingName: String
        let recipients: [(name: String, key: Key)]
    }

    nonisolated private static let cryptoQueue = DispatchQueue(label: "kryptos.pgp.crypto", qos: .userInitiated)

    nonisolated private static func onCryptoQueue<T: Sendable>(
        _ work: @escaping @Sendable () throws -> T
    ) async throws -> T {
        try await withCheckedThrowingContinuation { continuation in
            cryptoQueue.async { continuation.resume(with: Result { try work() }) }
        }
    }

    private static let indexStoreKey = "pgp.index"
    private static let recipientsStoreKey = "pgp.recipients"
    private static let indexKey = "pgp.identities.index.v1"
    private static let recipientsKey = "pgp.recipients.v1"
    private static let legacySecret = "pgp.secretkey.v1"
    private static func secretAccount(_ id: UUID) -> String { "pgp.secret.\(id.uuidString)" }

    var currentIdentity: PGPIdentity? { identities.first { $0.id == currentID } }

    private var storeUnavailable = false

    init() {}

    private var booted = false

    func start() {
        retryBootstrapIfNeeded()
    }

    private func bootstrap() {
        booted = true
        storeUnavailable = false
        guard let loadedRecipients = Self.loadRecipientsStrict(),
              var index = Self.loadIndexStrict() else {
            storeUnavailable = true
            ready = false
            return
        }
        recipients = loadedRecipients
        resealStoredBlobs(index)

        if index.identities.isEmpty, let data = Keychain.load(account: Self.legacySecret),
           let key = try? ObjectivePGP.readKeys(from: data).first {
            let ident = PGPIdentity(id: UUID(), name: String(localized: "My key"), email: "", fingerprint: Self.fingerprint(of: key), algo: "imported", createdAt: Date(), publicKey: Self.exportPublicArmored(key))
            let secret = Self.exportSecret(key)
            if !secret.isEmpty, Keychain.save(secret, account: Self.secretAccount(ident.id)) {
                let migrated = PGPIndex(identities: [ident], currentID: ident.id)
                if Self.saveIndex(migrated) {
                    Keychain.delete(account: Self.legacySecret)
                    index = migrated
                } else {
                    Keychain.delete(account: Self.secretAccount(ident.id))
                }
            }
        }

        identities = index.identities
        currentID = index.identities.contains { $0.id == index.currentID } ? index.currentID : (index.identities.first?.id ?? UUID())

        if identities.isEmpty {
            generate(name: String(localized: "My key"), email: "", algo: .curve25519)
        } else {
            loadCurrent()
        }
    }

    /// Blobs written before they were sealed are rewritten once, so the plain copy does not
    /// survive on disk.
    private func resealStoredBlobs(_ index: PGPIndex) {
        if !SecureBlob.isSealed(Self.indexStoreKey), !index.identities.isEmpty {
            _ = Self.saveIndex(index)
        }
        if !SecureBlob.isSealed(Self.recipientsStoreKey), !recipients.isEmpty {
            saveRecipients()
        }
    }

    private func retryBootstrapIfNeeded() {
        if !booted || storeUnavailable { bootstrap() }
    }

    func archivedIdentities() -> [KeyArchive.ArchivedPgpIdentity]? {
        retryBootstrapIfNeeded()
        guard !storeUnavailable else { return nil }
        var out: [KeyArchive.ArchivedPgpIdentity] = []
        for ident in identities {
            guard case .found(var secret) = Keychain.loadStrict(account: Self.secretAccount(ident.id)) else { return nil }
            defer { secret.resetBytes(in: secret.startIndex ..< secret.endIndex) }
            guard let armored = String(data: secret, encoding: .utf8), !armored.isEmpty else { return nil }
            out.append(KeyArchive.ArchivedPgpIdentity(
                id: ident.id.uuidString, name: ident.name, email: ident.email,
                fingerprint: ident.fingerprint, algo: ident.algo,
                created: Int64(ident.createdAt.timeIntervalSince1970 * 1000),
                publicKey: ident.publicKey, secret: armored))
        }
        return out
    }

    func archivedRecipients() -> [KeyArchive.ArchivedPgpRecipient] {
        retryBootstrapIfNeeded()
        return recipients.map {
            KeyArchive.ArchivedPgpRecipient(name: $0.name, publicKey: $0.publicKey, fingerprint: $0.fingerprint)
        }
    }

    @discardableResult
    func restore(identities list: [KeyArchive.ArchivedPgpIdentity],
                 recipients incoming: [KeyArchive.ArchivedPgpRecipient]) -> Bool {
        retryBootstrapIfNeeded()
        guard !storeUnavailable else { return false }

        var staged: [(identity: PGPIdentity, secret: Data)] = []
        var seen = Set<String>()
        for entry in list {
            guard seen.insert(entry.id).inserted,
                  let id = UUID(uuidString: entry.id), !entry.secret.isEmpty else { continue }
            let secret = Data(entry.secret.utf8)
            guard let key = (try? ObjectivePGP.readKeys(from: secret))?.first else { continue }
            staged.append((PGPIdentity(id: id, name: entry.name, email: entry.email,
                                       fingerprint: Self.fingerprint(of: key),
                                       algo: Self.restoredAlgo(entry.algo),
                                       createdAt: Date(timeIntervalSince1970: Double(entry.created) / 1000),
                                       publicKey: Self.exportPublicArmored(key)), secret))
        }
        guard !list.isEmpty else {
            recipients = Self.restoredRecipients(incoming)
            saveRecipients()
            return true
        }
        guard !staged.isEmpty else { return false }

        var restored: [PGPIdentity] = []
        for item in staged where Keychain.save(item.secret, account: Self.secretAccount(item.identity.id)) {
            restored.append(item.identity)
        }
        guard !restored.isEmpty else { return false }

        let keep = Set(restored.map(\.id))
        for ident in identities where !keep.contains(ident.id) {
            Keychain.delete(account: Self.secretAccount(ident.id))
        }

        recipients = Self.restoredRecipients(incoming)
        saveRecipients()

        identities = restored
        currentID = restored[0].id
        persistIndex()
        loadCurrent()
        return true
    }

    /// A backup file is untrusted input: the fingerprint shown next to a key has to come from the
    /// key itself, not from the file.
    nonisolated private static func restoredAlgo(_ stored: String) -> String {
        PGPAlgo.matching(label: stored)?.token ?? "imported"
    }

    nonisolated private static func restoredRecipients(_ list: [KeyArchive.ArchivedPgpRecipient]) -> [PGPRecipient] {
        var seen = Set<String>()
        return list.compactMap { entry in
            guard let key = (try? ObjectivePGP.readKeys(from: Data(entry.publicKey.utf8)))?.first else { return nil }
            let fp = fingerprint(of: key)
            guard fp.isEmpty || seen.insert(fp).inserted else { return nil }
            return PGPRecipient(name: entry.name.isEmpty ? "Contact" : entry.name,
                                publicKey: entry.publicKey, fingerprint: fp)
        }
    }

    func resetAfterWipe() {
        currentKey = nil
        identities = []
        recipients = []
        myPublicKey = ""
        currentID = UUID()
        ready = false
        busy = false
        failure = nil
        storeUnavailable = false
        bootstrap()
    }

    private static func loadIndexStrict() -> PGPIndex? {
        switch SecureBlob.readStrict(indexStoreKey) {
        case .unavailable:
            return nil
        case .found(let d):
            return try? JSONDecoder().decode(PGPIndex.self, from: d)
        case .absent:
            if let d = UserDefaults.standard.data(forKey: indexKey), let i = try? JSONDecoder().decode(PGPIndex.self, from: d) {
                saveIndex(i)
                UserDefaults.standard.removeObject(forKey: indexKey)
                return i
            }
            return PGPIndex(identities: [], currentID: UUID())
        }
    }
    @discardableResult
    private static func saveIndex(_ index: PGPIndex) -> Bool {
        guard let d = try? JSONEncoder().encode(index) else { return false }
        return SecureBlob.write(indexStoreKey, d)
    }

    @discardableResult
    private func persistIndex() -> Bool {
        guard !storeUnavailable else { return false }
        guard Self.saveIndex(PGPIndex(identities: identities, currentID: currentID)) else {
            storeUnavailable = true
            ready = false
            return false
        }
        return true
    }

    private static func loadRecipientsStrict() -> [PGPRecipient]? {
        switch SecureBlob.readStrict(recipientsStoreKey) {
        case .unavailable:
            return nil
        case .found(let data):
            return try? JSONDecoder().decode([PGPRecipient].self, from: data)
        case .absent:
            if let data = UserDefaults.standard.data(forKey: recipientsKey),
               let list = try? JSONDecoder().decode([PGPRecipient].self, from: data) {
                if let d = try? JSONEncoder().encode(list) { SecureBlob.write(recipientsStoreKey, d) }
                UserDefaults.standard.removeObject(forKey: recipientsKey)
                return list
            }
            return []
        }
    }
    private func saveRecipients() {
        guard !storeUnavailable else { return }
        if let data = try? JSONEncoder().encode(recipients) { SecureBlob.write(Self.recipientsStoreKey, data) }
    }

    private func loadCurrent() {
        let data: Data
        switch Keychain.loadStrict(account: Self.secretAccount(currentID)) {
        case .found(let stored):
            data = stored
        case .absent:
            currentKey = nil; myPublicKey = ""; ready = false
            return
        case .unavailable:
            storeUnavailable = true
            currentKey = nil; myPublicKey = ""; ready = false
            return
        }
        guard let key = try? ObjectivePGP.readKeys(from: data).first else {
            storeUnavailable = true
            currentKey = nil; myPublicKey = ""; ready = false
            return
        }
        currentKey = key
        myPublicKey = currentIdentity?.publicKey ?? ""
        if myPublicKey.isEmpty { myPublicKey = Self.exportPublicArmored(key) }
        ready = true
    }

    nonisolated private static func exportSecret(_ key: Key) -> Data {
        guard let secret = try? key.export(keyType: .secret) else { return Data() }
        return Data(Armor.armored(secret, as: .secretKey).utf8)
    }

    nonisolated private static func exportPublicArmored(_ key: Key) -> String {
        guard let pub = try? key.export(keyType: .public), !pub.isEmpty else { return "" }
        return Armor.armored(pub, as: .publicKey)
    }

    nonisolated private static func fingerprint(of key: Key) -> String {
        let raw = key.publicKey?.fingerprint.description ?? key.keyID.longIdentifier
        let hex = raw.replacingOccurrences(of: " ", with: "").uppercased()
        return stride(from: 0, to: hex.count, by: 4).map {
            let s = hex.index(hex.startIndex, offsetBy: $0)
            let e = hex.index(s, offsetBy: 4, limitedBy: hex.endIndex) ?? hex.endIndex
            return String(hex[s ..< e])
        }.joined(separator: " ")
    }

    nonisolated private static func generator(for algo: PGPAlgo) -> KeyGenerator {
        let aes256 = PGPSymmetricAlgorithm(rawValue: 9)!
        let sha256 = PGPHashAlgorithm(rawValue: 8)!
        switch algo {
        case .curve25519: return KeyGenerator(algorithm: .edDSA, keyBitsLength: 0, cipherAlgorithm: aes256, hashAlgorithm: sha256)
        case .rsa3072: return KeyGenerator(algorithm: .RSA, keyBitsLength: 3072, cipherAlgorithm: aes256, hashAlgorithm: sha256)
        case .rsa4096: return KeyGenerator(algorithm: .RSA, keyBitsLength: 4096, cipherAlgorithm: aes256, hashAlgorithm: sha256)
        }
    }

    func generate(name: String, email: String, algo: PGPAlgo) {
        retryBootstrapIfNeeded()
        guard !storeUnavailable else { return }
        busy = true
        failure = nil
        let userID = PGPIdentity(id: UUID(), name: name, email: email, fingerprint: "", algo: algo.rawValue, createdAt: Date()).userID
        Task.detached(priority: .userInitiated) {
            let key = Self.generator(for: algo).generate(for: userID, passphrase: nil)
            let secret = Self.exportSecret(key)
            let pub = Self.exportPublicArmored(key)
            let fp = Self.fingerprint(of: key)
            await MainActor.run {
                self.busy = false
                let ident = PGPIdentity(id: UUID(), name: name, email: email, fingerprint: fp, algo: algo.token, createdAt: Date(), publicKey: pub)
                guard !secret.isEmpty, Keychain.save(secret, account: Self.secretAccount(ident.id)) else {
                    self.failure = String(localized: "Could not save the key to the keychain.")
                    return
                }
                let previousIdentities = self.identities
                let previousCurrent = self.currentID
                self.identities.append(ident)
                self.currentID = ident.id
                guard self.persistIndex() else {
                    self.identities = previousIdentities
                    self.currentID = previousCurrent
                    Keychain.delete(account: Self.secretAccount(ident.id))
                    self.failure = String(localized: "Could not save the key to the keychain.")
                    return
                }
                self.loadCurrent()
            }
        }
    }

    func switchTo(_ id: UUID) {
        retryBootstrapIfNeeded()
        guard identities.contains(where: { $0.id == id }) else { return }
        currentID = id
        persistIndex()
        loadCurrent()
    }

    func regenerateCurrent(algo: PGPAlgo) {
        retryBootstrapIfNeeded()
        guard !storeUnavailable, let ident = currentIdentity else { return }
        busy = true
        failure = nil
        let userID = ident.userID
        let id = ident.id
        Task.detached(priority: .userInitiated) {
            let key = Self.generator(for: algo).generate(for: userID, passphrase: nil)
            let secret = Self.exportSecret(key)
            let pub = Self.exportPublicArmored(key)
            let fp = Self.fingerprint(of: key)
            await MainActor.run {
                self.busy = false
                guard !secret.isEmpty, Keychain.save(secret, account: Self.secretAccount(id)) else {
                    self.failure = String(localized: "Could not save the key to the keychain.")
                    return
                }
                if let idx = self.identities.firstIndex(where: { $0.id == id }) {
                    self.identities[idx].fingerprint = fp
                    self.identities[idx].algo = algo.token
                    self.identities[idx].createdAt = Date()
                    self.identities[idx].publicKey = pub
                }
                guard self.persistIndex() else {
                    self.failure = String(localized: "Could not save the key to the keychain.")
                    return
                }
                self.loadCurrent()
            }
        }
    }

    func deleteIdentity(_ id: UUID) {
        retryBootstrapIfNeeded()
        guard !storeUnavailable, identities.contains(where: { $0.id == id }) else { return }
        let previousIdentities = identities
        let previousCurrent = currentID
        let remaining = identities.filter { $0.id != id }
        identities = remaining
        if currentID == id { currentID = remaining.first?.id ?? UUID() }
        guard persistIndex() else {
            identities = previousIdentities
            currentID = previousCurrent
            return
        }
        Keychain.delete(account: Self.secretAccount(id))
        if remaining.isEmpty {
            generate(name: String(localized: "My key"), email: "", algo: .curve25519)
            return
        }
        loadCurrent()
    }

    func addRecipient(name: String, armoredKey: String) throws {
        retryBootstrapIfNeeded()
        guard !storeUnavailable else { throw PGPError.storageUnavailable }
        guard armoredKey.utf8.count <= Self.maxMessageBytes else { throw PGPError.tooLarge }
        guard let key = Self.firstKey(in: armoredKey) else { throw PGPError.badKey }
        let fp = Self.fingerprint(of: key)
        if let idx = recipients.firstIndex(where: { $0.fingerprint == fp && !fp.isEmpty }) {
            recipients[idx].name = name.isEmpty ? recipients[idx].name : name
            recipients[idx].publicKey = armoredKey
        } else {
            recipients.append(PGPRecipient(name: name.isEmpty ? "Contact" : name, publicKey: armoredKey, fingerprint: fp))
        }
        saveRecipients()
    }

    func removeRecipient(_ recipient: PGPRecipient) {
        retryBootstrapIfNeeded()
        guard !storeUnavailable else { return }
        recipients.removeAll { $0.id == recipient.id }
        saveRecipients()
    }

    private var cachedRecipientKeys: [(name: String, key: Key)]?

    private func allRecipientKeys() -> [(name: String, key: Key)] {
        if let cachedRecipientKeys { return cachedRecipientKeys }
        let keys = recipients.compactMap { recipient in
            Self.firstKey(in: recipient.publicKey).map { (name: recipient.name, key: $0) }
        }
        cachedRecipientKeys = keys
        return keys
    }

    nonisolated private static func firstKey(in armored: String) -> Key? {
        (try? ObjectivePGP.readKeys(from: Data(armored.utf8)))?.first
    }

    func encrypt(_ text: String, to recipient: PGPRecipient) async throws -> String {
        retryBootstrapIfNeeded()
        guard !storeUnavailable else { throw PGPError.storageUnavailable }
        guard let currentKey else { throw PGPError.notReady }
        guard let recipientKey = Self.firstKey(in: recipient.publicKey) else { throw PGPError.badKey }
        let keys = KeySet(signing: currentKey, signingName: currentIdentity?.name ?? "",
                          recipients: [(recipient.name, recipientKey)])
        return try await Self.onCryptoQueue { try Self.seal(text, keys: keys) }
    }

    nonisolated private static func seal(_ text: String, keys: KeySet) throws -> String {
        let encrypted = try ObjectivePGP.encrypt(Data(text.utf8), addSignature: true,
                                                 using: keys.recipients.map(\.key) + [keys.signing], passphraseForKey: nil)
        return Armor.armored(encrypted, as: .message)
    }

    nonisolated private static let maxMessageBytes = 8 * 1024 * 1024
    nonisolated private static let maxPlaintextBytes = 8 * 1024 * 1024
    nonisolated private static let maxCompressedLayers = 1

    func decrypt(_ armored: String) async throws -> (text: String, verification: PGPVerification) {
        retryBootstrapIfNeeded()
        guard !storeUnavailable else { throw PGPError.storageUnavailable }
        guard let currentKey else { throw PGPError.notReady }
        guard armored.utf8.count <= Self.maxMessageBytes else { throw PGPError.tooLarge }
        let keys = KeySet(signing: currentKey, signingName: currentIdentity?.name ?? "",
                          recipients: allRecipientKeys())
        return try await Self.onCryptoQueue { try Self.open(armored, keys: keys) }
    }

    nonisolated private static func open(_ armored: String, keys: KeySet) throws -> (text: String, verification: PGPVerification) {
        let binary: Data
        if let blocks = try? Armor.convertArmoredMessage2BinaryBlocks(whenNecessary: Data(armored.utf8)), let b = blocks.first {
            binary = b
        } else {
            binary = Data(armored.utf8)
        }
        let shape = OpenPGPEnvelope.shape(of: binary)
        guard shape.encrypted else { throw PGPError.notEncrypted }
        guard !shape.unprotected else { throw PGPError.badMessage }
        guard shape.compressedLayers <= maxCompressedLayers else { throw PGPError.tooLarge }
        let verifyKeys = [keys.signing] + keys.recipients.map(\.key)
        var verifiedCode: Int32 = -1
        var decryptionError: NSError?
        let verifiedAttempt = try? ObjectivePGP.decrypt(binary, verified: &verifiedCode, certifyWithRootKey: false,
                                                        using: verifyKeys, passphraseForKey: nil,
                                                        decryptionError: &decryptionError)
        let plain: Data
        if let verified = verifiedAttempt, decryptionError == nil {
            plain = verified
        } else if let unverified = try? ObjectivePGP.decrypt(binary, andVerifySignature: false,
                                                             using: [keys.signing], passphraseForKey: nil) {
            plain = unverified
        } else {
            throw PGPError.badMessage
        }
        guard plain.count <= maxPlaintextBytes else { throw PGPError.tooLarge }
        let signer = verifiedCode == 0 ? signer(of: binary, keys: keys) : nil
        return (String(decoding: plain, as: UTF8.self), signer.map { .verified(signer: $0) } ?? .unverified)
    }

    nonisolated private static func signer(of binary: Data, keys: KeySet) -> String? {
        if verifies(binary, with: [keys.signing]) { return keys.signingName }
        return keys.recipients.first { verifies(binary, with: [keys.signing, $0.key]) }?.name
    }

    nonisolated private static func verifies(_ binary: Data, with keys: [Key]) -> Bool {
        var code: Int32 = -1
        var failure: NSError?
        let plain = try? ObjectivePGP.decrypt(binary, verified: &code, certifyWithRootKey: false,
                                              using: keys, passphraseForKey: nil, decryptionError: &failure)
        return plain != nil && failure == nil && code == 0
    }

    static func eraseAllStorage() {
        for source in [SecureBlob.read(indexStoreKey), UserDefaults.standard.data(forKey: indexKey)] {
            guard let d = source, let index = try? JSONDecoder().decode(PGPIndex.self, from: d) else { continue }
            for ident in index.identities { Keychain.delete(account: secretAccount(ident.id)) }
        }
        Keychain.delete(account: legacySecret)
        SharedStore.delete(indexStoreKey)
        SharedStore.delete(recipientsStoreKey)
        UserDefaults.standard.removeObject(forKey: indexKey)
        UserDefaults.standard.removeObject(forKey: recipientsKey)
    }

}
