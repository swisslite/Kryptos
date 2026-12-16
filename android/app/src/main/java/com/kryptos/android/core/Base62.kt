package com.kryptos.android.core

object Base62 {
    private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private const val BLOCK_BYTES = 32
    private const val BLOCK_LIMBS = BLOCK_BYTES / 4
    private const val GROUP_DIGITS = 5
    private const val LIMB_MASK = 0xFFFFFFFFL
    private val RADIX = ALPHABET.length.toLong()
    private val POWERS = LongArray(GROUP_DIGITS + 1).also { p ->
        p[0] = 1
        for (i in 1..GROUP_DIGITS) p[i] = p[i - 1] * RADIX
    }
    private val VALUES = IntArray(128) { -1 }.also { v -> ALPHABET.forEachIndexed { i, c -> v[c.code] = i } }
    private val CHARS_FOR_BYTES = IntArray(BLOCK_BYTES + 1) { digitsOfMax(it) }
    private val BLOCK_CHARS = CHARS_FOR_BYTES[BLOCK_BYTES]
    private val BYTES_FOR_CHARS = IntArray(BLOCK_CHARS + 1) { -1 }.also { b ->
        CHARS_FOR_BYTES.forEachIndexed { bytes, chars -> b[chars] = bytes }
    }

    fun encode(data: ByteArray): String {
        val out = CharArray(data.size / BLOCK_BYTES * BLOCK_CHARS + CHARS_FOR_BYTES[data.size % BLOCK_BYTES])
        val limbs = IntArray(BLOCK_LIMBS)
        var offset = 0
        var end = 0
        while (offset < data.size) {
            val bytes = minOf(BLOCK_BYTES, data.size - offset)
            val count = load(data, offset, bytes, limbs)
            val start = end
            end += CHARS_FOR_BYTES[bytes]
            var pos = end
            while (pos > start) {
                var group = divide(limbs, count, POWERS[GROUP_DIGITS])
                repeat(minOf(GROUP_DIGITS, pos - start)) {
                    out[--pos] = ALPHABET[(group % RADIX).toInt()]
                    group /= RADIX
                }
            }
            offset += bytes
        }
        return String(out)
    }

    fun decodedSize(length: Int): Int? {
        val tail = BYTES_FOR_CHARS[length % BLOCK_CHARS]
        return if (tail < 0) null else length / BLOCK_CHARS * BLOCK_BYTES + tail
    }

    fun decode(text: String): ByteArray? {
        val out = ByteArray(decodedSize(text.length) ?: return null)
        val limbs = IntArray(BLOCK_LIMBS)
        var pos = 0
        var offset = 0
        while (pos < text.length) {
            val chars = minOf(BLOCK_CHARS, text.length - pos)
            val bytes = BYTES_FOR_CHARS[chars]
            val count = (bytes + 3) / 4
            limbs.fill(0, 0, count)
            var group = (chars - 1) % GROUP_DIGITS + 1
            val end = pos + chars
            while (pos < end) {
                var value = 0L
                repeat(group) {
                    val code = text[pos++].code
                    val digit = if (code < VALUES.size) VALUES[code] else -1
                    if (digit < 0) return null
                    value = value * RADIX + digit
                }
                if (multiplyAdd(limbs, count, POWERS[group], value) != 0L) return null
                group = GROUP_DIGITS
            }
            val spare = bytes % 4
            if (spare != 0 && limbs[count - 1] ushr (8 * spare) != 0) return null
            store(limbs, bytes, out, offset)
            offset += bytes
        }
        return out
    }

    private fun load(data: ByteArray, offset: Int, bytes: Int, limbs: IntArray): Int {
        val count = (bytes + 3) / 4
        limbs.fill(0, 0, count)
        for (i in 0 until bytes) {
            val p = bytes - 1 - i
            limbs[p shr 2] = limbs[p shr 2] or ((data[offset + i].toInt() and 0xFF) shl (8 * (p and 3)))
        }
        return count
    }

    private fun store(limbs: IntArray, bytes: Int, out: ByteArray, offset: Int) {
        for (i in 0 until bytes) {
            val p = bytes - 1 - i
            out[offset + i] = (limbs[p shr 2] ushr (8 * (p and 3))).toByte()
        }
    }

    private fun divide(limbs: IntArray, count: Int, divisor: Long): Long {
        var remainder = 0L
        for (i in count - 1 downTo 0) {
            val current = (remainder shl 32) or (limbs[i].toLong() and LIMB_MASK)
            limbs[i] = (current / divisor).toInt()
            remainder = current % divisor
        }
        return remainder
    }

    private fun multiplyAdd(limbs: IntArray, count: Int, factor: Long, addend: Long): Long {
        var carry = addend
        for (i in 0 until count) {
            val current = (limbs[i].toLong() and LIMB_MASK) * factor + carry
            limbs[i] = current.toInt()
            carry = current ushr 32
        }
        return carry
    }

    private fun digitsOfMax(bytes: Int): Int {
        val limbs = IntArray(BLOCK_LIMBS)
        val count = load(ByteArray(bytes) { -1 }, 0, bytes, limbs)
        var digits = 0
        while (limbs.any { it != 0 }) {
            divide(limbs, count, RADIX)
            digits++
        }
        return digits
    }
}
