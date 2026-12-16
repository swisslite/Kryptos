package com.kryptos.android.screen

object ScreenChrome {

    enum class Edge { TOP, BOTTOM, NONE }

    fun covers(barLeft: Int, barRight: Int, clipLeft: Int, clipRight: Int): Boolean {
        val overlap = minOf(barRight, clipRight) - maxOf(barLeft, clipLeft)
        return overlap > 0 && overlap >= (clipRight - clipLeft) * 4 / 5
    }

    fun dock(
        hostLeft: Int,
        hostTop: Int,
        hostRight: Int,
        hostBottom: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): Edge =
        when {
            !covers(left, right, hostLeft, hostRight) -> Edge.NONE
            bottom >= hostBottom && top > hostTop -> Edge.BOTTOM
            top <= hostTop && bottom < hostBottom -> Edge.TOP
            else -> Edge.NONE
        }

    fun side(areaTop: Int, areaBottom: Int, top: Int, bottom: Int): Edge =
        if (top + bottom > areaTop + areaBottom) Edge.BOTTOM else Edge.TOP

    fun beside(clipLeft: Int, clipRight: Int, left: Int, right: Int): IntArray =
        if (left + right < clipLeft + clipRight) {
            intArrayOf(maxOf(clipLeft, right), clipRight)
        } else {
            intArrayOf(clipLeft, minOf(clipRight, left))
        }
}
