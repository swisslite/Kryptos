package com.kryptos.android.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.math.roundToInt

internal object ImageDecoding {
    const val MAX_BYTES = 64L * 1024 * 1024
    const val HEAD_SIZE = 12
    private const val MAX_PIXELS = 400_000_000L
    private const val MAX_DECODED_BYTES = 256L * 1024 * 1024
    private val HEIF_BOX = "ftyp".toByteArray(Charsets.US_ASCII)

    fun isHeif(head: ByteArray): Boolean =
        head.size >= HEAD_SIZE && HEIF_BOX.indices.all { head[4 + it] == HEIF_BOX[it] }

    fun decode(input: InputStream, side: Int): Bitmap? {
        val data = input.readBytes()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS) return null
        val decoded = BitmapFactory.decodeByteArray(
            data, 0, data.size,
            BitmapFactory.Options().apply { inSampleSize = sample(width, height, side, bytesPerPixel(bounds.outConfig)) },
        ) ?: return null
        return displayable(decoded, side, orientation(data))
    }

    fun bytesPerPixel(config: Bitmap.Config?): Int = when (config) {
        Bitmap.Config.RGBA_F16 -> 8
        Bitmap.Config.ALPHA_8 -> 1
        Bitmap.Config.RGB_565 -> 2
        else -> 4
    }

    fun sample(width: Int, height: Int, side: Int, bytesPerPixel: Int = 4): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= side ||
            (width / sample).toLong() * (height / sample) * bytesPerPixel > MAX_DECODED_BYTES
        ) {
            sample *= 2
        }
        return sample
    }

    private fun displayable(bitmap: Bitmap, side: Int, orientation: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        val scale = if (longest > side) side.toFloat() / longest else 1f
        val turn = turn(orientation)
        if (scale == 1f && turn == null && bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
        val matrix = Matrix().apply {
            setScale(scale, scale)
            turn?.let { postConcat(it) }
        }
        val area = RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()).also { matrix.mapRect(it) }
        matrix.postTranslate(-area.left, -area.top)
        val space = (bitmap.colorSpace as? ColorSpace.Rgb)
            ?.takeIf { bitmap.config == Bitmap.Config.ARGB_8888 && it.transferParameters != null }
            ?: ColorSpace.get(ColorSpace.Named.SRGB)
        val shown = Bitmap.createBitmap(
            area.width().roundToInt().coerceIn(1, side),
            area.height().roundToInt().coerceIn(1, side),
            Bitmap.Config.ARGB_8888,
            true,
            space,
        )
        Canvas(shown).drawBitmap(bitmap, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        bitmap.recycle()
        return shown
    }

    private fun orientation(data: ByteArray): Int =
        runCatching {
            ExifInterface(ByteArrayInputStream(data))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun turn(orientation: Int): Matrix? = when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Matrix().apply { setScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_180 -> Matrix().apply { setRotate(180f) }
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> Matrix().apply { setScale(1f, -1f) }
        ExifInterface.ORIENTATION_TRANSPOSE -> Matrix().apply { setRotate(90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> Matrix().apply { setRotate(90f) }
        ExifInterface.ORIENTATION_TRANSVERSE -> Matrix().apply { setRotate(-90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> Matrix().apply { setRotate(-90f) }
        else -> null
    }
}
