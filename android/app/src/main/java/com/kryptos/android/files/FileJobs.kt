package com.kryptos.android.files

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import com.kryptos.android.KryptosApp
import com.kryptos.android.core.CachePurge
import com.kryptos.android.core.CipherException
import com.kryptos.android.core.FileFormat
import com.kryptos.android.core.FilePointer
import com.kryptos.android.core.FileTooLargeException
import com.kryptos.android.core.hexOf
import com.kryptos.android.core.randomBytes
import com.kryptos.android.signal.FileForgottenException
import com.kryptos.android.signal.FileNotForUsException
import com.kryptos.android.signal.FileRef
import com.kryptos.android.signal.SignalService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

class FileJob internal constructor(name: String, val profile: String, val contact: String?, val file: String?) {
    private val label = MutableStateFlow(name)
    val name: StateFlow<String> = label.asStateFlow()
    private val state = MutableStateFlow<Float?>(null)
    val progress: StateFlow<Float?> = state.asStateFlow()

    internal val signal = CancellationSignal()
    internal var onCancel: () -> Unit = {}

    @Volatile internal var cancelled = false
        private set
    @Volatile private var total = 0L
    @Volatile private var source: Closeable? = null

    internal fun describe(name: String, size: Long?) {
        label.value = name
        total = size?.takeIf { it > 0 } ?: 0L
        state.value = if (total > 0) 0f else null
    }

    internal fun check() {
        if (cancelled) throw CancellationException("cancelled")
    }

    internal fun advance(done: Long) {
        check()
        if (total <= 0) return
        val next = (done.toDouble() / total).toFloat().coerceIn(0f, 1f)
        val shown = state.value ?: 0f
        if (next - shown >= STEP || next == 1f) state.value = next
    }

    internal fun <T : Closeable, R> reading(stream: T, block: (T) -> R): R =
        stream.use {
            source = it
            try {
                check()
                block(it)
            } catch (e: IOException) {
                check()
                throw e
            } finally {
                source = null
            }
        }

    fun cancel() {
        cancelled = true
        runCatching { signal.cancel() }
        source?.let { runCatching { it.close() } }
        onCancel()
    }

    private companion object {
        const val STEP = 0.01f
    }
}

object FileJobs {
    private const val HEAVY = 32L * 1024 * 1024
    private const val RETRY_MS = 100L

    private val jobs = MutableStateFlow<List<FileJob>>(emptyList())
    val active: StateFlow<List<FileJob>> = jobs.asStateFlow()

    init {
        CachePurge.register { jobs.value.forEach { it.cancel() } }
    }

    private class Described(val name: String, val mime: String, val size: Long?)

    private fun describe(resolver: ContentResolver, uri: Uri, signal: CancellationSignal): Described {
        var name: String? = null
        var size: Long? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, signal)?.use { row ->
                if (!row.moveToFirst()) return@use
                val nameAt = row.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeAt = row.getColumnIndex(OpenableColumns.SIZE)
                if (nameAt >= 0 && !row.isNull(nameAt)) name = row.getString(nameAt)
                if (sizeAt >= 0 && !row.isNull(sizeAt)) size = row.getLong(sizeAt).takeIf { it >= 0 }
            }
        }
        val label = FilePointer.cleanName(name ?: uri.lastPathSegment?.substringAfterLast('/'))
        val types = MimeTypeMap.getSingleton()
        val extension = label.substringAfterLast('.', "").lowercase()
        val declared = runCatching { resolver.getType(uri) }.getOrNull()
        val mime = FilePointer.cleanMime(
            declared?.takeUnless { it == FilePointer.DEFAULT_MIME } ?: types.getMimeTypeFromExtension(extension) ?: declared,
        )
        val missing = if (extension.isEmpty()) types.getExtensionFromMimeType(mime) else null
        return Described(if (missing != null) FilePointer.cleanName("$label.$missing") else label, mime, size)
    }

    private fun label(uri: Uri): String = FilePointer.cleanName(uri.lastPathSegment?.substringAfterLast('/'))

    private fun open(resolver: ContentResolver, uri: Uri, signal: CancellationSignal): InputStream {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || FilesProvider.isOwn(uri)) throw FileNotFoundException("unsupported source")
        val descriptor = resolver.openAssetFileDescriptor(uri, "r", signal) ?: throw FileNotFoundException("empty source")
        return descriptor.createInputStream()
    }

    private fun Context.serve(job: FileJob, name: String, size: Long?) {
        job.describe(name, size)
        if (size == null || size >= HEAVY) FileJobService.start(this)
    }

    private suspend fun <T> run(
        name: String,
        profile: String,
        contact: String?,
        file: String?,
        block: (FileJob) -> T,
    ): T {
        val job = FileJob(name, profile, contact, file)
        val outcome = CompletableDeferred<T>()
        job.onCancel = {
            outcome.completeExceptionally(CancellationException("cancelled"))
            jobs.update { it - job }
        }
        jobs.update { it + job }
        KryptosApp.scope.launch(Dispatchers.IO) {
            try {
                outcome.complete(block(job))
            } catch (e: Throwable) {
                outcome.completeExceptionally(
                    when {
                        job.cancelled -> CancellationException("cancelled")
                        e is IOException && outOfSpace(e) -> NoSpaceException()
                        else -> e
                    },
                )
            } finally {
                jobs.update { it - job }
            }
        }
        return try {
            outcome.await()
        } catch (e: CancellationException) {
            job.cancel()
            throw e
        }
    }

    private fun outOfSpace(failure: Throwable): Boolean =
        generateSequence(failure) { it.cause }.take(8)
            .any { (it as? ErrnoException)?.errno == OsConstants.ENOSPC }

    suspend fun encrypt(context: Context, uri: Uri, profile: String, contact: String): SignalService.OpenedFile {
        val app = context.applicationContext
        val resolver = app.contentResolver
        return run(label(uri), profile, contact, null) { job ->
            val about = describe(resolver, uri, job.signal)
            about.size?.let { if (it > FileFormat.MAX_SIZE) throw FileTooLargeException() }
            app.serve(job, about.name, about.size)
            about.size?.let { FileVault.ensureSpace(FileFormat.containerSize(it)) }
            val id = randomBytes(FileFormat.ID_SIZE)
            val key = randomBytes(FileFormat.KEY_SIZE)
            val draft = FileVault.begin(profile, hexOf(id)) ?: throw IOException("busy")
            try {
                val size = job.reading(open(resolver, uri, job.signal)) { input ->
                    FileOutputStream(draft.file).use { output ->
                        output.write(ByteArray(FileFormat.HEADER_SIZE))
                        FileFormat.encrypt(input, output, key, id, job::advance).also { output.fd.sync() }
                    }
                }
                job.check()
                SignalService.sendFile(profile, contact, FilePointer(id, key, size, about.name, about.mime)) { header ->
                    RandomAccessFile(draft.file, "rw").use { target ->
                        target.write(header)
                        target.fd.sync()
                    }
                    FileVault.commit(draft)
                }
            } catch (t: Throwable) {
                FileVault.abort(draft)
                FileVault.delete(profile, listOf(draft.id))
                throw t
            } finally {
                key.fill(0)
            }
        }
    }

    suspend fun isOurs(context: Context, uri: Uri): Boolean {
        val resolver = context.applicationContext.contentResolver
        return try {
            run(label(uri), SignalService.currentID.value, null, null) { job ->
                val header = ByteArray(FileFormat.HEADER_SIZE)
                job.reading(open(resolver, uri, job.signal)) { FileFormat.fill(it, header) } == header.size &&
                    SignalService.knowsFile(header)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    suspend fun receive(context: Context, uri: Uri): SignalService.OpenedFile {
        val app = context.applicationContext
        val resolver = app.contentResolver
        return run(label(uri), SignalService.currentID.value, null, null) { job ->
            val about = describe(resolver, uri, job.signal)
            app.serve(job, about.name, about.size)
            job.reading(open(resolver, uri, job.signal)) { input ->
                val header = ByteArray(FileFormat.HEADER_SIZE)
                if (FileFormat.fill(input, header) != header.size) throw FileNotForUsException()
                val file = SignalService.openFile(header)
                try {
                    store(job, input, header, file, about.size)
                } finally {
                    SignalService.settleFile(file)
                }
                file
            }
        }
    }

    private fun store(job: FileJob, input: InputStream, header: ByteArray, opened: SignalService.OpenedFile, length: Long?) {
        val pointer = opened.file.pointer() ?: throw CipherException(CipherException.Kind.MALFORMED)
        val profile = opened.profileId
        var draft: FileVault.Draft? = null
        while (draft == null) {
            if (FileVault.has(profile, opened.file.id)) return
            job.check()
            draft = FileVault.begin(profile, opened.file.id)
            if (draft == null) Thread.sleep(RETRY_MS)
        }
        try {
            FileVault.ensureSpace(minOf(length ?: FileFormat.containerSize(pointer.size), FileFormat.largestContainer(pointer.size)))
            FileOutputStream(draft.file).use { output ->
                output.write(header)
                FileFormat.verify(input, output, pointer, job::advance)
                output.fd.sync()
            }
            SignalService.settleFile(opened)
            FileVault.commit(draft)
        } catch (t: Throwable) {
            FileVault.abort(draft)
            throw t
        }
        if (!SignalService.hasFile(profile, opened.chat, opened.file.id)) {
            FileVault.delete(profile, listOf(opened.file.id))
            throw FileForgottenException()
        }
    }

    suspend fun save(context: Context, profile: String, file: FileRef, target: Uri) {
        val app = context.applicationContext
        val pointer = file.pointer() ?: throw CipherException(CipherException.Kind.MALFORMED)
        run(file.name, profile, null, file.id) { job ->
            app.serve(job, file.name, file.size)
            val source = FileVault.open(profile, pointer)
            try {
                app.contentResolver.overwrite(target) { output ->
                    job.reading(source.stream()) { input ->
                        val buffer = ByteArray(FileFormat.CHUNK_SIZE)
                        var done = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            done += n
                            job.advance(done)
                        }
                        buffer.fill(0)
                    }
                }
            } finally {
                FileVault.release(source)
            }
        }
    }

    suspend fun renew(profile: String, contact: String, file: FileRef) = withContext(Dispatchers.IO) {
        SignalService.resendFile(profile, contact, file) { header -> FileVault.rewriteHeader(profile, file.id, header) }
    }
}
