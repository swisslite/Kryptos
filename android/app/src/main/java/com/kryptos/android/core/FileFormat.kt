package com.kryptos.android.core

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.GeneralSecurityException
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class FileTooLargeException : IOException("file is too large")

class FileDamagedException(cause: Throwable? = null) : IOException("file is damaged", cause)

class FilePointer(val id: ByteArray, val key: ByteArray, val size: Long, name: String, mime: String) {
    val name: String = cleanName(name)
    val mime: String = cleanMime(mime)

    fun encode(): ByteArray {
        require(id.size == FileFormat.ID_SIZE && key.size == FileFormat.KEY_SIZE)
        require(size in 0..FileFormat.MAX_SIZE)
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val mimeBytes = mime.toByteArray(Charsets.US_ASCII)
        return ByteBuffer.allocate(SIZE)
            .put(VERSION).put(id).put(key).putLong(size)
            .putShort(nameBytes.size.toShort()).put(nameBytes)
            .putShort(mimeBytes.size.toShort()).put(mimeBytes)
            .array()
    }

    override fun toString(): String = "FilePointer(size=$size)"

    companion object {
        const val SIZE = 1024
        const val DEFAULT_MIME = "application/octet-stream"
        private const val VERSION: Byte = 1
        private const val MAX_NAME_BYTES = 255
        private const val MAX_MIME_BYTES = 127
        private const val MAX_EXTENSION_CHARS = 16
        private const val DEFAULT_NAME = "file"
        private val MIME = Regex("[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*")
        private val DIRECTION_MARKS = setOf('\u061C', '\u200E', '\u200F') + ('\u202A'..'\u202E') + ('\u2066'..'\u2069')

        fun decode(data: ByteArray): FilePointer {
            val input = ByteBuffer.wrap(data)
            fun take(n: Int): ByteArray {
                if (n > input.remaining()) throw CipherException(CipherException.Kind.MALFORMED)
                return ByteArray(n).also { input.get(it) }
            }
            if (take(1)[0] != VERSION) throw CipherException(CipherException.Kind.UNSUPPORTED_FORMAT)
            val id = take(FileFormat.ID_SIZE)
            val key = take(FileFormat.KEY_SIZE)
            val size = ByteBuffer.wrap(take(Long.SIZE_BYTES)).long
            if (size !in 0..FileFormat.MAX_SIZE) throw CipherException(CipherException.Kind.MALFORMED)
            fun text(): String = String(take(ByteBuffer.wrap(take(Short.SIZE_BYTES)).short.toInt() and 0xFFFF), Charsets.UTF_8)
            return FilePointer(id, key, size, text(), text())
        }

        fun cleanMime(raw: String?): String {
            val value = raw.orEmpty().trim().lowercase()
            return if (value.length <= MAX_MIME_BYTES && MIME.matches(value)) value else DEFAULT_MIME
        }

        fun cleanName(raw: String?): String {
            val value = Normalizer.normalize(raw.orEmpty(), Normalizer.Form.NFC)
                .filterNot { it == '/' || it == '\\' || it.isISOControl() || it in DIRECTION_MARKS }
                .trim()
                .let { if (it.all { c -> c == '.' }) "" else it }
                .ifEmpty { DEFAULT_NAME }
            if (utf8Size(value) <= MAX_NAME_BYTES) return value
            val dot = value.lastIndexOf('.')
            val extension = if (dot > 0 && value.length - dot <= MAX_EXTENSION_CHARS) value.substring(dot) else ""
            val stem = value.substring(0, value.length - extension.length)
            val room = MAX_NAME_BYTES - utf8Size(extension)
            var end = 0
            var used = 0
            while (end < stem.length) {
                val point = stem.codePointAt(end)
                val bytes = utf8Size(String(Character.toChars(point)))
                if (used + bytes > room) break
                used += bytes
                end += Character.charCount(point)
            }
            return stem.substring(0, end) + extension
        }

        private fun utf8Size(text: String): Int = text.toByteArray(Charsets.UTF_8).size
    }
}

object FileFormat {
    const val HEADER_SIZE = 4096
    const val ID_SIZE = 16
    const val KEY_SIZE = 32
    const val SALT_SIZE = 16
    const val TAG_SIZE = 16
    const val CHUNK_SIZE = 64 * 1024
    const val SEALED_CHUNK_SIZE = CHUNK_SIZE + TAG_SIZE
    const val MAX_SIZE = 64L shl 30

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val VERSION: Byte = 1
    private const val TYPE_MASK = 0x0F
    private const val FROM_LOWER = 0x10
    private const val FIXED_SIZE = 1 + 1 + ID_SIZE + 2
    private const val NONCE_SIZE = 12
    private const val TAG_BITS = TAG_SIZE * 8
    private const val PADDING_FLOOR = 16L * 1024
    private const val PADDING_STEPS_LOG = 4
    private const val NAME_BYTES = 12
    private const val PADDING_SLACK = 16L * 1024 * 1024

    private val HEADER_INFO = "kryptos/file/v1/header".toByteArray(Charsets.UTF_8)
    private val BODY_INFO = "kryptos/file/v1/body".toByteArray(Charsets.UTF_8)

    sealed class Opened {
        class Found(val id: ByteArray, val fromLower: Boolean, val type: Int, val message: ByteArray) : Opened()
        object Unsupported : Opened()
        object Absent : Opened()
    }

    fun randomName(): String = Base62.encode(randomBytes(NAME_BYTES)) + ".bin"

    fun paddedSize(size: Long): Long {
        require(size in 0..MAX_SIZE)
        if (size <= PADDING_FLOOR) return PADDING_FLOOR
        val step = 1L shl (Long.SIZE_BITS - 1 - size.countLeadingZeroBits() - PADDING_STEPS_LOG)
        return (size + step - 1) / step * step
    }

    fun containerSize(size: Long): Long {
        val padded = paddedSize(size)
        return HEADER_SIZE + padded + (padded + CHUNK_SIZE - 1) / CHUNK_SIZE * TAG_SIZE
    }

    fun largestContainer(size: Long): Long = HEADER_SIZE + 2 * size + PADDING_SLACK

    fun sealHeader(
        pairKey: ByteArray,
        id: ByteArray,
        fromLower: Boolean,
        type: Int,
        message: ByteArray,
        salt: ByteArray = randomBytes(SALT_SIZE),
    ): ByteArray {
        val plain = ByteArray(HEADER_SIZE - SALT_SIZE - TAG_SIZE)
        require(id.size == ID_SIZE && salt.size == SALT_SIZE && message.size <= plain.size - FIXED_SIZE)
        ByteBuffer.wrap(plain)
            .put(VERSION).put((type or if (fromLower) FROM_LOWER else 0).toByte())
            .put(id).putShort(message.size.toShort()).put(message)
        val out = salt.copyOf(HEADER_SIZE)
        val cipher = headerCipher(Cipher.ENCRYPT_MODE, pairKey, salt)
        cipher.doFinal(plain, 0, plain.size, out, SALT_SIZE)
        return out
    }

    fun openHeader(pairKey: ByteArray, raw: ByteArray): Opened {
        if (raw.size != HEADER_SIZE) return Opened.Absent
        val plain = try {
            headerCipher(Cipher.DECRYPT_MODE, pairKey, raw.copyOf(SALT_SIZE)).doFinal(raw, SALT_SIZE, HEADER_SIZE - SALT_SIZE)
        } catch (e: GeneralSecurityException) {
            return Opened.Absent
        }
        val input = ByteBuffer.wrap(plain)
        if (input.get() != VERSION) return Opened.Unsupported
        val flags = input.get().toInt() and 0xFF
        if (flags and (TYPE_MASK or FROM_LOWER).inv() != 0) return Opened.Unsupported
        val id = ByteArray(ID_SIZE).also { input.get(it) }
        val length = input.short.toInt() and 0xFFFF
        if (length > input.remaining()) return Opened.Unsupported
        val message = ByteArray(length).also { input.get(it) }
        return Opened.Found(id, flags and FROM_LOWER != 0, flags and TYPE_MASK, message)
    }

    fun encrypt(
        input: InputStream,
        output: OutputStream,
        key: ByteArray,
        id: ByteArray,
        progress: (Long) -> Unit = {},
    ): Long {
        val cipher = BodyCipher(key, id)
        var current = ByteArray(CHUNK_SIZE)
        var next = ByteArray(CHUNK_SIZE)
        val sealed = ByteArray(SEALED_CHUNK_SIZE)
        var index = 0L
        var size = 0L
        var length = fill(input, current)
        while (true) {
            size += length
            if (size > MAX_SIZE) throw FileTooLargeException()
            progress(size)
            val following = if (length == CHUNK_SIZE) fill(input, next) else 0
            if (following == 0) break
            output.write(sealed, 0, cipher.seal(index++, false, current, CHUNK_SIZE, sealed))
            val swap = current
            current = next
            next = swap
            length = following
        }
        var rest = paddedSize(size) - index * CHUNK_SIZE
        while (rest > 0) {
            val count = minOf(rest, CHUNK_SIZE.toLong()).toInt()
            current.fill(0, length, count)
            rest -= count
            output.write(sealed, 0, cipher.seal(index++, rest == 0L, current, count, sealed))
            length = 0
        }
        current.fill(0)
        next.fill(0)
        return size
    }

    fun verify(
        input: InputStream,
        output: OutputStream,
        pointer: FilePointer,
        progress: (Long) -> Unit = {},
    ) {
        val cipher = BodyCipher(pointer.key, pointer.id)
        val limit = largestContainer(pointer.size) - HEADER_SIZE
        var current = ByteArray(SEALED_CHUNK_SIZE)
        var next = ByteArray(SEALED_CHUNK_SIZE)
        var index = 0L
        var plain = 0L
        var total = 0L
        var length = fill(input, current)
        while (true) {
            val following = if (length == SEALED_CHUNK_SIZE) fill(input, next) else 0
            val last = following == 0
            if (length <= TAG_SIZE) throw FileDamagedException()
            total += length
            if (total > limit) throw FileDamagedException()
            plain += cipher.check(index++, last, current, length)
            output.write(current, 0, length)
            progress(HEADER_SIZE + total)
            if (last) break
            val swap = current
            current = next
            next = swap
            length = following
        }
        if (plain < pointer.size) throw FileDamagedException()
    }

    fun fill(input: InputStream, target: ByteArray): Int {
        var at = 0
        while (at < target.size) {
            val n = input.read(target, at, target.size - at)
            if (n < 0) break
            at += n
        }
        return at
    }

    private fun headerCipher(mode: Int, pairKey: ByteArray, salt: ByteArray): Cipher {
        val key = WireFormat.hkdfSha256(pairKey, salt, HEADER_INFO, KEY_SIZE)
        return Cipher.getInstance(TRANSFORMATION).apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, ByteArray(NONCE_SIZE)))
        }
    }

    internal class BodyCipher(fileKey: ByteArray, id: ByteArray) {
        private val key = SecretKeySpec(WireFormat.hkdfSha256(fileKey, id, BODY_INFO, KEY_SIZE), "AES")
        private val cipher = Cipher.getInstance(TRANSFORMATION)
        private val scratch = ByteArray(SEALED_CHUNK_SIZE)

        private fun start(mode: Int, index: Long, last: Boolean) {
            val nonce = ByteArray(NONCE_SIZE)
            ByteBuffer.wrap(nonce).putLong(NONCE_SIZE - 1 - Long.SIZE_BYTES, index)
            nonce[NONCE_SIZE - 1] = if (last) 1 else 0
            cipher.init(mode, key, GCMParameterSpec(TAG_BITS, nonce))
        }

        fun seal(index: Long, last: Boolean, plain: ByteArray, length: Int, target: ByteArray): Int {
            start(Cipher.ENCRYPT_MODE, index, last)
            return cipher.doFinal(plain, 0, length, target, 0)
        }

        fun open(index: Long, last: Boolean, sealed: ByteArray, length: Int, target: ByteArray): Int =
            try {
                start(Cipher.DECRYPT_MODE, index, last)
                cipher.doFinal(sealed, 0, length, target, 0)
            } catch (e: GeneralSecurityException) {
                throw FileDamagedException(e)
            }

        fun check(index: Long, last: Boolean, sealed: ByteArray, length: Int): Int =
            open(index, last, sealed, length, scratch)
    }
}

class FileSource(file: File, pointer: FilePointer) : Closeable {
    val size: Long = pointer.size
    private val channel: FileChannel = RandomAccessFile(file, "r").channel
    private val cipher = FileFormat.BodyCipher(pointer.key, pointer.id)
    private val sealed = ByteArray(FileFormat.SEALED_CHUNK_SIZE)
    private val plain = ByteArray(FileFormat.SEALED_CHUNK_SIZE)
    private val bodySize = channel.size() - FileFormat.HEADER_SIZE
    private val lastIndex = (bodySize - 1) / FileFormat.SEALED_CHUNK_SIZE
    private var loaded = -1L
    private var available = 0

    init {
        val lastLength = bodySize - lastIndex * FileFormat.SEALED_CHUNK_SIZE
        if (bodySize <= 0 || lastLength <= FileFormat.TAG_SIZE ||
            bodySize - (lastIndex + 1) * FileFormat.TAG_SIZE < size
        ) {
            channel.close()
            throw FileDamagedException()
        }
    }

    @Synchronized
    fun read(position: Long, target: ByteArray, offset: Int, count: Int): Int {
        if (!channel.isOpen) throw IOException("closed")
        if (position < 0 || position >= size) return -1
        val end = minOf(position + count, size)
        var at = position
        var written = offset
        while (at < end) {
            load(at / FileFormat.CHUNK_SIZE)
            val from = (at % FileFormat.CHUNK_SIZE).toInt()
            val n = minOf(end - at, (available - from).toLong()).toInt()
            if (n <= 0) throw FileDamagedException()
            plain.copyInto(target, written, from, from + n)
            at += n
            written += n
        }
        return written - offset
    }

    fun stream(): InputStream = object : InputStream() {
        private var position = 0L
        private val single = ByteArray(1)

        override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xFF

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val n = this@FileSource.read(position, b, off, len)
            if (n > 0) position += n
            return n
        }
    }

    @Synchronized
    override fun close() {
        channel.close()
        loaded = -1L
        plain.fill(0)
    }

    private fun load(index: Long) {
        if (index == loaded) return
        loaded = -1L
        val start = FileFormat.HEADER_SIZE + index * FileFormat.SEALED_CHUNK_SIZE
        val length = minOf(FileFormat.SEALED_CHUNK_SIZE.toLong(), FileFormat.HEADER_SIZE + bodySize - start).toInt()
        val buffer = ByteBuffer.wrap(sealed, 0, length)
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, start + buffer.position()) < 0) throw EOFException()
        }
        available = cipher.open(index, index == lastIndex, sealed, length, plain)
        loaded = index
    }
}
