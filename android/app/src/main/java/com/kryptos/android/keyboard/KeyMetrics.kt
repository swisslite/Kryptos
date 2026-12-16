package com.kryptos.android.keyboard

import com.kryptos.android.signal.AppSettingsStore.KeyDimensions

object KeyMetrics {

    private const val ROWS = 4
    private const val COMPACT_HEIGHT_DP = 37f
    private const val COMPACT_ROW_GAP_DP = 6f
    private const val MAX_GAP_SHARE = 0.22f

    fun keyHeightDp(size: KeyDimensions, compact: Boolean): Float =
        if (compact) COMPACT_HEIGHT_DP else size.heightDp

    fun labelHeightDp(compact: Boolean): Float = keyHeightDp(KeyDimensions.MEDIUM, compact)

    fun rowGapDp(size: KeyDimensions, compact: Boolean): Float =
        if (compact) COMPACT_ROW_GAP_DP else size.rowGapDp

    fun rowsHeightDp(size: KeyDimensions, compact: Boolean): Float =
        ROWS * keyHeightDp(size, compact) + (ROWS - 1) * rowGapDp(size, compact)

    fun keyGapDp(size: KeyDimensions, cellDp: Float): Float =
        size.keyGapDp.coerceAtMost(maxOf(KeyDimensions.MEDIUM.keyGapDp, cellDp * MAX_GAP_SHARE))
}
