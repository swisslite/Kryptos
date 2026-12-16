package com.kryptos.android.ui

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kryptos.android.R
import com.kryptos.android.files.FileJob
import com.kryptos.android.files.FileKind
import com.kryptos.android.files.FilePreviews
import com.kryptos.android.files.FileVault
import com.kryptos.android.signal.FileRef
import com.kryptos.android.signal.SignalService

internal fun fileIcon(file: FileRef): ImageVector = when (FileKind.of(file)) {
    FileKind.IMAGE -> Icons.Default.Image
    FileKind.VIDEO -> Icons.Default.Movie
    FileKind.AUDIO -> Icons.Default.Audiotrack
    FileKind.OTHER -> Icons.AutoMirrored.Filled.InsertDriveFile
}

@Composable
internal fun rememberFilePresent(profile: String, file: FileRef): Boolean {
    val version by FileVault.version.collectAsState()
    return remember(profile, file.id, version) { runCatching { FileVault.has(profile, file.id) }.getOrDefault(false) }
}

@Composable
internal fun rememberThumb(profile: String, file: FileRef, present: Boolean): Bitmap? {
    var bitmap by remember(file.id, present) { mutableStateOf(if (present) FilePreviews.cached(file) else null) }
    LaunchedEffect(profile, file.id, present) {
        if (present && bitmap == null) bitmap = FilePreviews.thumb(profile, file)
    }
    return bitmap
}

@Composable
internal fun FileJobCard(job: FileJob, modifier: Modifier = Modifier) {
    val progress by job.progress.collectAsState()
    val name by job.name.collectAsState()
    Row(
        modifier
            .widthIn(max = 480.dp)
            .fillMaxWidth()
            .clip(KShape.cardShape)
            .background(K.surface)
            .border(1.dp, K.hairline, KShape.cardShape)
            .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                name,
                fontSize = 14.sp, fontWeight = FontWeight.Medium, color = K.textPrimary,
                maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
            )
            Spacer(Modifier.height(8.dp))
            val done = progress
            if (done == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = K.accent, trackColor = K.fieldFill)
            } else {
                LinearProgressIndicator({ done }, Modifier.fillMaxWidth(), color = K.accent, trackColor = K.fieldFill, drawStopIndicator = {})
            }
        }
        Spacer(Modifier.width(4.dp))
        Box(
            Modifier.size(40.dp).clip(CircleShape).quietClickable { job.cancel() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.Close, stringResource(R.string.cancel), Modifier.size(20.dp), tint = K.textSecondary)
        }
    }
}

@Composable
internal fun FileRow(opened: SignalService.OpenedFile, onOpen: () -> Unit) {
    val file = opened.file
    GlassCard(padding = 14.dp, onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FileBadge(file, K.accent, K.accent.copy(alpha = 0.14f))
            Spacer(Modifier.width(12.dp))
            FileLabels(file, K.textPrimary, K.textSecondary, Modifier.weight(1f))
        }
    }
}

@Composable
private fun FileBadge(file: FileRef, tint: Color, fill: Color) {
    Box(Modifier.size(42.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
        Icon(fileIcon(file), null, Modifier.size(22.dp), tint = tint)
    }
}

@Composable
private fun FileLabels(file: FileRef, primary: Color, secondary: Color, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            file.name,
            fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, color = primary,
            maxLines = 2, overflow = TextOverflow.MiddleEllipsis,
            style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
        )
        FileSizeText(file, secondary)
    }
}

@Composable
internal fun FileSizeText(file: FileRef, color: Color) {
    val context = LocalContext.current
    Text(
        remember(file.size) { Formatter.formatShortFileSize(context, file.size) },
        fontSize = 12.sp, color = color, maxLines = 1,
        style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FileBubble(
    profile: String,
    file: FileRef,
    mine: Boolean,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    val bright = K.accentBright
    val accent = K.accent
    val incoming = K.incomingBubble
    val fill = remember(mine, bright, accent, incoming) {
        if (mine) Brush.verticalGradient(listOf(bright, accent)) else SolidColor(incoming)
    }
    val present = rememberFilePresent(profile, file)
    val thumb = rememberThumb(profile, file, present)
    var menu by remember { mutableStateOf(false) }
    Box(
        modifier.fillMaxWidth(),
        contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box {
            Box(
                Modifier
                    .widthIn(max = 300.dp)
                    .alpha(if (present) 1f else 0.6f)
                    .clip(shape)
                    .background(fill)
                    .then(if (mine) Modifier else Modifier.border(1.dp, K.hairline, shape))
                    .combinedClickable(
                        interactionSource = null,
                        indication = null,
                        onClick = onOpen,
                        onLongClick = { menu = true },
                    ),
            ) {
                if (thumb != null) {
                    Thumb(thumb, file)
                } else {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val tint = if (mine) Color.White else K.accent
                        FileBadge(file, tint, tint.copy(alpha = 0.16f))
                        Spacer(Modifier.width(10.dp))
                        FileLabels(
                            file,
                            if (mine) Color.White else K.textPrimary,
                            if (mine) Color.White.copy(alpha = 0.75f) else K.textSecondary,
                        )
                    }
                }
            }
            DropdownMenu(
                expanded = menu,
                onDismissRequest = { menu = false },
                properties = MENU_OVER_KEYBOARD,
            ) {
                ObscuredTouchGuard()
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Default.Delete, null, Modifier.size(18.dp), tint = K.danger) },
                    text = { Text(stringResource(R.string.delete_message), color = K.danger) },
                    onClick = { menu = false; onDelete() },
                )
            }
        }
    }
}

@Composable
private fun Thumb(bitmap: Bitmap, file: FileRef) {
    val ratio = (bitmap.width.toFloat() / bitmap.height).coerceIn(0.6f, 1.8f)
    Box(Modifier.width(240.dp).aspectRatio(ratio)) {
        Image(
            remember(bitmap) { bitmap.asImageBitmap() },
            file.name,
            Modifier.matchParentSize(),
            contentScale = ContentScale.Crop,
        )
        if (FileKind.of(file) == FileKind.VIDEO) {
            Box(
                Modifier.align(Alignment.Center).size(52.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(30.dp), tint = Color.White)
            }
        }
    }
}
