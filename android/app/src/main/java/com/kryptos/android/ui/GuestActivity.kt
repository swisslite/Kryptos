package com.kryptos.android.ui

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import com.kryptos.android.AppLanguage
import com.kryptos.android.security.AppLock
import com.kryptos.android.security.DataWipe
import com.kryptos.android.signal.AppSettingsStore
import com.kryptos.android.store.SecureStore

abstract class GuestActivity : FragmentActivity() {
    private val access = mutableStateOf<AppLock.Guest?>(null)
    private val covered = mutableStateOf(false)
    private val main = Handler(Looper.getMainLooper())
    private val recheck = Runnable { enter() }
    private var owner = false
    private val wipesSeen = DataWipe.wipes.value

    protected open val overlay: Boolean get() = false

    override fun attachBaseContext(newBase: Context) {
        SecureStore.init(newBase)
        AppSettingsStore.loadUiState()
        super.attachBaseContext(runCatching { AppLanguage.wrap(newBase) }.getOrDefault(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        applyShield()
        hardenWindow()
        setContent {
            KryptosTheme {
                NoKeyboardLearning { Gate() }
            }
        }
    }

    @Composable
    private fun Gate() {
        val locked by AppLock.locked.collectAsState()
        val wipes by DataWipe.wipes.collectAsState()
        if (wipes != wipesSeen) {
            LaunchedEffect(Unit) { close() }
            return
        }
        when (access.value) {
            null -> Unit
            AppLock.Guest.UNAVAILABLE -> StorageLockedScreen()
            AppLock.Guest.LOCKED -> if (locked) LockScreen(this) else Opened()
            AppLock.Guest.OPEN -> Opened()
        }
    }

    @Composable
    private fun Opened() {
        Content()
        if (covered.value && !overlay) Box(Modifier.fillMaxSize().background(K.bg))
    }

    @Composable
    protected abstract fun Content()

    private fun close() {
        if (isTaskRoot) finishAndRemoveTask() else finish()
    }

    private fun enter() {
        val next = AppLock.enterGuest(this)
        if (next == AppLock.Guest.LOCKED) owner = true
        access.value = next
        main.removeCallbacks(recheck)
        if (!owner) AppLock.cryptoSessionEndsIn()?.let { main.postDelayed(recheck, it + RECHECK_MARGIN_MS) }
    }

    override fun onResume() {
        super.onResume()
        if (DataWipe.wipes.value != wipesSeen) {
            close()
            return
        }
        covered.value = false
        enter()
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(recheck)
        covered.value = true
        if (owner) {
            owner = false
            AppLock.leaveGuest()
        }
    }

    private companion object {
        const val RECHECK_MARGIN_MS = 200L
    }
}
