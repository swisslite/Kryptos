package com.kryptos.android.keyboard

object FieldClear {

    const val POLL_MS = 32L
    const val WAIT_MS = 1_000L

    enum class Outcome { CLEARED, PENDING, FIELD_CHANGED, REFUSED, PARTIAL }

    fun outcome(
        sameField: Boolean,
        empty: Boolean,
        waitedMs: Long,
        original: String,
        current: () -> String,
    ): Outcome = when {
        !sameField -> Outcome.FIELD_CHANGED
        empty -> Outcome.CLEARED
        waitedMs < WAIT_MS -> Outcome.PENDING
        current() == original -> Outcome.REFUSED
        else -> Outcome.PARTIAL
    }
}
