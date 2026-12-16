package com.kryptos.android.core

import java.text.Normalizer
import java.util.Locale

enum class StegoLanguage {
    ENGLISH, RUSSIAN, GERMAN, CHINESE, PERSIAN, PORTUGUESE, SPANISH;

    val words: List<String>
        get() = when (this) {
            ENGLISH -> Wordlists.english
            RUSSIAN -> Wordlists.russian
            GERMAN -> Wordlists.german
            CHINESE -> Wordlists.chinese
            PERSIAN -> Wordlists.persian
            PORTUGUESE -> Wordlists.portuguese
            SPANISH -> Wordlists.spanish
        }

    val isHan: Boolean get() = this == CHINESE

    val needsWideResync: Boolean get() = this == CHINESE || this == PERSIAN

    val comma: String
        get() = when (this) {
            CHINESE -> "\uFF0C"
            PERSIAN -> "\u060C"
            else -> ","
        }

    val question: String
        get() = when (this) {
            CHINESE -> "\uFF1F"
            PERSIAN -> "\u061F"
            else -> "?"
        }

    val bang: String get() = if (isHan) "\uFF01" else "!"

    val stop: String get() = if (isHan) "\u3002" else "."

    val questionOpen: String get() = if (this == SPANISH) "\u00BF" else ""

    val bangOpen: String get() = if (this == SPANISH) "\u00A1" else ""

    internal val indexMap: Map<String, Int>
        get() = when (this) {
            ENGLISH -> Wordlists.englishIndex
            RUSSIAN -> Wordlists.russianIndex
            GERMAN -> Wordlists.germanIndex
            CHINESE -> Wordlists.chineseIndex
            PERSIAN -> Wordlists.persianIndex
            PORTUGUESE -> Wordlists.portugueseIndex
            SPANISH -> Wordlists.spanishIndex
        }

    companion object {
        fun forSystem(): StegoLanguage =
            when (Locale.getDefault().language.lowercase()) {
                "ru" -> RUSSIAN
                "de" -> GERMAN
                "zh" -> CHINESE
                "fa" -> PERSIAN
                "pt" -> PORTUGUESE
                "es" -> SPANISH
                else -> ENGLISH
            }
    }
}

internal object Wordlists {
    val english: List<String> by lazy { load("english") }
    val russian: List<String> by lazy { load("russian") }
    val german: List<String> by lazy { load("german") }
    val chinese: List<String> by lazy { load("chinese") }
    val persian: List<String> by lazy { load("persian") }
    val portuguese: List<String> by lazy { load("portuguese") }
    val spanish: List<String> by lazy { load("spanish") }
    val englishIndex: Map<String, Int> by lazy { index(english) }
    val russianIndex: Map<String, Int> by lazy { index(russian) }
    val germanIndex: Map<String, Int> by lazy { index(german) }
    val chineseIndex: Map<String, Int> by lazy { index(chinese) }
    val persianIndex: Map<String, Int> by lazy { index(persian) }
    val portugueseIndex: Map<String, Int> by lazy { index(portuguese) }
    val spanishIndex: Map<String, Int> by lazy { index(spanish) }

    private fun load(name: String): List<String> {
        val stream = Wordlists::class.java.classLoader!!.getResourceAsStream("wordlists/$name.txt")
            ?: error("wordlist $name missing from resources")
        val words = stream.use { it.bufferedReader(Charsets.UTF_8).readLines().filter { line -> line.isNotBlank() } }
        check(words.size == 4096) { "word list must hold exactly 4096 words, got ${words.size}" }
        return words
    }

    private fun index(words: List<String>): Map<String, Int> =
        words.withIndex().associate { (i, w) -> Normalizer.normalize(w, Normalizer.Form.NFC) to i }
}

object TextStego {
    private const val BITS_PER_WORD = 12
    private const val WORD_MASK = 0xFFF
    private const val RESYNC_STARTS = 3
    private const val WIDE_RESYNC_STARTS = 8
    private const val EXTENDED_RESYNC_STARTS = 16
    private const val MAGIC = 0xC7

    const val MAX_PAYLOAD_BYTES = 0x7FFF

    fun encode(data: ByteArray, language: StegoLanguage = StegoLanguage.forSystem()): String? =
        StegoSafety.firstCleanCover(data.size) { seed -> encode(data, language, seed) }

    internal fun encode(data: ByteArray, language: StegoLanguage, seed: Int): String {
        val words = language.words
        require(data.size <= MAX_PAYLOAD_BYTES) { "payload too large for the stego frame" }

        val shortLen = data.size <= 0x7F
        val headerSize = if (shortLen) 2 else 3
        val inner = ByteArray(headerSize + data.size + 1)
        inner[0] = MAGIC.toByte()
        if (shortLen) {
            inner[1] = data.size.toByte()
        } else {
            inner[1] = (0x80 or (data.size shr 8)).toByte()
            inner[2] = (data.size and 0xFF).toByte()
        }
        data.copyInto(inner, headerSize)
        inner[inner.size - 1] = crc8(inner, 0, inner.size - 1).toByte()

        val framed = ByteArray(1 + inner.size)
        framed[0] = seed.toByte()
        var x = seed and 0xFF
        for (i in inner.indices) {
            x = (x * 197 + 91) and 0xFF
            framed[1 + i] = (inner[i].toInt() xor x).toByte()
        }

        val indices = ArrayList<Int>((framed.size * 8 + BITS_PER_WORD - 1) / BITS_PER_WORD)
        var acc = 0
        var bits = 0
        for (byte in framed) {
            acc = (acc shl 8) or (byte.toInt() and 0xFF)
            bits += 8
            while (bits >= BITS_PER_WORD) {
                bits -= BITS_PER_WORD
                indices.add((acc shr bits) and WORD_MASK)
            }
        }
        if (bits > 0) indices.add((acc shl (BITS_PER_WORD - bits)) and WORD_MASK)

        return prettify(indices.map { words[it] }, seed, language)
    }

    fun decode(text: String): ByteArray? = frames(text, extended = false, limit = 1).firstOrNull()

    internal fun frames(text: String, extended: Boolean, limit: Int): List<ByteArray> {
        val found = ArrayList<ByteArray>()
        if (limit <= 0) return found
        val tokens = tokenize(text)
        if (tokens.isEmpty()) return found
        for (language in StegoLanguage.entries) {
            val index = language.indexMap
            val kept = tokens.filter { index.containsKey(it) }
            val primary = if (language.needsWideResync) WIDE_RESYNC_STARTS else RESYNC_STARTS
            val starts = if (extended) primary until EXTENDED_RESYNC_STARTS else 0 until primary
            for (start in starts) {
                if (start >= kept.size) break
                val data = decodeFrom(kept, start, index) ?: continue
                found.add(data)
                if (found.size == limit) return found
            }
        }
        return found
    }

    fun mightBeStego(text: String, sample: Int = 6): Boolean {
        val tokens = tokenize(text.take(200))
        if (tokens.size < sample) return false
        val head = tokens.take(sample * 2)
        return StegoLanguage.entries.any { lang -> head.count { lang.indexMap.containsKey(it) } >= sample }
    }

    private fun decodeFrom(kept: List<String>, start: Int, index: Map<String, Int>): ByteArray? {
        val tokens = if (start == 0) kept else kept.subList(start, kept.size)
        var acc = 0L
        var bits = 0
        var bytes = ByteArray(minOf(tokens.size * BITS_PER_WORD / 8 + 2, 1024))
        var count = 0
        for (token in tokens) {
            val value = index[token] ?: continue
            acc = (acc shl BITS_PER_WORD) or value.toLong()
            bits += BITS_PER_WORD
            while (bits >= 8) {
                bits -= 8
                if (count == bytes.size) bytes = bytes.copyOf(bytes.size * 2 + 2)
                bytes[count++] = ((acc shr bits) and 0xFF).toByte()
                if (count == 2) {
                    val mask = ((bytes[0].toInt() and 0xFF) * 197 + 91) and 0xFF
                    if (((bytes[1].toInt() and 0xFF) xor mask) != MAGIC) return null
                }
            }
        }
        if (count < 4) return null
        var x = bytes[0].toInt() and 0xFF
        val inner = ByteArray(count - 1)
        for (i in inner.indices) {
            x = (x * 197 + 91) and 0xFF
            inner[i] = (bytes[1 + i].toInt() xor x).toByte()
        }
        if ((inner[0].toInt() and 0xFF) != MAGIC) return null
        val b1 = inner[1].toInt() and 0xFF
        val n: Int
        val offset: Int
        if (b1 < 0x80) {
            n = b1
            offset = 2
        } else {
            if (inner.size < 3) return null
            n = ((b1 and 0x7F) shl 8) or (inner[2].toInt() and 0xFF)
            offset = 3
        }
        if (inner.size < offset + n + 1) return null
        if ((inner[offset + n].toInt() and 0xFF) != crc8(inner, 0, offset + n)) return null
        return inner.copyOfRange(offset, offset + n)
    }

    private fun crc8(data: ByteArray, from: Int, to: Int): Int {
        var crc = 0
        for (i in from until to) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc
    }

    private fun prettify(words: List<String>, seed: Int, language: StegoLanguage): String {
        if (words.isEmpty()) return ""
        val han = language.isHan
        var x = (seed xor 0xA5) and 0xFF
        fun next(): Int {
            x = (x * 197 + 91) and 0xFF
            return x
        }
        val sentences = ArrayList<String>()
        var i = 0
        while (i < words.size) {
            val len = if (han) 8 + next() % 12 else 4 + next() % 6
            val chunk = words.subList(i, minOf(i + len, words.size))
            val sb = StringBuilder()
            for ((k, word) in chunk.withIndex()) {
                if (k > 0 && !han) sb.append(' ')
                sb.append(word)
                if (k < chunk.size - 1 && next() % 6 == 0) sb.append(language.comma)
            }
            val (open, mark) = when (next() % 10) {
                8 -> language.questionOpen to language.question
                9 -> language.bangOpen to language.bang
                else -> "" to language.stop
            }
            val body = if (han) sb.toString() else sb.toString().replaceFirstChar { it.uppercase() }
            sentences.add(open + body + mark)
            i += len
        }
        return sentences.joinToString(if (han) "" else " ")
    }

    private fun tokenize(text: String): List<String> = StegoTokenizer.split(text)
}
