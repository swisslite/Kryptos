import Foundation

public enum KeyText {
    public static let prefix = "KRYPTOS-KEY:"
    static let maxBlobChars = 16 * 1024

    static func isBase64Char(_ c: Character) -> Bool {
        c.isASCII && (c.isLetter || c.isNumber || c == "+" || c == "/" || c == "=")
    }

    public static func blobs(in raw: String) -> [Data] {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let range = trimmed.range(of: prefix) else { return [] }
        let rest = trimmed[range.upperBound...].prefix(maxBlobChars)
        let direct = String(rest.prefix { !$0.isWhitespace })
        let joined = String(rest.prefix { $0.isWhitespace || isBase64Char($0) }.filter { !$0.isWhitespace })
        var out: [Data] = []
        if let d = decode(direct) { out.append(d) }
        if joined.count > direct.count, let d = decode(joined) { out.append(d) }
        return out
    }

    private static func decode(_ text: String) -> Data? {
        let missing = (4 - text.utf8.count % 4) % 4
        return Data(base64Encoded: missing == 0 ? text : text + String(repeating: "=", count: missing))
    }
}
