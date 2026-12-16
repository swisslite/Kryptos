package com.kryptos.android.files

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.kryptos.android.KryptosApp
import com.kryptos.android.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class FileJobService : Service() {
    private var watcher: Job? = null
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val shown = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION, notification())
            }
        }.isSuccess
        if (!shown) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (awake?.isHeld != true) {
            awake = runCatching {
                getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kryptos:files")
                    .apply { setReferenceCounted(false); acquire(AWAKE_MS) }
            }.getOrNull()
        }
        watcher?.cancel()
        watcher = KryptosApp.scope.launch(Dispatchers.Main) {
            FileJobs.active.first { it.isEmpty() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        watcher?.cancel()
        awake?.let { if (it.isHeld) it.release() }
        awake = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.files_files), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            },
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_kb_lock)
            .setContentTitle(getString(R.string.app_name))
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .build()
    }

    companion object {
        private const val CHANNEL = "files"
        private const val NOTIFICATION = 1
        private const val AWAKE_MS = 6L * 60 * 60 * 1000

        fun start(context: Context) {
            val app = context.applicationContext
            runCatching { app.startForegroundService(Intent(app, FileJobService::class.java)) }
        }
    }
}
