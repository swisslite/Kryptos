package com.kryptos.android

import android.app.Application
import com.kryptos.android.files.ImageDecodeService
import com.kryptos.android.keyboard.EmojiData
import com.kryptos.android.keyboard.SuggestionEngine
import com.kryptos.android.security.DataWipe
import com.kryptos.android.signal.AppSettingsStore
import com.kryptos.android.store.SecureStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

class KryptosApp : Application() {

    companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
    override fun onCreate() {
        super.onCreate()
        if (ImageDecodeService.inIsolatedProcess()) return
        SecureStore.init(this)
        runCatching { AppLanguage.applyProcessLocale() }
        Security.removeProvider("BC")
        Security.addProvider(BouncyCastleProvider())
        purgeLegacyPlaintext()
    }

    private fun purgeLegacyPlaintext() {
        Thread {
            runCatching { DataWipe.restoreKeyboard(this) }
            runCatching { AppSettingsStore.resealCodes() }
            runCatching { SuggestionEngine.migrateLegacyPlaintext() }
            runCatching { EmojiData.migrateLegacy() }
            runCatching { SecureStore.retireLegacyPrefs() }
            runCatching { SecureStore.purgeObsolete() }
            runCatching { AppSettingsStore.purgeObsolete() }
            runCatching { SecureStore.resealLegacy() }
            runCatching { SecureStore.migrateKeyPolicyIfNeeded() }
        }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }
}
