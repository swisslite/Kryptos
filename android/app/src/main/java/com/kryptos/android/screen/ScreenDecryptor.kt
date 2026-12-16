package com.kryptos.android.screen

import android.os.SystemClock
import com.kryptos.android.core.CachePurge
import com.kryptos.android.core.ExpiringCache
import com.kryptos.android.core.LetterStego
import com.kryptos.android.core.SmartTextStego
import com.kryptos.android.core.TextStego
import com.kryptos.android.core.WireFormat
import com.kryptos.android.core.sha256Hex
import com.kryptos.android.signal.SignalService
import com.kryptos.android.signal.SignalWire
import java.util.concurrent.atomic.AtomicInteger

object ScreenDecryptor {
    private const val MAX_ENTRIES = 500
    private const val HIT_TTL_MS = 5 * 60 * 1000L
    private const val NEG_RETRY_MS = 60_000L
    private const val MAX_STEGO_CHARS = 64_000
    private const val NO_PAYLOAD = 'N'

    const val MAX_SCAN_CHARS = MAX_STEGO_CHARS

    class Result(val name: String, val text: String, val mine: Boolean, val target: String)

    private val clock: () -> Long = { SystemClock.elapsedRealtime() }
    private val cache = ExpiringCache<Result>(MAX_ENTRIES, HIT_TTL_MS, NEG_RETRY_MS, clock)
    private val keys = ExpiringCache<String>(MAX_ENTRIES, HIT_TTL_MS, HIT_TTL_MS, clock)
    private val epoch = AtomicInteger()

    @Volatile var onPurge: ((full: Boolean) -> Unit)? = null

    init {
        CachePurge.register { forget(); onPurge?.invoke(true) }
        CachePurge.registerDecrypted { forget(); onPurge?.invoke(false) }
        CachePurge.registerMisses { cache.clearMisses() }
    }

    fun forget() {
        epoch.incrementAndGet()
        cache.clear()
        keys.clear()
    }

    fun quickCheck(text: String): Boolean {
        if (text.length > MAX_STEGO_CHARS) return false
        if (WireFormat.extractToken(text) != null) return true
        return text.length >= 40 &&
            (TextStego.mightBeStego(text) || SmartTextStego.mightBeStego(text) || LetterStego.mightBeStego(text))
    }

    fun decryptIfPresent(text: String): Result? {
        val start = epoch.get()
        val textKey = sha256Hex(text.toByteArray(Charsets.UTF_8))
        val key = keys.lookup(textKey)?.value ?: dedupKey(text).also { keys.remember(textKey, it) }
        cache.lookup(key)?.let { return it.value }
        val result = if (key[0] == NO_PAYLOAD) null else attempt(text)
        if (epoch.get() == start) cache.remember(key, result)
        return result
    }

    private fun attempt(text: String): Result? {
        val opened = runCatching { SignalService.open(text) }.getOrNull() as? SignalService.Opened.Text ?: return null
        return Result(opened.title, opened.text, opened.mine, opened.chat)
    }

    private fun dedupKey(text: String): String {
        WireFormat.extractToken(text)?.let { run ->
            WireFormat.tokenBytes(run)?.let { return "W" + sha256Hex(it) }
        }
        if (text.length in 40..MAX_STEGO_CHARS) {
            SignalWire.stegoFrame(text)?.let { return "S" + sha256Hex(it) }
        }
        return NO_PAYLOAD + sha256Hex(text.trim().toByteArray(Charsets.UTF_8))
    }
}
