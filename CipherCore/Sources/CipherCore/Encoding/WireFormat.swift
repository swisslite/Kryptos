import Foundation
import CryptoKit
import CommonCrypto

public enum WireFormat {
    public static let saltLength = 8
    static let marker: UInt8 = 0x03
    static let info = Data("kryptos/wire/v3".utf8)
    static let pairInfo = Data("kryptos/wire/pair/v1".utf8)
    static let minTokenBytes = 24
    static let maxTokenChars = 2_000_000
    public static let groupType: UInt8 = 9
    static let controlBit: UInt8 = 0x40
    static let knownHeaderBits: UInt8 = 0x0F | 0x10 | 0x20 | controlBit

    public enum Opened {
        case message(type: UInt8, deflate: Bool, body: Data)
        case control(type: UInt8, body: Data)
        case group(body: Data)
        case unsupported
        case absent
    }

    public enum Attempt<T> {
        case done(T)
        case failed(Error)
        case fatal(Error)
    }

    public static func pairSecret(agreement: Data, _ a: String, _ b: String) -> Data {
        let salt = Data((a <= b ? a + b : b + a).utf8)
        let okm = HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: agreement),
                                         salt: salt, info: pairInfo, outputByteCount: 32)
        return okm.withUnsafeBytes { Data($0) }
    }

    public static func sealedSize(ciphertext: Int, padded: Bool) -> Int {
        saltLength + 2 + (padded ? Padding.target(4 + ciphertext) : ciphertext)
    }

    public static func fitsStego(ciphertext: Int, padded: Bool) -> Bool {
        sealedSize(ciphertext: ciphertext, padded: padded) <= TextStego.maxPayloadBytes
    }

    public static func hkdf(_ ikm: Data, salt: Data, info: Data, count: Int) -> Data {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: ikm), salt: salt, info: info, outputByteCount: count)
            .withUnsafeBytes { Data($0) }
    }

    public static func seal(_ body: Data, type: UInt8, deflate: Bool, padded: Bool, pairKey: Data,
                            control: Bool = false) throws -> Data {
        try seal(body, type: type, deflate: deflate, padded: padded, pairKey: pairKey, salt: randomBytes(saltLength),
                 control: control)
    }

    public static func seal(_ body: Data, type: UInt8, deflate: Bool, padded: Bool, pairKey: Data, salt: Data,
                            control: Bool = false) throws -> Data {
        var plain = Data([marker, (type & 0x0F) | (deflate ? 0x10 : 0x00) | (padded ? 0x20 : 0x00)
            | (control ? controlBit : 0x00)])
        plain.append(padded ? Padding.frame(body) : body)
        let (key, iv) = derive(pairKey: pairKey, salt: salt)
        guard let masked = ctr(key: key, iv: iv, plain) else { throw CipherError.invalidInput }
        var sealed = salt
        sealed.append(masked)
        return sealed
    }

    public static func open(_ raw: Data, pairKey: Data) -> Opened {
        guard raw.count > saltLength + 1 else { return .absent }
        let start = raw.startIndex + saltLength
        let (key, iv) = derive(pairKey: pairKey, salt: Data(raw[raw.startIndex ..< start]))
        guard let head = ctr(key: key, iv: iv, Data(raw[start ..< start + 2])), head[head.startIndex] == marker else {
            return .absent
        }
        let header = head[head.startIndex + 1]
        guard header & ~knownHeaderBits == 0 else { return .unsupported }
        let type = header & 0x0F
        let deflate = header & 0x10 != 0
        let control = header & controlBit != 0
        let signal = type == 2 || type == 3
        guard signal || (type == groupType && !control), !(control && deflate), !(type == groupType && deflate) else {
            return .unsupported
        }
        guard let plain = ctr(key: key, iv: iv, Data(raw[start...])) else { return .absent }
        let inner = Data(plain.suffix(from: plain.startIndex + 2))
        let body: Data
        if header & 0x20 != 0 {
            guard let unpadded = Padding.unframe(inner) else { return .absent }
            body = unpadded
        } else {
            body = inner
        }
        if control { return .control(type: type, body: body) }
        if type == groupType { return .group(body: body) }
        return .message(type: type, deflate: deflate, body: body)
    }

    public static func candidates(_ text: String, stego: [Data]) -> [Data] {
        var out: [Data] = []
        if let run = extractToken(text), let raw = Base62.decode(run) { out.append(raw) }
        for data in stego where !out.contains(data) { out.append(data) }
        return out
    }

    public static func firstMessage<T>(_ candidates: [Data], pairKey: Data,
                                       _ attempt: (_ raw: Data, _ type: UInt8, _ deflate: Bool, _ body: Data) -> Attempt<T>) throws -> T {
        var failure: Error?
        var unsupported = false
        for raw in candidates {
            switch open(raw, pairKey: pairKey) {
            case .absent, .control, .group:
                continue
            case .unsupported:
                unsupported = true
            case .message(let type, let deflate, let body):
                switch attempt(raw, type, deflate, body) {
                case .done(let value): return value
                case .failed(let error): if failure == nil { failure = error }
                case .fatal(let error): throw error
                }
            }
        }
        if let failure { throw failure }
        throw unsupported ? CipherError.unsupportedFormat : CipherError.notAKryptosMessage
    }

    public static func wrap(_ body: Data, type: UInt8, deflate: Bool, padded: Bool, pairKey: Data) throws -> String {
        try wrap(body, type: type, deflate: deflate, padded: padded, pairKey: pairKey, salt: randomBytes(saltLength))
    }

    public static func wrap(_ body: Data, type: UInt8, deflate: Bool, padded: Bool, pairKey: Data, salt: Data) throws -> String {
        Base62.encode(try seal(body, type: type, deflate: deflate, padded: padded, pairKey: pairKey, salt: salt))
    }

    public static func unwrap(_ text: String, pairKey: Data) -> Opened {
        guard let raw = rawBytes(text) else { return .absent }
        return open(raw, pairKey: pairKey)
    }

    public static func token(_ raw: Data) -> String { Base62.encode(raw) }

    public static func tokenBytes(_ text: String) -> Data? { rawBytes(text) }

    static func rawBytes(_ text: String) -> Data? {
        guard let run = longestRun(text) else { return nil }
        return Base62.decode(run)
    }

    public static func isToken(_ text: String) -> Bool {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        var n = 0
        for c in t {
            guard isTokenChar(c) else { return false }
            n += 1
            if n > maxTokenChars { return false }
        }
        return isTokenSized(n) && Base62.decode(t) != nil
    }

    public static func extractToken(_ text: String) -> String? {
        guard let run = longestRun(text), run.utf8.count <= maxTokenChars, isTokenSized(run.utf8.count),
              Base62.decode(run) != nil else { return nil }
        return run
    }

    static func isTokenSized(_ length: Int) -> Bool {
        (Base62.decodedCount(length) ?? 0) >= minTokenBytes
    }

    static func longestRun(_ text: String) -> String? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if !t.isEmpty, t.allSatisfy(isTokenChar) { return t }
        var bestStart = text.startIndex, bestEnd = text.startIndex, bestLength = 0
        var runStart = text.startIndex, runLength = 0
        var i = text.startIndex
        while i < text.endIndex {
            if isTokenChar(text[i]) {
                if runLength == 0 { runStart = i }
                runLength += 1
            } else {
                if runLength > bestLength { bestLength = runLength; bestStart = runStart; bestEnd = i }
                runLength = 0
            }
            i = text.index(after: i)
        }
        if runLength > bestLength { bestLength = runLength; bestStart = runStart; bestEnd = text.endIndex }
        return bestLength > 0 ? String(text[bestStart ..< bestEnd]) : nil
    }

    static func derive(pairKey: Data, salt: Data) -> (Data, Data) {
        let okm = HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: pairKey),
                                         salt: salt, info: info, outputByteCount: 48)
        let bytes = okm.withUnsafeBytes { Data($0) }
        return (bytes.prefix(32), bytes.suffix(16))
    }

    static func ctr(key: Data, iv: Data, _ input: Data) -> Data? {
        guard !input.isEmpty else { return Data() }
        var cryptor: CCCryptorRef?
        let status = key.withUnsafeBytes { k in
            iv.withUnsafeBytes { i in
                CCCryptorCreateWithMode(CCOperation(kCCEncrypt), CCMode(kCCModeCTR), CCAlgorithm(kCCAlgorithmAES),
                                        CCPadding(ccNoPadding), i.baseAddress, k.baseAddress, key.count,
                                        nil, 0, 0, CCModeOptions(kCCModeOptionCTR_BE), &cryptor)
            }
        }
        guard status == kCCSuccess, let c = cryptor else { return nil }
        defer { CCCryptorRelease(c) }
        var out = Data(count: input.count)
        let outCount = out.count
        var moved = 0
        let updated = out.withUnsafeMutableBytes { o in
            input.withUnsafeBytes { i in
                CCCryptorUpdate(c, i.baseAddress, input.count, o.baseAddress, outCount, &moved)
            }
        }
        guard updated == kCCSuccess, moved == input.count else { return nil }
        return out
    }

    static func isTokenChar(_ c: Character) -> Bool {
        c.isASCII && (c.isLetter || c.isNumber)
    }
}
