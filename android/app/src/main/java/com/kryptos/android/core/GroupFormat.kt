package com.kryptos.android.core

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Base64
import java.util.UUID

object GroupFormat {
    const val VERSION = 1
    const val CARRIER_VERSION = 2
    const val ID_SIZE = 16
    const val MEMBER_KEY_SIZE = 32
    const val DAY_KEY_SIZE = 32
    const val CODE_SIZE = 16
    const val HASH_SIZE = 16
    const val SIGNATURE_SIZE = 64
    const val MAX_MEMBERS = 15
    const val MAX_NAME_CHARS = 32
    const val SLOT_SIZE = 160
    const val DAY_MS = 86_400_000L
    const val RETENTION_DAYS = 30
    const val FUTURE_DAYS = 2
    const val INVITE_LIFETIME_MS = 28 * DAY_MS
    const val MAX_TOKEN_CHARS = 4096
    const val FLAG_CLOSED = 0x01
    const val INVITE_PREFIX = "KRYPTOS-GROUP:"

    private const val CRITICAL_FLAGS = 0x0F
    private const val MAX_U32 = 0xFFFFFFFFL
    private const val MAX_INVITE_CHARS = 16 * 1024

    private const val RECORD_SENDER = 0x01
    private const val RECORD_TEXT = 0x02
    private const val RECORD_LEAVE = 0x03
    private const val RECORD_FILE = 0x84
    private const val RECORD_CRITICAL = 0x80
    private const val TEXT_DEFLATE = 0x01

    private const val CONTROL_JOIN = 0x01
    private const val CONTROL_EPOCH = 0x02

    private val NEXT_INFO = utf8("kryptos/group/next/v1")
    private val MASK_INFO = utf8("kryptos/group/mask/v1")
    private val DISTRIBUTION_INFO = utf8("kryptos/group/distribution/v1")
    private val STATE_INFO = utf8("kryptos/group/state/v1")
    private val INVITE_INFO = utf8("kryptos/group/invite/v1")
    private val FILE_INFO = utf8("kryptos/group/file/v1")
    private val WELCOME_INFO = utf8("kryptos/group/welcome/v1")
    private val STATE_CONTEXT = utf8("kryptos/group/state-signature/v1")
    private val SENDER_CONTEXT = utf8("kryptos/group/sender-signature/v1")
    private val LEAVE_CONTEXT = utf8("kryptos/group/leave-signature/v1")

    private val DIRECTION_MARKS = setOf(0x061C, 0x200E, 0x200F) + (0x202A..0x202E) + (0x2066..0x2069)

    private fun utf8(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    fun dayOf(millis: Long): Long = Math.floorDiv(millis, DAY_MS)

    fun nextDay(key: ByteArray): ByteArray = WireFormat.hkdfSha256(key, ByteArray(0), NEXT_INFO, DAY_KEY_SIZE)

    fun advance(key: ByteArray, steps: Long): ByteArray {
        require(steps >= 0)
        var current = key
        var left = steps
        while (left > 0) {
            current = nextDay(current)
            left--
        }
        return current
    }

    fun maskKey(dayKey: ByteArray): ByteArray = WireFormat.hkdfSha256(dayKey, ByteArray(0), MASK_INFO, 32)

    fun stateKey(dayKey: ByteArray): ByteArray = WireFormat.hkdfSha256(dayKey, ByteArray(0), STATE_INFO, 32)

    fun distributionId(dayKey: ByteArray): UUID {
        val raw = ByteBuffer.wrap(WireFormat.hkdfSha256(dayKey, ByteArray(0), DISTRIBUTION_INFO, 16))
        return UUID(raw.long, raw.long)
    }

    fun fileKey(dayKey: ByteArray): ByteArray = WireFormat.hkdfSha256(dayKey, ByteArray(0), FILE_INFO, 32)

    fun inviteKey(code: ByteArray, ownerKey: ByteArray): ByteArray =
        WireFormat.hkdfSha256(code, ownerKey, INVITE_INFO, 32)

    fun welcomeKey(pairKey: ByteArray, code: ByteArray): ByteArray =
        WireFormat.hkdfSha256(pairKey, code, WELCOME_INFO, 32)

    fun hash(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data).copyOf(HASH_SIZE)

    fun cleanName(raw: String): String {
        val text = Normalizer.normalize(raw, Normalizer.Form.NFC)
        val out = StringBuilder()
        var count = 0
        var gap = false
        var i = 0
        while (i < text.length && count < MAX_NAME_CHARS) {
            val point = text.codePointAt(i)
            i += Character.charCount(point)
            if (Character.isWhitespace(point) || Character.isSpaceChar(point)) {
                gap = true
                continue
            }
            if (!visible(point)) continue
            if (gap && out.isNotEmpty()) {
                out.append(' ')
                count++
                if (count >= MAX_NAME_CHARS) break
            }
            gap = false
            out.appendCodePoint(point)
            count++
        }
        return out.toString()
    }

    private fun visible(point: Int): Boolean {
        if (point in DIRECTION_MARKS) return false
        return when (Character.getType(point)) {
            Character.CONTROL.toInt(),
            Character.SURROGATE.toInt(),
            Character.PRIVATE_USE.toInt(),
            Character.UNASSIGNED.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            -> false
            Character.FORMAT.toInt() -> point == 0x200C || point == 0x200D
            else -> true
        }
    }

    private fun strictUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: CharacterCodingException) {
        null
    }

    private fun nameBytes(name: String): ByteArray {
        val bytes = utf8(name)
        if (bytes.size > 0xFF) throw CipherException(CipherException.Kind.INVALID_INPUT)
        return bytes
    }

    private fun checkU32(value: Long) {
        if (value < 0 || value > MAX_U32) throw CipherException(CipherException.Kind.INVALID_INPUT)
    }

    private fun ByteBuffer.u32(): Long = int.toLong() and MAX_U32

    private fun ByteBuffer.u16(): Int = short.toInt() and 0xFFFF

    private fun ByteBuffer.u8(): Int = get().toInt() and 0xFF

    private fun ByteBuffer.take(n: Int): ByteArray {
        if (n < 0 || n > remaining()) throw CipherException(CipherException.Kind.MALFORMED)
        return ByteArray(n).also { get(it) }
    }

    class State(
        val group: ByteArray,
        val epoch: Long,
        val previous: ByteArray,
        val startDay: Long,
        val flags: Int,
        val name: String,
        val members: List<ByteArray>,
        val signature: ByteArray,
    ) {
        val owner: ByteArray get() = members[0]
        val closed: Boolean get() = flags and FLAG_CLOSED != 0

        fun body(): ByteArray = stateBody(group, epoch, previous, startDay, flags, name, members)

        fun encode(): ByteArray = body() + signature

        fun signedMessage(): ByteArray = STATE_CONTEXT + body()

        fun hash(): ByteArray = hash(encode())

        fun indexOf(member: ByteArray): Int = members.indexOfFirst { it.contentEquals(member) }

        fun contains(member: ByteArray): Boolean = indexOf(member) >= 0
    }

    fun stateBody(
        group: ByteArray,
        epoch: Long,
        previous: ByteArray,
        startDay: Long,
        flags: Int,
        name: String,
        members: List<ByteArray>,
    ): ByteArray {
        if (group.size != ID_SIZE || previous.size != HASH_SIZE) throw CipherException(CipherException.Kind.INVALID_INPUT)
        if (members.isEmpty() || members.size > MAX_MEMBERS) throw CipherException(CipherException.Kind.INVALID_INPUT)
        if (members.any { it.size != MEMBER_KEY_SIZE }) throw CipherException(CipherException.Kind.INVALID_INPUT)
        if (flags !in 0..0xFF) throw CipherException(CipherException.Kind.INVALID_INPUT)
        checkU32(epoch)
        checkU32(startDay)
        val label = nameBytes(name)
        val out = ByteBuffer.allocate(1 + ID_SIZE + 4 + HASH_SIZE + 4 + 1 + 1 + label.size + 1 + MEMBER_KEY_SIZE * members.size)
        out.put(VERSION.toByte())
        out.put(group)
        out.putInt(epoch.toInt())
        out.put(previous)
        out.putInt(startDay.toInt())
        out.put(flags.toByte())
        out.put(label.size.toByte())
        out.put(label)
        out.put(members.size.toByte())
        members.forEach { out.put(it) }
        return out.array()
    }

    fun stateSigningMessage(body: ByteArray): ByteArray = STATE_CONTEXT + body

    fun decodeState(data: ByteArray): State? = try {
        val input = ByteBuffer.wrap(data)
        if (input.u8() != VERSION) {
            null
        } else {
            val group = input.take(ID_SIZE)
            val epoch = input.u32()
            val previous = input.take(HASH_SIZE)
            val startDay = input.u32()
            val flags = input.u8()
            val name = strictUtf8(input.take(input.u8()))
            val count = input.u8()
            val members = List(count) { input.take(MEMBER_KEY_SIZE) }
            val signature = input.take(SIGNATURE_SIZE)
            val unique = members.map { hexOf(it) }.toSet().size == members.size
            if (name == null || input.hasRemaining() || flags and CRITICAL_FLAGS and FLAG_CLOSED.inv() != 0 ||
                count !in 1..MAX_MEMBERS || !unique || epoch == 0L
            ) {
                null
            } else {
                State(group, epoch, previous, startDay, flags, name, members, signature)
            }
        }
    } catch (e: CipherException) {
        null
    } catch (e: BufferUnderflowException) {
        null
    }

    class Sender(val index: Int, val name: String, val distribution: ByteArray, val signature: ByteArray)

    class Text(val deflate: Boolean, val message: ByteArray)

    class Leave(val index: Int, val signature: ByteArray)

    class Container(val sender: Sender?, val text: Text?, val leave: Leave?, val file: ByteArray? = null)

    fun senderMessage(group: ByteArray, epoch: Long, day: Long, member: ByteArray, name: String, distribution: ByteArray): ByteArray {
        checkU32(epoch)
        checkU32(day)
        val label = nameBytes(name)
        val out = ByteBuffer.allocate(SENDER_CONTEXT.size + ID_SIZE + 4 + 4 + MEMBER_KEY_SIZE + 1 + label.size + distribution.size)
        out.put(SENDER_CONTEXT).put(group).putInt(epoch.toInt()).putInt(day.toInt()).put(member)
        out.put(label.size.toByte()).put(label).put(distribution)
        return out.array()
    }

    fun leaveMessage(group: ByteArray, epoch: Long, member: ByteArray): ByteArray {
        checkU32(epoch)
        val out = ByteBuffer.allocate(LEAVE_CONTEXT.size + ID_SIZE + 4 + MEMBER_KEY_SIZE)
        out.put(LEAVE_CONTEXT).put(group).putInt(epoch.toInt()).put(member)
        return out.array()
    }

    fun encodeContainer(sender: Sender?, text: Text?, leave: Leave?, file: ByteArray? = null): ByteArray {
        val records = ArrayList<Pair<Int, ByteArray>>(4)
        sender?.let { s ->
            if (s.index !in 0 until MAX_MEMBERS || s.signature.size != SIGNATURE_SIZE || s.distribution.size > 0xFFFF) {
                throw CipherException(CipherException.Kind.INVALID_INPUT)
            }
            val label = nameBytes(s.name)
            val body = ByteBuffer.allocate(1 + 1 + label.size + 2 + s.distribution.size + SIGNATURE_SIZE)
            body.put(s.index.toByte()).put(label.size.toByte()).put(label)
            body.putShort(s.distribution.size.toShort()).put(s.distribution).put(s.signature)
            records.add(RECORD_SENDER to body.array())
        }
        text?.let { t -> records.add(RECORD_TEXT to byteArrayOf((if (t.deflate) TEXT_DEFLATE else 0).toByte()) + t.message) }
        leave?.let { l ->
            if (l.index !in 0 until MAX_MEMBERS || l.signature.size != SIGNATURE_SIZE) {
                throw CipherException(CipherException.Kind.INVALID_INPUT)
            }
            records.add(RECORD_LEAVE to byteArrayOf(l.index.toByte()) + l.signature)
        }
        file?.let { records.add(RECORD_FILE to it) }
        if (records.isEmpty()) throw CipherException(CipherException.Kind.INVALID_INPUT)
        val out = ByteBuffer.allocate(records.sumOf { 5 + it.second.size })
        for ((kind, body) in records) {
            out.put(kind.toByte()).putInt(body.size).put(body)
        }
        return out.array()
    }

    fun decodeContainer(data: ByteArray): Container {
        val input = ByteBuffer.wrap(data)
        var sender: Sender? = null
        var text: Text? = null
        var leave: Leave? = null
        var file: ByteArray? = null
        try {
            while (input.hasRemaining()) {
                val kind = input.u8()
                val length = input.u32()
                if (length > input.remaining()) throw CipherException(CipherException.Kind.MALFORMED)
                val body = ByteBuffer.wrap(input.take(length.toInt()))
                when (kind) {
                    RECORD_SENDER -> {
                        if (sender != null) throw CipherException(CipherException.Kind.MALFORMED)
                        val index = body.u8()
                        val name = strictUtf8(body.take(body.u8())) ?: throw CipherException(CipherException.Kind.MALFORMED)
                        val distribution = body.take(body.u16())
                        val signature = body.take(SIGNATURE_SIZE)
                        if (body.hasRemaining() || index >= MAX_MEMBERS) throw CipherException(CipherException.Kind.MALFORMED)
                        sender = Sender(index, name, distribution, signature)
                    }
                    RECORD_TEXT -> {
                        if (text != null) throw CipherException(CipherException.Kind.MALFORMED)
                        val flags = body.u8()
                        if (flags and TEXT_DEFLATE.inv() != 0) throw CipherException(CipherException.Kind.UNSUPPORTED_FORMAT)
                        text = Text(flags and TEXT_DEFLATE != 0, body.take(body.remaining()))
                    }
                    RECORD_LEAVE -> {
                        if (leave != null) throw CipherException(CipherException.Kind.MALFORMED)
                        val index = body.u8()
                        val signature = body.take(SIGNATURE_SIZE)
                        if (body.hasRemaining() || index >= MAX_MEMBERS) throw CipherException(CipherException.Kind.MALFORMED)
                        leave = Leave(index, signature)
                    }
                    RECORD_FILE -> {
                        if (file != null) throw CipherException(CipherException.Kind.MALFORMED)
                        file = body.take(body.remaining())
                    }
                    else -> if (kind and RECORD_CRITICAL != 0) throw CipherException(CipherException.Kind.UNSUPPORTED_FORMAT)
                }
            }
        } catch (e: BufferUnderflowException) {
            throw CipherException(CipherException.Kind.MALFORMED)
        }
        if (sender == null && text == null && leave == null && file == null) throw CipherException(CipherException.Kind.MALFORMED)
        return Container(sender, text, leave, file)
    }

    sealed class Control {
        class Join(val code: ByteArray, val name: String) : Control()
        class Epoch(val epoch: Long, val day: Long, val dayKey: ByteArray, val stateOffset: Int, val messageOffset: Int? = null) : Control()
    }

    fun encodeJoin(code: ByteArray, name: String): ByteArray {
        if (code.size != CODE_SIZE) throw CipherException(CipherException.Kind.INVALID_INPUT)
        val label = nameBytes(name)
        return ByteBuffer.allocate(2 + CODE_SIZE + 1 + label.size)
            .put(CONTROL_JOIN.toByte()).put(VERSION.toByte()).put(code)
            .put(label.size.toByte()).put(label)
            .array()
    }

    fun encodeEpoch(epoch: Long, day: Long, dayKey: ByteArray, stateOffset: Int, messageOffset: Int? = null): ByteArray {
        checkU32(epoch)
        checkU32(day)
        if (dayKey.size != DAY_KEY_SIZE || stateOffset !in 0..0xFFFF || (messageOffset != null && messageOffset !in 0..0xFFFF)) {
            throw CipherException(CipherException.Kind.INVALID_INPUT)
        }
        val out = ByteBuffer.allocate(2 + 4 + 4 + DAY_KEY_SIZE + 2 + (if (messageOffset == null) 0 else 2))
            .put(CONTROL_EPOCH.toByte()).put((if (messageOffset == null) VERSION else CARRIER_VERSION).toByte())
            .putInt(epoch.toInt()).putInt(day.toInt()).put(dayKey).putShort(stateOffset.toShort())
        messageOffset?.let { out.putShort(it.toShort()) }
        return out.array()
    }

    fun decodeControl(data: ByteArray): Control? = try {
        val input = ByteBuffer.wrap(data)
        val kind = input.u8()
        val version = input.u8()
        val control = when {
            kind == CONTROL_JOIN && version == VERSION -> {
                val code = input.take(CODE_SIZE)
                strictUtf8(input.take(input.u8()))?.let { Control.Join(code, it) }
            }
            kind == CONTROL_EPOCH && (version == VERSION || version == CARRIER_VERSION) -> Control.Epoch(
                input.u32(), input.u32(), input.take(DAY_KEY_SIZE), input.u16(), if (version == CARRIER_VERSION) input.u16() else null,
            )
            else -> null
        }
        if (input.hasRemaining()) null else control
    } catch (e: CipherException) {
        null
    } catch (e: BufferUnderflowException) {
        null
    }

    fun frameControl(message: ByteArray, sealedSize: Int? = null): ByteArray? {
        if (message.size > 0xFFFF) return null
        val bodySize = if (sealedSize == null) 2 + message.size else sealedSize - WireFormat.SALT_LENGTH - 2
        if (bodySize < 2 + message.size) return null
        val out = ByteBuffer.allocate(bodySize)
        out.putShort(message.size.toShort()).put(message)
        return out.array()
    }

    fun unframeControl(body: ByteArray): ByteArray? {
        if (body.size < 2) return null
        val length = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        if (length == 0 || length > body.size - 2) return null
        return body.copyOfRange(2, 2 + length)
    }

    class Invite(val code: ByteArray, val bundle: ByteArray)

    fun encodeInvite(code: ByteArray, bundle: ByteArray): String {
        if (code.size != CODE_SIZE) throw CipherException(CipherException.Kind.INVALID_INPUT)
        return INVITE_PREFIX + Base64.getEncoder().encodeToString(byteArrayOf(VERSION.toByte()) + code + bundle)
    }

    fun decodeInvite(text: String): Invite? {
        val start = text.indexOf(INVITE_PREFIX)
        if (start < 0) return null
        val from = start + INVITE_PREFIX.length
        val rest = text.substring(from, minOf(text.length, from + MAX_INVITE_CHARS))
        val joined = rest.takeWhile { it.isWhitespace() || isBase64Char(it) }.filterNot { it.isWhitespace() }
        val raw = runCatching { Base64.getDecoder().decode(joined) }.getOrNull() ?: return null
        if (raw.size <= 1 + CODE_SIZE || raw[0].toInt() != VERSION) return null
        return Invite(raw.copyOfRange(1, 1 + CODE_SIZE), raw.copyOfRange(1 + CODE_SIZE, raw.size))
    }

    fun inviteQr(text: String): ByteArray? {
        val invite = decodeInvite(text) ?: return null
        return utf8(INVITE_PREFIX) + byteArrayOf(VERSION.toByte()) + invite.code + invite.bundle
    }

    fun decodeInviteQr(data: ByteArray): Invite? {
        val prefix = utf8(INVITE_PREFIX)
        val from = prefix.size + 1
        if (data.size > from + CODE_SIZE && data.copyOf(prefix.size).contentEquals(prefix) && data[prefix.size].toInt() == VERSION) {
            return Invite(data.copyOfRange(from, from + CODE_SIZE), data.copyOfRange(from + CODE_SIZE, data.size))
        }
        return decodeInvite(String(data, Charsets.ISO_8859_1))
    }

    private fun isBase64Char(c: Char): Boolean =
        c.code < 128 && (c.isLetterOrDigit() || c == '+' || c == '/' || c == '=')
}
