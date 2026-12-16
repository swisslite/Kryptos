import Foundation
import CipherCore

struct KeyArchive: Codable {
    static let magic = "keys"
    static let version = 1
    static let minPasswordLength = 8
    static let maxFileBytes = 48 * 1024 * 1024
    static let maxContentBytes = 64 * 1024 * 1024

    var kryptos: String
    var v: Int
    var created: Int64
    var profiles: [ArchivedProfile]
    var pgpIdentities: [ArchivedPgpIdentity]
    var pgpRecipients: [ArchivedPgpRecipient]

    struct ArchivedProfile: Codable {
        var id: String
        var name: String
        var identity: String
        var registrationId: Int64
        var signedPreKeyId: Int64
        var signedPreKeyPub: String
        var signedPreKeySig: String
        var kyberPreKeyId: Int64
        var kyberPreKeyPub: String
        var kyberPreKeySig: String
        var prekeyCreatedAt: Int64?
        var nextSignedPreKeyId: Int64
        var nextKyberPreKeyId: Int64
        var nextOneTimePreKeyId: Int64
        var oneTimePreKeyIds: [Int64]
        var retired: [ArchivedRetired]
        var autoDelete: [String: Double]
        var pinned: [String]?
        var verified: [String]?
        var usedPreKeys: [String]?
        var seenIncoming: [String]?
        var contacts: [ArchivedContact]
        var preKeys: [String: String]
        var signedPreKeys: [String: String]
        var kyberPreKeys: [String: String]
        var sessions: [String: String]
        var identities: [String: String]
        var usedBaseKeys: [String]?
        var peerKeys: [String: ArchivedPeerKey]?
        var shelves: [String: [ArchivedSession]]?
        var chats: [String: [ArchivedMessage]]?
        var groups: String?
    }

    struct ArchivedPeerKey: Codable {
        var bundle: String
        var addedAt: Int64
    }

    struct ArchivedSession: Codable {
        var record: String
        var shelvedAt: Int64
    }

    struct ArchivedMessage: Codable {
        var id: String
        var text: String
        var mine: Bool
        var date: Int64
        var expiresAfter: Double?
        var file: ArchivedFile?
        var sender: String?
        var event: String?
    }

    struct ArchivedFile: Codable {
        var id: String
        var key: String
        var size: Int64
        var name: String
        var mime: String
    }

    struct ArchivedRetired: Codable {
        var signedPreKeyId: Int64
        var kyberPreKeyId: Int64
        var retiredAt: Int64
    }

    struct ArchivedContact: Codable {
        var fingerprint: String
        var displayName: String
    }

    struct ArchivedPgpIdentity: Codable {
        var id: String
        var name: String
        var email: String
        var fingerprint: String
        var algo: String
        var created: Int64
        var publicKey: String
        var secret: String
    }

    struct ArchivedPgpRecipient: Codable {
        var name: String
        var publicKey: String
        var fingerprint: String
    }

    var isEmpty: Bool { profiles.isEmpty && pgpIdentities.isEmpty && pgpRecipients.isEmpty }

    var contactCount: Int { profiles.reduce(0) { $0 + $1.contacts.count } }

    var messageCount: Int {
        profiles.reduce(0) { $0 + ($1.chats?.values.reduce(0) { $0 + $1.count } ?? 0) }
    }
}

enum KeyArchiveError: LocalizedError {
    case passwordTooShort
    case unreadable
    case nothingToExport
    case writeFailed
    case tooLarge

    var errorDescription: String? {
        switch self {
        case .passwordTooShort:
            return String(localized: "Use at least 8 characters for the backup password.")
        case .unreadable:
            return String(localized: "Could not read this backup — wrong password, or the file is not a Kryptos key backup.")
        case .nothingToExport:
            return String(localized: "There are no keys to export yet.")
        case .writeFailed:
            return String(localized: "Could not create the backup file.")
        case .tooLarge:
            return String(localized: "This backup is too large to be restored later. Turn off chat backup and try again.")
        }
    }
}

extension KeyArchive {
    static func make(profiles: [ArchivedProfile],
                     pgpIdentities: [ArchivedPgpIdentity],
                     pgpRecipients: [ArchivedPgpRecipient]) -> KeyArchive {
        KeyArchive(kryptos: magic, v: version,
                   created: Int64(Date().timeIntervalSince1970 * 1000),
                   profiles: profiles, pgpIdentities: pgpIdentities, pgpRecipients: pgpRecipients)
    }

    func sealed(password: String) throws -> String {
        guard password.count >= KeyArchive.minPasswordLength else { throw KeyArchiveError.passwordTooShort }
        guard !isEmpty else { throw KeyArchiveError.nothingToExport }
        var plain = try JSONEncoder().encode(self)
        defer { plain.resetBytes(in: plain.startIndex ..< plain.endIndex) }
        guard plain.count <= KeyArchive.maxContentBytes else { throw KeyArchiveError.tooLarge }
        let raw = try PasswordCipher.encrypt(plain, password: password)
        let text = KeyArchive.base64URLEncode(raw)
        guard text.utf8.count <= KeyArchive.maxFileBytes else { throw KeyArchiveError.tooLarge }
        return text
    }

    static func opened(_ text: String, password: String) throws -> KeyArchive {
        guard let raw = base64URLDecode(text.trimmingCharacters(in: .whitespacesAndNewlines)),
              var plain = try? PasswordCipher.decrypt(raw, password: password, limit: KeyArchive.maxContentBytes) else {
            throw KeyArchiveError.unreadable
        }
        defer { plain.resetBytes(in: plain.startIndex ..< plain.endIndex) }
        guard let archive = try? JSONDecoder().decode(KeyArchive.self, from: plain),
              archive.kryptos == magic, archive.v == version, !archive.isEmpty else {
            throw KeyArchiveError.unreadable
        }
        return archive
    }

    private static func base64URLEncode(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private static func base64URLDecode(_ string: String) -> Data? {
        var s = string.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        let pad = s.count % 4
        if pad > 0 { s += String(repeating: "=", count: 4 - pad) }
        return Data(base64Encoded: s)
    }
}
