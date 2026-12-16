import Foundation

public enum SmartTextStego {
    private static let magic: UInt8 = 0xC6
    public static let maxPayloadBytes = 0x7FFF

    public static func encode(_ data: Data, language: StegoLanguage = .forSystem()) -> String? {
        StegoSafety.firstCleanCover(payload: data.count) { seed in
            encode(data, language: language, seed: seed)
        }
    }

    static func encode(_ data: Data, language: StegoLanguage, seed: Int) -> String {
        precondition(data.count <= maxPayloadBytes, "payload too large for the smart stego frame")
        let g = grammar(language)
        let framed = frameEncode(data, seed: seed)
        let reader = BitReader(framed)
        var bodies: [String] = []
        while reader.position < reader.total {
            let openerIdx = reader.read(g.openerBits)
            let structure = g.structures[g.structOf[openerIdx]]
            var parts: [String] = []
            parts.reserveCapacity(structure.count)
            for element in structure {
                switch element {
                case .literal(let word):
                    parts.append(word)
                case .slot(let type):
                    parts.append(g.slots[type][reader.read(g.slotBits[type])])
                }
            }
            bodies.append(render(opener: g.openers[openerIdx], kind: g.openerKind[openerIdx],
                                 parts: parts, style: g.style))
        }
        return assemble(bodies, seed: seed, style: g.style)
    }

    public static func decode(_ text: String) -> Data? {
        frames(text, limit: 1).first
    }

    static func frames(_ text: String, limit: Int) -> [Data] {
        var found: [Data] = []
        guard limit > 0 else { return found }
        let tokens = tokenize(text)
        guard !tokens.isEmpty else { return found }
        for g in grammars {
            collect(tokens, grammar: g, into: &found, limit: limit)
            if found.count == limit { break }
        }
        return found
    }

    private static func collect(_ rawTokens: [String], grammar g: Grammar, into found: inout [Data], limit: Int) {
        guard g.style.unit > 1 else {
            scanStarts(rawTokens.filter { g.vocab.contains($0) }, grammar: g, into: &found, limit: limit)
            return
        }
        let chars = rawTokens.filter { g.charVocab.contains($0) }
        guard chars.count >= g.style.unit else { return }
        for alignment in 0 ..< g.style.unit {
            scanStarts(group(chars, unit: g.style.unit, from: alignment), grammar: g, into: &found, limit: limit)
            if found.count == limit { return }
        }
    }

    private static func group(_ chars: [String], unit: Int, from alignment: Int) -> [String] {
        var symbols: [String] = []
        symbols.reserveCapacity(max(0, (chars.count - alignment) / unit))
        var i = alignment
        while i + unit <= chars.count {
            symbols.append(chars[i ..< i + unit].joined())
            i += unit
        }
        return symbols
    }

    private static func scanStarts(_ tokens: [String], grammar g: Grammar, into found: inout [Data], limit: Int) {
        let starts = g.style.unit > 1 ? hanResyncStarts : resyncStarts
        var tried = 0
        for start in tokens.indices where g.openerIndex[tokens[start]] != nil {
            if let data = decodeFrom(tokens, start: start, grammar: g) {
                found.append(data)
                if found.count == limit { return }
            }
            tried += 1
            if tried >= starts { return }
        }
    }

    private static func decodeFrom(_ tokens: [String], start: Int, grammar g: Grammar) -> Data? {
        var pos = start
        let writer = BitWriter()
        var sentences = 0
        while pos < tokens.count {
            guard let openerIdx = g.openerIndex[tokens[pos]] else { break }
            var pending: [(value: Int, bits: Int)] = [(openerIdx, g.openerBits)]
            var next = pos + 1
            var complete = true
            for element in g.structures[g.structOf[openerIdx]] {
                switch element {
                case .literal(let word):
                    if next < tokens.count, tokens[next] == word { next += 1 } else { complete = false }
                case .slot(let type):
                    if next < tokens.count, let idx = g.slotIndex[type][tokens[next]] {
                        pending.append((idx, g.slotBits[type]))
                        next += 1
                    } else {
                        complete = false
                    }
                }
                if !complete { break }
            }
            if !complete { break }
            for item in pending { writer.append(item.value, bits: item.bits) }
            pos = next
            sentences += 1
        }
        guard sentences > 0 else { return nil }
        return frameDecode(writer.bytes)
    }

    private static let resyncStarts = 3
    private static let hanResyncStarts = 8

    private static let commaBefore: Set<String> = ["but", "so", "yet", "then", "while", "because", "though", "aber", "denn", "sondern", "и", "но", "а", "затем", "потом", "пока", "когда", "поэтому", "\u{800C}\u{4E14}", "\u{4F46}\u{662F}", "\u{7136}\u{540E}", "\u{56E0}\u{6B64}", "\u{0627}\u{0645}\u{0627}", "\u{0648}\u{0644}\u{06CC}", "\u{067E}\u{0633}", "mas", "por\u{00E9}m", "ent\u{00E3}o", "porque", "pois", "contudo", "todavia", "pero", "aunque", "pues", "mientras", "luego", "entonces"]

    struct Style {
        let unit: Int
        let space: String
        let comma: String
        let stop: String
        let bang: String
        var bangOpen = ""

        static let latin = Style(unit: 1, space: " ", comma: ",", stop: ".", bang: "!")
        static let han = Style(unit: 2, space: "", comma: "\u{FF0C}", stop: "\u{3002}", bang: "\u{FF01}")
        static let persian = Style(unit: 1, space: " ", comma: "\u{060C}", stop: ".", bang: "!")
        static let spanish = Style(unit: 1, space: " ", comma: ",", stop: ".", bang: "!", bangOpen: "\u{00A1}")
    }

    private static func render(opener: String, kind: Int, parts: [String], style: Style) -> String {
        var sentence = style.unit > 1 ? opener : opener.prefix(1).uppercased() + opener.dropFirst()
        if kind == 0 { sentence += style.comma }
        for part in parts {
            if commaBefore.contains(part) { sentence += style.comma }
            sentence += style.space + part
        }
        return sentence
    }

    private static func assemble(_ bodies: [String], seed: Int, style: Style) -> String {
        var x = (seed ^ 0x3B) & 0xFF
        func next() -> Int {
            x = (x * 197 + 91) & 0xFF
            return x
        }
        var out = ""
        for (i, body) in bodies.enumerated() {
            if i > 0 { out += next() % 7 == 0 ? "\n" : style.space }
            out += next() % 10 == 9 ? style.bangOpen + body + style.bang : body + style.stop
        }
        return out
    }

    private static func frameEncode(_ data: Data, seed: Int) -> [UInt8] {
        var inner = [UInt8]()
        inner.reserveCapacity(4 + data.count)
        inner.append(magic)
        if data.count <= 0x7F {
            inner.append(UInt8(data.count))
        } else {
            inner.append(UInt8(0x80 | (data.count >> 8)))
            inner.append(UInt8(data.count & 0xFF))
        }
        inner.append(contentsOf: data)
        inner.append(crc8(inner, 0, inner.count))

        var framed = [UInt8]()
        framed.reserveCapacity(1 + inner.count)
        framed.append(UInt8(seed & 0xFF))
        var x = seed & 0xFF
        for byte in inner {
            x = (x * 197 + 91) & 0xFF
            framed.append(byte ^ UInt8(x))
        }
        return framed
    }

    private static func frameDecode(_ bytes: [UInt8]) -> Data? {
        guard bytes.count >= 4 else { return nil }
        var x = Int(bytes[0])
        var inner = [UInt8]()
        inner.reserveCapacity(bytes.count - 1)
        for i in 1 ..< bytes.count {
            x = (x * 197 + 91) & 0xFF
            inner.append(bytes[i] ^ UInt8(x))
        }
        guard inner[0] == magic else { return nil }
        let b1 = Int(inner[1])
        let n: Int
        let offset: Int
        if b1 < 0x80 {
            n = b1
            offset = 2
        } else {
            guard inner.count >= 3 else { return nil }
            n = ((b1 & 0x7F) << 8) | Int(inner[2])
            offset = 3
        }
        guard inner.count >= offset + n + 1 else { return nil }
        guard inner[offset + n] == crc8(inner, 0, offset + n) else { return nil }
        return Data(inner[offset ..< offset + n])
    }

    private static func crc8(_ data: [UInt8], _ from: Int, _ to: Int) -> UInt8 {
        var crc = 0
        for i in from ..< to {
            crc ^= Int(data[i])
            for _ in 0 ..< 8 {
                crc = (crc & 0x80) != 0 ? ((crc << 1) ^ 0x07) & 0xFF : (crc << 1) & 0xFF
            }
        }
        return UInt8(crc)
    }

    private static func tokenize(_ text: String) -> [String] { StegoTokenizer.split(text) }

    private static let englishGrammar = Grammar(SmartStegoData.english, style: .latin)
    private static let russianGrammar = Grammar(SmartStegoData.russian, style: .latin)
    private static let germanGrammar = Grammar(SmartStegoData.german, style: .latin)
    private static let chineseGrammar = Grammar(SmartStegoData.chinese, style: .han)
    private static let persianGrammar = Grammar(SmartStegoData.persian, style: .persian)
    private static let portugueseGrammar = Grammar(SmartStegoData.portuguese, style: .latin)
    private static let spanishGrammar = Grammar(SmartStegoData.spanish, style: .spanish)
    private static let grammars = [englishGrammar, russianGrammar, germanGrammar, chineseGrammar,
                                   persianGrammar, portugueseGrammar, spanishGrammar]

    private static func grammar(_ language: StegoLanguage) -> Grammar {
        switch language {
        case .russian: return russianGrammar
        case .german: return germanGrammar
        case .chinese: return chineseGrammar
        case .persian: return persianGrammar
        case .portuguese: return portugueseGrammar
        case .spanish: return spanishGrammar
        case .english: return englishGrammar
        }
    }

    private struct Grammar {
        enum Element {
            case literal(String)
            case slot(Int)
        }

        let openers: [String]
        let openerKind: [Int]
        let structOf: [Int]
        let slots: [[String]]
        let structures: [[Element]]
        let openerBits: Int
        let slotBits: [Int]
        let openerIndex: [String: Int]
        let slotIndex: [[String: Int]]
        let vocab: Set<String>
        let charVocab: Set<String>
        let style: Style

        init(_ raw: SmartStegoData.Grammar, style: Style) {
            self.style = style
            let normalizedOpeners = raw.openers.map { $0.precomposedStringWithCanonicalMapping }
            let normalizedSlots = raw.slots.map { $0.map { $0.precomposedStringWithCanonicalMapping } }
            openers = normalizedOpeners
            openerKind = raw.openerKind
            structOf = raw.structOf
            slots = normalizedSlots
            openerBits = Grammar.bits(normalizedOpeners.count)
            slotBits = normalizedSlots.map { Grammar.bits($0.count) }
            structures = raw.structures.map { row in
                row.map { token -> Element in
                    if token.hasPrefix("#") { return .slot(Int(token.dropFirst())!) }
                    return .literal(token.precomposedStringWithCanonicalMapping)
                }
            }
            var openerMap = [String: Int](minimumCapacity: normalizedOpeners.count)
            for (i, word) in normalizedOpeners.enumerated() { openerMap[word.lowercased()] = i }
            openerIndex = openerMap
            slotIndex = normalizedSlots.map { list in
                var map = [String: Int](minimumCapacity: list.count)
                for (i, word) in list.enumerated() { map[word.lowercased()] = i }
                return map
            }
            var allWords = Set(normalizedOpeners.map { $0.lowercased() })
            for list in normalizedSlots { allWords.formUnion(list.map { $0.lowercased() }) }
            for row in structures {
                for element in row {
                    if case .literal(let word) = element { allWords.insert(word.lowercased()) }
                }
            }
            vocab = allWords
            if style.unit > 1 {
                var characters = Set<String>()
                for word in allWords {
                    for character in word { characters.insert(String(character)) }
                }
                charVocab = characters
            } else {
                charVocab = []
            }
        }

        static func bits(_ n: Int) -> Int {
            precondition(n > 0 && (n & (n - 1)) == 0, "grammar list size must be a power of two")
            return n.trailingZeroBitCount
        }
    }

    private final class BitReader {
        private let bytes: [UInt8]
        let total: Int
        private(set) var position = 0

        init(_ bytes: [UInt8]) {
            self.bytes = bytes
            total = bytes.count * 8
        }

        func read(_ n: Int) -> Int {
            var value = 0
            for _ in 0 ..< n {
                let bit = position < total ? Int((bytes[position >> 3] >> (7 - (position & 7))) & 1) : 0
                value = (value << 1) | bit
                position += 1
            }
            return value
        }
    }

    private final class BitWriter {
        private var out = [UInt8]()
        private var current = 0
        private var count = 0

        func append(_ value: Int, bits n: Int) {
            var i = n - 1
            while i >= 0 {
                current = (current << 1) | ((value >> i) & 1)
                count += 1
                if count == 8 {
                    out.append(UInt8(current))
                    current = 0
                    count = 0
                }
                i -= 1
            }
        }

        var bytes: [UInt8] {
            if count > 0 { return out + [UInt8((current << (8 - count)) & 0xFF)] }
            return out
        }
    }
}
