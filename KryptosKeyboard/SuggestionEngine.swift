import Foundation

final class SuggestionEngine: @unchecked Sendable {
    static let shared = SuggestionEngine()
    private init() {}

    private struct Dict {
        let rank: [String: Int]
        let sorted: [String]
        let size: Int
        let capitalized: Set<String>

        init(byFrequency: [String]) {
            var r = [String: Int](minimumCapacity: byFrequency.count * 2)
            var caps: Set<String> = []
            for (i, raw) in byFrequency.enumerated() {
                let w = raw.lowercased()
                guard r[w] == nil else { continue }
                r[w] = i
                if raw.first?.isUppercase == true { caps.insert(w) }
            }
            rank = r
            sorted = r.keys.sorted()
            size = max(1, r.count)
            capitalized = caps
        }

        func display(_ w: String) -> String {
            guard capitalized.contains(w), let f = w.first else { return w }
            return f.uppercased() + w.dropFirst()
        }

        func contains(_ word: String) -> Bool { rank[word] != nil }

        private func lowerBound(_ prefix: String) -> Int {
            var lo = 0, hi = sorted.count
            while lo < hi {
                let mid = (lo + hi) / 2
                if sorted[mid] < prefix { lo = mid + 1 } else { hi = mid }
            }
            return lo
        }

        func isPrefix(_ prefix: String) -> Bool {
            guard !prefix.isEmpty else { return false }
            let lo = lowerBound(prefix)
            return lo < sorted.count && sorted[lo].hasPrefix(prefix)
        }

        func complete(_ prefix: String, limit: Int) -> [String] {
            guard !prefix.isEmpty, limit > 0 else { return [] }
            var words = [String](repeating: "", count: limit)
            var ranks = [Int](repeating: .max, count: limit)
            var kept = 0
            var i = lowerBound(prefix)
            while i < sorted.count, sorted[i].hasPrefix(prefix) {
                let w = sorted[i]
                i += 1
                guard w.count > prefix.count else { continue }
                let r = rank[w] ?? .max
                if kept == limit, r >= ranks[limit - 1] { continue }
                var at = kept < limit ? kept : limit - 1
                while at > 0, ranks[at - 1] > r {
                    ranks[at] = ranks[at - 1]
                    words[at] = words[at - 1]
                    at -= 1
                }
                ranks[at] = r
                words[at] = w
                if kept < limit { kept += 1 }
            }
            return Array(words[0 ..< kept])
        }
    }

    struct Lexicon {
        let chars: [UInt16]
        let starts: [Int32]
        let ranks: [Int32]

        static let noRank = Int32.max

        var size: Int { starts.count - 1 }

        func len(_ j: Int) -> Int { Int(starts[j + 1] - starts[j]) }
        func charAt(_ j: Int, _ p: Int) -> UInt16 { chars[Int(starts[j]) + p] }
        func rank(_ j: Int) -> Int32 { ranks[j] }

        func word(_ j: Int) -> String {
            chars.withUnsafeBufferPointer {
                String(utf16CodeUnits: $0.baseAddress! + Int(starts[j]), count: len(j))
            }
        }

        func contains(_ w: String) -> Bool {
            guard size > 0 else { return false }
            let t = Array(w.utf16)
            var lo = 0, hi = size - 1
            while lo <= hi {
                let mid = (lo + hi) / 2
                let c = cmpWord(mid, t)
                if c == 0 { return true }
                if c < 0 { lo = mid + 1 } else { hi = mid - 1 }
            }
            return false
        }

        private func cmpWord(_ j: Int, _ t: [UInt16]) -> Int {
            let from = Int(starts[j]), to = Int(starts[j + 1])
            var i = from, k = 0
            while i < to, k < t.count {
                if chars[i] != t[k] { return chars[i] < t[k] ? -1 : 1 }
                i += 1; k += 1
            }
            return (to - from) - t.count
        }

        func childEnd(_ from: Int, _ hi: Int, _ p: Int, _ c: UInt16) -> Int {
            var lo = from + 1
            var h = hi
            while lo < h {
                let mid = (lo + h) / 2
                if charAt(mid, p) <= c { lo = mid + 1 } else { h = mid }
            }
            return lo
        }

        func findChild(_ lo: Int, _ hi: Int, _ p: Int, _ c: UInt16) -> (Int, Int)? {
            var a = lo + (len(lo) == p ? 1 : 0)
            var b = hi
            while a < b {
                let mid = (a + b) / 2
                if charAt(mid, p) < c { a = mid + 1 } else { b = mid }
            }
            guard a < hi, charAt(a, p) == c else { return nil }
            return (a, childEnd(a, hi, p, c))
        }

        private static func decodeUTF16(_ bytes: UnsafeBufferPointer<UInt8>, _ from: Int, _ to: Int,
                                        into out: inout [UInt16]) {
            var i = from
            while i < to {
                let b = bytes[i]
                if b < 0x80 {
                    out.append(UInt16(b)); i += 1
                } else if b < 0xE0 {
                    guard i + 1 < to else { return }
                    out.append(UInt16(UInt32(b & 0x1F) << 6 | UInt32(bytes[i + 1] & 0x3F)))
                    i += 2
                } else if b < 0xF0 {
                    guard i + 2 < to else { return }
                    let scalar = UInt32(b & 0x0F) << 12 | UInt32(bytes[i + 1] & 0x3F) << 6 | UInt32(bytes[i + 2] & 0x3F)
                    out.append(UInt16(scalar)); i += 3
                } else {
                    guard i + 3 < to else { return }
                    let scalar = UInt32(b & 0x07) << 18 | UInt32(bytes[i + 1] & 0x3F) << 12
                        | UInt32(bytes[i + 2] & 0x3F) << 6 | UInt32(bytes[i + 3] & 0x3F)
                    let v = scalar - 0x10000
                    out.append(UInt16(0xD800 + (v >> 10)))
                    out.append(UInt16(0xDC00 + (v & 0x3FF)))
                    i += 4
                }
            }
        }

        private static func compareUnits(_ a: [UInt16], _ b: [UInt16]) -> Int {
            var i = 0
            while i < a.count, i < b.count {
                if a[i] != b[i] { return a[i] < b[i] ? -1 : 1 }
                i += 1
            }
            return a.count - b.count
        }

        static func build(dictSorted: [String], rankOf: (String) -> Int32, vocab: Data) -> Lexicon {
            var dictChars = 0
            for w in dictSorted { dictChars += w.utf16.count }

            var chars: [UInt16] = []
            var starts: [Int32] = [0]
            var ranks: [Int32] = []
            var di = 0
            var dw: [UInt16] = di < dictSorted.count ? Array(dictSorted[di].utf16) : []

            func appendDict() {
                chars.append(contentsOf: dw)
                ranks.append(rankOf(dictSorted[di]))
                starts.append(Int32(chars.count))
                di += 1
                dw = di < dictSorted.count ? Array(dictSorted[di].utf16) : []
            }

            func appendLine(_ line: [UInt16]) {
                chars.append(contentsOf: line)
                ranks.append(noRank)
                starts.append(Int32(chars.count))
            }

            vocab.withUnsafeBytes { raw in
                let bytes = raw.bindMemory(to: UInt8.self)
                let n = bytes.count
                var scalars = 0
                var lines = 0
                var i = 0
                while i < n {
                    let b = bytes[i]
                    if b == 0x0A { lines += 1 } else if (b & 0xC0) != 0x80 { scalars += 1 }
                    i += 1
                }
                if n > 0, bytes[n - 1] != 0x0A { lines += 1 }
                chars.reserveCapacity(scalars + dictChars)
                starts.reserveCapacity(dictSorted.count + lines + 1)
                ranks.reserveCapacity(dictSorted.count + lines)

                var line: [UInt16] = []
                line.reserveCapacity(64)
                var pos = 0
                while pos < n || di < dictSorted.count {
                    if pos >= n { appendDict(); continue }
                    var end = pos
                    while end < n, bytes[end] != 0x0A { end += 1 }
                    if end == pos { pos = end + 1; continue }
                    line.removeAll(keepingCapacity: true)
                    decodeUTF16(bytes, pos, end, into: &line)
                    if di >= dictSorted.count { appendLine(line); pos = end + 1; continue }
                    let c = compareUnits(line, dw)
                    if c < 0 { appendLine(line); pos = end + 1 }
                    else if c > 0 { appendDict() }
                    else { appendDict(); pos = end + 1 }
                }
            }
            return Lexicon(chars: chars, starts: starts, ranks: ranks)
        }
    }

    private struct Bigrams {
        let rank: [String: Int]
        let next: [String: [String]]
        let vocab: Set<String>
        let size: Int

        init(lines: [String]) {
            var r: [String: Int] = [:]
            var n: [String: [String]] = [:]
            var v: Set<String> = []
            var i = 0
            for line in lines {
                let parts = line.trimmingCharacters(in: .whitespaces).split(separator: " ")
                guard parts.count == 2 else { continue }
                let a = String(parts[0]), b = String(parts[1])
                let key = "\(a) \(b)"
                guard r[key] == nil else { continue }
                r[key] = i
                n[a, default: []].append(b)
                v.insert(a); v.insert(b)
                i += 1
            }
            rank = r
            next = n
            vocab = v
            size = max(1, i)
        }
    }

    private static let ruRows = ["йцукенгшщзх", "фывапролджэ", "ячсмитьбю"]
    private static let enRows = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]
    private static let deRows = ["qwertzuiopü", "asdfghjklöä", "yxcvbnmß"]
    private static let faRows = ["ضصثقفغعهخحجچ", "شسیبلاتنمکگ", "ظطژزرذدپوآ"]
    private static let ptRows = enRows
    private static let esRows = ["qwertyuiop", "asdfghjklñ", "zxcvbnm"]

    private static func buildConfusable(_ groups: [String]) -> Set<String> {
        var out: Set<String> = []
        for group in groups {
            for a in group {
                for b in group where a != b { out.insert("\(a)\(b)") }
            }
        }
        return out
    }

    private static func buildNeighbors(_ rows: [String]) -> [Character: Set<Character>] {
        let grid = rows.map(Array.init)
        var map: [Character: Set<Character>] = [:]
        for (r, row) in grid.enumerated() {
            for (c, ch) in row.enumerated() {
                var set = map[ch] ?? []
                if c > 0 { set.insert(row[c - 1]) }
                if c < row.count - 1 { set.insert(row[c + 1]) }
                for nr in [r - 1, r + 1] where grid.indices.contains(nr) {
                    for nc in [c - 1, c, c + 1] where grid[nr].indices.contains(nc) {
                        set.insert(grid[nr][nc])
                    }
                }
                map[ch] = set
            }
        }
        return map
    }

    private static let ruNeighbors = buildNeighbors(ruRows)
    private static let enNeighbors = buildNeighbors(enRows)
    private static let ptNeighbors = buildNeighbors(ptRows)
    private static let esNeighbors = buildNeighbors(esRows)
    private static let deNeighbors = buildNeighbors(deRows)
    private static let faNeighbors = buildNeighbors(faRows)

    private static let ruConfusable: Set<String> = ["еи", "ие", "ао", "оа", "ея", "яе", "ьъ", "ъь"]
    private static let deConfusable: Set<String> = ["äa", "aä", "öo", "oö", "üu", "uü", "ßs", "sß", "ei", "ie"]
    private static let faConfusable: Set<String> = buildConfusable(["سصث", "زذضظ", "تط", "هح", "قغ", "اآ", "یئ", "وؤ"])
    private static let ptConfusable: Set<String> = buildConfusable(["aáàâã", "eéê", "ií", "oóôõ", "uú", "cç", "sç", "sz", "gj"])
    private static let esAccents: Set<String> = buildConfusable(["aá", "eé", "ií", "oó", "uúü", "nñ"])
    private static let esConfusable: Set<String> = buildConfusable(["bv", "szc", "gj"])
    private static let esMarked: [Character: [Character]] = ["a": ["á"], "e": ["é"], "i": ["í"], "o": ["ó"], "u": ["ú", "ü"], "n": ["ñ"]]
    private static let enVowels: Set<Character> = ["a", "e", "i", "o", "u"]
    private static let deVowels: Set<Character> = ["a", "e", "i", "o", "u", "ä", "ö", "ü"]
    private static let ptVowels: Set<Character> = ["a", "e", "i", "o", "u", "á", "à", "â", "ã", "é", "ê", "í", "ó", "ô", "õ", "ú"]
    private static let esVowels: Set<Character> = ["a", "e", "i", "o", "u", "á", "é", "í", "ó", "ú", "ü"]

    private static let ruAlphabet = Array("абвгдеёжзийклмнопрстуфхцчшщъыьэюя")
    private static let enAlphabet = Array("abcdefghijklmnopqrstuvwxyz")
    private static let deAlphabet = Array("abcdefghijklmnopqrstuvwxyzäöüß")
    private static let faAlphabet = Array("آابپتثجچحخدذرزژسشصضطظعغفقکگلمنوهیءئؤ")
    private static let ptAlphabet = Array("abcdefghijklmnopqrstuvwxyzáàâãçéêíóôõú")
    private static let esAlphabet = Array("abcdefghijklmnopqrstuvwxyzáéíóúüñ")

    private static let startToken = "^"
    private static let ruCommon = ["привет", "да", "нет", "спасибо", "как", "хорошо", "я", "что"]
    private static let enCommon = ["hi", "yes", "no", "thanks", "how", "okay", "i", "the"]
    private static let deCommon = ["hallo", "ja", "nein", "danke", "wie", "gut", "ich", "das"]
    private static let faCommon = ["سلام", "بله", "نه", "ممنون", "چطوری", "خوبم", "من", "که"]
    private static let ptCommon = ["oi", "sim", "não", "obrigado", "como", "bom", "eu", "que"]
    private static let esCommon = ["hola", "sí", "no", "gracias", "cómo", "bien", "yo", "que"]

    private static func alphabet(_ code: String) -> [Character] {
        switch code {
        case "ru": return ruAlphabet
        case "de": return deAlphabet
        case "fa": return faAlphabet
        case "pt": return ptAlphabet
        case "es": return esAlphabet
        default: return enAlphabet
        }
    }

    private static func neighbors(_ code: String) -> [Character: Set<Character>] {
        switch code {
        case "ru": return ruNeighbors
        case "de": return deNeighbors
        case "fa": return faNeighbors
        case "pt": return ptNeighbors
        case "es": return esNeighbors
        default: return enNeighbors
        }
    }

    private static func common(_ code: String) -> [String] {
        switch code {
        case "ru": return ruCommon
        case "de": return deCommon
        case "fa": return faCommon
        case "pt": return ptCommon
        case "es": return esCommon
        default: return enCommon
        }
    }

    private static func confusable(_ code: String) -> Set<String> {
        switch code {
        case "ru": return ruConfusable
        case "de": return deConfusable
        case "fa": return faConfusable
        case "pt": return ptConfusable
        case "es": return esConfusable
        default: return []
        }
    }

    private static func vowels(_ code: String) -> Set<Character> {
        switch code {
        case "ru", "fa": return []
        case "de": return deVowels
        case "pt": return ptVowels
        case "es": return esVowels
        default: return enVowels
        }
    }

    static func isLatin(_ code: String) -> Bool { code != "ru" && code != "fa" }

    private let lock = NSLock()
    private var dicts: [String: Dict] = [:]
    private var bigramTables: [String: Bigrams] = [:]
    private var lexicons: [String: Lexicon] = [:]
    private var loadStarted = false
    private var wipeGeneration = 0
    private var claimedLanguages: Set<String> = []
    private var loadedLanguages: Set<String> = []

    static let supportedLanguages: Set<String> = ["en", "ru", "de", "fa", "pt", "es"]

    private static func buildLexicon(_ dict: Dict, _ vocab: Data) -> Lexicon {
        Lexicon.build(
            dictSorted: dict.sorted,
            rankOf: { dict.rank[$0].map(Int32.init) ?? Lexicon.noRank },
            vocab: vocab,
        )
    }

    func warmUp(languages: Set<String>, typingAids: Bool) {
        let wanted = typingAids ? languages.intersection(Self.supportedLanguages) : []
        lock.lock()
        let toLoad = wanted.subtracting(claimedLanguages)
        claimedLanguages.formUnion(toLoad)
        let needPersonal = typingAids && !loadStarted
        if needPersonal { loadStarted = true }
        let generation = wipeGeneration
        lock.unlock()
        guard !toLoad.isEmpty || needPersonal else { return }
        DispatchQueue.global(qos: .utility).async { [self] in
            func read(_ name: String) -> [String] {
                let data = readData(name)
                guard !data.isEmpty else { return [] }
                var lines: [String] = []
                lines.reserveCapacity(data.count / 12)
                data.withUnsafeBytes { raw in
                    guard let base = raw.bindMemory(to: UInt8.self).baseAddress else { return }
                    var start = 0
                    for i in 0 ..< raw.count where base[i] == 0x0A {
                        if i > start {
                            lines.append(String(decoding: UnsafeBufferPointer(start: base + start, count: i - start),
                                                as: UTF8.self))
                        }
                        start = i + 1
                    }
                    if start < raw.count {
                        lines.append(String(decoding: UnsafeBufferPointer(start: base + start, count: raw.count - start),
                                            as: UTF8.self))
                    }
                }
                return lines
            }
            func readData(_ name: String) -> Data {
                guard let url = Bundle.main.url(forResource: name, withExtension: "txt"),
                      let d = try? Data(contentsOf: url, options: .mappedIfSafe) else { return Data() }
                return d
            }
            func load(_ code: String) -> (Dict, Bigrams, Lexicon) {
                let dict = Dict(byFrequency: read("dict-\(code)"))
                let pairs = Bigrams(lines: read("bigrams-\(code)"))
                let forms = Self.buildLexicon(dict, readData("vocab-\(code)"))
                return (dict, pairs, forms)
            }

            if needPersonal {
                let stored = SecureBlob.read(Self.storeKey)
                let personal = Self.decodePersonal(stored)
                lock.lock()
                if wipeGeneration == generation, !loadedFromStore, words.isEmpty, bigrams.isEmpty {
                    words = personal.words
                    bigrams = personal.bigrams
                    loadedFromStore = stored != nil
                }
                lock.unlock()
            }

            for code in toLoad.sorted() {
                let (dict, pairs, forms) = load(code)
                lock.lock()
                dicts[code] = dict
                bigramTables[code] = pairs
                lexicons[code] = forms
                loadedLanguages.insert(code)
                lock.unlock()
            }
        }
    }

    /// Frees the dictionaries of every language except the one being typed in. A keyboard
    /// extension has a small memory budget and each language costs several megabytes.
    func evictLanguages(keeping code: String) {
        lock.lock()
        defer { lock.unlock() }
        let dropped = loadedLanguages.subtracting([code])
        guard !dropped.isEmpty else { return }
        for language in dropped {
            dicts[language] = nil
            bigramTables[language] = nil
            lexicons[language] = nil
        }
        loadedLanguages.subtract(dropped)
        claimedLanguages.subtract(dropped)
    }

    static let storeKey = TypingMemory.wordsKey
    private static let maxWords = 800
    private static let maxBigrams = 1600

    private struct Personal: Codable {
        var words: [String: Int] = [:]
        var bigrams: [String: Int] = [:]
    }

    private var words: [String: Int] = [:]
    private var bigrams: [String: Int] = [:]
    private var sessionWords: [String: Int] = [:]
    private var sessionBigrams: [String: Int] = [:]
    private var dirty = false
    private var loadedFromStore = false

    private static func decodePersonal(_ data: Data?) -> Personal {
        guard let data, let p = try? JSONDecoder().decode(Personal.self, from: data) else { return Personal() }
        return p
    }

    func forgetTypingSession() {
        lock.lock()
        defer { lock.unlock() }
        guard !sessionWords.isEmpty || !sessionBigrams.isEmpty else { return }
        for (word, count) in sessionWords {
            let left = (words[word] ?? 0) - count
            if left > 0 { words[word] = left } else { words[word] = nil }
        }
        for (key, count) in sessionBigrams {
            let left = (bigrams[key] ?? 0) - count
            if left > 0 { bigrams[key] = left } else { bigrams[key] = nil }
        }
        sessionWords.removeAll()
        sessionBigrams.removeAll()
        sessionSkip.removeAll()
        dirty = true
    }

    func dropIfStoreGone() {
        lock.lock()
        let hadCopy = loadedFromStore
        lock.unlock()
        guard hadCopy, SharedStore.read(Self.storeKey) == nil else { return }
        dropEverything()
    }

    func dropEverything() {
        lock.lock()
        defer { lock.unlock() }
        wipeGeneration &+= 1
        words.removeAll()
        bigrams.removeAll()
        sessionWords.removeAll()
        sessionBigrams.removeAll()
        sessionSkip.removeAll()
        loadedFromStore = false
        dirty = false
    }

    func persist() {
        lock.lock()
        defer { lock.unlock() }
        guard dirty else { return }
        guard SharedStore.isShared else {
            SharedStore.delete(Self.storeKey)
            loadedFromStore = false
            dirty = false
            return
        }
        if loadedFromStore, SharedStore.read(Self.storeKey) == nil {
            words = [:]
            bigrams = [:]
            sessionWords.removeAll()
            sessionBigrams.removeAll()
            loadedFromStore = false
            dirty = false
            return
        }
        guard let d = try? JSONEncoder().encode(Personal(words: words, bigrams: bigrams)),
              SecureBlob.write(Self.storeKey, d) else { return }
        loadedFromStore = true
        dirty = false
    }

    private func decay(_ map: inout [String: Int]) {
        map = map.compactMapValues { $0 / 2 == 0 ? nil : $0 / 2 }
    }

    func learn(_ rawWord: String, previous rawPrevious: String?) {
        guard let word = Self.normalize(rawWord), word.count >= 2 else { return }
        lock.lock()
        defer { lock.unlock() }
        words[word, default: 0] += 1
        sessionWords[word, default: 0] += 1
        if words.count > Self.maxWords { decay(&words) }
        let key = rawPrevious.flatMap(Self.normalize).map { "\($0) \(word)" }
            ?? "\(Self.startToken) \(word)"
        bigrams[key, default: 0] += 1
        sessionBigrams[key, default: 0] += 1
        if bigrams.count > Self.maxBigrams { decay(&bigrams) }
        dirty = true
    }

    private var sessionSkip: Set<String> = []
    private static let sessionSkipCap = 128

    func noteUndoneCorrection(_ rawWord: String) {
        guard let word = Self.normalize(rawWord) else { return }
        lock.lock()
        defer { lock.unlock() }
        if sessionSkip.count >= Self.sessionSkipCap { sessionSkip.removeAll(keepingCapacity: true) }
        sessionSkip.insert(word)
    }

    func noteRejectedCorrection(_ rawWord: String) {
        guard let word = Self.normalize(rawWord), word.count >= 2 else { return }
        lock.lock()
        defer { lock.unlock() }
        words[word, default: 0] += 2
        sessionWords[word, default: 0] += 2
        dirty = true
    }

    private static func normalize(_ raw: String) -> String? {
        let w = raw.trimmingCharacters(in: .whitespaces).lowercased()
        guard !w.isEmpty, w.count <= 32,
              let first = w.first, first.isLetter,
              w.allSatisfy({ $0.isLetter || $0 == "'" || $0 == "-" || $0 == "’" }) else { return nil }
        return w
    }

    private struct Lang {
        let code: String
        let dict: Dict
        let bigrams: Bigrams?
        let lex: Lexicon?
        let alphabet: [Character]


        func knows(_ w: String) -> Bool { dict.contains(w) || lex?.contains(w) == true }
    }

    static func isPersianLetter(_ c: Character) -> Bool {
        guard let v = c.unicodeScalars.first?.value else { return false }
        return v >= 0x0600 && v <= 0x06FF
    }

    private static func codeFor(firstChar: Character?, active: String) -> String {
        guard let c = firstChar else { return active }
        if ("а"..."я").contains(c) || ("А"..."Я").contains(c) || c == "ё" || c == "Ё" { return "ru" }
        if "äöüßÄÖÜ".contains(c) { return "de" }
        if isPersianLetter(c) { return "fa" }
        if ("a"..."z").contains(c) || ("A"..."Z").contains(c) { return isLatin(active) ? active : "en" }
        return active
    }

    private func langFor(firstChar: Character?, active: String) -> Lang? {
        let code = Self.codeFor(firstChar: firstChar, active: active)
        guard let dict = dicts[code] else { return nil }
        return Lang(code: code, dict: dict, bigrams: bigramTables[code], lex: lexicons[code],
                    alphabet: Self.alphabet(code))
    }

    private static func toU16(_ c: Character) -> UInt16 {
        guard let scalar = c.unicodeScalars.first, scalar.value <= 0xFFFF else { return 0 }
        return UInt16(scalar.value)
    }

    private static let alphabetUnitsByCode: [String: [UInt16]] =
        Dictionary(uniqueKeysWithValues: supportedLanguages.map { ($0, alphabet($0).map(toU16)) })

    private static func neighborsU(_ code: String) -> [UInt16: Set<UInt16>] {
        var m: [UInt16: Set<UInt16>] = [:]
        for (k, v) in neighbors(code) { m[toU16(k)] = Set(v.map(toU16)) }
        return m
    }

    private static func confusableU(_ code: String) -> Set<UInt32> { pairUnits(confusable(code)) }

    private static func pairUnits(_ pairs: Set<String>) -> Set<UInt32> {
        Set(pairs.map { pair -> UInt32 in
            let u = Array(pair.utf16)
            return (UInt32(u[0]) << 16) | UInt32(u[1])
        })
    }

    private static let esAccentsU = pairUnits(esAccents)

    private static let neighborsByCode: [String: [UInt16: Set<UInt16>]] =
        Dictionary(uniqueKeysWithValues: supportedLanguages.map { ($0, neighborsU($0)) })
    private static let confusableByCode: [String: Set<UInt32>] =
        Dictionary(uniqueKeysWithValues: supportedLanguages.map { ($0, confusableU($0)) })
    private static let vowelsByCode: [String: Set<UInt16>] =
        Dictionary(uniqueKeysWithValues: supportedLanguages.map { ($0, Set(vowels($0).map(toU16))) })

    private static let yeU: UInt16 = 0x0435
    private static let yoU: UInt16 = 0x0451

    private static func subAdjustU(_ orig: UInt16, _ a: UInt16, code: String) -> Double {
        if (orig == yeU && a == yoU) || (orig == yoU && a == yeU) { return subYo }
        if code == "es", esAccentsU.contains((UInt32(orig) << 16) | UInt32(a)) { return subEsAccent }
        if confusableByCode[code]?.contains((UInt32(orig) << 16) | UInt32(a)) == true { return subRuConfuse }
        if neighborsByCode[code]?[orig]?.contains(a) == true { return subAdjacent }
        if let vs = vowelsByCode[code], vs.contains(orig), vs.contains(a) { return subEnVowel }
        return subOther
    }

    private static let oovLM = -12.0
    private static let personalPerUse = 0.8
    private static let personalCap = 8
    private static let userBigramBase = 3.6
    private static let userBigramPerUse = 0.25
    private static let embeddedBigramTop = 3.4
    private static let embeddedBigramSpan = 1.6

    private static let subAdjacent = -1.1
    private static let subYo = -0.4
    private static let subEsAccent = -0.2
    private static let subRuConfuse = -0.9
    private static let subEnVowel = -1.3
    private static let subOther = -2.6
    private static let transpose = -1.2
    private static let deleteDup = -0.9
    private static let insertDup = -0.6
    private static let deleteCost = -1.6
    private static let insertCost = -1.6
    private static let completePerChar = -0.5
    private static let splitCost = -1.9
    private static let splitPairBonus = 2.6
    private static let extPreference = -0.15
    private static let fuzzyExtra = -0.3

    private static let fuzzySuggestBudget = 3.35
    private static let fuzzyAcBudget = 3.9
    private static let fuzzyTwoEditCap = 3.6
    private static let fuzzyThreeEditCap = 3.9
    private static let singleEditLead = 1.2
    private static let fuzzyPopsSuggest = 3500
    private static let fuzzyPopsAc = 6000
    private static let fuzzyScanRange = 4000
    private static let fuzzyScanTotal = 12000
    private static let fuzzyExtMax = 12
    private static let fuzzyResults = 12
    private static let cheapTwoEdits = 2.4

    struct FuzzyMatch {
        let word: String
        let cost: Double
        let edits: Int
        let ext: Int
        let rank: Int32
    }

    private struct FState {
        let lo: Int
        let hi: Int
        let p: Int
        let i: Int
        let cost: Double
        let edits: Int
    }

    private struct FHeap {
        var items: [FState] = []

        mutating func push(_ s: FState) {
            items.append(s)
            var i = items.count - 1
            while i > 0 {
                let parent = (i - 1) / 2
                if items[parent].cost <= items[i].cost { break }
                items.swapAt(parent, i)
                i = parent
            }
        }

        mutating func pop() -> FState? {
            guard let first = items.first else { return nil }
            let last = items.removeLast()
            if !items.isEmpty {
                items[0] = last
                var i = 0
                while true {
                    let l = 2 * i + 1, r = 2 * i + 2
                    var m = i
                    if l < items.count, items[l].cost < items[m].cost { m = l }
                    if r < items.count, items[r].cost < items[m].cost { m = r }
                    if m == i { break }
                    items.swapAt(i, m)
                    i = m
                }
            }
            return first
        }
    }

    private final class FuzzyHit {
        var cost: Double
        var edits: Int
        var ext: Int
        var proxy: Double

        init(cost: Double, edits: Int, ext: Int, proxy: Double) {
            self.cost = cost; self.edits = edits; self.ext = ext; self.proxy = proxy
        }
    }

    private func fuzzy(
        lex: Lexicon,
        lang: Lang,
        q: [UInt16],
        prefixMode: Bool,
        maxEdits: Int,
        budget: Double,
        maxPops: Int,
    ) -> [FuzzyMatch] {
        let qn = q.count
        guard qn > 0, lex.size > 0 else { return [] }
        var pq = FHeap()
        var seen: [Int64: Double] = [:]
        var hits: [Int: FuzzyHit] = [:]
        var pops = 0
        var scanBudget = Self.fuzzyScanTotal
        let langCode = lang.code

        func key(_ lo: Int, _ p: Int, _ i: Int) -> Int64 {
            (Int64(lo) << 24) | (Int64(p) << 8) | Int64(i)
        }

        func push(_ lo: Int, _ hi: Int, _ p: Int, _ i: Int, _ cost: Double, _ edits: Int) {
            if cost > budget || edits > maxEdits { return }
            let k = key(lo, p, i)
            if let old = seen[k], old <= cost { return }
            seen[k] = cost
            pq.push(FState(lo: lo, hi: hi, p: p, i: i, cost: cost, edits: edits))
        }

        func emit(_ j: Int, _ cost: Double, _ edits: Int, _ ext: Int) {
            let rank = lex.rank(j)
            let lmProxy = rank == Lexicon.noRank ? Self.extraLM : -log(Double(rank) + 1.5)
            let proxy = lmProxy - cost + Self.extPreference * Double(ext)
            if let h = hits[j] {
                if proxy > h.proxy {
                    h.cost = cost; h.edits = edits; h.ext = ext; h.proxy = proxy
                }
            } else {
                hits[j] = FuzzyHit(cost: cost, edits: edits, ext: ext, proxy: proxy)
            }
        }

        func scanRange(_ lo: Int, _ hi: Int, _ cost: Double, _ edits: Int) {
            let count = hi - lo
            if count > Self.fuzzyScanRange || scanBudget <= 0 { return }
            scanBudget -= count
            for j in lo ..< hi {
                let ext = lex.len(j) - qn
                if ext > Self.fuzzyExtMax { continue }
                emit(j, cost, edits, max(0, ext))
            }
        }

        push(0, lex.size, 0, 0, 0.0, 0)
        while pops < maxPops, let s = pq.pop() {
            pops += 1
            if let recorded = seen[key(s.lo, s.p, s.i)], recorded < s.cost { continue }
            let terminal = lex.len(s.lo) == s.p
            if s.i == qn {
                if prefixMode {
                    if s.p >= 2 { scanRange(s.lo, s.hi, s.cost, s.edits) }
                    continue
                }
                if terminal { emit(s.lo, s.cost, s.edits, 0) }
            } else {
                let qc = q[s.i]
                let dup = (s.i > 0 && q[s.i - 1] == qc) || (s.i + 1 < qn && q[s.i + 1] == qc)
                push(s.lo, s.hi, s.p, s.i + 1, s.cost + (dup ? -Self.deleteDup : -Self.deleteCost), s.edits + 1)
            }
            let lastLex: UInt16 = s.p > 0 ? lex.charAt(s.lo, s.p - 1) : 0
            var j = s.lo + (terminal ? 1 : 0)
            while j < s.hi {
                let c = lex.charAt(j, s.p)
                let end = lex.childEnd(j, s.hi, s.p, c)
                if s.i < qn {
                    let qc = q[s.i]
                    if c == qc {
                        push(j, end, s.p + 1, s.i + 1, s.cost, s.edits)
                    } else {
                        push(j, end, s.p + 1, s.i + 1, s.cost - Self.subAdjustU(qc, c, code: langCode), s.edits + 1)
                        if s.i + 1 < qn, q[s.i + 1] == c, qc != c,
                           let g = lex.findChild(j, end, s.p + 1, qc) {
                            push(g.0, g.1, s.p + 2, s.i + 2, s.cost - Self.transpose, s.edits + 1)
                        }
                    }
                    let dupIns = c == lastLex || c == qc
                    push(j, end, s.p + 1, s.i, s.cost + (dupIns ? -Self.insertDup : -Self.insertCost), s.edits + 1)
                } else {
                    let dupIns = c == lastLex
                    push(j, end, s.p + 1, s.i, s.cost + (dupIns ? -Self.insertDup : -Self.insertCost), s.edits + 1)
                }
                j = end
            }
        }
        return hits
            .sorted { $0.value.proxy > $1.value.proxy }
            .prefix(Self.fuzzyResults)
            .map { j, h in FuzzyMatch(word: lex.word(j), cost: h.cost, edits: h.edits, ext: h.ext, rank: lex.rank(j)) }
    }

    private static func lm(_ word: String, dict: Dict) -> Double? {
        guard let r = dict.rank[word] else { return nil }
        return -log(Double(r) + 1.5)
    }

    private static let extraLM = -9.5

    private static func lmFull(_ word: String, lang: Lang) -> Double? {
        if let l = lm(word, dict: lang.dict) { return l }
        return lang.lex?.contains(word) == true ? extraLM : nil
    }

    private func base(_ word: String, lang: Lang, prevNorm: String?) -> Double {
        var s = Self.lmFull(word, lang: lang) ?? Self.oovLM
        if let c = words[word] { s += Double(min(c, Self.personalCap)) * Self.personalPerUse }
        if let prev = prevNorm {
            var big = 0.0
            if let c = bigrams["\(prev) \(word)"] {
                big = Self.userBigramBase + Double(min(c, 6)) * Self.userBigramPerUse
            }
            if let rk = lang.bigrams?.rank["\(prev) \(word)"] {
                big = max(big, Self.embeddedBigramTop - Self.embeddedBigramSpan * Double(rk) / Double(lang.bigrams?.size ?? 1))
            }
            s += big
        }
        return s
    }

    private static func edits1(_ word: String, lang: Lang) -> [String: Double] {
        var out: [String: Double] = [:]
        let chars = Array(word)
        let n = chars.count
        func offer(_ arr: [Character], _ cost: Double) {
            let s = String(arr)
            guard s != word else { return }
            if let old = out[s] { out[s] = max(old, cost) } else { out[s] = cost }
        }
        for i in 0 ..< n {
            var c = chars; c.remove(at: i)
            let dup = (i > 0 && chars[i] == chars[i - 1]) || (i < n - 1 && chars[i] == chars[i + 1])
            offer(c, dup ? deleteDup : deleteCost)
        }
        for i in 0 ..< max(0, n - 1) where chars[i] != chars[i + 1] {
            var c = chars; c.swapAt(i, i + 1)
            offer(c, transpose)
        }
        let units = alphabetUnitsByCode[lang.code] ?? []
        for i in 0 ..< n {
            let orig = chars[i]
            let origU = toU16(orig)
            for (k, a) in lang.alphabet.enumerated() where a != orig {
                let cost = subAdjustU(origU, k < units.count ? units[k] : toU16(a), code: lang.code)
                var c = chars; c[i] = a
                offer(c, cost)
            }
        }
        for i in 0 ... n {
            for a in lang.alphabet {
                var c = chars; c.insert(a, at: i)
                let dup = (i < n && a == chars[i]) || (i > 0 && a == chars[i - 1])
                offer(c, dup ? insertDup : insertCost)
            }
        }
        return out
    }

    func suggest(prefix: String, previous: String?, language: String, capitalizeAtStart: Bool,
                 limit: Int = 3) -> [String] {
        lock.lock()
        defer { lock.unlock() }
        if prefix.isEmpty {
            return predictEmpty(previous: previous, language: language, limit: limit,
                                capitalize: capitalizeAtStart)
        }
        let folded = prefix.lowercased()
        guard let lang = langFor(firstChar: folded.first, active: language) else { return [] }
        let prevNorm = previous.flatMap(Self.normalize)

        struct Cand { var adjust: Double }
        var cands: [String: Cand] = [:]
        func offer(_ w: String, _ adjust: Double) {
            guard w != folded else { return }
            if var c = cands[w] {
                c.adjust = max(c.adjust, adjust)
                cands[w] = c
            } else {
                cands[w] = Cand(adjust: adjust)
            }
        }

        let completions = lang.dict.complete(folded, limit: limit + 9)
        for w in completions { offer(w, Self.extPreference * Double(w.count - folded.count)) }

        if let prev = prevNorm {
            for w in continuationsOf(prev, lang: lang, limit: limit * 3) where w.hasPrefix(folded) {
                offer(w, 0)
            }
        }

        for w in personalMatches(folded) { offer(w, 0) }

        let isPrefix = lang.dict.isPrefix(folded)
        if (2 ... 18).contains(folded.count), !(isPrefix && completions.count >= limit) {
            let edits = Self.edits1(folded, lang: lang)
            for (cand, cost) in edits where lang.knows(cand) {
                offer(cand, cost)
            }
            if folded.count >= 3, completions.count < 2, !isPrefix {
                var budget = 12
                outer: for (cand, cost) in edits where lang.dict.isPrefix(cand) {
                    for full in lang.dict.complete(cand, limit: 2) {
                        offer(full, cost + Self.fuzzyExtra
                                    + Self.extPreference * Double(full.count - folded.count))
                        budget -= 1
                        if budget <= 0 { break outer }
                    }
                }
            }
        }

        if (5 ... 18).contains(folded.count), !(isPrefix && completions.count >= limit), let lex = lang.lex {
            let maxE = folded.count >= 7 ? 3 : 2
            for m in fuzzy(lex: lex, lang: lang, q: Array(folded.utf16), prefixMode: true,
                           maxEdits: maxE, budget: Self.fuzzySuggestBudget, maxPops: Self.fuzzyPopsSuggest) {
                let adjust = -m.cost + Self.extPreference * Double(m.ext) + (m.edits > 0 ? Self.fuzzyExtra : 0)
                offer(m.word, adjust)
            }
        }

        let ranked = cands
            .map { (word: $0.key, score: base($0.key, lang: lang, prevNorm: prevNorm) + $0.value.adjust) }
            .sorted { $0.score > $1.score }
        return ranked.prefix(limit).map { Self.matchCase(typed: prefix, suggestion: lang.dict.display($0.word)) }
    }

    private func continuationsOf(_ prev: String, lang: Lang, limit: Int) -> [String] {
        var out: [String] = []
        var seen: Set<String> = []
        for w in continuationsOfUser(prev, limit: limit) where seen.insert(w).inserted {
            out.append(w)
        }
        if let curated = lang.bigrams?.next[prev] {
            for w in curated where out.count < limit && seen.insert(w).inserted {
                out.append(w)
            }
        }
        return out
    }

    private typealias Scored = (word: String, count: Int)

    private static func outranks(_ a: Scored, _ b: Scored) -> Bool {
        a.count != b.count ? a.count > b.count : a.word < b.word
    }

    private static func keepTop(_ item: Scored, in best: inout [Scored], limit: Int) {
        guard limit > 0 else { return }
        if best.count < limit {
            let idx = best.firstIndex { outranks(item, $0) } ?? best.count
            best.insert(item, at: idx)
            return
        }
        guard let last = best.last, outranks(item, last) else { return }
        let idx = best.firstIndex { outranks(item, $0) } ?? best.count - 1
        best.insert(item, at: idx)
        best.removeLast()
    }

    private func continuationsOfUser(_ prev: String, limit: Int) -> [String] {
        let marker = "\(prev) "
        var best: [Scored] = []
        for (key, count) in bigrams where key.hasPrefix(marker) {
            Self.keepTop((String(key.dropFirst(marker.count)), count), in: &best, limit: limit)
        }
        return best.map(\.word)
    }

    private func personalMatches(_ folded: String) -> [String] {
        var best: [Scored] = []
        for (word, count) in words where count >= 2 && word.count > folded.count && word.hasPrefix(folded) {
            Self.keepTop((word, count), in: &best, limit: 3)
        }
        return best.map(\.word)
    }

    private func predictEmpty(previous: String?, language: String, limit: Int, capitalize: Bool) -> [String] {
        let atStart = previous == nil
        let prevNorm = previous.flatMap(Self.normalize)
        var out: [String] = []
        func add(_ raw: String) {
            guard raw != prevNorm else { return }
            guard Self.matchesScript(raw, language: language) else { return }
            let shown = dicts[Self.codeFor(firstChar: raw.first, active: language)]?.display(raw) ?? raw
            let w = atStart && capitalize ? Self.capitalizeFirst(shown) : shown
            if !out.contains(w) { out.append(w) }
        }
        if atStart {
            continuationsOfUser(Self.startToken, limit: limit * 2).forEach(add)
        } else if let prev = prevNorm {
            continuationsOfUser(prev, limit: limit * 2).forEach(add)
            let table = bigramTables[Self.codeFor(firstChar: prev.first, active: language)]
            if let curated = table?.next[prev] {
                for w in curated where out.count < limit { add(w) }
            }
        }
        if out.count < limit {
            var best: [Scored] = []
            for (word, count) in words where count >= 2 {
                Self.keepTop((word, count), in: &best, limit: limit * 2)
            }
            best.forEach { add($0.word) }
        }
        if atStart, out.count < limit {
            for w in Self.common(language) where out.count < limit { add(w) }
        }
        return Array(out.prefix(limit))
    }

    private static let acMarginOOV = 0.8
    private static let acMarginInVocab = 2.2
    private static let acRareRank = 3000
    private static let acNearTie = 0.4
    static let acDeepFreqCap = 8000
    private static let acPrefixLead = 0.5

    private static let informalEN: Set<String> = [
        "dont", "cant", "didnt", "doesnt", "isnt", "wasnt", "arent", "havent", "hasnt", "hadnt",
        "couldnt", "shouldnt", "wouldnt", "wont", "aint", "im", "ive", "youre", "youve", "youll",
        "youd", "theyre", "theyve", "weve", "thats", "whats", "theres", "heres", "lets",
    ]
    private static let informalRU: Set<String> = ["спс", "пж", "плз", "мб", "хз", "крч", "оч", "прив", "пон", "лан", "збс", "кст", "чел"]

    func autocorrect(_ word: String, previous: String?, language: String, deep: Bool = true) -> String? {
        let folded = word.lowercased()
        guard folded.allSatisfy({ $0.isLetter || $0 == "'" || $0 == "-" || $0 == "’" }) else { return nil }
        if folded == "i", word != "I", Self.codeFor(firstChar: "i", active: language) == "en" {
            lock.lock()
            defer { lock.unlock() }
            if (words["i"] ?? 0) >= 2 { return nil }
            return "I"
        }
        guard (3 ... 18).contains(folded.count) else { return nil }
        let cyr = folded.contains { ("а"..."я").contains($0) || $0 == "ё" }
        let lat = folded.contains { ("a"..."z").contains($0) }
        if cyr && lat { return nil }

        lock.lock()
        defer { lock.unlock() }
        guard let lang = langFor(firstChar: folded.first, active: language) else { return nil }

        if lang.bigrams?.vocab.contains(folded) == true { return nil }
        if Self.informalEN.contains(folded) || Self.informalRU.contains(folded) { return nil }
        if sessionSkip.contains(folded) { return nil }
        let personalUses = words[folded] ?? 0
        if personalUses >= 2 { return nil }

        let prevNorm = previous.flatMap(Self.normalize)
        let typedRank = lang.dict.rank[folded]
        let inVocab = typedRank != nil
        if !inVocab, lang.lex?.contains(folded) == true { return nil }
        if !inVocab, lang.code == "es", !splitsIntoKnownPair(folded, lang: lang),
           let twin = Self.accentTwin(folded, lang: lang) {
            return Self.matchCase(typed: word, suggestion: lang.dict.display(twin))
        }
        if let tr = typedRank, tr < Self.acRareRank || folded.count < 4 || personalUses > 0 { return nil }

        let typedBase = inVocab ? base(folded, lang: lang, prevNorm: prevNorm) : Self.oovLM
        let margin = inVocab ? Self.acMarginInVocab : Self.acMarginOOV

        enum Kind { case edit, completion, twoEdits }
        struct Best { var word: String; var score: Double; var kind: Kind; var contextual: Bool; var adjust: Double }
        var best: Best?
        var second = -Double.infinity
        func offer(_ w: String, score s: Double, kind: Kind, contextual: Bool, adjust: Double) {
            if let b = best {
                if w == b.word {
                    if s > b.score { best = Best(word: w, score: s, kind: kind, contextual: contextual, adjust: adjust) }
                } else if s > b.score {
                    second = max(second, b.score)
                    best = Best(word: w, score: s, kind: kind, contextual: contextual, adjust: adjust)
                } else if s > second {
                    second = s
                }
            } else {
                best = Best(word: w, score: s, kind: kind, contextual: contextual, adjust: adjust)
            }
        }
        func pairKnown(_ w: String) -> Bool {
            guard let prev = prevNorm else { return false }
            return bigrams["\(prev) \(w)"] != nil || lang.bigrams?.rank["\(prev) \(w)"] != nil
        }
        func offerAdjusted(_ w: String, _ adjust: Double, kind: Kind) {
            offer(w, score: base(w, lang: lang, prevNorm: prevNorm) + adjust,
                  kind: kind, contextual: pairKnown(w), adjust: adjust)
        }

        let isPrefix = lang.dict.isPrefix(folded)
        var bestSingle = -Double.infinity

        for (cand, cost) in Self.edits1(folded, lang: lang) {
            guard lang.knows(cand) else { continue }
            if inVocab, cand.count != folded.count || cost < Self.subAdjacent { continue }
            if !inVocab, isPrefix, cand.count != folded.count { continue }
            let s = base(cand, lang: lang, prevNorm: prevNorm) + cost
            if s > bestSingle { bestSingle = s }
            offer(cand, score: s, kind: .edit, contextual: pairKnown(cand), adjust: cost)
        }

        if deep, !inVocab {
            if folded.count >= 5 {
                for full in lang.dict.complete(folded, limit: 3) {
                    let ext = full.count - folded.count
                    if ext <= 2 { offerAdjusted(full, Self.completePerChar * Double(ext), kind: .completion) }
                }
            }
        }
        if deep {
            let chars = Array(folded)
            let splits = inVocab && lang.code == "es" ? 1 : chars.count
            for i in 1 ..< splits {
                let l = String(chars[..<i])
                let r = String(chars[i...])
                guard let lLm = Self.lm(l, dict: lang.dict), let rLm = Self.lm(r, dict: lang.dict) else { continue }
                let known = lang.bigrams?.rank["\(l) \(r)"] != nil || bigrams["\(l) \(r)"] != nil
                if !known {
                    if l.count < 3 || r.count < 3 { continue }
                    if (lang.dict.rank[l] ?? .max) >= 2000 || (lang.dict.rank[r] ?? .max) >= 2000 { continue }
                }
                let s = min(lLm, rLm) + Self.splitCost + (known ? Self.splitPairBonus : 0)
                offer("\(l) \(r)", score: s, kind: .edit, contextual: known, adjust: Self.splitCost)
            }
            if !inVocab, folded.count >= 5, !isPrefix, let lex = lang.lex {
                let maxE = folded.count >= 8 ? 3 : 2
                let matches = fuzzy(lex: lex, lang: lang, q: Array(folded.utf16), prefixMode: false,
                                    maxEdits: maxE, budget: Self.fuzzyAcBudget, maxPops: Self.fuzzyPopsAc)
                    .filter {
                        $0.cost <= ($0.edits <= 1 ? Double.greatestFiniteMagnitude
                                    : $0.edits == 2 ? Self.fuzzyTwoEditCap : Self.fuzzyThreeEditCap)
                    }
                for m in matches where m.edits <= 1 {
                    let s = base(m.word, lang: lang, prevNorm: prevNorm) - m.cost
                    if s > bestSingle { bestSingle = s }
                }
                for m in matches {
                    let s = base(m.word, lang: lang, prevNorm: prevNorm) - m.cost
                    if m.edits >= 2, s < bestSingle + Self.singleEditLead { continue }
                    offer(m.word, score: s, kind: m.edits >= 2 ? .twoEdits : .edit,
                          contextual: pairKnown(m.word), adjust: -m.cost)
                }
            }
        }

        guard let b = best else { return nil }
        if b.score < typedBase + margin { return nil }
        if inVocab, !b.contextual { return nil }
        if b.kind == .twoEdits, (lang.dict.rank[b.word] ?? .max) >= Self.acDeepFreqCap,
           b.adjust < -Self.cheapTwoEdits { return nil }
        if !inVocab, isPrefix, b.kind != .completion,
           let topCompletion = lang.dict.complete(folded, limit: 1).first {
            let ext = min(topCompletion.count - folded.count, 2)
            let prior = (Self.lm(topCompletion, dict: lang.dict) ?? Self.oovLM) + Self.completePerChar * Double(ext)
            if b.score < prior + Self.acPrefixLead { return nil }
        }
        if !b.contextual, second > b.score - Self.acNearTie { return nil }
        return Self.matchCase(typed: word, suggestion: lang.dict.display(b.word))
    }

    private func splitsIntoKnownPair(_ word: String, lang: Lang) -> Bool {
        let chars = Array(word)
        for i in 1 ..< chars.count {
            let pair = "\(String(chars[..<i])) \(String(chars[i...]))"
            if lang.bigrams?.rank[pair] != nil || bigrams[pair] != nil { return true }
        }
        return false
    }

    private static func accentTwin(_ word: String, lang: Lang) -> String? {
        let chars = Array(word)
        let spots = chars.indices.filter { esMarked[chars[$0]] != nil }
        var best: String?
        var bestRank = Int.max
        func consider(_ c: [Character]) {
            let w = String(c)
            guard let rank = lang.dict.rank[w], rank < bestRank else { return }
            best = w
            bestRank = rank
        }
        for (n, i) in spots.enumerated() {
            for a in esMarked[chars[i]] ?? [] {
                var one = chars
                one[i] = a
                consider(one)
                for j in spots[(n + 1)...] {
                    for b in esMarked[chars[j]] ?? [] {
                        var two = one
                        two[j] = b
                        consider(two)
                    }
                }
            }
        }
        return best
    }

    private static func matchesScript(_ w: String, language: String) -> Bool {
        guard let c = w.first(where: \.isLetter) else { return true }
        if ("а"..."я").contains(c) || ("А"..."Я").contains(c) || c == "ё" || c == "Ё" { return language == "ru" }
        if ("a"..."z").contains(c) || ("A"..."Z").contains(c) || "äöüßÄÖÜ".contains(c) { return isLatin(language) }
        if isPersianLetter(c) { return language == "fa" }
        return true
    }

    private static func capitalizeFirst(_ w: String) -> String {
        guard let f = w.first else { return w }
        return f.uppercased() + w.dropFirst()
    }

    private static func matchCase(typed: String, suggestion: String) -> String {
        if typed.count >= 2, typed.allSatisfy({ !$0.isLetter || $0.isUppercase }) {
            return suggestion.uppercased()
        }
        if let first = typed.first, first.isUppercase {
            return suggestion.prefix(1).uppercased() + suggestion.dropFirst()
        }
        return suggestion
    }
}
