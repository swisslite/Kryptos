package com.kryptos.android.keyboard

object KeyboardField {
    private class Field(val pkg: String, val inputType: Int)

    @Volatile private var current: Field? = null

    fun started(pkg: String?, inputType: Int) {
        current = pkg?.let { Field(it, inputType) }
    }

    fun finished() {
        current = null
    }

    fun inputType(pkg: String): Int? = current?.takeIf { it.pkg == pkg }?.inputType
}
