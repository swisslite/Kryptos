package com.kryptos.android.screen

import android.text.InputType

object LockRules {
    const val MAX_PLAIN_CHARS = 64 * 1024
    const val MIN_FIELD_CHARS = 64

    enum class Field { EMPTY, SEALED, TOO_LONG, READY }

    private val unsuitableTextVariations = setOf(
        InputType.TYPE_TEXT_VARIATION_URI,
        InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
        InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS,
        InputType.TYPE_TEXT_VARIATION_PASSWORD,
        InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        InputType.TYPE_TEXT_VARIATION_FILTER,
        InputType.TYPE_TEXT_VARIATION_PHONETIC,
        InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
    )

    fun suitable(inputType: Int, maxLength: Int): Boolean {
        if (maxLength in 1 until MIN_FIELD_CHARS) return false
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> false
            InputType.TYPE_CLASS_TEXT -> (inputType and InputType.TYPE_MASK_VARIATION) !in unsuitableTextVariations
            else -> true
        }
    }

    fun plain(text: CharSequence?, hint: CharSequence?, showingHint: Boolean): String {
        if (showingHint) return ""
        val value = text?.toString().orEmpty()
        return if (hint != null && hint.isNotEmpty() && value == hint.toString()) "" else value
    }

    fun check(plain: String, maxLength: Int, sealed: (String) -> Boolean): Field = when {
        plain.isBlank() -> Field.EMPTY
        plain.length <= MAX_PLAIN_CHARS && sealed(plain) -> Field.SEALED
        plain.length > MAX_PLAIN_CHARS || (maxLength > 0 && plain.length >= maxLength) -> Field.TOO_LONG
        else -> Field.READY
    }
}
