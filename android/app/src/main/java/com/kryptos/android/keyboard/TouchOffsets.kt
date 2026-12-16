package com.kryptos.android.keyboard

import kotlin.math.abs

class TouchOffsets private constructor(private val means: FloatArray, private val counts: IntArray) {

    constructor() : this(FloatArray(ROWS), IntArray(ROWS))

    fun record(row: Int, errorDp: Float, pitchDp: Float): Boolean {
        if (row !in 0 until ROWS || !errorDp.isFinite() || !(pitchDp > 0f)) return false
        if (abs(errorDp) > pitchDp * MAX_SAMPLE_SHARE) return false
        val n = minOf(counts[row] + 1, MAX_SAMPLES)
        means[row] += (errorDp - means[row]) / n
        counts[row] = n
        return true
    }

    fun shiftDp(upperRow: Int, rowGapDp: Float, keyHeightDp: Float): Float {
        var sum = 0f
        var rows = 0
        for (row in upperRow..upperRow + 1) {
            if (row !in 0 until ROWS || counts[row] < MIN_SAMPLES) continue
            sum += means[row]
            rows++
        }
        if (rows == 0 || !(keyHeightDp > 0f)) return 0f
        return (sum / rows - rowGapDp / 2).coerceIn(0f, keyHeightDp * MAX_SHIFT_SHARE)
    }

    fun encode(): String = (0 until ROWS).joinToString(";") { "${means[it]},${counts[it]}" }

    companion object {
        const val ROWS = 4
        const val MIN_SAMPLES = 40
        const val MAX_SAMPLES = 200
        private const val MAX_SAMPLE_SHARE = 0.5f
        private const val MAX_SHIFT_SHARE = 0.25f

        fun decode(text: String): TouchOffsets? {
            val parts = text.split(';')
            if (parts.size != ROWS) return null
            val means = FloatArray(ROWS)
            val counts = IntArray(ROWS)
            parts.forEachIndexed { i, part ->
                val fields = part.split(',')
                if (fields.size != 2) return null
                val mean = fields[0].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
                val count = fields[1].toIntOrNull()?.takeIf { it in 0..MAX_SAMPLES } ?: return null
                means[i] = mean
                counts[i] = count
            }
            return TouchOffsets(means, counts)
        }
    }
}
