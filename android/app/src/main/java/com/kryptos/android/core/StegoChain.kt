package com.kryptos.android.core

object StegoChain {
    const val MAX_INPUT_CHARS = 1_000_000
    const val MAX_FRAMES = 32

    class Scan(val first: ByteArray?, val frames: List<ByteArray>) {
        companion object {
            val EMPTY = Scan(null, emptyList())
        }
    }

    fun first(text: String): ByteArray? =
        TextStego.decode(text) ?: SmartTextStego.decode(text) ?: LetterStego.decode(text)

    fun scan(text: String): Scan {
        if (text.length > MAX_INPUT_CHARS) return Scan.EMPTY
        val frames = ArrayList<ByteArray>()
        fun add(found: List<ByteArray>) {
            for (data in found) {
                if (frames.size < MAX_FRAMES && frames.none { it.contentEquals(data) }) frames.add(data)
            }
        }
        add(TextStego.frames(text, extended = false, limit = MAX_FRAMES))
        add(SmartTextStego.frames(text, limit = MAX_FRAMES - frames.size))
        add(LetterStego.frames(text, limit = MAX_FRAMES - frames.size))
        val first = frames.firstOrNull()
        add(TextStego.frames(text, extended = true, limit = MAX_FRAMES - frames.size))
        return Scan(first, frames)
    }
}
