package com.kryptos.android.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.util.Base64

@Serializable
data class ArchivedContact(val fingerprint: String, val displayName: String)

@Serializable
data class ArchivedFile(val id: String, val key: String, val size: Long, val name: String, val mime: String) {
    override fun toString(): String = "ArchivedFile(size=$size)"
}

@Serializable
data class ArchivedMessage(
    val id: String,
    val text: String,
    val mine: Boolean,
    val date: Long,
    val expiresAfter: Double? = null,
    val file: ArchivedFile? = null,
    val sender: String? = null,
    val event: String? = null,
) {
    override fun toString(): String = "ArchivedMessage(id=$id, mine=$mine, date=$date)"
}

@Serializable
data class ArchivedRetired(val signedPreKeyId: Long, val kyberPreKeyId: Long, val retiredAt: Long)

@Serializable
data class ArchivedPeerKey(val bundle: String, val addedAt: Long)

@Serializable
data class ArchivedSession(val record: String, val shelvedAt: Long) {
    override fun toString(): String = "ArchivedSession(shelvedAt=$shelvedAt)"
}

@Serializable
data class ArchivedProfile(
    val id: String,
    val name: String,
    val identity: String,
    val registrationId: Long,
    val signedPreKeyId: Long,
    val signedPreKeyPub: String,
    val signedPreKeySig: String,
    val kyberPreKeyId: Long,
    val kyberPreKeyPub: String,
    val kyberPreKeySig: String,
    val prekeyCreatedAt: Long? = null,
    val nextSignedPreKeyId: Long,
    val nextKyberPreKeyId: Long,
    val nextOneTimePreKeyId: Long,
    val oneTimePreKeyIds: List<Long> = emptyList(),
    val retired: List<ArchivedRetired> = emptyList(),
    val autoDelete: Map<String, Double> = emptyMap(),
    val pinned: List<String> = emptyList(),
    val verified: List<String> = emptyList(),
    val usedPreKeys: List<String> = emptyList(),
    val seenIncoming: List<String> = emptyList(),
    val contacts: List<ArchivedContact> = emptyList(),
    val preKeys: Map<String, String> = emptyMap(),
    val signedPreKeys: Map<String, String> = emptyMap(),
    val kyberPreKeys: Map<String, String> = emptyMap(),
    val sessions: Map<String, String> = emptyMap(),
    val identities: Map<String, String> = emptyMap(),
    val usedBaseKeys: List<String> = emptyList(),
    val peerKeys: Map<String, ArchivedPeerKey> = emptyMap(),
    val shelves: Map<String, List<ArchivedSession>> = emptyMap(),
    val chats: Map<String, List<ArchivedMessage>> = emptyMap(),
    val groups: String? = null,
) {
    override fun toString(): String = "ArchivedProfile(id=$id, contacts=${contacts.size})"
}

@Serializable
data class ArchivedPgpIdentity(
    val id: String,
    val name: String,
    val email: String,
    val fingerprint: String,
    val algo: String,
    val created: Long,
    val publicKey: String,
    val secret: String,
) {
    override fun toString(): String = "ArchivedPgpIdentity(id=$id, fingerprint=$fingerprint)"
}

@Serializable
data class ArchivedPgpRecipient(val name: String, val publicKey: String, val fingerprint: String)

@Serializable
data class KeyArchive(
    val kryptos: String = MAGIC,
    val v: Int = VERSION,
    val created: Long = System.currentTimeMillis(),
    val profiles: List<ArchivedProfile> = emptyList(),
    val pgpIdentities: List<ArchivedPgpIdentity> = emptyList(),
    val pgpRecipients: List<ArchivedPgpRecipient> = emptyList(),
) {
    val isEmpty: Boolean get() = profiles.isEmpty() && pgpIdentities.isEmpty() && pgpRecipients.isEmpty()

    val contactCount: Int get() = profiles.sumOf { it.contacts.size }

    val messageCount: Int get() = profiles.sumOf { p -> p.chats.values.sumOf { it.size } }

    companion object {
        const val MAGIC = "keys"
        const val VERSION = 1
        const val MIN_PASSWORD_LENGTH = 8
        const val MAX_FILE_BYTES = 48 * 1024 * 1024
        const val MAX_CONTENT_BYTES = 64 * 1024 * 1024

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        @OptIn(ExperimentalSerializationApi::class)
        fun seal(archive: KeyArchive, password: String): String {
            if (password.length < MIN_PASSWORD_LENGTH) throw ArchiveException(ArchiveException.Kind.PASSWORD_TOO_SHORT)
            if (archive.isEmpty) throw ArchiveException(ArchiveException.Kind.NOTHING_TO_EXPORT)
            val plain = wipingBytes { json.encodeToStream(serializer(), archive, it) }
            try {
                if (plain.size > MAX_CONTENT_BYTES) throw ArchiveException(ArchiveException.Kind.TOO_LARGE)
                val text = Base64.getUrlEncoder().withoutPadding().encodeToString(PasswordCipher.encrypt(plain, password))
                if (text.length > MAX_FILE_BYTES) throw ArchiveException(ArchiveException.Kind.TOO_LARGE)
                return text
            } finally {
                plain.fill(0)
            }
        }

        @OptIn(ExperimentalSerializationApi::class)
        fun open(text: String, password: String): KeyArchive {
            val raw = runCatching { Base64.getUrlDecoder().decode(text.trim()) }.getOrNull()
                ?: throw ArchiveException(ArchiveException.Kind.UNREADABLE)
            val plain = try {
                PasswordCipher.decrypt(raw, password, MAX_CONTENT_BYTES)
            } catch (e: Exception) {
                throw ArchiveException(ArchiveException.Kind.UNREADABLE)
            }
            val archive = try {
                json.decodeFromStream<KeyArchive>(java.io.ByteArrayInputStream(plain))
            } catch (e: Exception) {
                throw ArchiveException(ArchiveException.Kind.UNREADABLE)
            } finally {
                plain.fill(0)
            }
            if (archive.kryptos != MAGIC || archive.v != VERSION || archive.isEmpty) {
                throw ArchiveException(ArchiveException.Kind.UNREADABLE)
            }
            return archive
        }
    }
}

class ArchiveException(val kind: Kind) : Exception(kind.name) {
    enum class Kind { PASSWORD_TOO_SHORT, UNREADABLE, NOTHING_TO_EXPORT, WRITE_FAILED, TOO_LARGE }
}
