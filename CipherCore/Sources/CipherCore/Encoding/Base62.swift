import Foundation

enum Base62 {
    static let alphabet = Array("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".utf8)
    static let blockBytes = 32
    static let groupDigits = 5
    static let radix = UInt64(alphabet.count)
    static let powers: [UInt64] = (0 ... groupDigits).map { n in (0 ..< n).reduce(1) { p, _ in p * radix } }
    static let values: [Int8] = {
        var v = [Int8](repeating: -1, count: 256)
        for (i, c) in alphabet.enumerated() { v[Int(c)] = Int8(i) }
        return v
    }()
    static let charsForBytes: [Int] = (0 ... blockBytes).map(digitsOfMax)
    static let blockChars = charsForBytes[blockBytes]
    static let bytesForChars: [Int] = {
        var b = [Int](repeating: -1, count: blockChars + 1)
        for (bytes, chars) in charsForBytes.enumerated() { b[chars] = bytes }
        return b
    }()

    static func encode(_ data: Data) -> String {
        let input = [UInt8](data)
        var out = [UInt8](repeating: 0, count: input.count / blockBytes * blockChars + charsForBytes[input.count % blockBytes])
        var limbs = [UInt32](repeating: 0, count: blockBytes / 4)
        var offset = 0
        var end = 0
        while offset < input.count {
            let bytes = min(blockBytes, input.count - offset)
            let count = load(input, offset, bytes, &limbs)
            let start = end
            end += charsForBytes[bytes]
            var pos = end
            while pos > start {
                var group = divide(&limbs, count, by: powers[groupDigits])
                for _ in 0 ..< min(groupDigits, pos - start) {
                    pos -= 1
                    out[pos] = alphabet[Int(group % radix)]
                    group /= radix
                }
            }
            offset += bytes
        }
        return String(decoding: out, as: UTF8.self)
    }

    static func decodedCount(_ length: Int) -> Int? {
        let tail = bytesForChars[length % blockChars]
        return tail < 0 ? nil : length / blockChars * blockBytes + tail
    }

    static func decode(_ text: String) -> Data? {
        let input = Array(text.utf8)
        guard let size = decodedCount(input.count) else { return nil }
        var out = [UInt8](repeating: 0, count: size)
        var limbs = [UInt32](repeating: 0, count: blockBytes / 4)
        var pos = 0
        var offset = 0
        while pos < input.count {
            let chars = min(blockChars, input.count - pos)
            let bytes = bytesForChars[chars]
            let count = (bytes + 3) / 4
            for i in 0 ..< count { limbs[i] = 0 }
            var group = (chars - 1) % groupDigits + 1
            let end = pos + chars
            while pos < end {
                var value: UInt64 = 0
                for _ in 0 ..< group {
                    let digit = values[Int(input[pos])]
                    guard digit >= 0 else { return nil }
                    value = value * radix + UInt64(digit)
                    pos += 1
                }
                guard multiplyAdd(&limbs, count, powers[group], value) == 0 else { return nil }
                group = groupDigits
            }
            let spare = bytes % 4
            guard spare == 0 || limbs[count - 1] >> (8 * spare) == 0 else { return nil }
            store(limbs, bytes, &out, offset)
            offset += bytes
        }
        return Data(out)
    }

    private static func load(_ input: [UInt8], _ offset: Int, _ bytes: Int, _ limbs: inout [UInt32]) -> Int {
        let count = (bytes + 3) / 4
        for i in 0 ..< count { limbs[i] = 0 }
        for i in 0 ..< bytes {
            let p = bytes - 1 - i
            limbs[p >> 2] |= UInt32(input[offset + i]) << (8 * (p & 3))
        }
        return count
    }

    private static func store(_ limbs: [UInt32], _ bytes: Int, _ out: inout [UInt8], _ offset: Int) {
        for i in 0 ..< bytes {
            let p = bytes - 1 - i
            out[offset + i] = UInt8(truncatingIfNeeded: limbs[p >> 2] >> (8 * (p & 3)))
        }
    }

    private static func divide(_ limbs: inout [UInt32], _ count: Int, by divisor: UInt64) -> UInt64 {
        var remainder: UInt64 = 0
        for i in stride(from: count - 1, through: 0, by: -1) {
            let current = remainder << 32 | UInt64(limbs[i])
            limbs[i] = UInt32(current / divisor)
            remainder = current % divisor
        }
        return remainder
    }

    private static func multiplyAdd(_ limbs: inout [UInt32], _ count: Int, _ factor: UInt64, _ addend: UInt64) -> UInt64 {
        var carry = addend
        for i in 0 ..< count {
            let current = UInt64(limbs[i]) * factor + carry
            limbs[i] = UInt32(truncatingIfNeeded: current)
            carry = current >> 32
        }
        return carry
    }

    private static func digitsOfMax(_ bytes: Int) -> Int {
        var limbs = [UInt32](repeating: 0, count: blockBytes / 4)
        let count = load([UInt8](repeating: 0xFF, count: bytes), 0, bytes, &limbs)
        var digits = 0
        while limbs.contains(where: { $0 != 0 }) {
            _ = divide(&limbs, count, by: radix)
            digits += 1
        }
        return digits
    }
}
