package com.kryptos.android.signal

import com.kryptos.android.core.ArchivedContact
import com.kryptos.android.core.ArchivedFile
import com.kryptos.android.core.ArchivedMessage
import com.kryptos.android.core.ArchivedPeerKey
import com.kryptos.android.core.ArchivedProfile
import com.kryptos.android.core.ArchivedRetired
import com.kryptos.android.core.ArchivedSession
import com.kryptos.android.AppLanguage
import com.kryptos.android.R
import com.kryptos.android.core.CachePurge
import com.kryptos.android.core.CipherException
import com.kryptos.android.core.Deflate
import com.kryptos.android.core.FileFormat
import com.kryptos.android.core.FilePointer
import com.kryptos.android.core.GroupFormat
import com.kryptos.android.core.KeyText
import com.kryptos.android.core.WireFormat
import com.kryptos.android.files.FileVault
import com.kryptos.android.security.ClipboardGuard
import com.kryptos.android.core.wipingBytes
import com.kryptos.android.store.SecureStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPrivateKey
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

object SignalService {
    private val KEY_PREFIX = KeyText.PREFIX

    private const val ROTATION_INTERVAL_MS = 2L * 24 * 3600 * 1000
    private const val RETENTION_MS = 30L * 24 * 3600 * 1000
    private const val ONE_TIME_POOL_LIMIT = 100

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val rng = SecureRandom()

    val profiles = MutableStateFlow<List<Profile>>(emptyList())
    val currentID = MutableStateFlow("")
    val contacts = MutableStateFlow<List<Contact>>(emptyList())
    val messages = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())
    val autoDelete = MutableStateFlow<Map<String, Double>>(emptyMap())
    val pinned = MutableStateFlow<Set<String>>(emptySet())
    val verified = MutableStateFlow<Set<String>>(emptySet())
    val myFingerprint = MutableStateFlow("")
    val mySafetyNumber = MutableStateFlow("")
    private val safetyCodes = ConcurrentHashMap<String, String>()
    private val receiving = HashSet<String>()
    val unavailableProfiles = MutableStateFlow<Set<String>>(emptySet())
    val groups = MutableStateFlow<List<GroupView>>(emptyList())
    val pendingJoins = MutableStateFlow<List<PendingJoinView>>(emptyList())

    private lateinit var identity: IdentityKeyPair
    private lateinit var store: KryptosSignalStore
    private lateinit var meta: Meta
    private lateinit var groupMe: GroupWire.Me
    private var history: HistoryStore? = null
    private var maintainedDay = Long.MIN_VALUE

    private object StoreKey {
        const val index = "index"
        fun identity(id: String) = "identity.$id"
        fun meta(id: String) = "meta.$id"
        fun store(id: String) = "store.$id"
    }

    @Volatile private var initialized = false

    val isReady: Boolean get() = initialized

    fun ensureInitialized() {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            var index = loadIndex()
            if (index.profiles.isEmpty()) {
                val p = Profile(name = defaultProfileName(1))
                index = ProfilesIndex(profiles = listOf(p), currentID = p.id)
                saveIndex(index)
            }
            val localized = index.profiles.map(::relocalizedDefaultName)
            profiles.value = localized
            val preferred = if (localized.any { it.id == index.currentID }) index.currentID else localized[0].id
            val order = listOf(preferred) + localized.map { it.id }.filter { it != preferred }
            var failure: Throwable? = null
            for (id in order) {
                val loaded = try {
                    readProfile(id)
                } catch (t: Throwable) {
                    failure = t
                    markUnavailable(id)
                    continue
                }
                adopt(id, loaded)
                clearUnavailable(id)
                if (localized != index.profiles && id == preferred) persistIndex()
                initialized = true
                return
            }
            throw IllegalStateException("no Kryptos profile could be opened", failure)
        }
    }

    private fun markUnavailable(id: String) {
        unavailableProfiles.value = unavailableProfiles.value + id
    }

    private fun clearUnavailable(id: String) {
        if (id in unavailableProfiles.value) unavailableProfiles.value = unavailableProfiles.value - id
    }

    private fun defaultProfileName(n: Int): String =
        AppLanguage.wrap(SecureStore.appContext()).getString(R.string.profile_n, n)

    private val autoNamePrefixes = listOf("Profile ", "Профиль ", "Profil ", "Perfil ", "个人资料 ", "نمایه ")

    private fun relocalizedDefaultName(profile: Profile): Profile {
        for (prefix in autoNamePrefixes) {
            if (!profile.name.startsWith(prefix)) continue
            val n = profile.name.substring(prefix.length).toIntOrNull() ?: continue
            val localized = defaultProfileName(n)
            return if (localized == profile.name) profile else profile.copy(name = localized)
        }
        return profile
    }

    private fun loadIndex(): ProfilesIndex =
        SecureStore.readStrict(StoreKey.index)?.let {
            try {
                json.decodeFromString<ProfilesIndex>(String(it, Charsets.UTF_8))
            } catch (e: Exception) {
                throw IllegalStateException("SignalService: profiles index exists but cannot be parsed", e)
            }
        } ?: ProfilesIndex(emptyList(), "")

    @OptIn(ExperimentalSerializationApi::class)
    private fun saveIndex(index: ProfilesIndex) {
        writeWiped(StoreKey.index, wipingBytes { json.encodeToStream(ProfilesIndex.serializer(), index, it) })
    }

    private fun writeWiped(name: String, data: ByteArray) {
        try {
            SecureStore.write(name, data)
        } finally {
            data.fill(0)
        }
    }

    private fun persistIndex() = saveIndex(ProfilesIndex(profiles.value, currentID.value))

    fun relocalizeProfileNames() {
        synchronized(lock) {
            if (!initialized) return
            val localized = profiles.value.map(::relocalizedDefaultName)
            if (localized == profiles.value) return
            profiles.value = localized
            persistIndex()
        }
    }

    fun switchTo(id: String): Boolean = synchronized(lock) {
        if (profiles.value.none { it.id == id }) return false
        if (initialized && currentID.value == id) return true
        val loaded = try {
            readProfile(id)
        } catch (t: Throwable) {
            markUnavailable(id)
            return false
        }
        CachePurge.purgeAll()
        adopt(id, loaded)
        clearUnavailable(id)
        persistIndex()
        true
    }

    fun createProfile(name: String): Profile? = synchronized(lock) {
        val trimmed = name.trim()
        val profile = Profile(name = trimmed.ifEmpty { defaultProfileName(profiles.value.size + 1) })
        val loaded = try {
            readProfile(profile.id)
        } catch (t: Throwable) {
            runCatching { wipeStorage(profile.id) }
            return null
        }
        CachePurge.purgeAll()
        profiles.value = profiles.value + profile
        adopt(profile.id, loaded)
        persistIndex()
        profile
    }

    fun renameProfile(id: String, name: String): Unit = synchronized(lock) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val list = profiles.value
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0 || list[idx].name == trimmed) return
        profiles.value = list.mapIndexed { i, p -> if (i == idx) p.copy(name = trimmed) else p }
        persistIndex()
    }

    fun renameContact(contact: Contact, name: String): Unit = synchronized(lock) {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || !initialized) return
        val list = contacts.value
        val idx = list.indexOfFirst { it.fingerprint == contact.fingerprint }
        if (idx < 0 || list[idx].displayName == trimmed) return
        contacts.value = list.mapIndexed { i, c -> if (i == idx) c.copy(displayName = trimmed) else c }
        saveMeta()
        CachePurge.purgeDecrypted()
    }

    fun deleteProfile(id: String): Boolean = synchronized(lock) {
        CachePurge.purgeAll()
        wipeStorage(id)
        clearUnavailable(id)
        var list = profiles.value.filter { it.id != id }
        if (list.isEmpty()) list = listOf(Profile(name = defaultProfileName(1)))
        profiles.value = list
        val target = if (list.any { it.id == currentID.value } && currentID.value != id) currentID.value else list[0].id
        val order = listOf(target) + list.map { it.id }.filter { it != target }
        for (next in order) {
            val loaded = try {
                readProfile(next)
            } catch (t: Throwable) {
                markUnavailable(next)
                continue
            }
            adopt(next, loaded)
            clearUnavailable(next)
            persistIndex()
            return true
        }
        initialized = false
        persistIndex()
        false
    }

    fun regenerateCurrentIdentity(): Boolean = synchronized(lock) {
        val id = currentID.value
        CachePurge.purgeAll()
        wipeStorage(id)
        val loaded = try {
            readProfile(id)
        } catch (t: Throwable) {
            markUnavailable(id)
            initialized = false
            return false
        }
        adopt(id, loaded)
        clearUnavailable(id)
        true
    }

    private fun wipeStorage(id: String) {
        if (id == currentID.value) closeHistory()
        SecureStore.delete(StoreKey.identity(id))
        SecureStore.delete(StoreKey.meta(id))
        SecureStore.delete(StoreKey.store(id))
        HistoryStore.delete(id)
        FileVault.deleteProfile(id)
        AppSettingsStore.clearKeyboardContact(id)
        OwnCipherMarker.clear()
    }

    private fun closeHistory() {
        history?.close()
        history = null
    }

    private fun rescheduleExpiry() {
        MessageExpiry.schedule(MessageExpiry.nextDueAt(messages.value))
    }

    private fun dropFromClipboard(texts: Collection<String>) {
        if (texts.isEmpty()) return
        runCatching { ClipboardGuard.clearIfHolds(SecureStore.appContext(), texts) }
    }

    private class Loaded(
        val identity: IdentityKeyPair,
        val fingerprint: String,
        val safetyNumber: String,
        val store: KryptosSignalStore,
        val meta: Meta,
        val digest: ByteArray?,
        val history: HistoryStore?,
        val messages: Map<String, List<ChatMessage>>,
    )

    private fun openHistory(
        id: String,
        legacy: Map<String, List<ChatMessage>>,
        storage: String?,
    ): Pair<HistoryStore?, Map<String, List<ChatMessage>>> {
        val existed = HistoryStore.exists(id)
        val (opened, stored) = try {
            HistoryStore.open(id)
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            if (existed && storage != Meta.HISTORY_IN_META) {
                throw IllegalStateException("SignalService: history of '$id' cannot be read", e)
            }
            return null to HistoryLog.merge(emptyMap(), legacy)
        }
        val (messages_, inDatabase) = opened.log.settle(stored, legacy, storage)
        if (inDatabase) return opened to messages_
        opened.close()
        return null to messages_
    }

    private fun readProfile(id: String): Loaded {
        val identityBytes = SecureStore.readStrict(StoreKey.identity(id))
        val identity_ = if (identityBytes != null) {
            try {
                IdentityKeyPair(identityBytes)
            } catch (e: Exception) {
                throw IllegalStateException("SignalService: identity '$id' exists but cannot be parsed", e)
            }
        } else {
            IdentityKeyPair.generate().also { SecureStore.write(StoreKey.identity(id), it.serialize()) }
        }

        val metaBytes = SecureStore.readStrict(StoreKey.meta(id))
        val loadedMeta = metaBytes?.let {
            try {
                json.decodeFromString<Meta>(String(it, Charsets.UTF_8))
            } catch (e: Exception) {
                throw IllegalStateException("SignalService: meta '$id' exists but cannot be parsed", e)
            }
        }
        val (history_, messages_) = openHistory(id, loadedMeta?.messages.orEmpty(), loadedMeta?.historyStorage)
        val regId = loadedMeta?.registrationId ?: (1L + rng.nextInt(0x3FFF))
        val store_: KryptosSignalStore
        val meta_: Meta
        try {
            store_ = KryptosSignalStore(identity_, regId.toInt(), StoreKey.store(id))
            meta_ = store_.batch {
                val m = loadedMeta ?: provisionInitial(regId, identity_, store_)
                maintainPreKeys(m, identity_, store_)
                GroupWire.maintain(store_, GroupWire.Me(identity_), System.currentTimeMillis())
                m
            }
        } catch (t: Throwable) {
            history_?.close()
            throw t
        }
        val fingerprint = SignalFormat.hex(identity_.publicKey.serialize())
        return Loaded(
            identity = identity_,
            fingerprint = fingerprint,
            safetyNumber = runCatching { SafetyCode.own(identity_.publicKey) }.getOrDefault(""),
            store = store_,
            meta = meta_,
            digest = metaBytes?.let { java.security.MessageDigest.getInstance("SHA-256").digest(it) },
            history = history_,
            messages = messages_,
        )
    }

    private fun adopt(id: String, loaded: Loaded) {
        if (history !== loaded.history) closeHistory()
        history = loaded.history
        identity = loaded.identity
        store = loaded.store
        meta = loaded.meta
        groupMe = GroupWire.Me(loaded.identity)
        maintainedDay = GroupFormat.dayOf(System.currentTimeMillis())
        lastMetaDigest = loaded.digest
        metaPending = false
        currentID.value = id
        safetyCodes.clear()
        myFingerprint.value = loaded.fingerprint
        mySafetyNumber.value = loaded.safetyNumber
        autoDelete.value = loaded.meta.autoDelete
        pinned.value = loaded.meta.pinned.toSet()
        verified.value = loaded.meta.verified.toSet()
        contacts.value = loaded.meta.contacts
        messages.value = loaded.messages
        publishGroups()
        saveMeta()
        purgeExpiredMessages()
        if (loaded.history?.complete == true) FileVault.keepOnly(id, fileIds(messages.value))
    }

    private fun fileIds(chats: Map<String, List<ChatMessage>>): Set<String> =
        chats.values.flatMapTo(HashSet()) { list -> list.mapNotNull { it.file?.id } }

    private fun dropFiles(gone: Collection<ChatMessage>) {
        val ids = gone.mapNotNull { it.file?.id }
        if (ids.isNotEmpty()) FileVault.delete(currentID.value, ids - fileIds(messages.value))
    }

    private fun provisionInitial(regId: Long, identity: IdentityKeyPair, store: KryptosSignalStore): Meta {
        val gen = generateSignedAndKyber(signedId = 1, kyberId = 2, identity = identity, store = store)
        return Meta(
            registrationId = regId,
            signedPreKeyId = gen.signedId, signedPreKeyPub = gen.signedPub, signedPreKeySig = gen.signedSig,
            kyberPreKeyId = gen.kyberId, kyberPreKeyPub = gen.kyberPub, kyberPreKeySig = gen.kyberSig,
            prekeyCreatedAt = System.currentTimeMillis(),
            nextSignedPreKeyId = 3, nextKyberPreKeyId = 4, nextOneTimePreKeyId = 1,
        )
    }

    private fun maintainPreKeys(meta: Meta, identity: IdentityKeyPair, store: KryptosSignalStore) {
        if (meta.prekeyCreatedAt == null) meta.prekeyCreatedAt = System.currentTimeMillis()

        meta.prekeyCreatedAt?.let { created ->
            if (System.currentTimeMillis() - created > ROTATION_INTERVAL_MS) {
                rotateSignedAndKyber(meta, identity, store)
            }
        }

        val cutoff = System.currentTimeMillis() - RETENTION_MS
        val kept = ArrayList<RetiredPreKeyGen>()
        for (g in meta.retiredPreKeyGens) {
            if (g.retiredAt < cutoff) {
                store.removeRetiredSignedPreKey(g.signedPreKeyId)
                store.removeRetiredKyberPreKey(g.kyberPreKeyId)
            } else {
                kept.add(g)
            }
        }
        meta.retiredPreKeyGens = kept
        store.dropExpired(System.currentTimeMillis())
    }

    private fun rotateSignedAndKyber(meta: Meta, identity: IdentityKeyPair, store: KryptosSignalStore) {
        meta.retiredPreKeyGens = meta.retiredPreKeyGens +
            RetiredPreKeyGen(meta.signedPreKeyId, meta.kyberPreKeyId, System.currentTimeMillis())

        val signedId = meta.nextSignedPreKeyId
        val kyberId = meta.nextKyberPreKeyId
        val gen = generateSignedAndKyber(signedId, kyberId, identity, store)
        meta.signedPreKeyId = gen.signedId; meta.signedPreKeyPub = gen.signedPub; meta.signedPreKeySig = gen.signedSig
        meta.kyberPreKeyId = gen.kyberId; meta.kyberPreKeyPub = gen.kyberPub; meta.kyberPreKeySig = gen.kyberSig
        meta.prekeyCreatedAt = System.currentTimeMillis()
        meta.nextSignedPreKeyId = signedId + 2
        meta.nextKyberPreKeyId = kyberId + 2
    }

    private data class GenKeys(
        val signedId: Long, val signedPub: ByteArray, val signedSig: ByteArray,
        val kyberId: Long, val kyberPub: ByteArray, val kyberSig: ByteArray,
    )

    private fun generateSignedAndKyber(
        signedId: Long,
        kyberId: Long,
        identity: IdentityKeyPair,
        store: KryptosSignalStore,
    ): GenKeys {
        val now = System.currentTimeMillis()
        val signed = ECKeyPair.generate()
        val signedSig = identity.privateKey.calculateSignature(signed.publicKey.serialize())
        store.storeSignedPreKey(signedId.toInt(), SignedPreKeyRecord(signedId.toInt(), now, signed, signedSig))
        val kyber = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val kyberSig = identity.privateKey.calculateSignature(kyber.publicKey.serialize())
        store.storeKyberPreKey(kyberId.toInt(), KyberPreKeyRecord(kyberId.toInt(), now, kyber, kyberSig))
        return GenKeys(signedId, signed.publicKey.serialize(), signedSig, kyberId, kyber.publicKey.serialize(), kyberSig)
    }

    private fun nextOneTimePreKeyForBundle(): Pair<Long, ByteArray> {
        var pool = meta.oneTimePreKeyIds.filter { store.containsPreKey(it.toInt()) }

        val id = meta.nextOneTimePreKeyId
        val priv = ECPrivateKey.generate()
        store.storePreKey(id.toInt(), PreKeyRecord(id.toInt(), ECKeyPair(priv.getPublicKey(), priv)))
        pool = pool + id
        var next = id + 1
        if (next > Int.MAX_VALUE.toLong() || next <= 0L) next = 1
        meta.nextOneTimePreKeyId = next

        if (pool.size > ONE_TIME_POOL_LIMIT) {
            for (old in pool.take(pool.size - ONE_TIME_POOL_LIMIT)) store.removePreKey(old.toInt())
            pool = pool.takeLast(ONE_TIME_POOL_LIMIT)
        }
        meta.oneTimePreKeyIds = pool
        return id to priv.getPublicKey().serialize()
    }

    private var lastMetaDigest: ByteArray? = null
    private var metaPending = false

    @OptIn(ExperimentalSerializationApi::class)
    private fun saveMeta() {
        meta.contacts = contacts.value
        val current = messages.value
        val log = history?.log
        val inDatabase = log != null && runCatching { log.sync(current) }.isSuccess
        meta.messages = if (inDatabase) emptyMap() else current
        meta.historyStorage = if (inDatabase) Meta.HISTORY_IN_DATABASE else Meta.HISTORY_IN_META
        val encoded = wipingBytes { json.encodeToStream(Meta.serializer(), meta, it) }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(encoded)
        if (lastMetaDigest?.contentEquals(digest) == true) {
            encoded.fill(0)
            metaPending = false
            return
        }
        try {
            writeWiped(StoreKey.meta(currentID.value), encoded)
        } catch (e: Exception) {
            metaPending = true
            if (!SecureStore.keysLocked()) throw e
            MessageExpiry.retryOnUnlock()
            return
        }
        lastMetaDigest = digest
        metaPending = false
    }

    class KeyShare(val payload: ByteArray) {
        val text: String get() = KEY_PREFIX + Base64.getEncoder().encodeToString(payload)
    }

    fun cachedSafetyCode(contactFingerprint: String): String? =
        safetyCodes["${myFingerprint.value}:$contactFingerprint"]

    fun safetyCode(contactFingerprint: String): String? {
        val mine = myFingerprint.value
        if (mine.isEmpty()) return null
        val key = "$mine:$contactFingerprint"
        safetyCodes[key]?.let { return it }
        val code = runCatching {
            val local = IdentityKey(SignalFormat.bytes(mine) ?: return null)
            val remote = IdentityKey(SignalFormat.bytes(contactFingerprint) ?: return null)
            SafetyCode.of(local, remote)
        }.getOrNull() ?: return null
        if (myFingerprint.value == mine) safetyCodes[key] = code
        return code
    }

    fun myKeyShare(): KeyShare = synchronized(lock) {
        ensureInitialized()
        val opk = store.batch { nextOneTimePreKeyForBundle() }
        saveMeta()
        val payload = BundlePayload(
            registrationId = meta.registrationId, deviceId = 1,
            identityKey = identity.publicKey.serialize(),
            signedPreKeyId = meta.signedPreKeyId, signedPreKey = meta.signedPreKeyPub,
            signedPreKeySignature = meta.signedPreKeySig,
            kyberPreKeyId = meta.kyberPreKeyId, kyberPreKey = meta.kyberPreKeyPub,
            kyberPreKeySignature = meta.kyberPreKeySig,
            oneTimePreKeyId = opk.first, oneTimePreKey = opk.second,
        )
        KeyShare(payload.encode())
    }

    private fun parseKeyPayload(blob: ByteArray): BundlePayload? =
        runCatching { BundlePayload.decode(blob) }.getOrNull()

    private fun parseKeyText(keyString: String): BundlePayload? =
        KeyText.blobs(keyString).firstNotNullOfOrNull { parseKeyPayload(it) }

    fun addContact(keyString: String, displayName: String): Contact =
        addPeer(parseKeyText(keyString) ?: throw BadKeyStringException(), displayName)

    fun addContactFromScan(raw: ByteArray, displayName: String): Contact {
        val peer = parseKeyPayload(raw)
            ?: parseKeyText(String(raw, Charsets.ISO_8859_1))
            ?: throw BadKeyStringException()
        return addPeer(peer, displayName)
    }

    private fun addPeer(peer: BundlePayload, displayName: String): Contact = synchronized(lock) {
        ready()
        val fp = SignalFormat.hex(peer.identityKey)
        if (fp == myFingerprint.value) throw OwnKeyException()

        val addr = SignalProtocolAddress(fp, 1)
        PeerSessions.verify(peer, addr, SignalProtocolAddress(myFingerprint.value, 1), identity)

        val otp = peer.oneTimePreKey
        val otpMark = if (peer.oneTimePreKeyId != null && otp != null && peer.oneTimeKey() != null) {
            PreKeyMark.of(peer.identityKey, otp)
        } else {
            null
        }
        val spent = otpMark != null && otpMark in meta.usedPreKeys
        if (otpMark != null && !spent) {
            meta.rememberUsedPreKey(otpMark)
            saveMeta()
        }
        store.batch { PeerSessions.accept(store, addr, peer.encode(), spent) }

        val name = displayName.ifEmpty { fp.take(8) }
        val list = contacts.value.toMutableList()
        val existing = list.indexOfFirst { it.fingerprint == fp }
        if (existing >= 0) list[existing] = list[existing].copy(displayName = name)
        else list.add(Contact(fingerprint = fp, displayName = name))
        contacts.value = list
        saveMeta()
        Contact(fingerprint = fp, displayName = name)
    }

    fun removeContact(contact: Contact) = synchronized(lock) {
        if (!initialized) return@synchronized
        CachePurge.purgeAll()
        if (!neededByGroups(contact.fingerprint)) store.removeSessionAndIdentity(contact.fingerprint)
        val erased = messages.value[contact.fingerprint].orEmpty()
        contacts.value = contacts.value.filter { it.fingerprint != contact.fingerprint }
        messages.value = messages.value - contact.fingerprint
        meta.autoDelete = meta.autoDelete - contact.fingerprint
        autoDelete.value = meta.autoDelete
        meta.pinned = meta.pinned - contact.fingerprint
        pinned.value = meta.pinned.toSet()
        meta.verified = meta.verified - contact.fingerprint
        verified.value = meta.verified.toSet()
        meta.purgeDecryptCache(contact.fingerprint)
        saveMeta()
        AppSettingsStore.clearKeyboardContact(currentID.value, contact.fingerprint)
        OwnCipherMarker.clear()
        dropFiles(erased)
        dropFromClipboard(erased.map { it.text })
        rescheduleExpiry()
    }

    fun ready(): Boolean = try {
        ensureInitialized()
        true
    } catch (e: IllegalStateException) {
        throw StorageUnavailableException(e)
    }

    fun encrypt(text: String, to: Contact): SignalWire.Sealed = synchronized(lock) {
        ready()
        val sealed = store.batch {
            SignalWire.encrypt(text, to.fingerprint, myFingerprint.value, store, AppSettingsStore.resolvedStegoLanguage(), AppSettingsStore.resolvedStegoMode(), AppSettingsStore.lengthPadding)
        }
        OwnCipherMarker.mark(sealed.armored)
        record(sealed.armored, to.fingerprint, text, mine = true)
        sealed
    }

    data class CacheHit(val chat: String, val title: String, val text: String, val mine: Boolean)

    fun cachedDecryptHit(armored: String): CacheHit? = synchronized(lock) {
        ensureInitialized()
        val hit = meta.cachedDecrypt(armored) ?: return null
        CacheHit(hit.fingerprint, titleOf(hit.fingerprint, hit.sender, hit.mine), hit.text, hit.mine)
    }

    private fun record(
        armored: String,
        chat: String,
        text: String,
        mine: Boolean,
        incoming: ByteArray? = null,
        sender: String? = null,
    ) {
        val message = ChatMessage(text = text, mine = mine, expiresAfter = meta.expiry(chat), sender = sender)
        meta.rememberDecrypt(armored, chat, text, mine, message.expiryAt, sender)
        if (incoming != null) meta.rememberIncoming(DecryptCacheKey.of(incoming))
        messages.value = messages.value + (chat to ((messages.value[chat] ?: emptyList()) + message))
        if (!purgeExpiredMessages()) saveMeta()
    }

    class OpenedFile(val profileId: String, val chat: String, val title: String, val message: ChatMessage, val file: FileRef)

    private fun addFile(chat: String, file: FileRef, incoming: String? = null, sender: String? = null): ChatMessage {
        val before = messages.value
        val seen = meta.seenIncoming
        val message = ChatMessage(
            text = "", mine = incoming == null, expiresAfter = if (incoming == null) meta.expiry(chat) else null, file = file, sender = sender,
        )
        try {
            if (incoming != null) meta.rememberIncoming(incoming)
            messages.value = before + (chat to (before[chat].orEmpty() + message))
            if (!purgeExpiredMessages()) saveMeta()
        } catch (t: Throwable) {
            messages.value = before
            meta.seenIncoming = seen
            throw t
        }
        rescheduleExpiry()
        return message
    }

    private fun fileTarget(profileId: String, chat: String): String {
        check(currentID.value == profileId) { "profile changed" }
        if (ChatId.groupOf(chat) != null) {
            if (!canWrite(chat)) throw GroupMemberException()
        } else {
            checkNotNull(contacts.value.firstOrNull { it.fingerprint == chat }) { "contact removed" }
        }
        return titleOf(chat, null, true)
    }

    private fun sealFileFor(chat: String, pointer: FilePointer, commit: (ByteArray) -> Unit) {
        val group = ChatId.groupOf(chat)
        if (group == null) {
            store.batch { commit(SignalWire.sealFile(pointer, chat, myFingerprint.value, store)) }
            return
        }
        maintainGroups()
        val now = System.currentTimeMillis()
        store.batch { commit(GroupWire.sealFile(store, groupMe, group, pointer, now)) }
    }

    fun sendFile(profileId: String, chat: String, pointer: FilePointer, commit: (ByteArray) -> Unit): OpenedFile =
        synchronized(lock) {
            ready()
            val title = fileTarget(profileId, chat)
            sealFileFor(chat, pointer, commit)
            val file = FileRef.of(pointer)
            OpenedFile(profileId, chat, title, addFile(chat, file), file)
        }

    fun resendFile(profileId: String, chat: String, file: FileRef, commit: (ByteArray) -> Unit) = synchronized(lock) {
        ready()
        fileTarget(profileId, chat)
        val pointer = checkNotNull(file.pointer()) { "bad file record" }
        sealFileFor(chat, pointer, commit)
    }

    fun openFile(header: ByteArray): OpenedFile = synchronized(lock) {
        ready()
        for (contact in contacts.value) {
            val fingerprint = contact.fingerprint
            val match = runCatching { SignalWire.matchFile(header, fingerprint, myFingerprint.value, store) }.getOrNull() ?: continue
            val found = match.opened as? FileFormat.Opened.Found
                ?: throw CipherException(CipherException.Kind.UNSUPPORTED_FORMAT)
            val id = SignalFormat.hex(found.id)
            val known = findFile(fingerprint, id)
            if (known != null) return OpenedFile(currentID.value, fingerprint, contact.displayName, known, known.file!!)
            val mark = DecryptCacheKey.of(found.message)
            if (match.mine || meta.hasSeenIncoming(mark)) throw FileForgottenException()
            receiving.add(id)
            val message = try {
                SignalWire.openFile(found, fingerprint, myFingerprint.value, store) { pointer ->
                    addFile(fingerprint, FileRef.of(pointer), mark)
                }
            } catch (e: Throwable) {
                receiving.remove(id)
                throw when (e) {
                    is org.signal.libsignal.protocol.NoSessionException -> NoSessionForContactException()
                    is org.signal.libsignal.protocol.InvalidKeyIdException -> PreKeyUnavailableException()
                    else -> e
                }
            }
            return OpenedFile(currentID.value, fingerprint, contact.displayName, message, message.file!!)
        }
        return openGroupFile(header)
    }

    private fun openGroupFile(header: ByteArray): OpenedFile {
        maintainGroups()
        val match = GroupWire.matchFile(store, header, System.currentTimeMillis()) ?: throw FileNotForUsException()
        val chat = ChatId.group(match.group)
        val id = SignalFormat.hex(match.id)
        findFile(chat, id)?.let { known -> return OpenedFile(currentID.value, chat, titleOf(chat, known.sender, known.mine), known, known.file!!) }
        val mark = DecryptCacheKey.of(match.message)
        if (match.sender == myFingerprint.value || meta.hasSeenIncoming(mark)) throw FileForgottenException()
        receiving.add(id)
        val message = try {
            GroupWire.openFile(store, groupMe, match) { pointer -> addFile(chat, FileRef.of(pointer), mark, match.sender) }
        } catch (e: Throwable) {
            receiving.remove(id)
            throw e
        }
        return OpenedFile(currentID.value, chat, titleOf(chat, match.sender, false), message, message.file!!)
    }

    fun settleFile(opened: OpenedFile): Unit = synchronized(lock) {
        if (!receiving.remove(opened.file.id) || !initialized || currentID.value != opened.profileId) return
        if (startTimers { message, _ -> message.id == opened.message.id }) {
            saveMeta()
            rescheduleExpiry()
        }
    }

    private fun startTimers(due: (ChatMessage, FileRef) -> Boolean): Boolean {
        val now = System.currentTimeMillis()
        var next: Map<String, List<ChatMessage>>? = null
        for ((fingerprint, list) in messages.value) {
            val seconds = meta.expiry(fingerprint) ?: continue
            var changed: MutableList<ChatMessage>? = null
            list.forEachIndexed { i, message ->
                val file = message.file
                if (message.mine || file == null || message.expiresAfter != null || !due(message, file)) return@forEachIndexed
                val started = message.copy(expiresAfter = seconds + (now - message.date).coerceAtLeast(0L) / 1000.0)
                (changed ?: list.toMutableList().also { changed = it })[i] = started
            }
            changed?.let { next = (next ?: messages.value) + (fingerprint to it) }
        }
        next?.let { messages.value = it }
        return next != null
    }

    fun knowsFile(header: ByteArray): Boolean = synchronized(lock) {
        ready()
        contacts.value.any { contact ->
            runCatching { SignalWire.matchFile(header, contact.fingerprint, myFingerprint.value, store) }.getOrNull() != null
        } || runCatching { GroupWire.knowsFile(store, header, System.currentTimeMillis()) }.getOrDefault(false)
    }

    private fun findFile(chat: String, id: String): ChatMessage? =
        messages.value[chat]?.firstOrNull { it.file?.id == id }

    fun hasFile(profileId: String, chat: String, id: String): Boolean = synchronized(lock) {
        currentID.value == profileId && findFile(chat, id) != null
    }

    fun setPinned(contact: Contact, value: Boolean) = setPinned(contact.fingerprint, value)

    fun setPinned(chat: String, value: Boolean) = synchronized(lock) {
        if (!initialized) return@synchronized
        val current = meta.pinned
        if (value == (chat in current)) return@synchronized
        val next = if (value) current + chat else current - chat
        meta.pinned = next
        pinned.value = next.toSet()
        saveMeta()
    }

    fun setVerified(contact: Contact, value: Boolean) = synchronized(lock) {
        if (!initialized) return@synchronized
        if (contacts.value.none { it.fingerprint == contact.fingerprint } && !isGroupMember(contact.fingerprint)) return@synchronized
        val current = meta.verified
        if (value == (contact.fingerprint in current)) return@synchronized
        val next = if (value) current + contact.fingerprint else current - contact.fingerprint
        meta.verified = next
        verified.value = next.toSet()
        saveMeta()
    }

    fun setAutoDelete(seconds: Double?, contact: Contact) = setAutoDelete(seconds, contact.fingerprint)

    fun setAutoDelete(seconds: Double?, chat: String) = synchronized(lock) {
        if (!initialized) return@synchronized
        meta.autoDelete = if (seconds != null && seconds > 0) {
            meta.autoDelete + (chat to seconds)
        } else {
            meta.autoDelete - chat
        }
        autoDelete.value = meta.autoDelete
        purgeExpiredMessages()
        saveMeta()
    }

    fun purgeExpiredMessages(): Boolean = synchronized(lock) {
        if (!initialized) return@synchronized false
        try {
            if (metaPending) runCatching { saveMeta() }
            val stalled = startTimers { _, file -> file.id !in receiving && !FileVault.has(currentID.value, file.id) }
            val before = messages.value
            meta.messages = before
            val changed = meta.purgeExpired()
            if (changed) {
                val after = meta.messages
                messages.value = after
                CachePurge.purgeDecrypted()
                val gone = vanished(before, after)
                dropFromClipboard(gone.map { it.text })
                saveMeta()
                dropFiles(gone)
            } else if (stalled) {
                saveMeta()
                rescheduleExpiry()
            }
            changed || stalled
        } finally {
            rescheduleExpiry()
        }
    }

    private fun vanished(
        before: Map<String, List<ChatMessage>>,
        after: Map<String, List<ChatMessage>>,
    ): List<ChatMessage> {
        val gone = ArrayList<ChatMessage>()
        for ((fingerprint, list) in before) {
            val kept = after[fingerprint].orEmpty().mapTo(HashSet()) { it.id }
            for (message in list) if (message.id !in kept) gone.add(message)
        }
        return gone
    }

    fun deleteMessage(contact: Contact, messageId: String): Unit = deleteMessage(contact.fingerprint, messageId)

    fun deleteMessage(chat: String, messageId: String): Unit = synchronized(lock) {
        if (!initialized) return
        val map = messages.value
        val list = map[chat] ?: return
        val target = list.firstOrNull { it.id == messageId } ?: return
        val next = list.filterNot { it.id == messageId }
        messages.value = if (next.isEmpty()) map - chat else map + (chat to next)
        if (target.file == null) meta.purgeDecrypted(chat, target.text)
        saveMeta()
        dropFiles(listOf(target))
        CachePurge.purgeDecrypted()
        dropFromClipboard(listOf(target.text))
        rescheduleExpiry()
    }

    fun clearChat(contact: Contact) = clearChat(contact.fingerprint)

    fun clearChat(chat: String) = synchronized(lock) {
        if (!initialized) return@synchronized
        val erased = messages.value[chat].orEmpty()
        messages.value = messages.value - chat
        meta.purgeDecryptCache(chat)
        saveMeta()
        dropFiles(erased)
        CachePurge.purgeDecrypted()
        dropFromClipboard(erased.map { it.text })
        rescheduleExpiry()
    }

    sealed class Opened(val chat: String, val title: String) {
        class Text(chat: String, title: String, val text: String, val mine: Boolean, val sender: String?) : Opened(chat, title)
        class Event(chat: String, title: String) : Opened(chat, title)
    }

    private class Attempts {
        var failure: Exception? = null
        var unsupported = false

        fun failed(e: Exception) {
            if (failure == null) failure = mapped(e)
        }
    }

    private fun mapped(e: Exception): Exception = when (e) {
        is org.signal.libsignal.protocol.NoSessionException -> NoSessionForContactException()
        is org.signal.libsignal.protocol.InvalidKeyIdException -> PreKeyUnavailableException()
        else -> e
    }

    fun open(armored: String): Opened = synchronized(lock) {
        ready()
        meta.cachedDecrypt(armored)?.let { hit ->
            return Opened.Text(hit.fingerprint, titleOf(hit.fingerprint, hit.sender, hit.mine), hit.text, hit.mine, hit.sender)
        }
        maintainGroups()
        val now = System.currentTimeMillis()
        val mine = myFingerprint.value
        val peers = peerFingerprints()
        val owners = slotOwners()
        val secrets = HashMap<String, ByteArray?>()
        fun secret(fp: String): ByteArray? = secrets.getOrPut(fp) { runCatching { SignalWire.pairSecret(store, mine, fp) }.getOrNull() }
        val seen: (ByteArray) -> Boolean = { meta.hasSeenIncoming(DecryptCacheKey.of(it)) }
        val attempts = Attempts()
        for (raw in SignalWire.candidates(armored)) {
            for (fp in peers) {
                val key = secret(fp) ?: continue
                when (val opened = WireFormat.open(raw, key)) {
                    is WireFormat.Opened.Message ->
                        when (val result = SignalWire.attempt(raw, opened.type, opened.deflate, opened.body, fp, mine, store, seen)) {
                            is WireFormat.Attempt.Done -> {
                                record(armored, fp, result.value.text, mine = false, incoming = result.value.payload)
                                return Opened.Text(fp, titleOf(fp, null, false), result.value.text, false, null)
                            }
                            is WireFormat.Attempt.Failed -> attempts.failed(result.error)
                            is WireFormat.Attempt.Fatal -> throw mapped(result.error)
                        }
                    WireFormat.Opened.Unsupported -> attempts.unsupported = true
                    else -> Unit
                }
            }
            if (seen(raw)) continue
            try {
                GroupWire.open(store, groupMe, raw, peers, owners, ::secret, now)?.let { return applied(it, armored, raw) }
            } catch (e: CipherException) {
                if (e.kind == CipherException.Kind.UNSUPPORTED_FORMAT) attempts.unsupported = true else attempts.failed(e)
            } catch (e: Exception) {
                attempts.failed(e)
            }
        }
        throw attempts.failure ?: CipherException(
            if (attempts.unsupported) CipherException.Kind.UNSUPPORTED_FORMAT else CipherException.Kind.NOT_A_KRYPTOS_MESSAGE,
        )
    }

    private fun applied(outcome: GroupWire.Outcome, armored: String, raw: ByteArray): Opened {
        val chat = ChatId.group(outcome.group)
        when (outcome) {
            is GroupWire.Outcome.Text -> {
                outcome.change?.let {
                    changed(chat, it)
                    publishGroups()
                }
                record(armored, chat, outcome.text, mine = false, incoming = raw, sender = outcome.sender)
                return Opened.Text(chat, titleOf(chat, outcome.sender, false), outcome.text, false, outcome.sender)
            }
            is GroupWire.Outcome.Epoch -> changed(chat, outcome)
            is GroupWire.Outcome.Left -> if (outcome.fresh) addEvents(chat, listOf(GroupEvents.LEFT + outcome.fingerprint))
            is GroupWire.Outcome.Request -> Unit
        }
        publishGroups()
        return Opened.Event(chat, titleOf(chat, null, false))
    }

    private fun changed(chat: String, outcome: GroupWire.Outcome.Epoch) {
        addEvents(chat, epochEvents(outcome))
        CachePurge.purgeMisses()
    }

    private fun epochEvents(outcome: GroupWire.Outcome.Epoch): List<String> {
        val out = ArrayList<String>()
        if (outcome.first) out.add(GroupEvents.JOINED)
        if (!outcome.first && outcome.added.isNotEmpty()) out.add(GroupEvents.ADDED + outcome.added.joinToString(","))
        if (outcome.removed.isNotEmpty()) out.add(GroupEvents.REMOVED + outcome.removed.joinToString(","))
        if (outcome.closed) out.add(GroupEvents.CLOSED)
        if (out.isEmpty()) out.add(GroupEvents.REKEYED)
        return out
    }

    private fun addEvents(chat: String, events: List<String>) {
        if (events.isEmpty()) return
        val expiry = meta.expiry(chat)
        val added = events.map { ChatMessage(text = "", mine = false, expiresAfter = expiry, event = it) }
        messages.value = messages.value + (chat to (messages.value[chat].orEmpty() + added))
        if (!purgeExpiredMessages()) saveMeta()
        rescheduleExpiry()
    }

    private fun maintainGroups() {
        val now = System.currentTimeMillis()
        val today = GroupFormat.dayOf(now)
        if (today == maintainedDay) return
        store.batch { GroupWire.maintain(store, groupMe, now) }
        maintainedDay = today
        publishGroups()
    }

    private fun currentState(record: GroupRecord): GroupFormat.State? =
        runCatching { GroupWire.state(GroupWire.current(record)) }.getOrNull()

    private fun peerFingerprints(): List<String> {
        val out = LinkedHashSet<String>()
        contacts.value.forEach { out.add(it.fingerprint) }
        val me = myFingerprint.value
        for (record in store.groupRecords()) {
            val state = currentState(record) ?: continue
            val owner = GroupWire.fingerprintOf(state.owner)
            if (owner == me) {
                state.members.forEach { out.add(GroupWire.fingerprintOf(it)) }
                record.requests.forEach { out.add(it.fingerprint) }
            } else {
                out.add(owner)
            }
        }
        store.pendingJoins().forEach { out.add(it.owner) }
        out.remove(me)
        return out.toList()
    }

    private fun slotOwners(): List<String> {
        val me = myFingerprint.value
        val owners = LinkedHashSet<String>()
        store.pendingJoins().forEach { owners.add(it.owner) }
        for (record in store.groupRecords()) {
            if (record.status == GroupRecord.LEFT) continue
            val state = currentState(record) ?: continue
            owners.add(GroupWire.fingerprintOf(state.owner))
        }
        owners.remove(me)
        return owners.toList()
    }

    private fun neededByGroups(fingerprint: String, except: String? = null): Boolean {
        if (store.pendingJoins().any { it.owner == fingerprint }) return true
        val me = myFingerprint.value
        return store.groupRecords().any { record ->
            if (record.id == except || record.status == GroupRecord.LEFT) return@any false
            val state = currentState(record) ?: return@any false
            val owner = GroupWire.fingerprintOf(state.owner)
            owner == fingerprint ||
                (owner == me && (state.members.any { GroupWire.fingerprintOf(it) == fingerprint } || record.requests.any { it.fingerprint == fingerprint }))
        }
    }

    private fun isGroupMember(fingerprint: String): Boolean = store.groupRecords().any { record ->
        currentState(record)?.members?.any { GroupWire.fingerprintOf(it) == fingerprint } == true
    }

    private fun memberName(record: GroupRecord?, fingerprint: String): String =
        GroupWire.memberLabel(fingerprint, contacts.value, record?.names.orEmpty())

    private fun titleOf(chat: String, sender: String?, mine: Boolean): String {
        val group = ChatId.groupOf(chat)
            ?: return contacts.value.firstOrNull { it.fingerprint == chat }?.displayName ?: chat.take(8)
        val record = store.groupRecord(group)
        val name = record?.let { currentState(it)?.name }?.let(GroupFormat::cleanName).orEmpty()
        return if (sender == null || mine) name else "${memberName(record, sender)} \u00B7 $name"
    }

    fun groupTitle(chat: String): String = synchronized(lock) {
        if (!initialized) return ""
        titleOf(chat, null, false)
    }

    private fun publishGroups() {
        val today = GroupFormat.dayOf(System.currentTimeMillis())
        val me = myFingerprint.value
        groups.value = store.groupRecords().mapNotNull { record ->
            val state = currentState(record) ?: return@mapNotNull null
            val owner = GroupWire.fingerprintOf(state.owner)
            val isOwner = owner == me
            GroupView(
                id = record.id,
                name = GroupFormat.cleanName(state.name),
                owner = owner,
                isOwner = isOwner,
                status = record.status,
                members = state.members.map { key ->
                    val fp = GroupWire.fingerprintOf(key)
                    GroupMemberView(fp, fp == me, fp == owner)
                },
                names = record.names + (me to record.myName),
                requests = record.requests,
                removals = record.removals,
                departures = record.departures,
                updatePending = isOwner && record.status == GroupRecord.ACTIVE && GroupWire.pending(record),
                canResend = isOwner && record.updates.isNotEmpty(),
                keysAgeDays = today - state.startDay,
            )
        }.sortedBy { it.name.lowercase() }
        pendingJoins.value = store.pendingJoins().map { PendingJoinView(it.owner, it.code, it.at) }
    }

    private fun groupBundle(): ByteArray = BundlePayload(
        registrationId = meta.registrationId, deviceId = 1,
        identityKey = identity.publicKey.serialize(),
        signedPreKeyId = meta.signedPreKeyId, signedPreKey = meta.signedPreKeyPub,
        signedPreKeySignature = meta.signedPreKeySig,
        kyberPreKeyId = meta.kyberPreKeyId, kyberPreKey = meta.kyberPreKeyPub,
        kyberPreKeySignature = meta.kyberPreKeySig,
    ).encode()

    class CreatedGroup(val id: String, val invite: String)

    fun createGroup(name: String, myName: String, invitees: List<String>): CreatedGroup = synchronized(lock) {
        ready()
        val now = System.currentTimeMillis()
        val created = store.batch {
            val record = GroupWire.create(store, groupMe, name, myName, now)
            CreatedGroup(record.id, GroupWire.invite(store, groupMe, record.id, invitees, groupBundle(), now))
        }
        addEvents(ChatId.group(created.id), listOf(GroupEvents.CREATED))
        publishGroups()
        created
    }

    fun groupInvite(id: String, invitees: List<String>): String = synchronized(lock) {
        ready()
        val invite = store.batch { GroupWire.invite(store, groupMe, id, invitees, groupBundle(), System.currentTimeMillis()) }
        publishGroups()
        invite
    }

    fun isGroupInvite(text: String): Boolean = GroupFormat.decodeInvite(text) != null

    fun joinGroup(text: String, ownerName: String, myName: String): String = synchronized(lock) {
        ready()
        val invite = GroupFormat.decodeInvite(text) ?: throw BadKeyStringException()
        val bundle = parseKeyPayload(invite.bundle) ?: throw BadKeyStringException()
        val owner = SignalFormat.hex(bundle.identityKey)
        if (owner == myFingerprint.value) throw OwnInviteException()
        val ownerAddress = SignalProtocolAddress(owner, 1)
        PeerSessions.verify(bundle, ownerAddress, SignalProtocolAddress(myFingerprint.value, 1), identity)
        val now = System.currentTimeMillis()
        val raw = store.batch {
            val usable = runCatching {
                store.loadSession(ownerAddress)?.hasSenderChain(java.time.Instant.ofEpochMilli(now)) == true
            }.getOrDefault(false)
            if (!usable) PeerSessions.accept(store, ownerAddress, bundle.encode(), spent = false, now = now)
            GroupWire.join(store, groupMe, invite, owner, myName, now)
        }
        if (contacts.value.none { it.fingerprint == owner }) {
            contacts.value = contacts.value + Contact(owner, GroupFormat.cleanName(ownerName).ifEmpty { owner.take(8) })
            saveMeta()
        }
        publishGroups()
        WireFormat.token(raw)
    }

    fun cancelJoin(owner: String, code: String) = synchronized(lock) {
        if (!initialized) return@synchronized
        store.batch { GroupWire.cancelJoin(store, owner, code) }
        publishGroups()
    }

    fun answerJoin(id: String, fingerprint: String, approved: Boolean) = synchronized(lock) {
        ready()
        val discard = !approved && contacts.value.none { it.fingerprint == fingerprint } && !neededByGroups(fingerprint, except = id)
        store.batch {
            GroupWire.approve(store, groupMe, id, fingerprint, approved)
            if (discard) store.removeSessionAndIdentity(fingerprint)
        }
        publishGroups()
    }

    fun setGroupRemoval(id: String, fingerprint: String, removed: Boolean) = synchronized(lock) {
        ready()
        store.batch { GroupWire.markRemoval(store, groupMe, id, fingerprint, removed) }
        publishGroups()
    }

    fun renameGroup(id: String, name: String) = synchronized(lock) {
        ready()
        store.batch { GroupWire.plan(store, groupMe, id, rename = name) }
        publishGroups()
    }

    fun refreshGroupKeys(id: String) = synchronized(lock) {
        ready()
        store.batch { GroupWire.plan(store, groupMe, id, rekey = true) }
        publishGroups()
    }

    fun closeGroup(id: String) = synchronized(lock) {
        ready()
        store.batch { GroupWire.plan(store, groupMe, id, closing = true) }
        publishGroups()
    }

    fun sendGroupUpdate(id: String): List<String> = synchronized(lock) {
        ready()
        val requests = store.groupRecord(id)?.requests ?: throw GroupMemberException()
        val update = GroupWire.update(store, groupMe, id, System.currentTimeMillis())
        adopt(requests, update.outcome)
        addEvents(ChatId.group(id), epochEvents(update.outcome))
        publishGroups()
        saveMeta()
        update.tokens.map(WireFormat::token)
    }

    private fun adopt(requests: List<GroupRequest>, outcome: GroupWire.Outcome.Epoch) {
        val joined = outcome.added.toSet()
        val added = requests.filter { request ->
            request.approved && request.fingerprint in joined && contacts.value.none { it.fingerprint == request.fingerprint }
        }.map { Contact(it.fingerprint, GroupWire.memberLabel(it.fingerprint, emptyList(), mapOf(it.fingerprint to it.name))) }
        if (added.isNotEmpty()) contacts.value = contacts.value + added
    }

    fun groupUpdateTokens(id: String): List<String> = synchronized(lock) {
        if (!initialized) return emptyList()
        store.groupRecord(id)?.updates.orEmpty()
    }

    fun leaveGroup(id: String): String? = synchronized(lock) {
        ready()
        val now = System.currentTimeMillis()
        val sealed = store.batch {
            GroupWire.leave(store, groupMe, id, now)?.let(::armorGroup).also { GroupWire.maintain(store, groupMe, now) }
        }
        sealed?.let { OwnCipherMarker.mark(it.armored) }
        addEvents(ChatId.group(id), listOf(GroupEvents.LEFT + myFingerprint.value))
        publishGroups()
        sealed?.armored
    }

    fun deleteGroup(id: String) = synchronized(lock) {
        if (!initialized) return@synchronized
        CachePurge.purgeAll()
        val chat = ChatId.group(id)
        val record = store.groupRecord(id)
        val others = record?.let { currentState(it) }?.members.orEmpty().map(GroupWire::fingerprintOf) +
            record?.requests.orEmpty().map { it.fingerprint }
        val now = System.currentTimeMillis()
        store.batch {
            GroupWire.forget(store, groupMe, id)
            GroupWire.maintain(store, groupMe, now)
            for (fp in others.distinct()) {
                if (fp != myFingerprint.value && contacts.value.none { it.fingerprint == fp } && !neededByGroups(fp)) {
                    store.removeSessionAndIdentity(fp)
                }
            }
        }
        val erased = messages.value[chat].orEmpty()
        messages.value = messages.value - chat
        meta.autoDelete = meta.autoDelete - chat
        autoDelete.value = meta.autoDelete
        meta.pinned = meta.pinned - chat
        pinned.value = meta.pinned.toSet()
        meta.purgeDecryptCache(chat)
        saveMeta()
        AppSettingsStore.clearKeyboardContact(currentID.value, chat)
        OwnCipherMarker.clear()
        dropFiles(erased)
        dropFromClipboard(erased.map { it.text })
        rescheduleExpiry()
        publishGroups()
    }

    private fun armorGroup(sealing: GroupWire.Sealing): SignalWire.Sealed =
        SignalWire.armor(
            sealing.prefix.size + sealing.body.size,
            AppSettingsStore.resolvedStegoLanguage(),
            AppSettingsStore.resolvedStegoMode(),
            AppSettingsStore.lengthPadding,
        ) { padded -> sealing.prefix + WireFormat.seal(sealing.body, WireFormat.GROUP_TYPE, false, padded, sealing.mask) }

    fun encryptGroup(text: String, id: String): SignalWire.Sealed = synchronized(lock) {
        ready()
        if (!SignalWire.fitsMessage(text)) throw CipherException(CipherException.Kind.INVALID_INPUT)
        maintainGroups()
        val body = Deflate.body(text)
        val now = System.currentTimeMillis()
        val requests = store.groupRecord(id)?.requests.orEmpty()
        val sent = GroupWire.send(store, groupMe, id, body.bytes, body.deflated, now, ::armorGroup) {
            it.armored.length <= GroupFormat.MAX_TOKEN_CHARS
        }
        val chat = ChatId.group(id)
        sent.update?.let { update ->
            adopt(requests, update.outcome)
            changed(chat, update.outcome)
            publishGroups()
        }
        OwnCipherMarker.mark(sent.value.armored)
        record(sent.value.armored, chat, text, mine = true)
        sent.value
    }

    fun encryptTo(text: String, chat: String): SignalWire.Sealed {
        ChatId.groupOf(chat)?.let { return encryptGroup(text, it) }
        val contact = contacts.value.firstOrNull { it.fingerprint == chat } ?: throw NoSessionForContactException()
        return encrypt(text, contact)
    }

    data class Recipient(val chat: String, val name: String, val group: Boolean)

    fun recipients(): List<Recipient> =
        groups.value.filter { it.active }.map { Recipient(it.chat, it.name, true) } +
            contacts.value.map { Recipient(it.fingerprint, it.displayName, false) }

    fun canWrite(chat: String): Boolean {
        val group = ChatId.groupOf(chat) ?: return contacts.value.any { it.fingerprint == chat }
        return groups.value.firstOrNull { it.id == group }?.let { it.active && it.members.any { m -> m.me } } == true
    }

    fun archivedProfiles(includeChats: Boolean): List<ArchivedProfile>? = synchronized(lock) {
        ensureInitialized()
        saveMeta()
        val out = ArrayList<ArchivedProfile>()
        for (profile in profiles.value) {
            val identityBytes = runCatching { SecureStore.readStrict(StoreKey.identity(profile.id)) }
                .getOrNull() ?: return@synchronized null
            val metaBytes = runCatching { SecureStore.readStrict(StoreKey.meta(profile.id)) }
                .getOrNull() ?: return@synchronized null
            val m = runCatching { json.decodeFromString<Meta>(String(metaBytes, Charsets.UTF_8)) }
                .getOrNull() ?: return@synchronized null
            val store = KryptosSignalStore.exportArchive(StoreKey.store(profile.id))
                ?: return@synchronized null
            out.add(
                ArchivedProfile(
                    id = profile.id,
                    name = profile.name,
                    identity = Base64.getEncoder().encodeToString(identityBytes),
                    registrationId = m.registrationId,
                    signedPreKeyId = m.signedPreKeyId,
                    signedPreKeyPub = Base64.getEncoder().encodeToString(m.signedPreKeyPub),
                    signedPreKeySig = Base64.getEncoder().encodeToString(m.signedPreKeySig),
                    kyberPreKeyId = m.kyberPreKeyId,
                    kyberPreKeyPub = Base64.getEncoder().encodeToString(m.kyberPreKeyPub),
                    kyberPreKeySig = Base64.getEncoder().encodeToString(m.kyberPreKeySig),
                    prekeyCreatedAt = m.prekeyCreatedAt,
                    nextSignedPreKeyId = m.nextSignedPreKeyId,
                    nextKyberPreKeyId = m.nextKyberPreKeyId,
                    nextOneTimePreKeyId = m.nextOneTimePreKeyId,
                    oneTimePreKeyIds = m.oneTimePreKeyIds,
                    retired = m.retiredPreKeyGens.map {
                        ArchivedRetired(it.signedPreKeyId, it.kyberPreKeyId, it.retiredAt)
                    },
                    autoDelete = m.autoDelete,
                    pinned = m.pinned,
                    verified = m.verified,
                    usedPreKeys = m.usedPreKeys,
                    seenIncoming = m.seenIncoming,
                    contacts = m.contacts.map { ArchivedContact(it.fingerprint, it.displayName) },
                    preKeys = store.parts["preKeys"].orEmpty(),
                    signedPreKeys = store.parts["signedPreKeys"].orEmpty(),
                    kyberPreKeys = store.parts["kyberPreKeys"].orEmpty(),
                    sessions = store.parts["sessions"].orEmpty(),
                    identities = store.parts["identities"].orEmpty(),
                    usedBaseKeys = store.usedBaseKeys,
                    peerKeys = store.peerKeys.mapValues { (_, key) ->
                        ArchivedPeerKey(Base64.getEncoder().encodeToString(key.bundle), key.addedAt)
                    },
                    shelves = store.shelves.mapValues { (_, shelf) ->
                        shelf.map { ArchivedSession(Base64.getEncoder().encodeToString(it.record), it.shelvedAt) }
                    },
                    chats = if (includeChats) {
                        val chats = if (profile.id == currentID.value) {
                            messages.value
                        } else {
                            runCatching { storedChats(profile.id, m) }.getOrNull() ?: return@synchronized null
                        }
                        archivedChats(m.contacts.map { it.fingerprint } + store.groupIds.map(ChatId::group), chats)
                    } else {
                        emptyMap()
                    },
                    groups = store.groups,
                )
            )
        }
        out
    }

    private fun storedChats(id: String, meta: Meta): Map<String, List<ChatMessage>> {
        if (meta.historyStorage == Meta.HISTORY_IN_META) return HistoryLog.merge(emptyMap(), meta.messages)
        return HistoryLog.merge(HistoryStore.read(id), meta.messages)
    }

    private fun archivedChats(keys: List<String>, chats: Map<String, List<ChatMessage>>): Map<String, List<ArchivedMessage>> {
        val now = System.currentTimeMillis()
        val out = LinkedHashMap<String, List<ArchivedMessage>>()
        for (key in keys) {
            val list = chats[key] ?: continue
            val kept = list.mapNotNull { message ->
                val due = message.expiryAt
                if (due != null && due <= now) {
                    null
                } else {
                    val file = message.file?.let { ArchivedFile(it.id, it.key, it.size, it.name, it.mime) }
                    ArchivedMessage(
                        message.id, file?.name ?: message.text, message.mine, message.date, message.expiresAfter, file,
                        message.sender, message.event,
                    )
                }
            }
            if (kept.isNotEmpty()) out[key] = kept
        }
        return out
    }

    fun restorableChats(
        chats: Map<String, List<ArchivedMessage>>,
        contacts: List<Contact>,
        groupChats: Set<String> = emptySet(),
    ): Map<String, List<ChatMessage>> {
        if (chats.isEmpty()) return emptyMap()
        val known = contacts.mapTo(HashSet()) { it.fingerprint } + groupChats
        val now = System.currentTimeMillis()
        val out = LinkedHashMap<String, List<ChatMessage>>()
        for ((fingerprint, list) in chats) {
            if (fingerprint !in known) continue
            val restored = list.mapNotNull { entry ->
                val seconds = entry.expiresAfter?.takeIf { it > 0 }
                val due = seconds?.let { entry.date + (it * 1000).toLong() }
                if (due != null && due <= now) {
                    null
                } else {
                    val file = entry.file?.let { FileRef(it.id, it.key, it.size, FilePointer.cleanName(it.name), FilePointer.cleanMime(it.mime)) }
                        ?.takeIf { it.pointer() != null }
                    ChatMessage(
                        entry.id, if (file != null) "" else entry.text, entry.mine, entry.date, seconds, file,
                        entry.sender, entry.event,
                    )
                }
            }
            if (restored.isNotEmpty()) out[fingerprint] = restored
        }
        return out
    }

    fun isRestorableFingerprint(fingerprint: String): Boolean =
        fingerprint.isNotEmpty() && fingerprint.length % 2 == 0 &&
            fingerprint.all { it in '0'..'9' || it in 'a'..'f' }

    fun restorableContacts(list: List<ArchivedContact>): List<Contact> {
        val seen = HashSet<String>()
        return list.mapNotNull { entry ->
            if (!isRestorableFingerprint(entry.fingerprint) || !seen.add(entry.fingerprint)) {
                null
            } else {
                Contact(entry.fingerprint, entry.displayName)
            }
        }
    }

    private fun merged(archived: List<String>, onDevice: List<String>, cap: Int? = null): List<String> {
        val out = archived + onDevice.filterNot { it in archived }
        return if (cap != null && out.size > cap) out.takeLast(cap) else out
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun restoreProfiles(list: List<ArchivedProfile>): Boolean = synchronized(lock) {
        CachePurge.purgeAll()
        val previous = profiles.value.map { it.id }
        val restored = ArrayList<Profile>()
        val seen = HashSet<String>()
        for (entry in list) {
            if (!seen.add(entry.id)) continue
            if (runCatching { java.util.UUID.fromString(entry.id) }.isFailure) continue
            val identityBytes = runCatching { Base64.getDecoder().decode(entry.identity) }.getOrNull() ?: continue
            if (runCatching { IdentityKeyPair(identityBytes) }.isFailure) continue
            val signedPub = runCatching { Base64.getDecoder().decode(entry.signedPreKeyPub) }.getOrNull() ?: continue
            val signedSig = runCatching { Base64.getDecoder().decode(entry.signedPreKeySig) }.getOrNull() ?: continue
            val kyberPub = runCatching { Base64.getDecoder().decode(entry.kyberPreKeyPub) }.getOrNull() ?: continue
            val kyberSig = runCatching { Base64.getDecoder().decode(entry.kyberPreKeySig) }.getOrNull() ?: continue
            val restoredContacts = restorableContacts(entry.contacts)
            val groupChats = runCatching { KryptosSignalStore.groupIds(entry.groups) }.getOrNull()?.mapTo(HashSet(), ChatId::group) ?: continue
            val keptChats = restoredContacts.map { it.fingerprint }.toSet() + groupChats
            val names = listOf(StoreKey.identity(entry.id), StoreKey.meta(entry.id), StoreKey.store(entry.id))
            val previousBlobs = runCatching { names.map { SecureStore.readStrict(it) } }.getOrNull() ?: continue
            val onDeviceSeen = runCatching { SecureStore.readStrict(StoreKey.meta(entry.id)) }.getOrNull()
                ?.let { runCatching { json.decodeFromString<Meta>(String(it, Charsets.UTF_8)).seenIncoming }.getOrNull() }
                .orEmpty()
            val onDeviceMarks = KryptosSignalStore.exportArchive(StoreKey.store(entry.id))?.usedBaseKeys.orEmpty()

            val restoredMeta = Meta(
                registrationId = entry.registrationId,
                signedPreKeyId = entry.signedPreKeyId,
                signedPreKeyPub = signedPub, signedPreKeySig = signedSig,
                kyberPreKeyId = entry.kyberPreKeyId,
                kyberPreKeyPub = kyberPub, kyberPreKeySig = kyberSig,
                contacts = restoredContacts,
                messages = restorableChats(entry.chats, restoredContacts, groupChats),
                prekeyCreatedAt = entry.prekeyCreatedAt,
                retiredPreKeyGens = entry.retired.map {
                    RetiredPreKeyGen(it.signedPreKeyId, it.kyberPreKeyId, it.retiredAt)
                },
                nextSignedPreKeyId = entry.nextSignedPreKeyId,
                nextKyberPreKeyId = entry.nextKyberPreKeyId,
                nextOneTimePreKeyId = entry.nextOneTimePreKeyId,
                oneTimePreKeyIds = entry.oneTimePreKeyIds,
                autoDelete = entry.autoDelete,
                pinned = entry.pinned.filter { it in keptChats },
                verified = entry.verified.filter { fp -> restoredContacts.any { it.fingerprint == fp } },
                decryptCache = emptyMap(),
                usedPreKeys = entry.usedPreKeys,
                seenIncoming = merged(entry.seenIncoming, onDeviceSeen, cap = 512),
                historyStorage = Meta.HISTORY_IN_META,
            )
            val ok = runCatching {
                writeWiped(StoreKey.identity(entry.id), identityBytes)
                writeWiped(
                    StoreKey.meta(entry.id),
                    wipingBytes { json.encodeToStream(Meta.serializer(), restoredMeta, it) },
                )
                KryptosSignalStore.writeArchive(
                    StoreKey.store(entry.id),
                    KryptosSignalStore.Archive(
                        mapOf(
                            "preKeys" to entry.preKeys,
                            "signedPreKeys" to entry.signedPreKeys,
                            "kyberPreKeys" to entry.kyberPreKeys,
                            "sessions" to entry.sessions,
                            "identities" to entry.identities,
                        ),
                        merged(entry.usedBaseKeys, onDeviceMarks),
                        entry.peerKeys.mapValues { (_, key) ->
                            PeerKey(Base64.getDecoder().decode(key.bundle), key.addedAt, spent = true)
                        },
                        entry.shelves.mapValues { (_, shelf) ->
                            shelf.map { ShelvedSession(Base64.getDecoder().decode(it.record), it.shelvedAt) }
                        },
                        entry.groups,
                    ),
                )
            }.isSuccess
            if (ok) {
                if (entry.id == currentID.value) closeHistory()
                runCatching { HistoryStore.delete(entry.id) }
                runCatching { FileVault.keepOnly(entry.id, fileIds(restoredMeta.messages)) }
                restored.add(relocalizedDefaultName(Profile(id = entry.id, name = entry.name)))
            } else {
                names.forEachIndexed { i, name ->
                    val blob = previousBlobs[i]
                    runCatching { if (blob == null) SecureStore.delete(name) else SecureStore.write(name, blob) }
                }
            }
            previousBlobs.forEach { it?.fill(0) }
        }

        if (restored.isEmpty()) return@synchronized false
        val keep = restored.map { it.id }.toSet()
        for (old in previous) if (old !in keep) wipeStorage(old)
        unavailableProfiles.value = emptySet()
        profiles.value = restored
        val loaded = try {
            readProfile(restored[0].id)
        } catch (t: Throwable) {
            currentID.value = restored[0].id
            markUnavailable(restored[0].id)
            persistIndex()
            initialized = false
            return@synchronized false
        }
        adopt(restored[0].id, loaded)
        persistIndex()
        initialized = true
        true
    }

    fun eraseStorage() = synchronized(lock) {
        CachePurge.purgeAll()
        MessageExpiry.schedule(null)
        initialized = false
        lastMetaDigest = null
        unavailableProfiles.value = emptySet()
        closeHistory()
        runCatching { HistoryStore.deleteAll() }
        SecureStore.deleteAll()
        SecureStore.eraseSettings()
        runCatching { FileVault.deleteAll() }
        AppSettingsStore.invalidateCaches()
        contacts.value = emptyList()
        messages.value = emptyMap()
        groups.value = emptyList()
        pendingJoins.value = emptyList()
        autoDelete.value = emptyMap()
        pinned.value = emptySet()
        verified.value = emptySet()
        profiles.value = emptyList()
        currentID.value = ""
        myFingerprint.value = ""
        mySafetyNumber.value = ""
        safetyCodes.clear()
    }

    fun eraseAndReinit(between: () -> Unit) = synchronized(lock) {
        eraseStorage()
        runCatching { between() }
        runCatching { ensureInitialized() }
    }
}
