import Foundation
import LibSignalClient
import CipherCore

enum SignalWire {
    private static let ctx = NullContext()
    static let maxMessageBytes = 1 << 20

    static func pairSecret(store: PersistentSignalStore, myFingerprint: String, peerFingerprint: String) throws -> Data {
        guard let peerKey = SignalFormat.bytes(peerFingerprint), let peer = try? PublicKey(peerKey) else {
            throw CipherError.invalidInput
        }
        var agreement = try store.identityKeyPair(context: ctx).privateKey.keyAgreement(with: peer)
        defer { agreement.resetBytes(in: agreement.startIndex ..< agreement.endIndex) }
        return WireFormat.pairSecret(agreement: agreement, myFingerprint, peerFingerprint)
    }

    struct Sealed: Sendable {
        let ciphertext: Data
        let type: UInt8
        let deflate: Bool
        let pad: Bool
        let secret: Data
        var prefix = Data()
    }

    struct Cover: Sendable {
        let text: String
        let hidden: Bool
    }

    static func seal(_ text: String, toFingerprint fp: String, myFingerprint: String,
                     store: PersistentSignalStore, pad: Bool) throws -> Sealed {
        guard text.utf8.count <= maxMessageBytes else { throw CipherError.invalidInput }
        let addr = try ProtocolAddress(name: fp, deviceId: 1)
        let myAddr = try ProtocolAddress(name: myFingerprint, deviceId: 1)
        let secret = try pairSecret(store: store, myFingerprint: myFingerprint, peerFingerprint: fp)
        let body = Deflate.body(text)
        try PeerSessions.ensure(peer: addr, me: myAddr, store: store)
        let ct = try signalEncrypt(message: Array(body.bytes), for: addr, localAddress: myAddr,
                                   sessionStore: store, identityStore: store, context: ctx)
        return Sealed(ciphertext: ct.serialize(), type: ct.messageType.rawValue, deflate: body.deflated,
                      pad: pad, secret: secret)
    }

    static func cover(_ sealed: Sealed, stego: StegoLanguage?, mode: StegoMode) throws -> Cover {
        if let language = stego {
            let padded = sealed.pad && WireFormat.fitsStego(ciphertext: sealed.prefix.count + sealed.ciphertext.count, padded: true)
            let payload = sealed.prefix + (try WireFormat.seal(sealed.ciphertext, type: sealed.type,
                                                               deflate: sealed.deflate, padded: padded, pairKey: sealed.secret))
            if payload.count <= TextStego.maxPayloadBytes {
                let cover: String?
                switch mode {
                case .words: cover = TextStego.encode(payload, language: language)
                case .smart: cover = SmartTextStego.encode(payload, language: language)
                case .letters: cover = LetterStego.encode(payload, language: language)
                }
                if let cover { return Cover(text: cover, hidden: true) }
            }
        }
        let token = WireFormat.token(sealed.prefix + (try WireFormat.seal(sealed.ciphertext, type: sealed.type,
                                                                          deflate: sealed.deflate, padded: sealed.pad,
                                                                          pairKey: sealed.secret)))
        return Cover(text: token, hidden: false)
    }

    static func encrypt(_ text: String, toFingerprint fp: String, myFingerprint: String,
                        store: PersistentSignalStore, stego: StegoLanguage? = nil, mode: StegoMode = .words,
                        pad: Bool = false) throws -> String {
        let sealed = try store.batch {
            try seal(text, toFingerprint: fp, myFingerprint: myFingerprint, store: store, pad: pad)
        }
        return try cover(sealed, stego: stego, mode: mode).text
    }

    static func sealFile(_ pointer: FilePointer, toFingerprint fp: String, myFingerprint: String,
                         store: PersistentSignalStore) throws -> Data {
        let addr = try ProtocolAddress(name: fp, deviceId: 1)
        let myAddr = try ProtocolAddress(name: myFingerprint, deviceId: 1)
        let secret = try pairSecret(store: store, myFingerprint: myFingerprint, peerFingerprint: fp)
        try PeerSessions.ensure(peer: addr, me: myAddr, store: store)
        var plain = pointer.encoded()
        defer { plain.resetBytes(in: plain.startIndex ..< plain.endIndex) }
        let ct = try signalEncrypt(message: plain, for: addr, localAddress: myAddr,
                                   sessionStore: store, identityStore: store, context: ctx)
        return try FileFormat.sealHeader(pairKey: secret, id: pointer.id, fromLower: myFingerprint < fp,
                                         type: ct.messageType.rawValue, message: ct.serialize())
    }

    struct FileMatch {
        let opened: FileFormat.Opened
        let mine: Bool
    }

    static func matchFile(_ header: Data, peerFingerprint fp: String, myFingerprint: String,
                          store: PersistentSignalStore) throws -> FileMatch? {
        let secret = try pairSecret(store: store, myFingerprint: myFingerprint, peerFingerprint: fp)
        let opened = FileFormat.openHeader(pairKey: secret, header)
        switch opened {
        case .absent: return nil
        case .unsupported: return FileMatch(opened: opened, mine: false)
        case .found(let found): return FileMatch(opened: opened, mine: found.fromLower == (myFingerprint < fp))
        }
    }

    static func openFile<T>(_ found: FileFormat.Header, fromFingerprint fp: String, myFingerprint: String,
                            store: PersistentSignalStore, accepted: (FilePointer) throws -> T) throws -> T {
        let addr = try ProtocolAddress(name: fp, deviceId: 1)
        let myAddr = try ProtocolAddress(name: myFingerprint, deviceId: 1)
        return try PeerSessions.open(type: found.type, body: found.message, peer: addr, me: myAddr, store: store) { plain in
            let pointer = try FilePointer.decode(plain)
            guard pointer.id == found.id else { throw CipherError.malformed }
            return try accepted(pointer)
        }
    }

    struct Probe: Sendable {
        let cacheStego: Data?
        let hasStego: Bool
        let candidates: [Data]

        init(_ text: String, stegoLimit: Int = StegoChain.maxInputChars) {
            let scan = text.utf16.count <= stegoLimit ? StegoChain.scan(text) : .empty
            let windowed = DecryptCacheKey.stegoChars.contains(text.utf16.count)
            cacheStego = windowed ? scan.first : nil
            hasStego = windowed && !scan.frames.isEmpty
            candidates = WireFormat.candidates(text, stego: scan.frames)
        }
    }

    struct Decrypted {
        let text: String
        let payload: Data
    }

    static func decrypt(_ candidates: [Data], fromFingerprint fp: String, myFingerprint: String,
                        store: PersistentSignalStore, seen: (Data) -> Bool) throws -> Decrypted {
        let addr = try ProtocolAddress(name: fp, deviceId: 1)
        let myAddr = try ProtocolAddress(name: myFingerprint, deviceId: 1)
        let secret = try pairSecret(store: store, myFingerprint: myFingerprint, peerFingerprint: fp)
        return try WireFormat.firstMessage(candidates, pairKey: secret) { raw, type, deflate, body in
            if seen(raw) { return .failed(CipherError.decryptionFailed) }
            var accepted = false
            do {
                let text = try PeerSessions.open(type: type, body: body, peer: addr, me: myAddr, store: store) { plain in
                    accepted = true
                    return try inflate(plain, deflate: deflate)
                }
                return .done(Decrypted(text: text, payload: raw))
            } catch {
                return accepted || store.needsReload || store.hadStaleConflict ? .fatal(error) : .failed(error)
            }
        }
    }

    private static func inflate(_ plain: Data, deflate: Bool) throws -> String {
        guard let text = Deflate.text(plain, deflated: deflate, limit: maxMessageBytes) else {
            throw CipherError.decryptionFailed
        }
        return text
    }
}
