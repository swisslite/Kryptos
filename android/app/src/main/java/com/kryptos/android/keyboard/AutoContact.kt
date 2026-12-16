package com.kryptos.android.keyboard

class AutoContact {
    private var lastSeen: String? = null
    private var sighted = false

    fun startSession() {
        sighted = false
    }

    fun reset() {
        lastSeen = null
        sighted = false
    }

    fun next(targets: Set<String>, hasText: () -> Boolean): String? {
        if (targets.isEmpty()) return null
        val first = !sighted
        sighted = true
        val seen = targets.singleOrNull() ?: return null
        if (seen == lastSeen || (!first && hasText())) return null
        lastSeen = seen
        return seen
    }
}
