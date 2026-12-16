package com.kryptos.android.ui

import android.content.ClipData
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.kryptos.android.core.FileFormat
import com.kryptos.android.core.FilePointer
import com.kryptos.android.files.FilesProvider
import com.kryptos.android.signal.FileRef
import com.kryptos.android.signal.SignalService

internal object FileIntents {
    const val MAX_SOURCES = 100

    @Suppress("DEPRECATION")
    fun sources(intent: Intent): List<Uri> {
        val found = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(runCatching { intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) }.getOrNull())
            Intent.ACTION_SEND_MULTIPLE ->
                runCatching { intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) }.getOrNull().orEmpty().filterNotNull()
            else -> emptyList()
        }
        return found.filter { it.scheme == ContentResolver.SCHEME_CONTENT && !FilesProvider.isOwn(it) }
            .distinct().take(MAX_SOURCES)
    }

    private fun sealed(file: SignalService.OpenedFile): Uri =
        FilesProvider.sealedUri(file.profileId, file.file.id, FileFormat.randomName())

    private fun sendIntent(context: Context, files: List<SignalService.OpenedFile>): Intent {
        val uris = files.map(::sealed)
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        val clip = ClipData.newUri(context.contentResolver, null, uris[0])
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        intent.clipData = clip
        return intent.setType(FilePointer.DEFAULT_MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun chooser(context: Context, intent: Intent): Intent =
        Intent.createChooser(intent, null).putExtra(
            Intent.EXTRA_EXCLUDE_COMPONENTS,
            arrayOf(ComponentName(context, FileActivity::class.java)),
        )

    fun share(context: Context, files: List<SignalService.OpenedFile>, host: String? = null) {
        if (files.isEmpty()) return
        val intent = sendIntent(context, files)
        if (host != null && host != context.packageName) {
            val direct = Intent(intent).setPackage(host).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(direct) }.isSuccess) return
        }
        context.startActivity(chooser(context, intent))
    }

    fun view(context: Context, profile: String, file: FileRef) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(FilesProvider.viewUri(profile, file), FilesProvider.typeOf(file))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(chooser(context, intent))
    }
}
