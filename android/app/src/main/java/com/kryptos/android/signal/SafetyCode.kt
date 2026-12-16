package com.kryptos.android.signal

import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator

object SafetyCode {
    private const val ITERATIONS = 5200
    private const val VERSION = 2
    private const val HALF = 30
    private const val GROUP = 5
    private const val SHORT_GROUPS = 3
    private const val ROW_GROUPS = 3
    private const val KEEP_TOGETHER = "\u00A0"

    fun of(local: IdentityKey, remote: IdentityKey): String =
        NumericFingerprintGenerator(ITERATIONS)
            .createFor(VERSION, local.serialize(), local, remote.serialize(), remote)
            .displayableFingerprint
            .displayText

    fun own(key: IdentityKey): String = of(key, key).take(HALF)

    fun short(code: String): String =
        listOf(code.take(HALF), code.drop(HALF))
            .map { groups(it).take(SHORT_GROUPS).joinToString(KEEP_TOGETHER) }
            .filter { it.isNotEmpty() }
            .joinToString(" ")

    fun rows(code: String): List<String> = groups(code).chunked(ROW_GROUPS).map { it.joinToString(" ") }

    private fun groups(digits: String): List<String> = digits.chunked(GROUP)
}
