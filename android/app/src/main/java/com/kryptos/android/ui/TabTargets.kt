package com.kryptos.android.ui

object TabTargets {

    fun indexAt(x: Float, starts: FloatArray, ends: FloatArray): Int {
        var best = -1
        var bestDistance = Float.POSITIVE_INFINITY
        for (i in starts.indices) {
            val distance = when {
                x < starts[i] -> starts[i] - x
                x > ends[i] -> x - ends[i]
                else -> return i
            }
            if (distance < bestDistance) {
                bestDistance = distance
                best = i
            }
        }
        return best
    }

    fun clampCenter(center: Float, halfWidth: Float, extent: Float): Float =
        if (extent <= 2f * halfWidth) extent / 2f else center.coerceIn(halfWidth, extent - halfWidth)
}
