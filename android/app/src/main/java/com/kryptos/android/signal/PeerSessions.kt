package com.kryptos.android.signal

import kotlinx.serialization.Serializable
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.InvalidMessageException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SessionStore
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.impl.InMemorySignalProtocolStore
import java.time.Instant

@Serializable
data class PeerKey(val bundle: Blob, val addedAt: Long, val spent: Boolean) {
    fun isFresh(now: Long): Boolean = now - addedAt < PeerSessions.KEY_LIFETIME_MS

    override fun toString(): String = "PeerKey(addedAt=$addedAt, spent=$spent)"
}

@Serializable
data class ShelvedSession(val record: Blob, val shelvedAt: Long) {
    override fun toString(): String = "ShelvedSession(shelvedAt=$shelvedAt)"
}

interface SessionVault : SignalProtocolStore {
    fun <T> batch(body: () -> T): T
    fun peerKey(name: String): PeerKey?
    fun storePeerKey(name: String, key: PeerKey)
    fun shelf(name: String): List<ShelvedSession>
    fun storeShelf(name: String, sessions: List<ShelvedSession>)
}

object PeerSessions {
    const val KEY_LIFETIME_MS = 28L * 24 * 3600 * 1000
    const val SHELF_LIFETIME_MS = 30L * 24 * 3600 * 1000
    const val SHELF_LIMIT = 8

    fun verify(bundle: BundlePayload, peer: SignalProtocolAddress, me: SignalProtocolAddress, identity: IdentityKeyPair) {
        SessionBuilder(InMemorySignalProtocolStore(identity, 1), peer, me).process(preKeyBundle(bundle, oneTime = true))
    }

    fun accept(
        vault: SessionVault,
        peer: SignalProtocolAddress,
        bundle: ByteArray,
        spent: Boolean,
        now: Long = System.currentTimeMillis(),
    ) {
        val saved = vault.peerKey(peer.name)
        if (!spent && saved?.bundle?.contentEquals(bundle) != true) {
            vault.storePeerKey(peer.name, PeerKey(bundle, now, spent = false))
            shelve(vault, peer, now)
        } else if (saved?.isFresh(now) != true && !isUsable(vault, peer, Instant.ofEpochMilli(now))) {
            vault.storePeerKey(peer.name, PeerKey(bundle, now, spent = true))
        }
    }

    fun ensure(
        vault: SessionVault,
        peer: SignalProtocolAddress,
        me: SignalProtocolAddress,
        now: Instant = Instant.now(),
    ) {
        if (isUsable(vault, peer, now)) return
        val key = vault.peerKey(peer.name)?.takeIf { it.isFresh(now.toEpochMilli()) }
            ?: throw NoSessionForContactException()
        shelve(vault, peer, now.toEpochMilli())
        SessionBuilder(vault, peer, me)
            .process(preKeyBundle(BundlePayload.decode(key.bundle), oneTime = !key.spent), now)
        vault.storePeerKey(peer.name, key.copy(spent = true))
    }

    fun <T> open(
        vault: SessionVault,
        peer: SignalProtocolAddress,
        me: SignalProtocolAddress,
        type: Int,
        body: ByteArray,
        accepted: (ByteArray) -> T,
    ): T {
        var failure = try {
            return vault.batch { accepted(decrypt(vault, vault, peer, me, type, body)) }
        } catch (e: Exception) {
            if (!isMiss(e)) throw e
            e
        }
        for (index in vault.shelf(peer.name).indices) {
            try {
                return vault.batch { accepted(decrypt(vault, Shelf(vault, index), peer, me, type, body)) }
            } catch (e: Exception) {
                if (!isMiss(e)) throw e
                failure = e
            }
        }
        throw failure
    }

    fun shelved(shelf: List<ShelvedSession>, record: ByteArray, now: Long): List<ShelvedSession> =
        (listOf(ShelvedSession(record, now)) + kept(shelf, now)).take(SHELF_LIMIT)

    fun kept(shelf: List<ShelvedSession>, now: Long): List<ShelvedSession> =
        shelf.filter { now - it.shelvedAt < SHELF_LIFETIME_MS }

    private fun isUsable(vault: SessionVault, peer: SignalProtocolAddress, now: Instant): Boolean =
        runCatching { vault.loadSession(peer)?.hasSenderChain(now) == true }.getOrDefault(false)

    private fun shelve(vault: SessionVault, peer: SignalProtocolAddress, now: Long) {
        if (!vault.containsSession(peer)) return
        runCatching { vault.loadSession(peer) }.getOrNull()?.let { record ->
            vault.storeShelf(peer.name, shelved(vault.shelf(peer.name), record.serialize(), now))
        }
        vault.deleteSession(peer)
    }

    private fun isMiss(error: Exception): Boolean =
        error is InvalidMessageException || error is InvalidKeyIdException || error is NoSessionException

    private fun decrypt(
        vault: SessionVault,
        sessions: SessionStore,
        peer: SignalProtocolAddress,
        me: SignalProtocolAddress,
        type: Int,
        body: ByteArray,
    ): ByteArray {
        val cipher = SessionCipher(sessions, vault, vault, vault, vault, me, peer)
        return if (type == CiphertextMessage.PREKEY_TYPE) {
            cipher.decrypt(PreKeySignalMessage(body))
        } else {
            cipher.decrypt(SignalMessage(body))
        }
    }

    private fun preKeyBundle(bundle: BundlePayload, oneTime: Boolean): PreKeyBundle {
        val id = bundle.oneTimePreKeyId?.takeIf { oneTime }
        val key = bundle.oneTimeKey()?.takeIf { id != null }
        return PreKeyBundle(
            bundle.registrationId.toInt(), bundle.deviceId.toInt(),
            if (key != null) id!!.toInt() else PreKeyBundle.NULL_PRE_KEY_ID, key,
            bundle.signedPreKeyId.toInt(), ECPublicKey(bundle.signedPreKey), bundle.signedPreKeySignature,
            IdentityKey(bundle.identityKey),
            bundle.kyberPreKeyId.toInt(), KEMPublicKey(bundle.kyberPreKey), bundle.kyberPreKeySignature,
        )
    }

    private class Shelf(private val vault: SessionVault, private val index: Int) : SessionStore by vault {
        override fun loadSession(address: SignalProtocolAddress): SessionRecord =
            SessionRecord(vault.shelf(address.name)[index].record)

        override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) {
            val sessions = vault.shelf(address.name).toMutableList()
            sessions[index] = sessions[index].copy(record = record.serialize())
            vault.storeShelf(address.name, sessions)
        }
    }
}
