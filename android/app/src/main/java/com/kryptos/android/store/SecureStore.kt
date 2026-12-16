package com.kryptos.android.store

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import androidx.core.content.ContextCompat
import com.kryptos.android.core.SealedBlob
import com.kryptos.android.core.randomBytes
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@SuppressLint("StaticFieldLeak")
object SecureStore {
    internal const val LEGACY_ALIAS = "kryptos.master"
    internal const val UNLOCKED_ALIAS = "kryptos.master.u"
    internal const val PLAIN_ALIAS = "kryptos.master.p"

    private val ALIASES = listOf(UNLOCKED_ALIAS, PLAIN_ALIAS, LEGACY_ALIAS)

    private const val TMP_SUFFIX = ".tmp"
    private const val IV_LENGTH = 12
    private const val TAG_BITS = 128
    private const val DATA_KEY_NAME = "datakey"
    private const val DATA_KEY_LENGTH = 32

    private lateinit var context: Context

    fun init(appContext: Context) {
        context = appContext.applicationContext
        watchScreen()
    }

    fun appContext(): Context = context

    @Volatile private var storeDir: File? = null

    private fun dir(): File {
        storeDir?.let { if (it.isDirectory) return it }
        val resolved = File(context.filesDir, "kryptos")
        if (!resolved.isDirectory) resolved.mkdirs()
        storeDir = resolved
        return resolved
    }

    private fun file(name: String): File {
        require(
            name.isNotEmpty() && name != "." && name != ".." && name != DATA_KEY_NAME &&
                name.none { it == '/' || it == '\\' }
        ) {
            "bad store key"
        }
        return File(dir(), name)
    }

    private fun dataKeyFile(): File = File(dir(), DATA_KEY_NAME)

    private class Master(val alias: String, val key: SecretKey)

    @Volatile private var cachedMaster: Master? = null

    @Volatile private var cachedData: SecretKey? = null

    private val watching = AtomicBoolean(false)

    private fun watchScreen() {
        if (!watching.compareAndSet(false, true)) return
        runCatching {
            ContextCompat.registerReceiver(
                context,
                object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) {
                        if (deviceSecure()) cachedData = null
                    }
                },
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    private fun keystore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun aliasKey(ks: KeyStore, alias: String): SecretKey? = ks.getKey(alias, null) as? SecretKey

    private fun master(): Master {
        cachedMaster?.let { return it }
        return resolveMaster().also { cachedMaster = it }
    }

    private fun hasStoredData(): Boolean =
        dir().listFiles()?.any { it.isFile && !it.name.endsWith(TMP_SUFFIX) } == true

    private fun keyguard(): android.app.KeyguardManager =
        context.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager

    private fun deviceSecure(): Boolean = runCatching { keyguard().isDeviceSecure }.getOrDefault(false)

    private fun deviceLocked(): Boolean = runCatching { keyguard().isDeviceLocked }.getOrDefault(false)

    private fun unlockedPolicySupported(): Boolean = KeyPolicy.unlockedSupported(Build.VERSION.SDK_INT)

    private fun softLocked(): Boolean = !unlockedPolicySupported() && deviceLocked()

    private fun resolveMaster(): Master {
        val ks = keystore()
        for (alias in ALIASES) aliasKey(ks, alias)?.let { return Master(alias, it) }
        if (hasStoredData()) {
            throw IllegalStateException("Keystore master key is gone while encrypted data is present")
        }
        return createMaster(deviceSecure() && unlockedPolicySupported())
    }

    private fun createMaster(preferUnlocked: Boolean): Master {
        var last: Throwable? = null
        for (unlockedOnly in listOf(true, false)) {
            if (unlockedOnly && !preferUnlocked) continue
            val alias = if (unlockedOnly) UNLOCKED_ALIAS else PLAIN_ALIAS
            for (strongBox in listOf(true, false)) {
                try {
                    val key = generateMasterKey(alias, strongBox, unlockedOnly)
                    selfTest(key)
                    return Master(alias, key)
                } catch (t: Throwable) {
                    last = t
                    deleteAlias(alias)
                }
            }
        }
        throw IllegalStateException("Keystore unavailable", last)
    }

    private fun selfTest(key: SecretKey) {
        val enc = Cipher.getInstance("AES/GCM/NoPadding")
        enc.init(Cipher.ENCRYPT_MODE, key)
        val probe = enc.doFinal(ByteArray(16))
        val dec = Cipher.getInstance("AES/GCM/NoPadding")
        dec.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, enc.iv))
        dec.doFinal(probe)
    }

    private fun generateMasterKey(alias: String, strongBox: Boolean, unlockedOnly: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
        if (Build.VERSION.SDK_INT >= 28) {
            if (unlockedOnly) spec.setUnlockedDeviceRequired(true)
            if (strongBox) spec.setIsStrongBoxBacked(true)
        } else {
            if (strongBox) throw IllegalStateException("StrongBox requires API 28")
            if (unlockedOnly) throw IllegalStateException("Unlocked-device policy requires API 28")
        }
        generator.init(spec.build())
        return generator.generateKey()
    }

    fun keysLocked(): Boolean {
        if (cachedData != null && dataKeyFile().exists()) return false
        if (softLocked()) return true
        val key = cachedMaster?.key ?: try {
            val ks = keystore()
            ALIASES.firstNotNullOfOrNull { aliasKey(ks, it) }
        } catch (e: Exception) {
            return true
        } ?: return false
        val failure = runCatching { selfTest(key) }.exceptionOrNull() ?: return false
        return needsUnlock(failure) || deviceLocked()
    }

    private fun needsUnlock(failure: Throwable): Boolean {
        if (failure is UserNotAuthenticatedException) return true
        if (Build.VERSION.SDK_INT < 33) return false
        val reported = generateSequence(failure) { it.cause }.take(8)
            .filterIsInstance<android.security.KeyStoreException>().firstOrNull() ?: return false
        return reported.requiresUserAuthentication() || reported.isTransientFailure
    }

    private fun deleteAlias(alias: String) {
        runCatching { keystore().deleteEntry(alias) }
    }

    @Synchronized
    fun destroyMasterKey() {
        cachedMaster = null
        cachedData = null
        for (alias in ALIASES) deleteAlias(alias)
    }

    @Synchronized
    fun migrateKeyPolicyIfNeeded(): Boolean {
        val migration: KeyPolicy.Migration
        val existing: SecretKey?
        try {
            val ks = keystore()
            val present = ALIASES.filter { aliasKey(ks, it) != null }.toSet()
            migration = KeyPolicy.migration(Build.VERSION.SDK_INT, deviceSecure(), present) ?: return false
            existing = aliasKey(ks, migration.target)
        } catch (e: Exception) {
            return false
        }
        val stale = migration.retired

        val target = existing ?: run {
            var made: SecretKey? = null
            for (strongBox in listOf(true, false)) {
                try {
                    val key = generateMasterKey(migration.target, strongBox, migration.target == UNLOCKED_ALIAS)
                    selfTest(key)
                    made = key
                    break
                } catch (t: Throwable) {
                    deleteAlias(migration.target)
                }
            }
            made ?: return false
        }
        cachedMaster = Master(migration.target, target)

        var complete = true
        val keyFile = dataKeyFile()
        if (keyFile.exists()) {
            val raw = keyFile.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }
                ?.let { openLegacy(it) }
            if (raw == null) {
                complete = false
            } else {
                val rewritten = runCatching { writeSealed(keyFile, seal(target, raw)) }.isSuccess
                raw.fill(0)
                if (!rewritten) complete = false
            }
        }
        for (f in dir().listFiles().orEmpty()) {
            if (!f.isFile || f.name == DATA_KEY_NAME) continue
            if (f.name.endsWith(TMP_SUFFIX)) {
                f.delete()
                continue
            }
            if (!runCatching { resealFile(f.name) }.getOrDefault(false)) complete = false
        }
        if (!complete) return false
        for (alias in stale) deleteAlias(alias)
        return true
    }

    fun resealLegacy(): Boolean {
        var complete = true
        for (f in dir().listFiles().orEmpty()) {
            if (!f.isFile || f.name == DATA_KEY_NAME || f.name.endsWith(TMP_SUFFIX)) continue
            if (!runCatching { resealFile(f.name) }.getOrDefault(false)) complete = false
        }
        return complete
    }

    @Synchronized
    private fun resealFile(name: String): Boolean {
        val f = file(name)
        if (!f.isFile) return true
        val blob = f.readBytes()
        val key = dataKey(create = true) ?: return false
        if (SealedBlob.open(key, blob, context(name))?.also { it.fill(0) } != null) return true
        val plain = openLegacy(blob) ?: return false
        try {
            writeSealed(f, SealedBlob.seal(key, plain, context(name)))
        } finally {
            plain.fill(0)
        }
        return true
    }

    private fun context(name: String): ByteArray = name.toByteArray(Charsets.UTF_8)

    private fun dataKey(create: Boolean): SecretKey? {
        val keyFile = dataKeyFile()
        cachedData?.let { cached ->
            if (keyFile.exists()) return cached
            cachedData = null
        }
        if (keyFile.exists()) {
            val raw = openLegacy(keyFile.readBytes())
                ?: throw IllegalStateException("SecureStore: data key exists but cannot be opened (device locked or Keystore unavailable)")
            try {
                if (raw.size != DATA_KEY_LENGTH) throw IllegalStateException("SecureStore: data key is damaged")
                return SecretKeySpec(raw, "AES").also { cachedData = it }
            } finally {
                raw.fill(0)
            }
        }
        if (!create) return null
        if (hasSealedData()) throw IllegalStateException("SecureStore: data key is gone while sealed data is present")
        val raw = randomBytes(DATA_KEY_LENGTH)
        try {
            writeSealed(keyFile, seal(master().key, raw))
            return SecretKeySpec(raw, "AES").also { cachedData = it }
        } finally {
            raw.fill(0)
        }
    }

    private fun hasSealedData(): Boolean =
        dir().listFiles().orEmpty().any { f ->
            f.isFile && f.name != DATA_KEY_NAME && !f.name.endsWith(TMP_SUFFIX) && runCatching {
                FileInputStream(f).use { input ->
                    val head = ByteArray(64)
                    var n = 0
                    while (n < head.size) {
                        val r = input.read(head, n, head.size - n)
                        if (r < 0) break
                        n += r
                    }
                    SealedBlob.isSealed(head.copyOf(n))
                }
            }.getOrDefault(false)
        }

    @Synchronized
    fun read(name: String): ByteArray? = decryptFile(file(name))

    @Synchronized
    fun readStrict(name: String): ByteArray? {
        val f = file(name)
        if (!f.exists()) return null
        return decryptFile(f)
            ?: throw IllegalStateException("SecureStore: '$name' exists but cannot be decrypted (device locked or Keystore unavailable)")
    }

    private fun decryptFile(f: File): ByteArray? {
        if (!f.exists()) return null
        val blob = runCatching { f.readBytes() }.getOrNull() ?: return null
        if (SealedBlob.isSealed(blob)) {
            val key = runCatching { dataKey(create = false) }.getOrNull()
            if (key != null) SealedBlob.open(key, blob, context(f.name))?.let { return it }
        }
        return openLegacy(blob)
    }

    private fun openLegacy(blob: ByteArray): ByteArray? {
        if (blob.size <= IV_LENGTH) return null
        val iv = blob.copyOfRange(0, IV_LENGTH)
        val ct = blob.copyOfRange(IV_LENGTH, blob.size)
        val active = runCatching { master() }.getOrNull()
        if (active != null) open(active.key, iv, ct)?.let { return it }
        val ks = runCatching { keystore() }.getOrNull() ?: return null
        for (alias in ALIASES) {
            if (alias == active?.alias) continue
            val key = runCatching { aliasKey(ks, alias) }.getOrNull() ?: continue
            open(key, iv, ct)?.let { return it }
        }
        return null
    }

    private fun open(key: SecretKey, iv: ByteArray, ct: ByteArray): ByteArray? = runCatching {
        check(!softLocked())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.doFinal(ct)
    }.getOrNull()

    private fun seal(key: SecretKey, data: ByteArray): ByteArray {
        check(!softLocked()) { "SecureStore: device is locked" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher.iv + cipher.doFinal(data)
    }

    @Synchronized
    fun write(name: String, data: ByteArray) {
        val target = file(name)
        val blob = try {
            SealedBlob.seal(dataKey(create = true)!!, data, context(target.name))
        } catch (first: Exception) {
            if (cachedMaster == null) throw first
            cachedMaster = null
            cachedData = null
            SealedBlob.seal(dataKey(create = true)!!, data, context(target.name))
        }
        writeSealed(target, blob)
    }

    private fun writeSealed(target: File, blob: ByteArray) {
        val tmp = File(dir(), "${target.name}$TMP_SUFFIX")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(blob)
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) throw IOException("SecureStore: cannot commit '${target.name}'")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    @Synchronized
    fun exists(name: String): Boolean = file(name).exists()

    @Synchronized
    fun delete(name: String) {
        file(name).delete()
    }

    private val OBSOLETE_KEYS = listOf("engine.check")

    @Synchronized
    fun purgeObsolete() {
        for (name in OBSOLETE_KEYS) file(name).delete()
    }

    @Synchronized
    fun deleteAll() {
        dir().listFiles()?.forEach { it.delete() }
        destroyMasterKey()
    }

    private const val SETTINGS_KEY = "settings"

    private val LEGACY_SETTING_KEYS = setOf(
        "kb.learned.words",
        "kb.learned.bigrams",
        "kb.emoji.recents",
        "kb.clip.handled",
        "privacy.duresspin",
        "privacy.duresspin.hash",
        "privacy.duresspin.salt",
        "privacy.duresspin.iter",
        "privacy.duresspin.argon2.hash",
        "privacy.duresspin.argon2.salt",
    )

    private val securePrefs: SecurePrefs by lazy {
        SecurePrefs(SETTINGS_KEY, ::legacyPrefs, LEGACY_SETTING_KEYS)
    }

    fun prefs(): SharedPreferences = securePrefs

    fun settingsReadable(): Boolean = runCatching { securePrefs.isReady() }.getOrDefault(false)

    fun legacyPrefs(): SharedPreferences =
        context.getSharedPreferences("kryptos.settings", Context.MODE_PRIVATE)

    fun retireLegacyPrefs() {
        if (!exists(SETTINGS_KEY)) return
        runCatching {
            val old = legacyPrefs()
            if (old.all.isNotEmpty()) old.edit().clear().commit()
        }
    }

    fun eraseSettings() {
        runCatching { prefs().edit().clear().commit() }
        runCatching { legacyPrefs().edit().clear().commit() }
    }
}

internal object KeyPolicy {
    private const val UNLOCKED_SINCE_SDK = 35

    class Migration(val target: String, val retired: List<String>)

    fun unlockedSupported(sdk: Int): Boolean = sdk >= UNLOCKED_SINCE_SDK

    fun migration(sdk: Int, deviceSecure: Boolean, present: Set<String>): Migration? {
        val unlocked = unlockedSupported(sdk)
        if (unlocked && !deviceSecure) return null
        val target = if (unlocked) SecureStore.UNLOCKED_ALIAS else SecureStore.PLAIN_ALIAS
        val retiring = if (unlocked) {
            listOf(SecureStore.PLAIN_ALIAS, SecureStore.LEGACY_ALIAS)
        } else {
            listOf(SecureStore.UNLOCKED_ALIAS)
        }
        val retired = retiring.filter { it in present }
        return if (retired.isEmpty()) null else Migration(target, retired)
    }
}
