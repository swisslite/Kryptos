package com.kryptos.android.files

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.FileNotFoundException
import java.io.OutputStream

internal fun ContentResolver.overwrite(target: Uri, write: (OutputStream) -> Unit) {
    val descriptor = runCatching { openFileDescriptor(target, "wt") }.getOrNull()
        ?: openFileDescriptor(target, "w")
        ?: throw FileNotFoundException("no target")
    ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
        write(output)
        output.flush()
        val channel = output.channel
        val end = runCatching { channel.position() }.getOrNull() ?: return@use
        if (runCatching { channel.size() }.getOrDefault(0L) > end) channel.truncate(end)
    }
}
