package com.kryptos.android.screen

import kotlin.math.roundToInt

data class LockBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

data class LockSpot(val right: Boolean, val side: Float, val keyboard: Boolean, val offset: Float) {

    fun encode(): String = "${bit(right)},${tenths(side)},${bit(keyboard)},${tenths(offset)}"

    companion object {
        const val DEFAULT_SIDE_DP = 8f
        const val DEFAULT_OFFSET_DP = 72f
        private const val MAX_DP = 10_000f

        fun default(rtl: Boolean): LockSpot = LockSpot(!rtl, DEFAULT_SIDE_DP, true, DEFAULT_OFFSET_DP)

        fun decode(raw: String?): LockSpot? {
            val parts = raw?.split(',') ?: return null
            if (parts.size != 4) return null
            return LockSpot(
                flag(parts[0]) ?: return null,
                distance(parts[1]) ?: return null,
                flag(parts[2]) ?: return null,
                distance(parts[3]) ?: return null,
            )
        }

        private fun bit(value: Boolean): String = if (value) "1" else "0"

        private fun flag(raw: String): Boolean? = when (raw) {
            "1" -> true
            "0" -> false
            else -> null
        }

        private fun distance(raw: String): Float? =
            raw.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f && it <= MAX_DP }

        private fun tenths(value: Float): Float = (value.coerceIn(0f, MAX_DP) * 10f).roundToInt() / 10f
    }
}

object LockPlacement {

    fun bar(display: LockBounds, window: LockBounds): Boolean {
        val wide = window.width * 5 >= display.width * 4 && window.height * 4 <= display.height
        val tall = window.height * 5 >= display.height * 4 && window.width * 4 <= display.width
        return (wide && (window.top <= display.top || window.bottom >= display.bottom)) ||
            (tall && (window.left <= display.left || window.right >= display.right))
    }

    fun area(display: LockBounds, bars: List<LockBounds>): LockBounds {
        var left = display.left
        var top = display.top
        var right = display.right
        var bottom = display.bottom
        for (window in bars) {
            if (!bar(display, window)) continue
            if (window.width * 5 >= display.width * 4) {
                if (window.top <= display.top) top = maxOf(top, window.bottom) else bottom = minOf(bottom, window.top)
            } else {
                if (window.left <= display.left) left = maxOf(left, window.right) else right = minOf(right, window.left)
            }
        }
        return if (right > left && bottom > top) LockBounds(left, top, right, bottom) else display
    }

    fun union(parts: List<LockBounds>): LockBounds? {
        if (parts.isEmpty()) return null
        return LockBounds(parts.minOf { it.left }, parts.minOf { it.top }, parts.maxOf { it.right }, parts.maxOf { it.bottom })
    }

    fun moving(display: LockBounds, ime: LockBounds?, previous: LockBounds?): Boolean =
        ime != null && (ime != previous || ime.bottom > display.bottom)

    fun floor(area: LockBounds, keyboard: List<LockBounds>, left: Int, size: Int): Int {
        var floor = area.bottom
        for (part in keyboard) {
            if (part.right <= left || part.left >= left + size || part.top >= area.bottom || part.bottom <= area.top) continue
            floor = minOf(floor, maxOf(part.top, area.top))
        }
        return floor
    }

    fun fits(area: LockBounds, floor: Int, size: Int): Boolean = area.width >= size && floor - area.top >= size

    fun clampLeft(left: Int, area: LockBounds, size: Int): Int = clamp(left, area.left, area.right - size)

    fun clampTop(top: Int, area: LockBounds, floor: Int, size: Int): Int = clamp(top, area.top, floor - size)

    fun left(spot: LockSpot, area: LockBounds, size: Int, density: Float): Int {
        val offset = (spot.side * density).roundToInt()
        return clampLeft(if (spot.right) area.right - offset - size else area.left + offset, area, size)
    }

    fun top(spot: LockSpot, area: LockBounds, floor: Int, size: Int, density: Float): Int {
        val offset = (spot.offset * density).roundToInt()
        return clampTop(if (spot.keyboard) floor - offset - size else area.top + offset, area, floor, size)
    }

    fun spot(left: Int, top: Int, area: LockBounds, floor: Int, size: Int, density: Float): LockSpot {
        val x = clampLeft(left, area, size)
        val y = clampTop(top, area, floor, size)
        val right = x * 2 + size > area.left + area.right
        val keyboard = y * 2 + size > area.top + floor
        val side = if (right) area.right - size - x else x - area.left
        val offset = if (keyboard) floor - size - y else y - area.top
        return LockSpot(right, side.coerceAtLeast(0) / density, keyboard, offset.coerceAtLeast(0) / density)
    }

    fun blocked(left: Int, top: Int, size: Int, blockers: List<LockBounds>): Boolean = blockers.any {
        it.width >= size * 2 && it.height >= size * 2 &&
            it.left < left + size && left < it.right && it.top < top + size && top < it.bottom
    }

    private fun clamp(value: Int, min: Int, max: Int): Int = if (max < min) min else value.coerceIn(min, max)
}
