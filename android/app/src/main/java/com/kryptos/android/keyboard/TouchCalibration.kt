package com.kryptos.android.keyboard

import com.kryptos.android.core.CachePurge
import com.kryptos.android.store.SecureStore

object TouchCalibration {
    private const val STORE = "kb.touch"

    @Volatile private var cached: TouchOffsets? = null
    @Volatile private var dirty = false
    @Volatile private var generation = 0

    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "kryptos-touch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    init {
        CachePurge.register { drop() }
    }

    fun prefetch() {
        if (cached != null) return
        val gen = generation
        runCatching {
            writer.execute {
                if (cached != null || gen != generation) return@execute
                val loaded = runCatching {
                    SecureStore.readStrict(STORE)?.let { TouchOffsets.decode(String(it, Charsets.UTF_8)) } ?: TouchOffsets()
                }.getOrNull() ?: return@execute
                synchronized(this) { if (cached == null && gen == generation) cached = loaded }
            }
        }
    }

    fun current(): TouchOffsets? = cached

    fun record(row: Int, errorDp: Float, pitchDp: Float) {
        val offsets = cached ?: return
        if (offsets.record(row, errorDp, pitchDp)) dirty = true
    }

    fun save() {
        val offsets = cached ?: return
        if (!dirty) return
        dirty = false
        val gen = generation
        val data = offsets.encode().toByteArray(Charsets.UTF_8)
        runCatching {
            writer.execute {
                if (gen != generation) return@execute
                runCatching { SecureStore.write(STORE, data) }
                if (gen != generation) runCatching { SecureStore.delete(STORE) }
            }
        }
    }

    @Synchronized fun forget() {
        drop()
        runCatching { SecureStore.delete(STORE) }
    }

    @Synchronized private fun drop() {
        generation++
        cached = null
        dirty = false
    }
}
