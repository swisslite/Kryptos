import Foundation
import CryptoKit

public enum FileFormatError: Error, Equatable {
    case tooLarge
    case damaged
}

public enum FileFormat {
    public static let headerSize = 4096
    public static let idSize = 16
    public static let keySize = 32
    public static let saltSize = 16
    public static let tagSize = 16
    public static let chunkSize = 64 * 1024
    public static let sealedChunkSize = chunkSize + tagSize
    public static let maxSize: Int64 = 64 << 30

    private static let version: UInt8 = 1
    private static let typeMask: UInt8 = 0x0F
    private static let fromLower: UInt8 = 0x10
    private static let fixedSize = 1 + 1 + idSize + 2
    private static let nonceSize = 12
    private static let paddingFloor: Int64 = 16 * 1024
    private static let paddingStepsLog = 4
    private static let paddingSlack: Int64 = 16 << 20
    private static let nameBytes = 12
    private static let headerInfo = Data("kryptos/file/v1/header".utf8)
    private static let bodyInfo = Data("kryptos/file/v1/body".utf8)

    public struct Header: Sendable {
        public let id: Data
        public let fromLower: Bool
        public let type: UInt8
        public let message: Data
    }

    public enum Opened: Sendable {
        case found(Header)
        case unsupported
        case absent
    }

    public static func randomName() -> String { Base62.encode(randomBytes(nameBytes)) + ".bin" }

    public static func paddedSize(_ size: Int64) -> Int64 {
        guard size > paddingFloor else { return paddingFloor }
        let step = Int64(1) << (Int64.bitWidth - 1 - size.leadingZeroBitCount - paddingStepsLog)
        return (size + step - 1) / step * step
    }

    public static func containerSize(_ size: Int64) -> Int64 {
        let padded = paddedSize(size)
        let chunks = (padded + Int64(chunkSize) - 1) / Int64(chunkSize)
        return Int64(headerSize) + padded + chunks * Int64(tagSize)
    }

    public static func largestContainer(_ size: Int64) -> Int64 { Int64(headerSize) + 2 * size + paddingSlack }

    public static func sealHeader(pairKey: Data, id: Data, fromLower lower: Bool, type: UInt8, message: Data) throws -> Data {
        try sealHeader(pairKey: pairKey, id: id, fromLower: lower, type: type, message: message, salt: randomBytes(saltSize))
    }

    static func sealHeader(pairKey: Data, id: Data, fromLower lower: Bool, type: UInt8, message: Data, salt: Data) throws -> Data {
        let room = headerSize - saltSize - tagSize
        guard id.count == idSize, salt.count == saltSize, type & ~typeMask == 0,
              message.count <= room - fixedSize else { throw CipherError.invalidInput }
        var plain = Data(capacity: room)
        plain.append(version)
        plain.append(type | (lower ? fromLower : 0))
        plain.append(id)
        plain.append(UInt8(message.count >> 8))
        plain.append(UInt8(message.count & 0xFF))
        plain.append(message)
        plain.append(Data(count: room - plain.count))
        let box = try AES.GCM.seal(plain, using: headerKey(pairKey, salt), nonce: headerNonce())
        return salt + box.ciphertext + box.tag
    }

    public static func openHeader(pairKey: Data, _ raw: Data) -> Opened {
        guard raw.count == headerSize else { return .absent }
        let salt = raw.prefix(saltSize)
        let sealed = raw.dropFirst(saltSize)
        guard let box = try? AES.GCM.SealedBox(nonce: headerNonce(), ciphertext: sealed.dropLast(tagSize),
                                               tag: sealed.suffix(tagSize)),
              let plain = try? AES.GCM.open(box, using: headerKey(pairKey, salt)) else { return .absent }
        var reader = BinaryReader(plain)
        guard let found = try? reader.readByte(), found == version,
              let flags = try? reader.readByte(), flags & ~(typeMask | fromLower) == 0,
              let id = try? reader.readRaw(idSize),
              let count = try? reader.readRaw(2).reduce(0, { $0 << 8 | Int($1) }),
              let message = try? reader.readRaw(count) else { return .unsupported }
        return .found(Header(id: id, fromLower: flags & fromLower != 0, type: flags & typeMask, message: message))
    }

    @discardableResult
    public static func encrypt(key: Data, id: Data, read: (Int) throws -> Data, write: (Data) throws -> Void,
                               progress: (Int64) throws -> Void = { _ in }) throws -> Int64 {
        let cipher = BodyCipher(fileKey: key, id: id)
        var index: Int64 = 0
        var size: Int64 = 0
        var current = try fill(chunkSize, read)
        while true {
            size += Int64(current.count)
            guard size <= maxSize else { throw FileFormatError.tooLarge }
            try progress(size)
            let next = current.count == chunkSize ? try fill(chunkSize, read) : Data()
            if next.isEmpty { break }
            try autoreleasepool { try write(cipher.seal(current, index: index, last: false)) }
            index += 1
            current = next
        }
        var rest = paddedSize(size) - index * Int64(chunkSize)
        while rest > 0 {
            let count = Int(min(rest, Int64(chunkSize)))
            rest -= Int64(count)
            current.append(Data(count: count - current.count))
            try autoreleasepool { try write(cipher.seal(current, index: index, last: rest == 0)) }
            index += 1
            current.removeAll(keepingCapacity: true)
        }
        return size
    }

    public static func verify(_ pointer: FilePointer, read: (Int) throws -> Data, write: (Data) throws -> Void,
                              progress: (Int64) throws -> Void = { _ in }) throws {
        let cipher = BodyCipher(fileKey: pointer.key, id: pointer.id)
        let limit = largestContainer(pointer.size) - Int64(headerSize)
        var index: Int64 = 0
        var plain: Int64 = 0
        var total: Int64 = 0
        var current = try fill(sealedChunkSize, read)
        while true {
            let next = current.count == sealedChunkSize ? try fill(sealedChunkSize, read) : Data()
            total += Int64(current.count)
            guard current.count > tagSize, total <= limit else { throw FileFormatError.damaged }
            plain += Int64(try autoreleasepool { try cipher.open(current, index: index, last: next.isEmpty).count })
            try write(current)
            try progress(Int64(headerSize) + total)
            if next.isEmpty { break }
            index += 1
            current = next
        }
        guard plain >= pointer.size else { throw FileFormatError.damaged }
    }

    public static func fill(_ count: Int, _ read: (Int) throws -> Data) throws -> Data {
        var out = try read(count)
        while out.count < count {
            let more = try read(count - out.count)
            if more.isEmpty { break }
            out.append(more)
        }
        return out
    }

    private static func headerKey(_ pairKey: Data, _ salt: Data) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: pairKey), salt: salt, info: headerInfo, outputByteCount: keySize)
    }

    private static func headerNonce() throws -> AES.GCM.Nonce { try AES.GCM.Nonce(data: Data(count: nonceSize)) }

    struct BodyCipher {
        private let key: SymmetricKey

        init(fileKey: Data, id: Data) {
            key = HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: fileKey), salt: id, info: bodyInfo, outputByteCount: keySize)
        }

        private func nonce(_ index: Int64, _ last: Bool) throws -> AES.GCM.Nonce {
            var bytes = Data(count: nonceSize - 1 - MemoryLayout<Int64>.size)
            withUnsafeBytes(of: index.bigEndian) { bytes.append(contentsOf: $0) }
            bytes.append(last ? 1 : 0)
            return try AES.GCM.Nonce(data: bytes)
        }

        func seal(_ plain: Data, index: Int64, last: Bool) throws -> Data {
            let box = try AES.GCM.seal(plain, using: key, nonce: nonce(index, last))
            var out = Data(capacity: plain.count + tagSize)
            out.append(box.ciphertext)
            out.append(box.tag)
            return out
        }

        func open(_ sealed: Data, index: Int64, last: Bool) throws -> Data {
            guard sealed.count > tagSize,
                  let box = try? AES.GCM.SealedBox(nonce: nonce(index, last), ciphertext: sealed.dropLast(tagSize),
                                                   tag: sealed.suffix(tagSize)),
                  let plain = try? AES.GCM.open(box, using: key) else { throw FileFormatError.damaged }
            return plain
        }
    }
}

public final class FileSource: @unchecked Sendable {
    public let size: Int64
    private let cipher: FileFormat.BodyCipher
    private let bodySize: Int64
    private let lastIndex: Int64
    private let lock = NSLock()
    private var descriptor: Int32
    private var loaded: Int64 = -1
    private var plain = Data()

    public init(url: URL, pointer: FilePointer) throws {
        size = pointer.size
        cipher = FileFormat.BodyCipher(fileKey: pointer.key, id: pointer.id)
        descriptor = Darwin.open(url.path, O_RDONLY | O_CLOEXEC)
        guard descriptor >= 0 else { throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
        bodySize = Int64(lseek(descriptor, 0, SEEK_END)) - Int64(FileFormat.headerSize)
        lastIndex = (bodySize - 1) / Int64(FileFormat.sealedChunkSize)
        let lastLength = bodySize - lastIndex * Int64(FileFormat.sealedChunkSize)
        guard bodySize > 0, lastLength > Int64(FileFormat.tagSize),
              bodySize - (lastIndex + 1) * Int64(FileFormat.tagSize) >= size else {
            Darwin.close(descriptor)
            descriptor = -1
            throw FileFormatError.damaged
        }
    }

    deinit { close() }

    public func read(at position: Int64, count: Int) throws -> Data {
        lock.lock()
        defer { lock.unlock() }
        guard descriptor >= 0 else { throw POSIXError(.EBADF) }
        guard position >= 0, position < size, count > 0 else { return Data() }
        let end = position + min(Int64(count), size - position)
        var out = Data(capacity: Int(end - position))
        var at = position
        while at < end {
            try load(at / Int64(FileFormat.chunkSize))
            let from = Int(at % Int64(FileFormat.chunkSize))
            let taken = Int(min(end - at, Int64(plain.count - from)))
            guard taken > 0 else { throw FileFormatError.damaged }
            out.append(plain[plain.startIndex + from ..< plain.startIndex + from + taken])
            at += Int64(taken)
        }
        return out
    }

    public func close() {
        lock.lock()
        defer { lock.unlock() }
        if descriptor >= 0 { Darwin.close(descriptor) }
        descriptor = -1
        forget()
    }

    private func load(_ index: Int64) throws {
        if index == loaded { return }
        forget()
        let start = Int64(FileFormat.headerSize) + index * Int64(FileFormat.sealedChunkSize)
        let length = Int(min(Int64(FileFormat.sealedChunkSize), Int64(FileFormat.headerSize) + bodySize - start))
        var sealed = Data(count: length)
        try sealed.withUnsafeMutableBytes { buffer in
            var done = 0
            while done < length {
                let n = pread(descriptor, buffer.baseAddress! + done, length - done, off_t(start) + off_t(done))
                if n < 0, errno == EINTR { continue }
                guard n > 0 else { throw FileFormatError.damaged }
                done += n
            }
        }
        plain = try cipher.open(sealed, index: index, last: index == lastIndex)
        loaded = index
    }

    private func forget() {
        loaded = -1
        plain.resetBytes(in: plain.startIndex ..< plain.endIndex)
        plain = Data()
    }
}
