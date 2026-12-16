package com.kryptos.android.files

import com.kryptos.android.core.FileFormat
import com.kryptos.android.core.FilePointer
import com.kryptos.android.core.FileSource
import com.kryptos.android.core.hexOf
import com.kryptos.android.core.randomBytes
import com.kryptos.android.store.SecureStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile

class NoSpaceException : IOException("not enough space")

object FileVault {
    private const val DIR = "kryptos-files"
    private const val PART = ".part"
    private const val RESERVE = 64L * 1024 * 1024
    private const val SHARES = ".shares"
    private const val SHARE_LIFETIME_MS = 24L * 60 * 60 * 1000
    private val PROFILE = Regex("[0-9A-Za-z-]{1,64}")
    private val ID = Regex("[0-9a-f]{32}")

    private const val ID_BYTES = 16
    private val lock = Any()
    private val writing = HashSet<String>()
    private val readers = HashMap<String, MutableSet<FileSource>>()
    private val changes = MutableStateFlow(0)
    val version: StateFlow<Int> = changes.asStateFlow()

    private fun root(): File = File(SecureStore.appContext().filesDir, DIR)

    private fun dir(profile: String): File {
        require(PROFILE.matches(profile)) { "bad profile id" }
        return File(root(), profile)
    }

    fun file(profile: String, id: String): File {
        require(ID.matches(id)) { "bad file id" }
        return File(dir(profile), id)
    }

    private fun part(profile: String, id: String) = File(file(profile, id).path + PART)

    fun has(profile: String, id: String): Boolean = file(profile, id).isFile

    fun ensureSpace(bytes: Long) {
        val base = SecureStore.appContext().filesDir
        if (base.usableSpace - RESERVE < bytes) throw NoSpaceException()
    }

    class Draft internal constructor(val profile: String, val id: String, val file: File)

    fun begin(profile: String, id: String): Draft? = synchronized(lock) {
        val part = part(profile, id)
        if (!writing.add(part.path)) return null
        val folder = dir(profile)
        if (!folder.isDirectory && !folder.mkdirs()) {
            writing.remove(part.path)
            throw IOException("cannot create folder")
        }
        Draft(profile, id, part)
    }

    fun commit(draft: Draft) = synchronized(lock) {
        writing.remove(draft.file.path)
        if (!draft.file.renameTo(file(draft.profile, draft.id))) {
            draft.file.delete()
            throw IOException("cannot commit file")
        }
        changes.update { it + 1 }
    }

    fun abort(draft: Draft): Unit = synchronized(lock) {
        writing.remove(draft.file.path)
        draft.file.delete()
    }

    fun open(profile: String, pointer: FilePointer): FileSource {
        val id = hexOf(pointer.id)
        val source = FileSource(file(profile, id), pointer)
        synchronized(lock) { readers.getOrPut(id) { HashSet() }.add(source) }
        return source
    }

    fun release(source: FileSource) {
        synchronized(lock) {
            readers.values.forEach { it.remove(source) }
            readers.values.removeAll { it.isEmpty() }
        }
        source.close()
    }

    private fun closeReaders(id: String) {
        synchronized(lock) { readers.remove(id) }?.forEach { runCatching { it.close() } }
    }

    fun closeAllReaders() {
        synchronized(lock) { readers.values.flatten().also { readers.clear() } }.forEach { runCatching { it.close() } }
    }

    fun delete(profile: String, ids: Collection<String>) {
        for (id in ids) {
            if (!ID.matches(id)) continue
            closeReaders(id)
            FilePreviews.forget(id)
            synchronized(lock) { file(profile, id).delete() }
        }
        changes.update { it + 1 }
    }

    fun deleteProfile(profile: String) {
        if (!PROFILE.matches(profile)) return
        closeAllReaders()
        synchronized(lock) { dir(profile).deleteRecursively() }
    }

    fun deleteAll() {
        closeAllReaders()
        synchronized(lock) { root().deleteRecursively() }
    }

    fun keepOnly(profile: String, ids: Set<String>): Unit = synchronized(lock) {
        for (entry in dir(profile).listFiles().orEmpty()) {
            if (entry.path in writing || entry.name in ids) continue
            entry.delete()
        }
    }

    fun share(profile: String, id: String): String {
        file(profile, id)
        val token = hexOf(randomBytes(ID_BYTES))
        val shares = File(root(), SHARES)
        synchronized(lock) {
            val now = System.currentTimeMillis()
            shares.listFiles()?.forEach { if (now - it.lastModified() > SHARE_LIFETIME_MS) it.delete() }
            if (!shares.isDirectory && !shares.mkdirs()) throw IOException("cannot create folder")
            File(shares, token).writeText("$profile\n$id")
        }
        return token
    }

    fun shared(token: String): File? {
        if (!ID.matches(token)) return null
        val record = File(File(root(), SHARES), token)
        val lines = synchronized(lock) {
            if (System.currentTimeMillis() - record.lastModified() > SHARE_LIFETIME_MS) return null
            runCatching { record.readLines() }.getOrNull()
        } ?: return null
        if (lines.size != 2) return null
        return runCatching { file(lines[0], lines[1]) }.getOrNull()?.takeIf { it.isFile }
    }

    fun rewriteHeader(profile: String, id: String, header: ByteArray) {
        require(header.size == FileFormat.HEADER_SIZE)
        if (!has(profile, id)) throw FileNotFoundException("no such file")
        RandomAccessFile(file(profile, id), "rw").use { target ->
            target.seek(0)
            target.write(header)
            target.fd.sync()
        }
    }
}
