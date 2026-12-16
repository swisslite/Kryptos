import Foundation
import LibSignalClient

enum SafetyCode {
    private static let iterations = 5200
    private static let version = 2
    private static let half = 30
    private static let group = 5
    private static let shortGroups = 3
    private static let rowGroups = 3
    private static let keepTogether = "\u{00A0}"

    static func of(local: IdentityKey, remote: IdentityKey) throws -> String {
        try NumericFingerprintGenerator(iterations: iterations).create(
            version: version,
            localIdentifier: local.serialize(),
            localKey: local.publicKey,
            remoteIdentifier: remote.serialize(),
            remoteKey: remote.publicKey
        ).displayable.formatted
    }

    static func own(_ key: IdentityKey) throws -> String {
        String(try of(local: key, remote: key).prefix(half))
    }

    static func short(_ code: String) -> String {
        [String(code.prefix(half)), String(code.dropFirst(half))]
            .map { groups($0).prefix(shortGroups).joined(separator: keepTogether) }
            .filter { !$0.isEmpty }
            .joined(separator: " ")
    }

    static func rows(_ code: String) -> [String] {
        let all = groups(code)
        return stride(from: 0, to: all.count, by: rowGroups).map {
            all[$0 ..< min($0 + rowGroups, all.count)].joined(separator: " ")
        }
    }

    private static func groups(_ digits: String) -> [String] {
        let chars = Array(digits)
        return stride(from: 0, to: chars.count, by: group).map {
            String(chars[$0 ..< min($0 + group, chars.count)])
        }
    }
}
