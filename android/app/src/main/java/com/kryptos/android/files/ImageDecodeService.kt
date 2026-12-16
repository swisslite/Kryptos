package com.kryptos.android.files

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process

class ImageDecodeService : Service() {
    private val worker = HandlerThread("image-decode")
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        worker.start()
        messenger = Messenger(Handler(worker.looper) { message -> decode(message); true })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        worker.quitSafely()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun decode(request: Message) {
        val input = request.data.apply { classLoader = ParcelFileDescriptor::class.java.classLoader }
        val bitmap: Bitmap? = try {
            input.getParcelable<ParcelFileDescriptor>(KEY_INPUT)?.let { descriptor ->
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { ImageDecoding.decode(it, input.getInt(KEY_SIDE)) }
            }
        } catch (t: Throwable) {
            null
        }
        val reply = Message.obtain(null, 0, request.arg1, 0)
        reply.data = Bundle().apply { putParcelable(KEY_BITMAP, bitmap) }
        runCatching { request.replyTo?.send(reply) }
        bitmap?.recycle()
    }

    companion object {
        internal const val KEY_INPUT = "input"
        internal const val KEY_SIDE = "side"
        internal const val KEY_BITMAP = "bitmap"
        private const val PER_USER = 100_000
        private val ISOLATED = 90_000..99_999

        fun inIsolatedProcess(): Boolean = Process.myUid() % PER_USER in ISOLATED
    }
}
