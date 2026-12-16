package com.kryptos.android.files

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import com.kryptos.android.core.CachePurge
import com.kryptos.android.core.FilePointer
import com.kryptos.android.core.FileSource
import com.kryptos.android.core.hexOf
import com.kryptos.android.core.randomBytes
import com.kryptos.android.signal.FileRef
import com.kryptos.android.store.SecureStore
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

class FilesProvider : ContentProvider() {
    private class Entry(val name: String, val mime: String, val size: Long, val sealed: File?, val view: View?)

    override fun onCreate(): Boolean {
        SecureStore.init(requireNotNull(context))
        return true
    }

    override fun attachInfo(context: Context, info: ProviderInfo) {
        check(!info.exported && info.grantUriPermissions)
        super.attachInfo(context, info)
    }

    private fun entry(uri: Uri): Entry? {
        val parts = uri.pathSegments
        return when {
            parts.size == 3 && parts[0] == SEALED -> {
                val file = FileVault.shared(parts[1]) ?: return null
                Entry(parts[2], FilePointer.DEFAULT_MIME, file.length(), file, null)
            }
            parts.size == 3 && parts[0] == VIEW -> {
                val view = views[parts[1]] ?: return null
                Entry(view.file.name, typeOf(view.file), view.file.size, null, view)
            }
            else -> null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val entry = entry(uri) ?: return null
        val known = mapOf<String, Any>(OpenableColumns.DISPLAY_NAME to entry.name, OpenableColumns.SIZE to entry.size)
        val columns = projection?.filter { it in known } ?: known.keys.toList()
        return MatrixCursor(columns.toTypedArray(), 1).apply { addRow(columns.map { known[it] }) }
    }

    override fun getType(uri: Uri): String? = entry(uri)?.mime

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("read only")
        val entry = entry(uri) ?: throw FileNotFoundException("unknown file")
        entry.sealed?.let { return ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
        val view = entry.view ?: throw FileNotFoundException("unknown file")
        val pointer = view.file.pointer() ?: throw FileNotFoundException("unknown file")
        val source = try {
            FileVault.open(view.profile, pointer)
        } catch (e: Exception) {
            throw FileNotFoundException("unreadable file")
        }
        val storage = requireNotNull(context).getSystemService(StorageManager::class.java)
        return try {
            storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, Reader(source), handler)
        } catch (e: Exception) {
            piped(uri, view, source)
        }
    }

    private fun piped(uri: Uri, view: View, source: FileSource): ParcelFileDescriptor =
        openPipeHelper(uri, view.file.mime, null, source) { output, _, _, _, stream ->
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(output).use { target -> stream?.stream()?.copyTo(target) }
            } catch (e: Exception) {
                runCatching { output.closeWithError("unreadable file") }
            } finally {
                stream?.let { FileVault.release(it) }
            }
        }

    private class Reader(private val source: FileSource) : ProxyFileDescriptorCallback() {
        override fun onGetSize(): Long = source.size

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int =
            try {
                source.read(offset, data, 0, minOf(size, data.size)).coerceAtLeast(0)
            } catch (e: Exception) {
                throw ErrnoException("read", OsConstants.EIO)
            }

        override fun onRelease() = FileVault.release(source)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    private class View(val profile: String, val file: FileRef)

    companion object {
        private const val SEALED = "sealed"
        private const val VIEW = "view"
        private const val TOKEN_BYTES = 16

        private val views = ConcurrentHashMap<String, View>()

        private val handler by lazy { Handler(HandlerThread("kryptos-files").apply { start() }.looper) }

        init {
            CachePurge.register { views.clear() }
        }

        private fun authority(): String = SecureStore.appContext().packageName + ".files"

        fun isOwn(uri: Uri): Boolean = uri.authority?.substringAfterLast('@') == authority()

        private fun builder(): Uri.Builder = Uri.Builder().scheme("content").authority(authority())

        fun sealedUri(profile: String, id: String, name: String): Uri =
            builder().appendPath(SEALED).appendPath(FileVault.share(profile, id)).appendPath(name).build()

        fun typeOf(file: FileRef): String {
            val extension = file.name.substringAfterLast('.', "").lowercase()
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: file.mime
        }

        fun viewUri(profile: String, file: FileRef): Uri {
            val token = hexOf(randomBytes(TOKEN_BYTES))
            views[token] = View(profile, file)
            return builder().appendPath(VIEW).appendPath(token).appendPath(file.name).build()
        }
    }
}
