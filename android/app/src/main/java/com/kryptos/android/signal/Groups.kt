package com.kryptos.android.signal

import com.kryptos.android.core.Base62
import com.kryptos.android.core.CipherException
import com.kryptos.android.core.Deflate
import com.kryptos.android.core.FileFormat
import com.kryptos.android.core.FilePointer
import com.kryptos.android.core.GroupFormat
import com.kryptos.android.core.WireFormat
import com.kryptos.android.core.hexOf
import com.kryptos.android.core.randomBytes
import kotlinx.serialization.Serializable
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.groups.GroupCipher
import org.signal.libsignal.protocol.groups.GroupSessionBuilder
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SenderKeyDistributionMessage
import org.signal.libsignal.protocol.message.SenderKeyMessage
import java.util.UUID

@Serializable
data class DayKey(val day: Long, val key: Blob) {
    override fun toString(): String = "DayKey(day=$day)"
}

@Serializable
data class GroupEpoch(val epoch: Long, val state: Blob, val days: List<DayKey>) {
    override fun toString(): String = "GroupEpoch(epoch=$epoch, days=${days.size})"
}

@Serializable
data class GroupInvite(val code: String, val createdAt: Long, val approved: List<String> = emptyList()) {
    override fun toString(): String = "GroupInvite(createdAt=$createdAt)"
}

@Serializable
data class GroupRequest(
    val fingerprint: String,
    val name: String,
    val at: Long,
    val approved: Boolean = false,
    val code: String = "",
) {
    override fun toString(): String = "GroupRequest(fingerprint=${fingerprint.take(8)}, approved=$approved)"
}

@Serializable
data class OwnChain(val epoch: Long, val day: Long, val distribution: Blob, val sent: Int = 0) {
    override fun toString(): String = "OwnChain(epoch=$epoch, day=$day, sent=$sent)"
}

@Serializable
data class GroupRecord(
    val id: String,
    val epochs: List<GroupEpoch>,
    val status: Int = ACTIVE,
    val myName: String = "",
    val names: Map<String, String> = emptyMap(),
    val invites: List<GroupInvite> = emptyList(),
    val requests: List<GroupRequest> = emptyList(),
    val removals: List<String> = emptyList(),
    val departures: List<String> = emptyList(),
    val rename: String? = null,
    val closing: Boolean = false,
    val rekey: Boolean = false,
    val updates: List<String> = emptyList(),
    val chains: List<OwnChain> = emptyList(),
    val restored: Boolean = false,
) {
    override fun toString(): String = "GroupRecord(id=${id.take(8)}, status=$status, epochs=${epochs.size})"

    companion object {
        const val ACTIVE = 0
        const val LEFT = 1
        const val CLOSED = 2
    }
}

@Serializable
data class PendingJoin(val owner: String, val code: String, val at: Long, val name: String) {
    override fun toString(): String = "PendingJoin(owner=${owner.take(8)}, at=$at)"
}

interface GroupVault : SessionVault {
    fun groupRecords(): List<GroupRecord>
    fun groupRecord(id: String): GroupRecord?
    fun storeGroupRecord(record: GroupRecord)
    fun removeGroupRecord(id: String)
    fun pendingJoins(): List<PendingJoin>
    fun storePendingJoins(joins: List<PendingJoin>)
    fun removeSenderKey(sender: SignalProtocolAddress, distributionId: UUID)
    fun retainSenderKeys(keep: Set<UUID>)
    fun senderKeyBytes(sender: SignalProtocolAddress): Int
}

class GroupMemberException : Exception("Not an active member of this group.")

class GroupFullException : Exception("A group holds at most ${GroupFormat.MAX_MEMBERS} members.")

class OwnInviteException : Exception("This is your own invitation.")

class TooManyInvitesException : Exception("Too many live invitations for this group.")

class MemberUnreachableException(val fingerprint: String) : Exception("No Signal session with a group member.")

object GroupWire {
    const val MAX_REQUESTS = 20
    private const val MAX_INVITES = 32
    private const val MAX_PENDING = 16
    private const val CHAIN_LIMIT = 1000
    private const val SENDER_KEY_BUDGET = 1 shl 20
    private const val RESTORE_JUMP = 1000L
    private const val ROTATION_DAYS = 7

    class Me(val identity: IdentityKeyPair) {
        val fingerprint: String = hexOf(identity.publicKey.serialize())
        val key: ByteArray = identity.publicKey.publicKey.publicKeyBytes
        val address = SignalProtocolAddress(fingerprint, 1)

        fun sign(message: ByteArray): ByteArray = identity.privateKey.calculateSignature(message)
    }

    sealed class Outcome(val group: String) {
        class Text(group: String, val sender: String, val name: String, val text: String, val change: Epoch? = null) : Outcome(group)
        class Epoch(group: String, val added: List<String>, val removed: List<String>, val first: Boolean, val closed: Boolean) :
            Outcome(group)
        class Request(group: String, val fingerprint: String, val name: String, val approved: Boolean) : Outcome(group)
        class Left(group: String, val fingerprint: String, val fresh: Boolean) : Outcome(group)
    }

    class Sealing(val body: ByteArray, val mask: ByteArray, val prefix: ByteArray = ByteArray(0))

    class Sent<T>(val value: T, val update: Update?)

    class Update(val tokens: List<ByteArray>, val outcome: Outcome.Epoch)

    class FileMatch internal constructor(
        val group: String,
        val sender: String,
        val id: ByteArray,
        val message: ByteArray,
        internal val epoch: Long,
        internal val state: GroupFormat.State,
        internal val day: Long,
        internal val key: ByteArray,
        internal val signer: GroupFormat.Sender,
        internal val file: ByteArray,
    )

    private class Candidate(val record: GroupRecord, val epoch: GroupEpoch, val state: GroupFormat.State, val day: Long, val key: ByteArray)

    private class Admitted(val fingerprint: String, val name: String, val plain: ByteArray)

    private class Sealed(val body: ByteArray, val key: ByteArray)

    private class Probe(val size: Int) : RuntimeException(null, null, false, false)

    private class NoRoom : RuntimeException(null, null, false, false)

    private class Draft(
        val record: GroupRecord,
        val state: GroupFormat.State,
        val members: List<ByteArray>,
        val next: Long,
        val today: Long,
        val stateBytes: ByteArray,
        val dayKey: ByteArray,
        val sealedState: ByteArray,
        val recipients: List<String>,
        val codes: Map<String, String>,
    )

    private class Welcome(val join: PendingJoin, val key: ByteArray)

    fun fingerprintOf(member: ByteArray): String = hexOf(ECPublicKey.fromPublicKeyBytes(member).serialize())

    fun memberLabel(fingerprint: String, contacts: List<Contact>, names: Map<String, String>): String {
        contacts.firstOrNull { it.fingerprint == fingerprint }?.let { return it.displayName }
        val tag = fingerprint.drop(2).take(8)
        val declared = names[fingerprint].orEmpty()
        return if (declared.isEmpty()) tag else "$declared ($tag)"
    }

    fun memberKey(fingerprint: String): ByteArray? =
        SignalFormat.bytes(fingerprint)?.let { runCatching { ECPublicKey(it).publicKeyBytes }.getOrNull() }

    fun current(record: GroupRecord): GroupEpoch = record.epochs.maxBy { it.epoch }

    fun state(epoch: GroupEpoch): GroupFormat.State =
        GroupFormat.decodeState(epoch.state) ?: throw IllegalStateException("stored group state cannot be parsed")

    fun owns(record: GroupRecord, me: Me): Boolean = state(current(record)).owner.contentEquals(me.key)

    private fun address(fingerprint: String) = SignalProtocolAddress(fingerprint, 1)

    private fun verify(member: ByteArray, message: ByteArray, signature: ByteArray): Boolean =
        runCatching { ECPublicKey.fromPublicKeyBytes(member).verifySignature(message, signature) }.getOrDefault(false)

    private fun malformed(): Nothing = throw CipherException(CipherException.Kind.MALFORMED)

    private fun dayKeys(epoch: GroupEpoch, first: Long, last: Long): Map<Long, ByteArray> {
        val anchors = epoch.days.sortedBy { it.day }
        val start = anchors.lastOrNull { it.day <= first } ?: anchors.firstOrNull() ?: return emptyMap()
        val out = HashMap<Long, ByteArray>()
        var day = start.day
        var key = start.key
        while (day <= last) {
            anchors.firstOrNull { it.day == day }?.let { key = it.key }
            if (day >= first) out[day] = key
            key = GroupFormat.nextDay(key)
            day++
        }
        return out
    }

    private fun dayKey(epoch: GroupEpoch, day: Long): ByteArray? {
        val anchor = epoch.days.filter { it.day <= day }.maxByOrNull { it.day } ?: return null
        return GroupFormat.advance(anchor.key, day - anchor.day)
    }

    private fun anchored(epoch: GroupEpoch, day: Long, key: ByteArray): GroupEpoch =
        if (epoch.days.any { it.day == day }) epoch else epoch.copy(days = (epoch.days + DayKey(day, key)).sortedBy { it.day })

    private fun withEpoch(record: GroupRecord, epoch: GroupEpoch): GroupRecord =
        record.copy(epochs = record.epochs.map { if (it.epoch == epoch.epoch) epoch else it })

    private fun liveInvites(record: GroupRecord, now: Long): List<GroupInvite> =
        record.invites.filter { now - it.createdAt in 0 until GroupFormat.INVITE_LIFETIME_MS }

    private fun owned(vault: GroupVault, me: Me, id: String): GroupRecord {
        val record = vault.groupRecord(id) ?: throw GroupMemberException()
        val state = state(current(record))
        if (record.status != GroupRecord.ACTIVE || !state.owner.contentEquals(me.key) || state.closed) {
            throw GroupMemberException()
        }
        return record
    }

    private fun dropChains(vault: GroupVault, me: Me, chains: List<OwnChain>) {
        for (chain in chains) {
            runCatching { SenderKeyDistributionMessage(chain.distribution).distributionId }.getOrNull()
                ?.let { vault.removeSenderKey(me.address, it) }
        }
    }

    fun create(vault: GroupVault, me: Me, name: String, myName: String, now: Long): GroupRecord {
        val id = randomBytes(GroupFormat.ID_SIZE)
        val day = GroupFormat.dayOf(now)
        val body = GroupFormat.stateBody(
            id, 1, ByteArray(GroupFormat.HASH_SIZE), day, 0, GroupFormat.cleanName(name), listOf(me.key),
        )
        val state = body + me.sign(GroupFormat.stateSigningMessage(body))
        val record = GroupRecord(
            id = hexOf(id),
            epochs = listOf(GroupEpoch(1, state, listOf(DayKey(day, randomBytes(GroupFormat.DAY_KEY_SIZE))))),
            myName = GroupFormat.cleanName(myName),
        )
        vault.storeGroupRecord(record)
        return record
    }

    fun invite(vault: GroupVault, me: Me, id: String, approved: List<String>, bundle: ByteArray, now: Long): String {
        val record = owned(vault, me, id)
        val live = liveInvites(record, now)
        if (live.size >= MAX_INVITES) throw TooManyInvitesException()
        val code = randomBytes(GroupFormat.CODE_SIZE)
        vault.storeGroupRecord(record.copy(invites = live + GroupInvite(hexOf(code), now, approved.distinct())))
        return GroupFormat.encodeInvite(code, bundle)
    }

    fun join(vault: GroupVault, me: Me, invite: GroupFormat.Invite, owner: String, myName: String, now: Long): ByteArray {
        val ownerAddress = address(owner)
        PeerSessions.ensure(vault, ownerAddress, me.address)
        val name = GroupFormat.cleanName(myName)
        val ciphertext = SessionCipher(vault, me.address, ownerAddress).encrypt(GroupFormat.encodeJoin(invite.code, name))
        val ownerKey = SignalFormat.bytes(owner) ?: throw CipherException(CipherException.Kind.INVALID_INPUT)
        val key = if (ciphertext.type == CiphertextMessage.PREKEY_TYPE) {
            GroupFormat.inviteKey(invite.code, ownerKey)
        } else {
            SignalWire.pairSecret(vault, me.fingerprint, owner)
        }
        val body = GroupFormat.frameControl(ciphertext.serialize()) ?: throw CipherException(CipherException.Kind.INVALID_INPUT)
        val raw = WireFormat.seal(body, ciphertext.type, false, false, key, control = true)
        val code = hexOf(invite.code)
        val joins = vault.pendingJoins().filterNot { it.owner == owner && it.code == code } + PendingJoin(owner, code, now, name)
        vault.storePendingJoins(joins.takeLast(MAX_PENDING))
        return raw
    }

    fun cancelJoin(vault: GroupVault, owner: String, code: String) {
        vault.storePendingJoins(vault.pendingJoins().filterNot { it.owner == owner && it.code == code })
    }

    fun open(
        vault: GroupVault,
        me: Me,
        raw: ByteArray,
        peers: List<String>,
        owners: List<String>,
        secret: (String) -> ByteArray?,
        now: Long,
    ): Outcome? {
        var failure: Exception? = null
        fun attempt(block: () -> Outcome?): Outcome? = try {
            block()
        } catch (e: Exception) {
            if (failure == null) failure = e
            null
        }
        val welcomes = vault.pendingJoins().mapNotNull { join ->
            val pair = secret(join.owner) ?: return@mapNotNull null
            val code = SignalFormat.bytes(join.code) ?: return@mapNotNull null
            Welcome(join, GroupFormat.welcomeKey(pair, code))
        }
        fun control(tail: ByteArray, senders: List<String>): Outcome? {
            for (sender in senders) {
                val key = secret(sender) ?: continue
                val opened = WireFormat.open(tail, key) as? WireFormat.Opened.Control ?: continue
                attempt { openControl(vault, me, sender, opened, raw, now, null) }?.let { return it }
            }
            for (welcome in welcomes) {
                val opened = WireFormat.open(tail, welcome.key) as? WireFormat.Opened.Control ?: continue
                attempt { openControl(vault, me, welcome.join.owner, opened, raw, now, welcome.join) }?.let { return it }
            }
            return null
        }
        control(raw, peers)?.let { return it }
        val end = minOf(raw.size, GroupFormat.MAX_MEMBERS * GroupFormat.SLOT_SIZE)
        var offset = GroupFormat.SLOT_SIZE
        while (offset < end) {
            control(raw.copyOfRange(offset, raw.size), owners)?.let { return it }
            offset += GroupFormat.SLOT_SIZE
        }
        attempt { openGroup(vault, me, raw, now) }?.let { return it }
        attempt { openInvite(vault, me, raw, now) }?.let { return it }
        failure?.let { throw it }
        return null
    }

    private fun openControl(
        vault: GroupVault,
        me: Me,
        peer: String,
        opened: WireFormat.Opened.Control,
        raw: ByteArray,
        now: Long,
        welcome: PendingJoin?,
    ): Outcome? {
        val message = GroupFormat.unframeControl(opened.body) ?: malformed()
        return PeerSessions.open(vault, address(peer), me.address, opened.type, message) { plain ->
            when (val control = GroupFormat.decodeControl(plain)) {
                is GroupFormat.Control.Join -> if (welcome == null) acceptJoin(vault, me, peer, control, now) else malformed()
                is GroupFormat.Control.Epoch -> acceptEpoch(vault, me, peer, control, raw, now, welcome)
                null -> throw CipherException(CipherException.Kind.UNSUPPORTED_FORMAT)
            }
        }
    }

    private fun openInvite(vault: GroupVault, me: Me, raw: ByteArray, now: Long): Outcome? {
        val myKey = me.identity.publicKey.serialize()
        for (record in vault.groupRecords()) {
            if (record.status != GroupRecord.ACTIVE || !owns(record, me)) continue
            for (invite in liveInvites(record, now)) {
                val code = SignalFormat.bytes(invite.code) ?: continue
                val opened = WireFormat.open(raw, GroupFormat.inviteKey(code, myKey)) as? WireFormat.Opened.Control ?: continue
                if (opened.type != CiphertextMessage.PREKEY_TYPE) continue
                val message = GroupFormat.unframeControl(opened.body) ?: continue
                val prekey = runCatching { PreKeySignalMessage(message) }.getOrNull() ?: continue
                val peer = hexOf(prekey.identityKey.serialize())
                if (peer == me.fingerprint) continue
                return PeerSessions.open(vault, address(peer), me.address, CiphertextMessage.PREKEY_TYPE, message) { plain ->
                    val join = GroupFormat.decodeControl(plain) as? GroupFormat.Control.Join
                        ?: throw CipherException(CipherException.Kind.UNSUPPORTED_FORMAT)
                    if (!join.code.contentEquals(code)) malformed()
                    acceptJoin(vault, me, peer, join, now) ?: throw CipherException(CipherException.Kind.DECRYPTION_FAILED)
                }
            }
        }
        return null
    }

    private fun acceptJoin(vault: GroupVault, me: Me, peer: String, join: GroupFormat.Control.Join, now: Long): Outcome? {
        val code = hexOf(join.code)
        val key = memberKey(peer) ?: return null
        for (record in vault.groupRecords()) {
            if (record.status != GroupRecord.ACTIVE) continue
            val state = state(current(record))
            if (!state.owner.contentEquals(me.key) || state.closed) continue
            val invite = liveInvites(record, now).firstOrNull { it.code == code } ?: continue
            if (state.contains(key)) return null
            val name = GroupFormat.cleanName(join.name)
            val existing = record.requests.firstOrNull { it.fingerprint == peer }
            val approved = peer in invite.approved || existing?.approved == true
            val requests = when {
                existing != null -> record.requests.map {
                    if (it.fingerprint == peer) it.copy(name = name, approved = approved, code = code) else it
                }
                record.requests.size >= MAX_REQUESTS -> throw CipherException(CipherException.Kind.DECRYPTION_FAILED)
                else -> record.requests + GroupRequest(peer, name, now, approved, code)
            }
            vault.storeGroupRecord(record.copy(requests = requests))
            return Outcome.Request(record.id, peer, name, approved)
        }
        throw CipherException(CipherException.Kind.DECRYPTION_FAILED)
    }

    private fun acceptEpoch(
        vault: GroupVault,
        me: Me,
        owner: String,
        control: GroupFormat.Control.Epoch,
        raw: ByteArray,
        now: Long,
        welcome: PendingJoin?,
    ): Outcome? {
        val end = control.messageOffset ?: raw.size
        if (control.stateOffset <= 0 || control.stateOffset >= end || end > raw.size) malformed()
        val opened = WireFormat.open(raw.copyOfRange(control.stateOffset, end), GroupFormat.stateKey(control.dayKey)) as? WireFormat.Opened.Group
            ?: malformed()
        val state = GroupFormat.decodeState(opened.body) ?: throw CipherException(CipherException.Kind.UNSUPPORTED_FORMAT)
        val change = applyEpoch(vault, me, owner, control, state, opened.body, now, welcome)
        val at = control.messageOffset ?: return change
        return carriedText(vault, me, state, opened.body, control, raw.copyOfRange(at, raw.size), change)
    }

    private fun applyEpoch(
        vault: GroupVault,
        me: Me,
        owner: String,
        control: GroupFormat.Control.Epoch,
        state: GroupFormat.State,
        stateBytes: ByteArray,
        now: Long,
        welcome: PendingJoin?,
    ): Outcome.Epoch? {
        val ownerKey = memberKey(owner) ?: malformed()
        val today = GroupFormat.dayOf(now)
        if (!state.owner.contentEquals(ownerKey) || state.epoch != control.epoch ||
            !verify(ownerKey, state.signedMessage(), state.signature) ||
            control.day < state.startDay || control.day > today + GroupFormat.FUTURE_DAYS || !state.contains(me.key)
        ) {
            malformed()
        }
        val id = hexOf(state.group)
        val epoch = GroupEpoch(state.epoch, stateBytes, listOf(DayKey(control.day, control.dayKey)))
        val status = if (state.closed) GroupRecord.CLOSED else GroupRecord.ACTIVE
        val record = vault.groupRecord(id)
        val joins = vault.pendingJoins()
        if (record == null) {
            val join = (if (welcome != null) welcome.takeIf { it in joins } else joins.singleOrNull { it.owner == owner }) ?: return null
            vault.storePendingJoins(joins - join)
            vault.storeGroupRecord(GroupRecord(id = id, epochs = listOf(epoch), status = status, myName = join.name))
            val others = state.members.filterNot { it.contentEquals(me.key) }.map(::fingerprintOf)
            return Outcome.Epoch(id, others, emptyList(), first = true, closed = state.closed)
        }
        val known = current(record)
        val knownState = state(known)
        if (!knownState.owner.contentEquals(ownerKey) || record.status == GroupRecord.LEFT) return null
        if (state.epoch <= known.epoch) {
            val same = record.epochs.firstOrNull { it.epoch == state.epoch }
            if (same == null) {
                if (linked(record, state, stateBytes)) vault.storeGroupRecord(record.copy(epochs = (record.epochs + epoch).sortedBy { it.epoch }))
                return null
            }
            if (!same.state.contentEquals(stateBytes) || same.days.any { it.day <= control.day }) return null
            vault.storeGroupRecord(withEpoch(record, same.copy(days = (same.days + DayKey(control.day, control.dayKey)).sortedBy { it.day })))
            return null
        }
        if (state.epoch == known.epoch + 1 && !state.previous.contentEquals(knownState.hash())) return null
        val added = state.members.filterNot { knownState.contains(it) || it.contentEquals(me.key) }.map(::fingerprintOf)
        val removed = knownState.members.filterNot { state.contains(it) }.map(::fingerprintOf)
        dropChains(vault, me, record.chains)
        if (welcome != null && welcome in joins) vault.storePendingJoins(joins - welcome)
        val departures = record.departures.filter { fingerprint -> memberKey(fingerprint)?.let(state::contains) == true }
        vault.storeGroupRecord(record.copy(epochs = record.epochs + epoch, status = status, chains = emptyList(), departures = departures))
        return Outcome.Epoch(id, added, removed, first = false, closed = state.closed)
    }

    private fun linked(record: GroupRecord, state: GroupFormat.State, stateBytes: ByteArray): Boolean {
        val before = record.epochs.firstOrNull { it.epoch == state.epoch - 1 }
        val after = record.epochs.firstOrNull { it.epoch == state.epoch + 1 }?.let { GroupFormat.decodeState(it.state) }
        return (before == null || state.previous.contentEquals(GroupFormat.hash(before.state))) &&
            (after == null || after.previous.contentEquals(GroupFormat.hash(stateBytes)))
    }

    private fun carriedText(
        vault: GroupVault,
        me: Me,
        state: GroupFormat.State,
        stateBytes: ByteArray,
        control: GroupFormat.Control.Epoch,
        message: ByteArray,
        change: Outcome.Epoch?,
    ): Outcome.Text {
        val id = hexOf(state.group)
        val record = vault.groupRecord(id)?.takeIf { it.status != GroupRecord.LEFT } ?: malformed()
        val epoch = record.epochs.firstOrNull { it.epoch == state.epoch && it.state.contentEquals(stateBytes) } ?: malformed()
        val opened = WireFormat.open(message, GroupFormat.maskKey(control.dayKey)) as? WireFormat.Opened.Group ?: malformed()
        val container = GroupFormat.decodeContainer(opened.body)
        if (container.sender?.index != 0 || container.leave != null) malformed()
        val text = receive(vault, me, id, epoch.epoch, state, control.day, control.dayKey, container) as? Outcome.Text ?: malformed()
        return Outcome.Text(id, text.sender, text.name, text.text, change)
    }

    private fun candidates(vault: GroupVault, now: Long): Sequence<Candidate> = sequence {
        val today = GroupFormat.dayOf(now)
        val floor = today - GroupFormat.RETENTION_DAYS
        for (record in vault.groupRecords()) {
            for (epoch in record.epochs.sortedByDescending { it.epoch }) {
                if (epoch.days.isEmpty()) continue
                val state = GroupFormat.decodeState(epoch.state) ?: continue
                val first = maxOf(state.startDay, floor, epoch.days.minOf { it.day })
                val last = today + GroupFormat.FUTURE_DAYS
                if (first > last) continue
                val keys = dayKeys(epoch, first, last)
                for (day in order(first, last, today)) {
                    val key = keys[day] ?: continue
                    yield(Candidate(record, epoch, state, day, key))
                }
            }
        }
    }

    private fun openGroup(vault: GroupVault, me: Me, raw: ByteArray, now: Long): Outcome? {
        for (candidate in candidates(vault, now)) {
            val opened = WireFormat.open(raw, GroupFormat.maskKey(candidate.key)) as? WireFormat.Opened.Group ?: continue
            val container = try {
                GroupFormat.decodeContainer(opened.body)
            } catch (e: CipherException) {
                if (e.kind == CipherException.Kind.UNSUPPORTED_FORMAT) throw e
                continue
            }
            return vault.batch {
                receive(vault, me, candidate.record.id, candidate.epoch.epoch, candidate.state, candidate.day, candidate.key, container)
            }
        }
        return null
    }

    fun knowsFile(vault: GroupVault, header: ByteArray, now: Long): Boolean =
        candidates(vault, now).any { FileFormat.openHeader(GroupFormat.fileKey(it.key), header) !is FileFormat.Opened.Absent }

    fun matchFile(vault: GroupVault, header: ByteArray, now: Long): FileMatch? {
        for (candidate in candidates(vault, now)) {
            val found = when (val opened = FileFormat.openHeader(GroupFormat.fileKey(candidate.key), header)) {
                is FileFormat.Opened.Found -> opened
                FileFormat.Opened.Unsupported -> throw CipherException(CipherException.Kind.UNSUPPORTED_FORMAT)
                FileFormat.Opened.Absent -> continue
            }
            if (found.type != WireFormat.GROUP_TYPE || found.fromLower) throw CipherException(CipherException.Kind.UNSUPPORTED_FORMAT)
            val container = GroupFormat.decodeContainer(found.message)
            val signer = container.sender ?: malformed()
            val file = container.file ?: malformed()
            if (container.text != null || container.leave != null) malformed()
            val member = candidate.state.members.getOrNull(signer.index) ?: malformed()
            return FileMatch(
                candidate.record.id, fingerprintOf(member), found.id, found.message,
                candidate.epoch.epoch, candidate.state, candidate.day, candidate.key, signer, file,
            )
        }
        return null
    }

    fun <T> openFile(vault: GroupVault, me: Me, match: FileMatch, accepted: (FilePointer) -> T): T = vault.batch {
        val record = vault.groupRecord(match.group) ?: throw CipherException(CipherException.Kind.DECRYPTION_FAILED)
        val epoch = record.epochs.firstOrNull { it.epoch == match.epoch } ?: throw CipherException(CipherException.Kind.DECRYPTION_FAILED)
        val admitted = admit(vault, me, record, match.epoch, match.state, match.day, match.key, match.signer, match.file)
        val pointer = try {
            FilePointer.decode(admitted.plain)
        } finally {
            admitted.plain.fill(0)
        }
        if (!pointer.id.contentEquals(match.id)) malformed()
        val result = accepted(pointer)
        settle(vault, record, epoch, match.day, match.key, admitted)
        result
    }

    private fun cutoff(record: GroupRecord, member: ByteArray, after: Long): Long? =
        record.epochs.filter { it.epoch > after }.mapNotNull { GroupFormat.decodeState(it.state) }
            .filter { it.closed || !it.contains(member) }.minOfOrNull { it.startDay }

    private fun order(first: Long, last: Long, today: Long): List<Long> {
        val out = ArrayList<Long>((last - first + 1).toInt().coerceAtLeast(0))
        var day = minOf(today, last)
        while (day >= first) out.add(day--)
        day = maxOf(today + 1, first)
        while (day <= last) out.add(day++)
        return out
    }

    private fun receive(
        vault: GroupVault,
        me: Me,
        id: String,
        epochNumber: Long,
        state: GroupFormat.State,
        day: Long,
        key: ByteArray,
        container: GroupFormat.Container,
    ): Outcome? {
        val record = vault.groupRecord(id) ?: return null
        val epoch = record.epochs.firstOrNull { it.epoch == epochNumber } ?: return null
        container.leave?.let { leave ->
            val member = state.members.getOrNull(leave.index) ?: malformed()
            if (!verify(member, GroupFormat.leaveMessage(state.group, state.epoch, member), leave.signature)) malformed()
            val fingerprint = fingerprintOf(member)
            if (fingerprint == me.fingerprint || state.closed || cutoff(record, member, epochNumber) != null) return null
            val fresh = fingerprint !in record.departures
            val departures = if (fresh) record.departures + fingerprint else record.departures
            vault.storeGroupRecord(withEpoch(record, anchored(epoch, day, key)).copy(departures = departures))
            return Outcome.Left(id, fingerprint, fresh)
        }
        val sender = container.sender ?: malformed()
        val text = container.text ?: malformed()
        if (container.file != null) malformed()
        val admitted = admit(vault, me, record, epochNumber, state, day, key, sender, text.message)
        val body = try {
            Deflate.text(admitted.plain, text.deflate, SignalWire.MAX_MESSAGE_BYTES)
        } finally {
            admitted.plain.fill(0)
        } ?: throw CipherException(CipherException.Kind.DECRYPTION_FAILED)
        settle(vault, record, epoch, day, key, admitted)
        return Outcome.Text(id, admitted.fingerprint, admitted.name, body)
    }

    private fun admit(
        vault: GroupVault,
        me: Me,
        record: GroupRecord,
        epochNumber: Long,
        state: GroupFormat.State,
        day: Long,
        key: ByteArray,
        sender: GroupFormat.Sender,
        payload: ByteArray,
    ): Admitted {
        val member = state.members.getOrNull(sender.index) ?: malformed()
        val fingerprint = fingerprintOf(member)
        val signed = GroupFormat.senderMessage(state.group, state.epoch, day, member, sender.name, sender.distribution)
        if (!verify(member, signed, sender.signature)) malformed()
        val distribution = runCatching { SenderKeyDistributionMessage(sender.distribution) }.getOrNull() ?: malformed()
        val message = runCatching { SenderKeyMessage(payload) }.getOrNull() ?: malformed()
        val expected = GroupFormat.distributionId(key)
        if (distribution.distributionId != expected || message.distributionId != expected) malformed()
        if (distribution.chainId != message.chainId || distribution.iteration != 0 || message.iteration >= CHAIN_LIMIT) malformed()
        if (fingerprint == me.fingerprint) throw CipherException(CipherException.Kind.DECRYPTION_FAILED)
        if (state.closed || cutoff(record, member, epochNumber)?.let { day > it } == true) {
            throw CipherException(CipherException.Kind.DECRYPTION_FAILED)
        }
        val from = address(fingerprint)
        val held = vault.senderKeyBytes(from)
        GroupSessionBuilder(vault).process(from, distribution)
        val plain = GroupCipher(vault, from).decrypt(payload)
        if (vault.senderKeyBytes(from) > maxOf(held, SENDER_KEY_BUDGET)) {
            plain.fill(0)
            throw CipherException(CipherException.Kind.DECRYPTION_FAILED)
        }
        return Admitted(fingerprint, GroupFormat.cleanName(sender.name), plain)
    }

    private fun settle(vault: GroupVault, record: GroupRecord, epoch: GroupEpoch, day: Long, key: ByteArray, admitted: Admitted) {
        val names = if (record.names[admitted.fingerprint] == admitted.name) record.names else record.names + (admitted.fingerprint to admitted.name)
        vault.storeGroupRecord(withEpoch(record, anchored(epoch, day, key)).copy(names = names))
    }

    fun <T> send(
        vault: GroupVault,
        me: Me,
        id: String,
        plain: ByteArray,
        deflate: Boolean,
        now: Long,
        armor: (Sealing) -> T,
        fits: (T) -> Boolean,
    ): Sent<T> {
        carry(vault, me, id, plain, deflate, now, armor, fits)?.let { return it }
        return Sent(vault.batch { armor(encrypt(vault, me, id, plain, deflate, now)) }, null)
    }

    private fun due(record: GroupRecord, me: Me, now: Long): Boolean {
        if (record.status != GroupRecord.ACTIVE || record.closing) return false
        val state = state(current(record))
        if (!state.owner.contentEquals(me.key) || state.closed) return false
        return pending(record) || GroupFormat.dayOf(now) - state.startDay >= ROTATION_DAYS
    }

    private fun <T> carry(
        vault: GroupVault,
        me: Me,
        id: String,
        plain: ByteArray,
        deflate: Boolean,
        now: Long,
        armor: (Sealing) -> T,
        fits: (T) -> Boolean,
    ): Sent<T>? {
        val record = vault.groupRecord(id) ?: return null
        if (!due(record, me, now)) return null
        val draft = try {
            draft(vault, me, id, now)
        } catch (e: GroupFullException) {
            return null
        }
        if (draft.recipients.isEmpty()) return null
        val sizes = try {
            draft.recipients.map { probe(vault, me, it, carrier = true) }
        } catch (e: MemberUnreachableException) {
            return null
        }
        if (sizes.any { it > GroupFormat.SLOT_SIZE }) return null
        val stateOffset = draft.recipients.size * GroupFormat.SLOT_SIZE
        val messageOffset = stateOffset + draft.sealedState.size
        val sent = try {
            vault.batch {
                val slots = draft.recipients.map {
                    slot(vault, me, it, draft.next, draft.today, draft.dayKey, stateOffset, GroupFormat.SLOT_SIZE, draft.codes[it], messageOffset)
                }
                val prefix = slots.fold(ByteArray(0)) { acc, part -> acc + part } + draft.sealedState
                val outcome = commit(vault, me, draft, emptyList())
                val sealed = sealAsMember(vault, me, id, plain, now) { sender, message ->
                    GroupFormat.encodeContainer(sender, GroupFormat.Text(deflate, message), null)
                }
                val value = armor(Sealing(sealed.body, GroupFormat.maskKey(sealed.key), prefix))
                if (!fits(value)) throw NoRoom()
                value to outcome
            }
        } catch (e: NoRoom) {
            return null
        } catch (e: MemberUnreachableException) {
            return null
        }
        val tokens = try {
            reissue(vault, me, draft)
        } catch (e: Exception) {
            emptyList()
        }
        return Sent(sent.first, Update(tokens, sent.second))
    }

    private fun reissue(vault: GroupVault, me: Me, draft: Draft): List<ByteArray> {
        val sizes = draft.recipients.associateWith { probe(vault, me, it) }
        return vault.batch {
            val tokens = tokens(vault, me, draft, sizes)
            vault.groupRecord(draft.record.id)?.let { vault.storeGroupRecord(it.copy(updates = tokens.map(WireFormat::token))) }
            tokens
        }
    }

    fun encrypt(vault: GroupVault, me: Me, id: String, plain: ByteArray, deflate: Boolean, now: Long): Sealing {
        val sealed = sealAsMember(vault, me, id, plain, now) { sender, message ->
            GroupFormat.encodeContainer(sender, GroupFormat.Text(deflate, message), null)
        }
        return Sealing(sealed.body, GroupFormat.maskKey(sealed.key))
    }

    fun sealFile(vault: GroupVault, me: Me, id: String, pointer: FilePointer, now: Long): ByteArray {
        val plain = pointer.encode()
        try {
            val sealed = sealAsMember(vault, me, id, plain, now) { sender, message ->
                GroupFormat.encodeContainer(sender, null, null, message)
            }
            return FileFormat.sealHeader(GroupFormat.fileKey(sealed.key), pointer.id, false, WireFormat.GROUP_TYPE, sealed.body)
        } finally {
            plain.fill(0)
        }
    }

    private fun sealAsMember(
        vault: GroupVault,
        me: Me,
        id: String,
        plain: ByteArray,
        now: Long,
        records: (GroupFormat.Sender, ByteArray) -> ByteArray,
    ): Sealed {
        val record = vault.groupRecord(id) ?: throw GroupMemberException()
        if (record.status != GroupRecord.ACTIVE) throw GroupMemberException()
        val epoch = current(record)
        val state = state(epoch)
        val index = state.indexOf(me.key)
        if (state.closed || index < 0) throw GroupMemberException()
        val day = maxOf(GroupFormat.dayOf(now), state.startDay)
        val key = dayKey(epoch, day) ?: throw IllegalStateException("group day key is missing")
        val distributionId = GroupFormat.distributionId(key)
        val stale = record.chains.filter { it.epoch != epoch.epoch || it.day != day || it.sent >= CHAIN_LIMIT }
        dropChains(vault, me, stale)
        val chain = (record.chains - stale.toSet()).firstOrNull() ?: run {
            vault.removeSenderKey(me.address, distributionId)
            OwnChain(epoch.epoch, day, GroupSessionBuilder(vault).create(me.address, distributionId).serialize())
        }
        val message = GroupCipher(vault, me.address).encrypt(distributionId, plain).serialize()
        val signature = me.sign(GroupFormat.senderMessage(state.group, state.epoch, day, me.key, record.myName, chain.distribution))
        val body = records(GroupFormat.Sender(index, record.myName, chain.distribution, signature), message)
        vault.storeGroupRecord(withEpoch(record, anchored(epoch, day, key)).copy(chains = listOf(chain.copy(sent = chain.sent + 1))))
        return Sealed(body, key)
    }

    fun leave(vault: GroupVault, me: Me, id: String, now: Long): Sealing? {
        val record = vault.groupRecord(id) ?: return null
        val epoch = current(record)
        val state = state(epoch)
        if (state.owner.contentEquals(me.key) && record.status == GroupRecord.ACTIVE && !state.closed) {
            throw GroupMemberException()
        }
        val index = state.indexOf(me.key)
        val day = maxOf(GroupFormat.dayOf(now), state.startDay)
        val key = if (record.status == GroupRecord.ACTIVE && index >= 0) dayKey(epoch, day) else null
        val sealing = key?.let {
            val signature = me.sign(GroupFormat.leaveMessage(state.group, state.epoch, me.key))
            Sealing(GroupFormat.encodeContainer(null, null, GroupFormat.Leave(index, signature)), GroupFormat.maskKey(it))
        }
        dropChains(vault, me, record.chains)
        vault.storeGroupRecord(
            record.copy(
                status = GroupRecord.LEFT,
                epochs = record.epochs.map { it.copy(days = emptyList()) },
                chains = emptyList(),
                invites = emptyList(),
                requests = emptyList(),
                removals = emptyList(),
                departures = emptyList(),
                updates = emptyList(),
            ),
        )
        return sealing
    }

    fun forget(vault: GroupVault, me: Me, id: String) {
        val record = vault.groupRecord(id) ?: return
        dropChains(vault, me, record.chains)
        vault.removeGroupRecord(id)
    }

    fun approve(vault: GroupVault, me: Me, id: String, fingerprint: String, approved: Boolean) {
        val record = owned(vault, me, id)
        val requests = if (approved) {
            record.requests.map { if (it.fingerprint == fingerprint) it.copy(approved = true) else it }
        } else {
            record.requests.filterNot { it.fingerprint == fingerprint }
        }
        vault.storeGroupRecord(record.copy(requests = requests))
    }

    fun markRemoval(vault: GroupVault, me: Me, id: String, fingerprint: String, removed: Boolean) {
        val record = owned(vault, me, id)
        if (fingerprint == me.fingerprint) return
        val removals = if (removed) (record.removals + fingerprint).distinct() else record.removals - fingerprint
        vault.storeGroupRecord(record.copy(removals = removals))
    }

    fun plan(vault: GroupVault, me: Me, id: String, rename: String? = null, closing: Boolean? = null, rekey: Boolean? = null) {
        val record = owned(vault, me, id)
        vault.storeGroupRecord(
            record.copy(
                rename = rename?.let { GroupFormat.cleanName(it) }?.takeIf { it.isNotEmpty() } ?: record.rename,
                closing = closing ?: record.closing,
                rekey = rekey ?: record.rekey,
            ),
        )
    }

    fun pending(record: GroupRecord): Boolean =
        record.requests.any { it.approved } || record.removals.isNotEmpty() || record.departures.isNotEmpty() ||
            record.rename != null || record.closing || record.rekey

    fun members(record: GroupRecord, me: Me): List<ByteArray> {
        val state = state(current(record))
        val leaving = (record.removals + record.departures).mapNotNull(::memberKey)
        val kept = state.members.filterNot { member -> leaving.any { it.contentEquals(member) } }
        val joining = record.requests.filter { it.approved }.mapNotNull { memberKey(it.fingerprint) }
            .filterNot { candidate -> kept.any { it.contentEquals(candidate) } }
        val all = kept + joining
        if (!all[0].contentEquals(me.key)) throw GroupMemberException()
        return all.distinctBy { hexOf(it) }
    }

    fun update(vault: GroupVault, me: Me, id: String, now: Long): Update {
        val draft = draft(vault, me, id, now)
        val sizes = draft.recipients.associateWith { probe(vault, me, it) }
        return vault.batch {
            val tokens = tokens(vault, me, draft, sizes)
            Update(tokens, commit(vault, me, draft, tokens))
        }
    }

    private fun draft(vault: GroupVault, me: Me, id: String, now: Long): Draft {
        val record = owned(vault, me, id)
        val epoch = current(record)
        val state = state(epoch)
        val members = members(record, me)
        if (members.size > GroupFormat.MAX_MEMBERS) throw GroupFullException()
        val today = GroupFormat.dayOf(now)
        val next = epoch.epoch + if (record.restored) RESTORE_JUMP else 1
        val flags = if (record.closing) GroupFormat.FLAG_CLOSED else 0
        val body = GroupFormat.stateBody(state.group, next, state.hash(), today, flags, record.rename ?: state.name, members)
        val stateBytes = body + me.sign(GroupFormat.stateSigningMessage(body))
        val dayKey = randomBytes(GroupFormat.DAY_KEY_SIZE)
        val sealedState = WireFormat.seal(stateBytes, WireFormat.GROUP_TYPE, false, false, GroupFormat.stateKey(dayKey))
        val codes = record.requests.filter { it.approved && it.code.isNotEmpty() }.associate { it.fingerprint to it.code }
        return Draft(record, state, members, next, today, stateBytes, dayKey, sealedState, members.drop(1).map(::fingerprintOf), codes)
    }

    private fun tokens(vault: GroupVault, me: Me, draft: Draft, sizes: Map<String, Int>): List<ByteArray> {
        val compact = draft.recipients.filter { sizes.getValue(it) <= GroupFormat.SLOT_SIZE }
        val large = draft.recipients - compact.toSet()
        val out = ArrayList<ByteArray>()
        for (chunk in compact.chunked(slotsPerToken(draft.sealedState.size).coerceAtLeast(1))) {
            val offset = chunk.size * GroupFormat.SLOT_SIZE
            val slots = chunk.map { slot(vault, me, it, draft.next, draft.today, draft.dayKey, offset, GroupFormat.SLOT_SIZE, draft.codes[it]) }
            out.add(slots.fold(ByteArray(0)) { acc, part -> acc + part } + draft.sealedState)
        }
        for (peer in large) {
            val size = sizes.getValue(peer)
            val cell = slot(vault, me, peer, draft.next, draft.today, draft.dayKey, size, null, draft.codes[peer])
            if (cell.size != size) throw NoRoom()
            out.add(cell + draft.sealedState)
        }
        return out
    }

    private fun commit(vault: GroupVault, me: Me, draft: Draft, tokens: List<ByteArray>): Outcome.Epoch {
        val record = draft.record
        val members = draft.members
        val joined = record.requests.filter { it.approved && memberKey(it.fingerprint)?.let { key -> members.any(key::contentEquals) } == true }
        dropChains(vault, me, record.chains)
        vault.storeGroupRecord(
            record.copy(
                epochs = record.epochs + GroupEpoch(draft.next, draft.stateBytes, listOf(DayKey(draft.today, draft.dayKey))),
                status = if (record.closing) GroupRecord.CLOSED else GroupRecord.ACTIVE,
                names = record.names + joined.associate { it.fingerprint to it.name },
                requests = record.requests.filterNot { request -> joined.any { it.fingerprint == request.fingerprint } },
                removals = emptyList(),
                departures = emptyList(),
                rename = null,
                closing = false,
                rekey = false,
                updates = tokens.map(WireFormat::token),
                chains = emptyList(),
                restored = false,
                invites = if (record.closing) emptyList() else record.invites,
            ),
        )
        val added = members.filterNot(draft.state::contains).map(::fingerprintOf)
        val removed = draft.state.members.filterNot { member -> members.any { it.contentEquals(member) } }.map(::fingerprintOf)
        return Outcome.Epoch(record.id, added, removed, first = false, closed = record.closing)
    }

    private fun slotsPerToken(stateSize: Int): Int {
        var count = GroupFormat.MAX_MEMBERS
        while (count > 1 && Base62.encode(ByteArray(count * GroupFormat.SLOT_SIZE + stateSize)).length > GroupFormat.MAX_TOKEN_CHARS) count--
        return count
    }

    private fun probe(vault: GroupVault, me: Me, peer: String, carrier: Boolean = false): Int = try {
        vault.batch {
            PeerSessions.ensure(vault, address(peer), me.address)
            val sample = GroupFormat.encodeEpoch(0, 0, ByteArray(GroupFormat.DAY_KEY_SIZE), 0, if (carrier) 0 else null)
            val ciphertext = SessionCipher(vault, me.address, address(peer)).encrypt(sample).serialize()
            throw Probe(WireFormat.SALT_LENGTH + 2 + 2 + ciphertext.size)
        }
    } catch (p: Probe) {
        p.size
    } catch (e: NoSessionForContactException) {
        throw MemberUnreachableException(peer)
    }

    private fun slot(
        vault: GroupVault,
        me: Me,
        peer: String,
        epoch: Long,
        day: Long,
        dayKey: ByteArray,
        stateOffset: Int,
        fixed: Int?,
        code: String?,
        messageOffset: Int? = null,
    ): ByteArray {
        val peerAddress = address(peer)
        try {
            PeerSessions.ensure(vault, peerAddress, me.address)
        } catch (e: NoSessionForContactException) {
            throw MemberUnreachableException(peer)
        }
        val ciphertext = SessionCipher(vault, me.address, peerAddress)
            .encrypt(GroupFormat.encodeEpoch(epoch, day, dayKey, stateOffset, messageOffset))
        val body = GroupFormat.frameControl(ciphertext.serialize(), fixed) ?: throw NoRoom()
        val pair = SignalWire.pairSecret(vault, me.fingerprint, peer)
        val mask = code?.let(SignalFormat::bytes)?.let { GroupFormat.welcomeKey(pair, it) } ?: pair
        return WireFormat.seal(body, ciphertext.type, false, false, mask, control = true)
    }

    fun maintain(vault: GroupVault, me: Me, now: Long) {
        val today = GroupFormat.dayOf(now)
        val floor = today - GroupFormat.RETENTION_DAYS
        val keep = HashSet<UUID>()
        for (record in vault.groupRecords()) {
            val sorted = record.epochs.sortedBy { it.epoch }
            if (sorted.isEmpty()) continue
            val epochs = sorted.mapIndexedNotNull { i, epoch ->
                val successor = sorted.getOrNull(i + 1)?.let { GroupFormat.decodeState(it.state)?.startDay }
                val lastDay = successor?.let { it + GroupFormat.FUTURE_DAYS }
                if (lastDay != null && lastDay < floor) null else epoch.copy(days = trimmed(epoch.days, floor))
            }
            epochs.forEach { epoch -> epoch.days.forEach { keep.add(GroupFormat.distributionId(it.key)) } }
            val staleChains = record.chains.filter { it.day < today }
            dropChains(vault, me, staleChains)
            val next = record.copy(
                epochs = epochs,
                chains = record.chains - staleChains.toSet(),
                invites = liveInvites(record, now),
                requests = record.requests.filter { now - it.at in 0 until GroupFormat.INVITE_LIFETIME_MS },
            )
            if (next != record) vault.storeGroupRecord(next)
        }
        val joins = vault.pendingJoins()
        val live = joins.filter { now - it.at in 0 until GroupFormat.INVITE_LIFETIME_MS }
        if (live.size != joins.size) vault.storePendingJoins(live)
        vault.retainSenderKeys(keep)
    }

    private fun trimmed(days: List<DayKey>, floor: Long): List<DayKey> {
        val kept = days.filter { it.day >= floor }
        if (kept.size == days.size) return days
        val oldest = days.filter { it.day < floor }.maxBy { it.day }
        if (kept.any { it.day == floor }) return kept
        return (listOf(DayKey(floor, GroupFormat.advance(oldest.key, floor - oldest.day))) + kept).sortedBy { it.day }
    }
}
