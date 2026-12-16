package com.kryptos.android.ui

import java.text.BreakIterator

object WordBreaks {

    fun keepWhole(text: String, lineEnds: IntArray): Boolean {
        if (lineEnds.isEmpty()) return true
        val breaks = BreakIterator.getLineInstance()
        breaks.setText(text)
        return lineEnds.all { breaks.isBoundary(it) }
    }
}
