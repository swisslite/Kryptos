import Foundation
import CryptoKit

public enum GroupFormat {
    public static let version: UInt8 = 1
    public static let carrierVersion: UInt8 = 2
    public static let idSize = 16
    public static let memberKeySize = 32
    public static let dayKeySize = 32
    public static let codeSize = 16
    public static let hashSize = 16
    public static let signatureSize = 64
    public static let maxMembers = 15
    public static let maxNameChars = 32
    public static let slotSize = 160
    public static let dayMillis: Int64 = 86_400_000
    public static let retentionDays: Int64 = 30
    public static let futureDays: Int64 = 2
    public static let inviteLifetimeMillis: Int64 = 28 * dayMillis
    public static let maxTokenChars = 4096
    public static let flagClosed: UInt8 = 0x01
    public static let invitePrefix = "KRYPTOS-GROUP:"

    private static let criticalFlags: UInt8 = 0x0F
    private static let maxU32 = Int64(UInt32.max)
    private static let maxInviteUnits = 16 * 1024

    private static let recordSender: UInt8 = 0x01
    private static let recordText: UInt8 = 0x02
    private static let recordLeave: UInt8 = 0x03
    private static let recordFile: UInt8 = 0x84
    private static let recordCritical: UInt8 = 0x80
    private static let textDeflate: UInt8 = 0x01

    private static let controlJoin: UInt8 = 0x01
    private static let controlEpoch: UInt8 = 0x02

    private static let nextInfo = Data("kryptos/group/next/v1".utf8)
    private static let maskInfo = Data("kryptos/group/mask/v1".utf8)
    private static let distributionInfo = Data("kryptos/group/distribution/v1".utf8)
    private static let stateInfo = Data("kryptos/group/state/v1".utf8)
    private static let inviteInfo = Data("kryptos/group/invite/v1".utf8)
    private static let fileInfo = Data("kryptos/group/file/v1".utf8)
    private static let welcomeInfo = Data("kryptos/group/welcome/v1".utf8)
    private static let stateContext = Data("kryptos/group/state-signature/v1".utf8)
    private static let senderContext = Data("kryptos/group/sender-signature/v1".utf8)
    private static let leaveContext = Data("kryptos/group/leave-signature/v1".utf8)

    private static let directionMarks: Set<UInt32> = Set([0x061C, 0x200E, 0x200F] + Array(0x202A ... 0x202E)
        + Array(0x2066 ... 0x2069))

    public static func dayOf(_ millis: Int64) -> Int64 {
        let quotient = millis / dayMillis
        return millis % dayMillis < 0 ? quotient - 1 : quotient
    }

    public static func nextDay(_ key: Data) -> Data {
        WireFormat.hkdf(key, salt: Data(), info: nextInfo, count: dayKeySize)
    }

    public static func advance(_ key: Data, steps: Int64) -> Data {
        precondition(steps >= 0)
        var current = key
        var left = steps
        while left > 0 {
            current = nextDay(current)
            left -= 1
        }
        return current
    }

    public static func maskKey(_ dayKey: Data) -> Data {
        WireFormat.hkdf(dayKey, salt: Data(), info: maskInfo, count: 32)
    }

    public static func stateKey(_ dayKey: Data) -> Data {
        WireFormat.hkdf(dayKey, salt: Data(), info: stateInfo, count: 32)
    }

    public static func distributionId(_ dayKey: Data) -> UUID {
        let raw = [UInt8](WireFormat.hkdf(dayKey, salt: Data(), info: distributionInfo, count: 16))
        return UUID(uuid: (raw[0], raw[1], raw[2], raw[3], raw[4], raw[5], raw[6], raw[7],
                           raw[8], raw[9], raw[10], raw[11], raw[12], raw[13], raw[14], raw[15]))
    }

    public static func fileKey(_ dayKey: Data) -> Data {
        WireFormat.hkdf(dayKey, salt: Data(), info: fileInfo, count: 32)
    }

    public static func inviteKey(code: Data, ownerKey: Data) -> Data {
        WireFormat.hkdf(code, salt: ownerKey, info: inviteInfo, count: 32)
    }

    public static func welcomeKey(pairKey: Data, code: Data) -> Data {
        WireFormat.hkdf(pairKey, salt: code, info: welcomeInfo, count: 32)
    }

    public static func hash(_ data: Data) -> Data {
        Data(SHA256.hash(data: data).prefix(hashSize))
    }

    public static func cleanName(_ raw: String) -> String {
        var out = String.UnicodeScalarView()
        var count = 0
        var gap = false
        for scalar in raw.precomposedStringWithCanonicalMapping.unicodeScalars {
            if count >= maxNameChars { break }
            if isSpace(scalar) {
                gap = true
                continue
            }
            if !isVisible(scalar) { continue }
            if gap && !out.isEmpty {
                out.append(" ")
                count += 1
                if count >= maxNameChars { break }
            }
            gap = false
            out.append(scalar)
            count += 1
        }
        return String(out)
    }

    static func isSpace(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x09 ... 0x0D, 0x1C ... 0x1F:
            return true
        default:
            switch scalar.properties.generalCategory {
            case .spaceSeparator, .lineSeparator, .paragraphSeparator: return true
            default: return false
            }
        }
    }

    private static func isVisible(_ scalar: Unicode.Scalar) -> Bool {
        if directionMarks.contains(scalar.value) { return false }
        switch scalar.properties.generalCategory {
        case .control, .surrogate, .privateUse, .unassigned, .lineSeparator, .paragraphSeparator:
            return false
        case .format:
            return scalar.value == 0x200C || scalar.value == 0x200D
        default:
            return true
        }
    }

    static func strictUTF8(_ bytes: Data) -> String? {
        let text = String(decoding: bytes, as: UTF8.self)
        return text.utf8.elementsEqual(bytes) ? text : nil
    }

    private static func nameBytes(_ name: String) throws -> Data {
        let bytes = Data(name.utf8)
        guard bytes.count <= 0xFF else { throw CipherError.invalidInput }
        return bytes
    }

    private static func u32(_ value: Int64) throws -> UInt32 {
        guard value >= 0, value <= maxU32 else { throw CipherError.invalidInput }
        return UInt32(value)
    }

    public struct State: Sendable {
        public let group: Data
        public let epoch: Int64
        public let previous: Data
        public let startDay: Int64
        public let flags: UInt8
        public let name: String
        public let members: [Data]
        public let signature: Data
        private let encoded: Data

        public var owner: Data { members[0] }
        public var closed: Bool { flags & GroupFormat.flagClosed != 0 }

        public func body() -> Data { Data(encoded.prefix(encoded.count - GroupFormat.signatureSize)) }
        public func encode() -> Data { encoded }
        public func signedMessage() -> Data { GroupFormat.stateContext + body() }
        public func hash() -> Data { GroupFormat.hash(encoded) }
        public func index(of member: Data) -> Int? { members.firstIndex(of: member) }
        public func contains(_ member: Data) -> Bool { members.contains(member) }

        fileprivate init(group: Data, epoch: Int64, previous: Data, startDay: Int64, flags: UInt8, name: String,
                         members: [Data], signature: Data, encoded: Data) {
            self.group = group
            self.epoch = epoch
            self.previous = previous
            self.startDay = startDay
            self.flags = flags
            self.name = name
            self.members = members
            self.signature = signature
            self.encoded = encoded
        }
    }

    public static func stateBody(group: Data, epoch: Int64, previous: Data, startDay: Int64, flags: UInt8,
                                 name: String, members: [Data]) throws -> Data {
        guard group.count == idSize, previous.count == hashSize else { throw CipherError.invalidInput }
        guard !members.isEmpty, members.count <= maxMembers else { throw CipherError.invalidInput }
        guard members.allSatisfy({ $0.count == memberKeySize }) else { throw CipherError.invalidInput }
        let epochValue = try u32(epoch)
        let startValue = try u32(startDay)
        let label = try nameBytes(name)
        var out = Data(capacity: 1 + idSize + 4 + hashSize + 4 + 1 + 1 + label.count + 1 + memberKeySize * members.count)
        out.append(version)
        out.append(group)
        out.appendBigEndian(epochValue)
        out.append(previous)
        out.appendBigEndian(startValue)
        out.append(flags)
        out.append(UInt8(label.count))
        out.append(label)
        out.append(UInt8(members.count))
        members.forEach { out.append($0) }
        return out
    }

    public static func stateSigningMessage(_ body: Data) -> Data { stateContext + body }

    public static func decodeState(_ data: Data) -> State? {
        var input = ByteReader(data)
        do {
            guard try input.u8() == version else { return nil }
            let group = try input.take(idSize)
            let epoch = Int64(try input.u32())
            let previous = try input.take(hashSize)
            let startDay = Int64(try input.u32())
            let flags = try input.u8()
            let name = strictUTF8(try input.take(Int(try input.u8())))
            let count = Int(try input.u8())
            var members: [Data] = []
            for _ in 0 ..< count { members.append(try input.take(memberKeySize)) }
            let signature = try input.take(signatureSize)
            guard let name, input.isAtEnd, flags & criticalFlags & ~flagClosed == 0,
                  (1 ... maxMembers).contains(count), Set(members).count == members.count, epoch != 0 else { return nil }
            return State(group: group, epoch: epoch, previous: previous, startDay: startDay, flags: flags, name: name,
                         members: members, signature: signature, encoded: Data(data))
        } catch {
            return nil
        }
    }

    public struct Sender: Sendable {
        public let index: Int
        public let name: String
        public let distribution: Data
        public let signature: Data

        public init(index: Int, name: String, distribution: Data, signature: Data) {
            self.index = index
            self.name = name
            self.distribution = distribution
            self.signature = signature
        }
    }

    public struct Text: Sendable {
        public let deflate: Bool
        public let message: Data

        public init(deflate: Bool, message: Data) {
            self.deflate = deflate
            self.message = message
        }
    }

    public struct Leave: Sendable {
        public let index: Int
        public let signature: Data

        public init(index: Int, signature: Data) {
            self.index = index
            self.signature = signature
        }
    }

    public struct Container: Sendable {
        public let sender: Sender?
        public let text: Text?
        public let leave: Leave?
        public let file: Data?
    }

    public static func senderMessage(group: Data, epoch: Int64, day: Int64, member: Data, name: String,
                                     distribution: Data) throws -> Data {
        let epochValue = try u32(epoch)
        let dayValue = try u32(day)
        let label = try nameBytes(name)
        var out = Data(capacity: senderContext.count + idSize + 8 + memberKeySize + 1 + label.count + distribution.count)
        out.append(senderContext)
        out.append(group)
        out.appendBigEndian(epochValue)
        out.appendBigEndian(dayValue)
        out.append(member)
        out.append(UInt8(label.count))
        out.append(label)
        out.append(distribution)
        return out
    }

    public static func leaveMessage(group: Data, epoch: Int64, member: Data) throws -> Data {
        let epochValue = try u32(epoch)
        var out = Data(capacity: leaveContext.count + idSize + 4 + memberKeySize)
        out.append(leaveContext)
        out.append(group)
        out.appendBigEndian(epochValue)
        out.append(member)
        return out
    }

    public static func encodeContainer(sender: Sender?, text: Text?, leave: Leave?, file: Data? = nil) throws -> Data {
        var records: [(UInt8, Data)] = []
        if let sender {
            guard (0 ..< maxMembers).contains(sender.index), sender.signature.count == signatureSize,
                  sender.distribution.count <= 0xFFFF else { throw CipherError.invalidInput }
            let label = try nameBytes(sender.name)
            var body = Data([UInt8(sender.index), UInt8(label.count)])
            body.append(label)
            body.appendBigEndian(UInt16(sender.distribution.count))
            body.append(sender.distribution)
            body.append(sender.signature)
            records.append((recordSender, body))
        }
        if let text {
            records.append((recordText, Data([text.deflate ? textDeflate : 0]) + text.message))
        }
        if let leave {
            guard (0 ..< maxMembers).contains(leave.index), leave.signature.count == signatureSize else {
                throw CipherError.invalidInput
            }
            records.append((recordLeave, Data([UInt8(leave.index)]) + leave.signature))
        }
        if let file { records.append((recordFile, file)) }
        guard !records.isEmpty else { throw CipherError.invalidInput }
        var out = Data(capacity: records.reduce(0) { $0 + 5 + $1.1.count })
        for (kind, body) in records {
            out.append(kind)
            out.appendBigEndian(UInt32(body.count))
            out.append(body)
        }
        return out
    }

    public static func decodeContainer(_ data: Data) throws -> Container {
        var input = ByteReader(data)
        var sender: Sender?
        var text: Text?
        var leave: Leave?
        var file: Data?
        while !input.isAtEnd {
            let kind = try input.u8()
            let length = Int(try input.u32())
            guard length <= input.remaining else { throw CipherError.malformed }
            var body = ByteReader(try input.take(length))
            switch kind {
            case recordSender:
                guard sender == nil else { throw CipherError.malformed }
                let index = Int(try body.u8())
                guard let name = strictUTF8(try body.take(Int(try body.u8()))) else { throw CipherError.malformed }
                let distribution = try body.take(Int(try body.u16()))
                let signature = try body.take(signatureSize)
                guard body.isAtEnd, index < maxMembers else { throw CipherError.malformed }
                sender = Sender(index: index, name: name, distribution: distribution, signature: signature)
            case recordText:
                guard text == nil else { throw CipherError.malformed }
                let flags = try body.u8()
                guard flags & ~textDeflate == 0 else { throw CipherError.unsupportedFormat }
                text = Text(deflate: flags & textDeflate != 0, message: try body.take(body.remaining))
            case recordLeave:
                guard leave == nil else { throw CipherError.malformed }
                let index = Int(try body.u8())
                let signature = try body.take(signatureSize)
                guard body.isAtEnd, index < maxMembers else { throw CipherError.malformed }
                leave = Leave(index: index, signature: signature)
            case recordFile:
                guard file == nil else { throw CipherError.malformed }
                file = try body.take(body.remaining)
            default:
                if kind & recordCritical != 0 { throw CipherError.unsupportedFormat }
            }
        }
        guard sender != nil || text != nil || leave != nil || file != nil else { throw CipherError.malformed }
        return Container(sender: sender, text: text, leave: leave, file: file)
    }

    public enum Control: Sendable {
        case join(code: Data, name: String)
        case epoch(epoch: Int64, day: Int64, dayKey: Data, stateOffset: Int, messageOffset: Int?)
    }

    public static func encodeJoin(code: Data, name: String) throws -> Data {
        guard code.count == codeSize else { throw CipherError.invalidInput }
        let label = try nameBytes(name)
        var out = Data([controlJoin, version])
        out.append(code)
        out.append(UInt8(label.count))
        out.append(label)
        return out
    }

    public static func encodeEpoch(epoch: Int64, day: Int64, dayKey: Data, stateOffset: Int,
                                   messageOffset: Int? = nil) throws -> Data {
        let epochValue = try u32(epoch)
        let dayValue = try u32(day)
        guard dayKey.count == dayKeySize, (0 ... 0xFFFF).contains(stateOffset),
              messageOffset.map({ (0 ... 0xFFFF).contains($0) }) ?? true else { throw CipherError.invalidInput }
        var out = Data([controlEpoch, messageOffset == nil ? version : carrierVersion])
        out.appendBigEndian(epochValue)
        out.appendBigEndian(dayValue)
        out.append(dayKey)
        out.appendBigEndian(UInt16(stateOffset))
        if let messageOffset { out.appendBigEndian(UInt16(messageOffset)) }
        return out
    }

    public static func decodeControl(_ data: Data) -> Control? {
        var input = ByteReader(data)
        do {
            let kind = try input.u8()
            let format = try input.u8()
            let control: Control?
            switch (kind, format) {
            case (controlJoin, version):
                let code = try input.take(codeSize)
                control = strictUTF8(try input.take(Int(try input.u8()))).map { .join(code: code, name: $0) }
            case (controlEpoch, version), (controlEpoch, carrierVersion):
                let epoch = Int64(try input.u32())
                let day = Int64(try input.u32())
                let dayKey = try input.take(dayKeySize)
                let stateOffset = Int(try input.u16())
                let messageOffset = format == carrierVersion ? Int(try input.u16()) : nil
                control = .epoch(epoch: epoch, day: day, dayKey: dayKey, stateOffset: stateOffset, messageOffset: messageOffset)
            default:
                control = nil
            }
            return input.isAtEnd ? control : nil
        } catch {
            return nil
        }
    }

    public static func frameControl(_ message: Data, sealedSize: Int? = nil) -> Data? {
        guard message.count <= 0xFFFF else { return nil }
        let bodySize = sealedSize.map { $0 - WireFormat.saltLength - 2 } ?? 2 + message.count
        guard bodySize >= 2 + message.count else { return nil }
        var out = Data(capacity: bodySize)
        out.appendBigEndian(UInt16(message.count))
        out.append(message)
        out.append(Data(count: bodySize - out.count))
        return out
    }

    public static func unframeControl(_ body: Data) -> Data? {
        let bytes = [UInt8](body)
        guard bytes.count >= 2 else { return nil }
        let length = Int(bytes[0]) << 8 | Int(bytes[1])
        guard length != 0, length <= bytes.count - 2 else { return nil }
        return Data(bytes[2 ..< 2 + length])
    }

    public struct Invite: Sendable {
        public let code: Data
        public let bundle: Data
    }

    public static func encodeInvite(code: Data, bundle: Data) throws -> String {
        guard code.count == codeSize else { throw CipherError.invalidInput }
        return invitePrefix + (Data([version]) + code + bundle).base64EncodedString()
    }

    public static func decodeInvite(_ text: String) -> Invite? {
        let units = Array(text.utf16)
        let prefix = Array(invitePrefix.utf16)
        guard let start = firstIndex(of: prefix, in: units) else { return nil }
        let from = start + prefix.count
        var joined = ""
        for unit in units[from ..< min(units.count, from + maxInviteUnits)] {
            guard let scalar = Unicode.Scalar(unit) else { break }
            if isSpace(scalar) { continue }
            guard isBase64(scalar) else { break }
            joined.unicodeScalars.append(scalar)
        }
        guard let raw = lenientBase64(joined), raw.count > 1 + codeSize, raw.first == version else { return nil }
        let bytes = [UInt8](raw)
        return Invite(code: Data(bytes[1 ... codeSize]), bundle: Data(bytes[(1 + codeSize)...]))
    }

    public static func inviteQR(_ text: String) -> Data? {
        guard let invite = decodeInvite(text) else { return nil }
        return Data(invitePrefix.utf8) + Data([version]) + invite.code + invite.bundle
    }

    public static func decodeInviteQR(_ data: Data) -> Invite? {
        let bytes = [UInt8](data)
        let prefix = [UInt8](invitePrefix.utf8)
        let from = prefix.count + 1
        if bytes.count > from + codeSize, bytes.starts(with: prefix), bytes[prefix.count] == version {
            return Invite(code: Data(bytes[from ..< from + codeSize]), bundle: Data(bytes[(from + codeSize)...]))
        }
        return String(data: data, encoding: .isoLatin1).flatMap(decodeInvite)
    }

    private static func firstIndex(of needle: [UInt16], in haystack: [UInt16]) -> Int? {
        guard !needle.isEmpty, haystack.count >= needle.count else { return nil }
        for i in 0 ... haystack.count - needle.count where haystack[i ..< i + needle.count].elementsEqual(needle) {
            return i
        }
        return nil
    }

    private static func isBase64(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x30 ... 0x39, 0x41 ... 0x5A, 0x61 ... 0x7A, 0x2B, 0x2F, 0x3D: return true
        default: return false
        }
    }

    static func lenientBase64(_ text: String) -> Data? {
        let data = text.prefix { $0 != "=" }
        let padding = text.dropFirst(data.count)
        let remainder = data.count % 4
        switch padding {
        case "": guard remainder != 1 else { return nil }
        case "=": guard remainder == 3 else { return nil }
        case "==": guard remainder == 2 else { return nil }
        default: return nil
        }
        return Data(base64Encoded: String(data) + String(repeating: "=", count: (4 - remainder) % 4))
    }
}

private struct ByteReader {
    private let bytes: [UInt8]
    private var offset = 0

    init(_ data: Data) { bytes = [UInt8](data) }

    var remaining: Int { bytes.count - offset }
    var isAtEnd: Bool { offset == bytes.count }

    mutating func take(_ count: Int) throws -> Data {
        guard count >= 0, count <= remaining else { throw CipherError.malformed }
        defer { offset += count }
        return Data(bytes[offset ..< offset + count])
    }

    mutating func u8() throws -> UInt8 {
        guard remaining >= 1 else { throw CipherError.malformed }
        defer { offset += 1 }
        return bytes[offset]
    }

    mutating func u16() throws -> UInt16 {
        let raw = try take(2)
        return raw.reduce(0) { $0 << 8 | UInt16($1) }
    }

    mutating func u32() throws -> UInt32 {
        let raw = try take(4)
        return raw.reduce(0) { $0 << 8 | UInt32($1) }
    }
}

private extension Data {
    mutating func appendBigEndian<T: FixedWidthInteger>(_ value: T) {
        Swift.withUnsafeBytes(of: value.bigEndian) { append(contentsOf: $0) }
    }
}
