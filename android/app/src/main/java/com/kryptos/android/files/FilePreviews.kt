package com.kryptos.android.files

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.kryptos.android.KryptosApp
import com.kryptos.android.core.CachePurge
import com.kryptos.android.core.FileSource
import com.kryptos.android.signal.FileRef
import com.kryptos.android.store.SecureStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class FileKind {
    IMAGE, VIDEO, AUDIO, OTHER;

    companion object {
        fun of(file: FileRef): FileKind = when {
            file.mime == "image/svg+xml" -> OTHER
            file.mime.startsWith("image/") -> IMAGE
            file.mime.startsWith("video/") -> VIDEO
            file.mime.startsWith("audio/") -> AUDIO
            else -> OTHER
        }
    }
}

class VaultMediaSource(private val source: FileSource) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
        if (size == 0) 0 else source.read(position, buffer, offset, size)

    override fun getSize(): Long = source.size

    override fun close() = FileVault.release(source)
}

object FilePreviews {
    const val THUMB_SIDE = 640
    private const val CACHE_BYTES = 32 * 1024 * 1024

    private val thumbs = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    private val turn = Mutex()

    init {
        CachePurge.register { thumbs.evictAll() }
    }

    fun cached(file: FileRef): Bitmap? = thumbs.get(file.id)

    fun forget(id: String) {
        thumbs.remove(id)
    }

    suspend fun thumb(profile: String, file: FileRef): Bitmap? {
        thumbs.get(file.id)?.let { return it }
        return turn.withLock {
            thumbs.get(file.id) ?: load(profile, file)?.also { thumbs.put(file.id, it) }
        }
    }

    private suspend fun load(profile: String, file: FileRef): Bitmap? = when (FileKind.of(file)) {
        FileKind.IMAGE -> image(profile, file, THUMB_SIDE, opened = false)
        FileKind.VIDEO -> frame(profile, file)
        else -> null
    }

    private suspend fun <T> opened(profile: String, file: FileRef, block: suspend (FileSource) -> T?): T? =
        withContext(Dispatchers.IO) {
            val source = runCatching { file.pointer()?.let { FileVault.open(profile, it) } }.getOrNull() ?: return@withContext null
            try {
                block(source)
            } finally {
                FileVault.release(source)
            }
        }

    suspend fun image(profile: String, file: FileRef, side: Int, opened: Boolean): Bitmap? {
        if (file.size > ImageDecoding.MAX_BYTES) return null
        return opened(profile, file) { source ->
            when {
                !systemCoded(source) -> IsolatedDecoder.decode(source, side)
                opened -> withContext(Dispatchers.IO) { runCatching { ImageDecoding.decode(source.stream(), side) }.getOrNull() }
                else -> null
            }
        }
    }

    private suspend fun systemCoded(source: FileSource): Boolean = withContext(Dispatchers.IO) {
        val head = ByteArray(ImageDecoding.HEAD_SIZE)
        runCatching { source.read(0, head, 0, head.size) == head.size && ImageDecoding.isHeif(head) }.getOrDefault(false)
    }

    private suspend fun frame(profile: String, file: FileRef): Bitmap? = opened(profile, file) { source ->
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(VaultMediaSource(source))
                if (Build.VERSION.SDK_INT >= 27) {
                    retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMB_SIDE, THUMB_SIDE)
                } else {
                    retriever.frameAtTime
                }
            } catch (e: Exception) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }
    }
}

private object IsolatedDecoder {
    private const val TIMEOUT_MS = 20_000L
    private const val IDLE_MS = 20_000L

    private val main = Handler(Looper.getMainLooper())
    private val waiting = HashMap<Int, CompletableDeferred<Bitmap?>>()
    private val bound = Mutex()
    private var connection: Link? = null
    private var number = 0
    private var users = 0

    private class Link : ServiceConnection {
        val service = CompletableDeferred<Messenger?>()

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service.complete(Messenger(binder))
        }

        override fun onServiceDisconnected(name: ComponentName) = lost(this)

        override fun onBindingDied(name: ComponentName) = lost(this)

        override fun onNullBinding(name: ComponentName) = lost(this)
    }

    private val replies = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            waiting.remove(message.arg1)?.complete(bitmap(message.data))
            true
        },
    )

    @Suppress("DEPRECATION")
    private fun bitmap(data: Bundle): Bitmap? = runCatching {
        data.classLoader = Bitmap::class.java.classLoader
        data.getParcelable<Bitmap>(ImageDecodeService.KEY_BITMAP)
    }.getOrNull()

    private fun lost(link: Link) {
        main.post {
            link.service.complete(null)
            if (connection === link) {
                connection = null
                runCatching { SecureStore.appContext().unbindService(link) }
                waiting.values.forEach { it.complete(null) }
                waiting.clear()
            }
        }
    }

    private suspend fun service(): Messenger? = bound.withLock {
        val link = connection ?: Link().also { fresh ->
            connection = fresh
            val context = SecureStore.appContext()
            val ok = runCatching {
                context.bindService(Intent(context, ImageDecodeService::class.java), fresh, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!ok) {
                connection = null
                fresh.service.complete(null)
            }
        }
        link.service.await()
    }

    suspend fun decode(source: FileSource, side: Int): Bitmap? = withContext(Dispatchers.Main) {
        users++
        try {
            withTimeoutOrNull(TIMEOUT_MS) { request(source, side) }
        } finally {
            users--
            rest()
        }
    }

    private suspend fun request(source: FileSource, side: Int): Bitmap? {
        val service = service() ?: return null
        val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: return null
        val id = ++number
        val answer = CompletableDeferred<Bitmap?>()
        waiting[id] = answer
        KryptosApp.scope.launch(Dispatchers.IO) {
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { source.stream().copyTo(it, COPY_BYTES) }
            }
        }
        try {
            val message = Message.obtain(null, 0, id, 0)
            message.data = Bundle().apply {
                putParcelable(ImageDecodeService.KEY_INPUT, pipe[0])
                putInt(ImageDecodeService.KEY_SIDE, side)
            }
            message.replyTo = replies
            val sent = runCatching { service.send(message) }.isSuccess
            runCatching { pipe[0].close() }
            return if (sent) answer.await() else null
        } finally {
            waiting.remove(id)
        }
    }

    private fun rest() {
        val before = number
        KryptosApp.scope.launch(Dispatchers.Main) {
            delay(IDLE_MS)
            if (users > 0 || number != before) return@launch
            val link = connection ?: return@launch
            connection = null
            runCatching { SecureStore.appContext().unbindService(link) }
        }
    }

    private const val COPY_BYTES = 64 * 1024
}
