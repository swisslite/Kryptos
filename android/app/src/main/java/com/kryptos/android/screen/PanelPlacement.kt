package com.kryptos.android.screen

object PanelPlacement {

    fun top(visibleTop: Int, visibleBottom: Int, height: Int, areaTop: Int, areaBottom: Int, margin: Int): Int {
        val minTop = areaTop + margin
        val maxTop = (areaBottom - margin - height).coerceAtLeast(minTop)
        return (((visibleTop + visibleBottom) shr 1) - height / 2).coerceIn(minTop, maxTop)
    }

    fun follow(textTop: Int, textBottom: Int, height: Int, areaTop: Int, areaBottom: Int, margin: Int): Int {
        val visibleTop = maxOf(textTop, areaTop)
        val visibleBottom = minOf(textBottom, areaBottom)
        var placed = top(visibleTop, visibleBottom, height, areaTop, areaBottom, margin)
        if (textTop < areaTop) placed = minOf(placed, maxOf(visibleBottom - margin - height, textTop + margin))
        if (textBottom > areaBottom) placed = maxOf(placed, minOf(visibleTop + margin, textBottom - margin - height))
        return placed
    }

    fun left(
        visibleLeft: Int,
        visibleRight: Int,
        width: Int,
        areaLeft: Int,
        areaRight: Int,
        margin: Int,
        inset: Int,
        mine: Boolean,
    ): Int {
        val minLeft = areaLeft + margin
        val maxLeft = (areaRight - margin - width).coerceAtLeast(minLeft)
        val spare = (visibleRight - visibleLeft - width).coerceAtLeast(0)
        val side = minOf(inset, spare / 2)
        val anchored = when {
            spare == 0 -> ((visibleLeft + visibleRight) shr 1) - width / 2
            mine -> visibleRight - width - side
            else -> visibleLeft + side
        }
        return anchored.coerceIn(minLeft, maxLeft)
    }
}
