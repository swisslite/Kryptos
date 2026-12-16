import Foundation

public struct FilePointer: Equatable, Sendable {
    public static let encodedSize = 1024
    public static let defaultMime = "application/octet-stream"
    private static let version: UInt8 = 1
    private static let maxNameBytes = 255
    private static let maxMimeBytes = 127
    private static let maxExtensionUnits = 16
    private static let defaultName = "file"

    public let id: Data
    public let key: Data
    public let size: Int64
    public let name: String
    public let mime: String

    public init(id: Data, key: Data, size: Int64, name: String, mime: String) throws {
        guard id.count == FileFormat.idSize, key.count == FileFormat.keySize,
              (0 ... FileFormat.maxSize).contains(size) else { throw CipherError.invalidInput }
        self.id = Data(id)
        self.key = Data(key)
        self.size = size
        self.name = FilePointer.cleanName(name)
        self.mime = FilePointer.cleanMime(mime)
    }

    public func encoded() -> Data {
        var out = Data(capacity: FilePointer.encodedSize)
        out.append(FilePointer.version)
        out.append(id)
        out.append(key)
        FilePointer.append(UInt64(size), to: &out)
        for text in [name, mime] {
            FilePointer.append(UInt16(text.utf8.count), to: &out)
            out.append(contentsOf: text.utf8)
        }
        out.append(Data(count: FilePointer.encodedSize - out.count))
        return out
    }

    public static func decode(_ data: Data) throws -> FilePointer {
        var reader = BinaryReader(data)
        guard try reader.readByte() == version else { throw CipherError.unsupportedFormat }
        let id = try reader.readRaw(FileFormat.idSize)
        let key = try reader.readRaw(FileFormat.keySize)
        let size = try reader.readRaw(8).reduce(UInt64(0)) { $0 << 8 | UInt64($1) }
        guard size <= UInt64(FileFormat.maxSize) else { throw CipherError.malformed }
        func text() throws -> String {
            let count = try reader.readRaw(2).reduce(0) { $0 << 8 | Int($1) }
            return String(decoding: try reader.readRaw(count), as: UTF8.self)
        }
        let name = try text()
        let mime = try text()
        return try FilePointer(id: id, key: key, size: Int64(size), name: name, mime: mime)
    }

    public static func cleanMime(_ raw: String?) -> String {
        let value = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard value.utf8.count <= maxMimeBytes else { return defaultMime }
        let parts = value.utf8.split(separator: UInt8(ascii: "/"), omittingEmptySubsequences: false)
        guard parts.count == 2, parts.allSatisfy({ isMimePart($0) }) else { return defaultMime }
        return value
    }

    private static func isMimePart(_ part: Substring.UTF8View) -> Bool {
        guard let first = part.first, isAlphanumeric(first) else { return false }
        return part.allSatisfy { isAlphanumeric($0) || "!#$&^_.+-".utf8.contains($0) }
    }

    private static func isAlphanumeric(_ byte: UInt8) -> Bool {
        (UInt8(ascii: "a") ... UInt8(ascii: "z")).contains(byte) || (UInt8(ascii: "0") ... UInt8(ascii: "9")).contains(byte)
    }

    public static func cleanName(_ raw: String?) -> String {
        var scalars = String.UnicodeScalarView()
        scalars.append(contentsOf: (raw ?? "").precomposedStringWithCanonicalMapping.unicodeScalars.lazy.filter { !isRemoved($0) })
        var value = String(scalars).trimmingCharacters(in: .whitespacesAndNewlines)
        if value.unicodeScalars.allSatisfy({ $0 == "." }) { value = defaultName }
        guard value.utf8.count > maxNameBytes else { return value }
        var stem = value[...]
        var ending = value[value.endIndex...]
        if let dot = value.unicodeScalars.lastIndex(of: "."), dot > value.startIndex,
           value.utf16.distance(from: dot, to: value.endIndex) <= maxExtensionUnits {
            stem = value[..<dot]
            ending = value[dot...]
        }
        let room = maxNameBytes - ending.utf8.count
        var kept = String.UnicodeScalarView()
        var used = 0
        for scalar in stem.unicodeScalars {
            used += UTF8.width(scalar)
            if used > room { break }
            kept.append(scalar)
        }
        return String(kept) + ending
    }

    private static func isRemoved(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x00 ... 0x1F, 0x7F ... 0x9F, 0x2F, 0x5C, 0x061C, 0x200E, 0x200F, 0x202A ... 0x202E, 0x2066 ... 0x2069:
            return true
        default:
            return false
        }
    }

    private static func append<T: FixedWidthInteger>(_ value: T, to data: inout Data) {
        withUnsafeBytes(of: value.bigEndian) { data.append(contentsOf: $0) }
    }
}
