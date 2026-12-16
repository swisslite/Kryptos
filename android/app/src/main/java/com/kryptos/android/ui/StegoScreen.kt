package com.kryptos.android.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kryptos.android.files.overwrite
import com.kryptos.android.R
import com.kryptos.android.security.launchFromApp
import com.kryptos.android.core.CipherException
import com.kryptos.android.core.ImageBridge
import com.kryptos.android.core.ImageStego
import com.kryptos.android.core.KryptosCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun StegoScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var hiding by remember { mutableStateOf(true) }
    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var message by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf("") }
    var pngToSave by remember { mutableStateOf<ByteArray?>(null) }

    fun onPicked(uri: Uri?) {
        if (uri == null) return
        pickedUri = uri
        status = null
        revealed = ""
        pngToSave = null
    }
    fun clearPhoto() {
        pickedUri = null
        status = null
        revealed = ""
        pngToSave = null
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { onPicked(it) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { onPicked(it) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val bytes = pngToSave
        if (uri == null) {
            pngToSave = null
        } else if (bytes == null) {
            status = context.getString(R.string.save_failed)
            isError = true
        } else {
            busy = true
            scope.launch {
                val ok = withContext(Dispatchers.IO + NonCancellable) {
                    runCatching { context.contentResolver.overwrite(uri) { it.write(bytes) } }.isSuccess
                }
                busy = false
                status = context.getString(if (ok) R.string.saved_as_file else R.string.save_failed)
                isError = !ok
                if (ok) pngToSave = null
            }
        }
    }

    LaunchedEffect(pickedUri) {
        val uri = pickedUri
        preview = if (uri == null) null else withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) > 900) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                    ?.rotated(exifRotation(context, uri))
            }.getOrNull()
        }
    }

    KScreen(
        stringResource(R.string.tab_stego),
        modifier,
        subtitle = stringResource(R.string.stego_hint),
    ) {
        KSegmented(
            listOf(stringResource(R.string.stego_hide), stringResource(R.string.stego_reveal)),
            selected = if (hiding) 0 else 1,
            onSelect = { hiding = it == 0; status = null; revealed = ""; pngToSave = null },
        )

        GlassCard {
            FieldLabel(stringResource(if (hiding) R.string.label_cover_photo else R.string.label_stego_photo))
            val shape = RoundedCornerShape(KShape.cornerSmall)
            val bmp = preview
            if (bmp != null) {
                val windowHeight = LocalWindowInfo.current.containerDpSize.height
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val tallest = minOf(PREVIEW_MAX_HEIGHT, windowHeight * PREVIEW_WINDOW_SHARE)
                        .coerceAtLeast(PREVIEW_MIN_HEIGHT)
                    Image(
                        bmp.asImageBitmap(), null,
                        Modifier
                            .fillMaxWidth()
                            .height((maxWidth / 2).coerceIn(PREVIEW_MIN_HEIGHT, tallest))
                            .clip(shape)
                            .quietClickable { picker.launchFromApp("image/*") },
                        contentScale = ContentScale.Crop,
                    )
                    if (!busy) {
                        GlassIconButton(
                            Icons.Default.Close,
                            stringResource(R.string.remove),
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(PHOTO_CLEAR_INSET),
                            size = PHOTO_CLEAR_SIZE,
                            tint = K.textPrimary,
                        ) { clearPhoto() }
                    }
                }
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(90.dp)
                        .clip(shape)
                        .background(K.fieldFill)
                        .border(1.dp, K.hairline, shape)
                        .quietClickable { picker.launchFromApp("image/*") },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.AddPhotoAlternate, null, tint = K.accent)
                        Text(
                            "  " + stringResource(R.string.pick_photo),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = K.accent,
                        )
                    }
                }
            }
            SecondaryButton(
                stringResource(R.string.pick_file),
                Modifier.fillMaxWidth(),
                icon = Icons.Default.FolderOpen,
            ) { filePicker.launchFromApp(arrayOf("image/*")) }
        }

        GlassCard(spacing = 14.dp) {
            FieldLabel(stringResource(R.string.password))
            KTextField(
                password, { password = it },
                placeholder = stringResource(R.string.shared_secret),
                password = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                error = if (hiding && password.isNotEmpty() && password.length < KryptosCore.MIN_PASSWORD_LENGTH) {
                    stringResource(R.string.password_min_length)
                } else {
                    null
                },
            )
            if (hiding) {
                FieldLabel(stringResource(R.string.label_message_text))
                KTextField(message, { message = it }, minLines = 4, maxLines = 8)
            }
            PrimaryButton(
                stringResource(if (hiding) R.string.stego_hide_action else R.string.stego_reveal_action),
                Modifier.fillMaxWidth(),
                icon = if (hiding) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                enabled = pickedUri != null &&
                    (if (hiding) password.length >= KryptosCore.MIN_PASSWORD_LENGTH else password.isNotEmpty()) &&
                    (!hiding || message.isNotBlank()),
                busy = busy,
            ) {
                status = null
                val uri = pickedUri ?: return@PrimaryButton
                val isHiding = hiding
                val secret = password
                val body = message
                busy = true
                scope.launch {
                    val outcome = withContext(Dispatchers.Default + NonCancellable) {
                        runCatching {
                            val degrees = if (isHiding) exifRotation(context, uri) else 0f
                            val budget = ImageBridge.pixelBudget()
                            val shrink = if (isHiding) minOf(ImageBridge.COVER_TARGET_PIXELS, budget) else null
                            val pixels = readPixels(context, uri, degrees, shrink, budget)
                                ?: throw CipherException(CipherException.Kind.INVALID_INPUT)
                            if (isHiding) {
                                val stego = ImageStego.hideInto(
                                    body.toByteArray(Charsets.UTF_8), secret,
                                    pixels.rgba, pixels.width, pixels.height,
                                )
                                StegoResult(ImageBridge.pngData(stego, pixels.width, pixels.height), null)
                            } else {
                                val plain = ImageStego.reveal(pixels.rgba, pixels.width, pixels.height, secret)
                                StegoResult(null, String(plain, Charsets.UTF_8))
                            }
                        }
                    }
                    busy = false
                    outcome.onSuccess {
                        if (it.png != null) {
                            pngToSave = it.png
                            saver.launchFromApp("kryptos.png")
                        } else {
                            revealed = it.text.orEmpty()
                            isError = false
                        }
                    }.onFailure { e ->
                        isError = true
                        status = context.getString(
                            when {
                                e is PhotoTooLargeException -> R.string.photo_too_large
                                e is OutOfMemoryError -> R.string.low_memory
                                e is CipherException &&
                                    e.kind == CipherException.Kind.STEGO_CAPACITY_EXCEEDED ->
                                    R.string.capacity_exceeded
                                e is CipherException &&
                                    e.kind == CipherException.Kind.DECRYPTION_FAILED ->
                                    R.string.stego_not_found
                                isHiding -> R.string.encrypt_failed
                                else -> R.string.stego_not_found
                            }
                        )
                    }
                }
            }
            if (hiding) {
                Text(
                    stringResource(R.string.stego_file_hint),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontFamily = FontFamily.Monospace,
                    color = K.textSecondary,
                )
            }
        }

        status?.let { Banner(it, if (isError) BannerKind.Error else BannerKind.Success) }

        if (revealed.isNotEmpty()) {
            GlassCard {
                FieldLabel(stringResource(R.string.label_hidden_message))
                Text(
                    linkedText(revealed, K.link),
                    fontSize = 16.sp,
                    color = K.textPrimary,
                    style = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrLtr),
                    modifier = Modifier.fillMaxWidth(),
                )
                SecondaryButton(
                    stringResource(R.string.copy),
                    Modifier.fillMaxWidth(),
                    accent = true,
                ) { copySensitive(context, revealed, context.getString(R.string.copied)) }
            }
        }
    }
}

private class StegoResult(val png: ByteArray?, val text: String?)

private class PhotoTooLargeException : Exception()

private fun readPixels(
    context: Context,
    uri: Uri,
    degrees: Float,
    shrinkTo: Long? = null,
    budget: Long = ImageBridge.MAX_PIXELS,
): ImageBridge.Pixels? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    val sample = shrinkTo?.let { ImageBridge.sampleSizeFor(bounds.outWidth, bounds.outHeight, it) } ?: 1
    if (!ImageBridge.withinLimits(bounds.outWidth, bounds.outHeight, sample)) throw PhotoTooLargeException()
    if (!ImageBridge.withinBudget(bounds.outWidth, bounds.outHeight, sample, budget)) throw PhotoTooLargeException()
    return context.contentResolver.openInputStream(uri)?.use { stream ->
        if (degrees == 0f && sample == 1) {
            ImageBridge.rgba(stream)
        } else {
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = sample
                if (degrees == 0f) inPremultiplied = false
            }
            val decoded = BitmapFactory.decodeStream(stream, null, options) ?: return@use null
            val rotated = try {
                decoded.rotated(degrees)
            } catch (t: Throwable) {
                decoded.recycle()
                throw t
            }
            try {
                ImageBridge.rgba(rotated)
            } finally {
                if (rotated !== decoded) rotated.recycle()
                decoded.recycle()
            }
        }
    }
}

private fun exifRotation(context: Context, uri: Uri): Float = runCatching {
    context.contentResolver.openInputStream(uri)?.use { stream ->
        when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    } ?: 0f
}.getOrDefault(0f)

private fun Bitmap.rotated(degrees: Float): Bitmap =
    if (degrees == 0f) this
    else Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees) }, true)

private val PREVIEW_MIN_HEIGHT = 170.dp
private val PREVIEW_MAX_HEIGHT = 280.dp
private const val PREVIEW_WINDOW_SHARE = 0.45f
private val PHOTO_CLEAR_SIZE = 34.dp
private val PHOTO_CLEAR_INSET = 8.dp
