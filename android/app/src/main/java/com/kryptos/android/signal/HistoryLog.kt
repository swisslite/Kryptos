package com.kryptos.android.signal

import com.kryptos.android.core.Padding
import com.kryptos.android.core.SealedBlob
import java.nio.ByteBuffer
import javax.crypto.SecretKey

internal interface HistoryRows {
    fun forEach(block: (seq: Long, body: ByteArray) -> Unit)

    fun apply(
        inserts: List<(seq: Long) -> ByteArray>,
        updates: List<Pair<Long, ByteArray>>,
        deletes: List<Long>,
        clearThrough: Long?,
    ): List<Long>

    fun repair()
}

internal class HistoryDamagedException(cause: Throwable? = null) : Exception(cause)

internal data class StoredMessage(val contact: String, val message: ChatMessage)

internal object HistoryCodec {
    private const val VERSION: Byte = 1
    private const val FILE_VERSION: Byte = 2
    private const val GROUP_VERSION: Byte = 3
    private const val GROUP_FILE_VERSION: Byte = 4
    private const val HAS_EXPIRY: Int = 0x01
    private const val MINE: Int = 0x02

    private fun context(profile: String, seq: Long): ByteArray =
        "kryptos/history/v1/$profile/$seq".toByteArray(Charsets.UTF_8)

    fun encode(contact: String, message: ChatMessage): ByteArray {
        val who = contact.toByteArray(Charsets.UTF_8)
        val id = message.id.toByteArray(Charsets.UTF_8)
        val text = message.text.toByteArray(Charsets.UTF_8)
        val file = message.file?.let { fileFields(it) }.orEmpty()
        val extra = if (message.sender != null || message.event != null) {
            listOf(message.sender.orEmpty(), message.event.orEmpty()).map { it.toByteArray(Charsets.UTF_8) }
        } else {
            emptyList()
        }
        require(who.size <= 0xFFFF && id.size <= 0xFFFF && (file + extra).all { it.size <= 0xFFFF }) { "field too long" }
        val expiry = message.expiresAfter
        val size = 1 + 1 + 2 + who.size + 2 + id.size + 8 + (if (expiry != null) 8 else 0) + 4 + text.size +
            (message.file?.let { 8 + file.sumOf { field -> 2 + field.size } } ?: 0) + extra.sumOf { 2 + it.size }
        val out = ByteBuffer.allocate(size)
        out.put(
            when {
                message.file != null && extra.isNotEmpty() -> GROUP_FILE_VERSION
                message.file != null -> FILE_VERSION
                extra.isNotEmpty() -> GROUP_VERSION
                else -> VERSION
            },
        )
        out.put(((if (expiry != null) HAS_EXPIRY else 0) or (if (message.mine) MINE else 0)).toByte())
        out.putShort(who.size.toShort()).put(who)
        out.putShort(id.size.toShort()).put(id)
        out.putLong(message.date)
        if (expiry != null) out.putDouble(expiry)
        out.putInt(text.size).put(text)
        message.file?.let { out.putLong(it.size) }
        for (field in file + extra) {
            out.putShort(field.size.toShort()).put(field)
            field.fill(0)
        }
        text.fill(0)
        return out.array()
    }

    private fun fileFields(file: FileRef): List<ByteArray> =
        listOf(file.id, file.key, file.name, file.mime).map { it.toByteArray(Charsets.UTF_8) }

    fun decode(plain: ByteArray): StoredMessage? {
        val input = ByteBuffer.wrap(plain)
        fun take(n: Int): ByteArray? = if (n < 0 || n > input.remaining()) null else ByteArray(n).also { input.get(it) }
        return try {
            if (input.remaining() < 2) return null
            val version = input.get()
            if (version != VERSION && version != FILE_VERSION && version != GROUP_VERSION && version != GROUP_FILE_VERSION) return null
            val flags = input.get().toInt()
            if (input.remaining() < 2) return null
            val who = take(input.short.toInt() and 0xFFFF) ?: return null
            if (input.remaining() < 2) return null
            val id = take(input.short.toInt() and 0xFFFF) ?: return null
            if (input.remaining() < 8) return null
            val date = input.long
            val expiry = if (flags and HAS_EXPIRY != 0) {
                if (input.remaining() < 8) return null
                input.double
            } else {
                null
            }
            if (input.remaining() < 4) return null
            val text = take(input.int) ?: return null
            val file = if (version == FILE_VERSION || version == GROUP_FILE_VERSION) {
                if (input.remaining() < 8) return null
                val length = input.long
                val fields = List(4) {
                    if (input.remaining() < 2) return null
                    String(take(input.short.toInt() and 0xFFFF) ?: return null, Charsets.UTF_8)
                }
                FileRef(fields[0], fields[1], length, fields[2], fields[3])
            } else {
                null
            }
            val extra = if (version == GROUP_VERSION || version == GROUP_FILE_VERSION) {
                List(2) {
                    if (input.remaining() < 2) return null
                    String(take(input.short.toInt() and 0xFFFF) ?: return null, Charsets.UTF_8).ifEmpty { null }
                }
            } else {
                listOf(null, null)
            }
            if (input.hasRemaining()) return null
            StoredMessage(
                String(who, Charsets.UTF_8),
                ChatMessage(
                    String(id, Charsets.UTF_8), String(text, Charsets.UTF_8).also { text.fill(0) }, flags and MINE != 0,
                    date, expiry, file, extra[0], extra[1],
                ),
            )
        } catch (e: Exception) {
            null
        }
    }

    fun seal(key: SecretKey, profile: String, seq: Long, contact: String, message: ChatMessage): ByteArray {
        val plain = encode(contact, message)
        val framed = Padding.frame(plain)
        plain.fill(0)
        try {
            return SealedBlob.seal(key, framed, context(profile, seq))
        } finally {
            framed.fill(0)
        }
    }

    fun open(key: SecretKey, profile: String, seq: Long, body: ByteArray): StoredMessage? {
        val framed = SealedBlob.open(key, body, context(profile, seq)) ?: return null
        val plain = Padding.unframe(framed)
        framed.fill(0)
        plain ?: return null
        try {
            return decode(plain)
        } finally {
            plain.fill(0)
        }
    }
}

internal class HistoryLog(private val profile: String, private val key: SecretKey, private val rows: HistoryRows) {
    private class Entry(val seq: Long, val contact: String, val message: ChatMessage)

    private val entries = HashMap<String, Entry>()
    private var synced: Map<String, List<ChatMessage>> = emptyMap()
    private var scanned = 0L
    private var rowCount = 0
    var complete = true
        private set

    fun load(): Map<String, List<ChatMessage>> =
        try {
            scan()
        } catch (e: HistoryDamagedException) {
            rows.repair()
            scan().also { complete = false }
        }

    private fun rewriteAfterRepair(target: Map<String, List<ChatMessage>>) {
        rows.repair()
        scan()
        replaceOnce(target)
    }

    private fun scan(): Map<String, List<ChatMessage>> {
        entries.clear()
        val lists = LinkedHashMap<String, MutableList<ChatMessage>>()
        var last = 0L
        var count = 0
        var unread = 0
        rows.forEach { seq, body ->
            count++
            if (seq > last) last = seq
            val stored = HistoryCodec.open(key, profile, seq, body)
            if (stored == null) {
                unread++
                return@forEach
            }
            if (entries.containsKey(stored.message.id)) return@forEach
            entries[stored.message.id] = Entry(seq, stored.contact, stored.message)
            lists.getOrPut(stored.contact) { ArrayList() }.add(stored.message)
        }
        scanned = last
        rowCount = count
        complete = unread == 0
        val loaded = LinkedHashMap<String, List<ChatMessage>>(lists.size)
        for ((contact, list) in lists) loaded[contact] = list
        synced = loaded
        return loaded
    }

    fun settle(
        stored: Map<String, List<ChatMessage>>,
        legacy: Map<String, List<ChatMessage>>,
        storage: String?,
    ): Pair<Map<String, List<ChatMessage>>, Boolean> {
        val pending = merge(emptyMap(), legacy)
        if (storage == Meta.HISTORY_IN_META) return rebuild(pending)
        if (pending.isEmpty()) return stored to true
        val merged = merge(stored, pending)
        if (storage == Meta.HISTORY_IN_DATABASE) return merged to runCatching { sync(merged) }.isSuccess
        return rebuild(merged)
    }

    private fun rebuild(target: Map<String, List<ChatMessage>>): Pair<Map<String, List<ChatMessage>>, Boolean> =
        target to runCatching {
            replace(target)
            matches(target)
        }.getOrDefault(false)

    fun replace(target: Map<String, List<ChatMessage>>) {
        try {
            replaceOnce(target)
        } catch (e: HistoryDamagedException) {
            rewriteAfterRepair(target)
        }
    }

    private fun replaceOnce(target: Map<String, List<ChatMessage>>) {
        val fresh = ArrayList<Pair<String, ChatMessage>>()
        for ((contact, list) in target) for (message in list) fresh.add(contact to message)
        val seqs = rows.apply(
            fresh.map { (contact, message) -> { seq: Long -> HistoryCodec.seal(key, profile, seq, contact, message) } },
            emptyList(),
            ownAboveScan(),
            clearThrough = if (rowCount > 0) scanned else null,
        )
        entries.clear()
        fresh.forEachIndexed { i, (contact, message) -> entries[message.id] = Entry(seqs[i], contact, message) }
        rowCount = seqs.size
        synced = target
    }

    private fun ownAboveScan(): List<Long> = entries.values.mapNotNull { it.seq.takeIf { seq -> seq > scanned } }

    fun sync(target: Map<String, List<ChatMessage>>) {
        try {
            syncOnce(target)
        } catch (e: HistoryDamagedException) {
            rewriteAfterRepair(target)
        }
    }

    private fun syncOnce(target: Map<String, List<ChatMessage>>) {
        if (target.values.all { it.isEmpty() }) {
            if (rowCount > 0) rows.apply(emptyList(), emptyList(), ownAboveScan(), clearThrough = scanned)
            rowCount = 0
            entries.clear()
            synced = target
            return
        }
        val pending = LinkedHashMap<String, Pair<String, ChatMessage>>()
        val changed = HashMap<String, Entry>()
        val dropped = HashSet<String>()
        val wanted = HashSet<String>()
        val contacts = LinkedHashSet<String>(synced.keys).apply { addAll(target.keys) }
        val pruned = ArrayList<String>()
        for (contact in contacts) {
            val before = synced[contact]
            val after = target[contact]
            if (before === after) continue
            val appended = before != null && after != null && after.size >= before.size &&
                before.indices.all { after[it] === before[it] }
            val start = if (appended) before.size else 0
            if (!appended && before != null) pruned.add(contact)
            if (after == null) continue
            for (i in start until after.size) wanted.add(after[i].id)
            for (i in start until after.size) {
                val message = after[i]
                if (pending.containsKey(message.id)) {
                    pending[message.id] = contact to message
                    continue
                }
                val known = changed[message.id] ?: entries[message.id]
                when {
                    known == null -> pending[message.id] = contact to message
                    known.contact == contact && (known.message === message || known.message == message) -> Unit
                    else -> changed[message.id] = Entry(known.seq, contact, message)
                }
            }
        }
        val deletes = ArrayList<Long>()
        for (contact in pruned) {
            val before = synced[contact] ?: continue
            for (message in before) {
                if (message.id in wanted || !dropped.add(message.id)) continue
                entries[message.id]?.let { deletes.add(it.seq) }
            }
        }
        if (pending.isEmpty() && changed.isEmpty() && deletes.isEmpty()) {
            synced = target
            return
        }
        val fresh = pending.values.toList()
        val seqs = rows.apply(
            fresh.map { (contact, message) -> { seq: Long -> HistoryCodec.seal(key, profile, seq, contact, message) } },
            changed.values.map { it.seq to HistoryCodec.seal(key, profile, it.seq, it.contact, it.message) },
            deletes,
            clearThrough = null,
        )
        for (id in dropped) entries.remove(id)
        entries.putAll(changed)
        fresh.forEachIndexed { i, (contact, message) -> entries[message.id] = Entry(seqs[i], contact, message) }
        rowCount += seqs.size - deletes.size
        synced = target
    }

    fun matches(target: Map<String, List<ChatMessage>>): Boolean {
        val fresh = HistoryLog(profile, key, rows).load()
        return fresh.filterValues { it.isNotEmpty() } == target.filterValues { it.isNotEmpty() }
    }

    companion object {
        fun merge(stored: Map<String, List<ChatMessage>>, legacy: Map<String, List<ChatMessage>>): Map<String, List<ChatMessage>> {
            if (legacy.values.all { it.isEmpty() }) return stored
            val known = HashSet<String>()
            for (list in stored.values) for (message in list) known.add(message.id)
            val out = LinkedHashMap(stored)
            for ((contact, list) in legacy) {
                val added = list.filter { known.add(it.id) }
                if (added.isEmpty()) continue
                out[contact] = out[contact].orEmpty() + added
            }
            return out
        }
    }
}
