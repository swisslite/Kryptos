package com.kryptos.android.keyboard

import kotlin.math.hypot

object KeyZones {

    const val HYSTERESIS_DP = 8f

    fun rowAt(y: Float, faceTops: FloatArray, shifts: FloatArray): Int {
        if (faceTops.isEmpty()) return -1
        for (i in 1 until faceTops.size) {
            if (y < faceTops[i] + shifts.getOrElse(i - 1) { 0f }) return i - 1
        }
        return faceTops.lastIndex
    }

    fun distanceOutside(left: Float, top: Float, right: Float, bottom: Float, x: Float, y: Float): Float {
        val dx = maxOf(left - x, x - right, 0f)
        val dy = maxOf(top - y, y - bottom, 0f)
        return hypot(dx, dy)
    }
}
