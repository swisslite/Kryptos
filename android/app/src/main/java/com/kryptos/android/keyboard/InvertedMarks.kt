package com.kryptos.android.keyboard

object InvertedMarks {

    fun stripTrailing(text: String): String? {
        var end = text.length
        while (end > 0 && (text[end - 1] == '¿' || text[end - 1] == '¡')) end--
        return if (end == text.length) null else text.substring(0, end)
    }
}
