package com.kryptos.android.keyboard

import android.view.inputmethod.EditorInfo

object ReturnAction {

    fun of(inputType: Int, imeOptions: Int): Int? {
        if (inputType == 0) return null
        if (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return null
        return when (val action = imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_PREVIOUS,
            -> action
            else -> null
        }
    }
}
