package com.kryptos.android.keyboard

object SplitKeys {

    const val HALF = 0.36f

    fun unit(sides: List<Pair<List<Float>, List<Float>>>, width: Float): Float {
        val widest = sides.maxOfOrNull { (left, right) -> maxOf(left.sum(), right.sum()) } ?: 0f
        return if (widest > 0f) width * HALF / widest else 0f
    }

    fun widths(weights: List<Float>, stretch: Int, unit: Float, width: Float): List<Float> {
        val widths = weights.map { it * unit }
        if (stretch < 0) return widths
        val spare = (width * HALF - widths.sum()).coerceAtLeast(0f)
        return widths.mapIndexed { j, w -> if (j == stretch) w + spare else w }
    }
}
