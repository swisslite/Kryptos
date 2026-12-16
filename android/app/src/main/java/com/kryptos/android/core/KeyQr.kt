package com.kryptos.android.core

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

object KeyQr {
    const val CHARSET = "ISO-8859-1"
    const val QUIET_ZONE = 4
    private const val MASKS = 8
    private val CHECK_SCALES = 3..8
    private const val INK = 0xFF000000.toInt()
    private const val PAPER = 0xFFFFFFFF.toInt()

    fun scaleFor(modules: Int, availablePx: Int): Int =
        if (modules <= 0) 1 else (availablePx / modules).coerceAtLeast(1)

    fun matrix(payload: ByteArray, correction: ErrorCorrectionLevel = ErrorCorrectionLevel.L): BitMatrix {
        val text = String(payload, Charsets.ISO_8859_1)
        val first = encode(text, correction, null)
        if (readable(first, text)) return first
        return (0 until MASKS).asSequence().map { encode(text, correction, it) }.firstOrNull { readable(it, text) } ?: first
    }

    private fun encode(text: String, correction: ErrorCorrectionLevel, mask: Int?): BitMatrix =
        QRCodeWriter().encode(
            text,
            BarcodeFormat.QR_CODE,
            0,
            0,
            buildMap {
                put(EncodeHintType.CHARACTER_SET, CHARSET)
                put(EncodeHintType.ERROR_CORRECTION, correction)
                put(EncodeHintType.MARGIN, QUIET_ZONE)
                if (mask != null) put(EncodeHintType.QR_MASK_PATTERN, mask)
            },
        )

    private fun readable(matrix: BitMatrix, text: String): Boolean = CHECK_SCALES.all { scale ->
        val size = matrix.width * scale
        val pixels = IntArray(size * size) { i -> if (matrix[i % size / scale, i / size / scale]) INK else PAPER }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, pixels)))
        runCatching {
            QRCodeReader().decode(bitmap, mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.CHARACTER_SET to CHARSET)).text == text
        }.getOrDefault(false)
    }

    fun bitmap(
        payload: ByteArray,
        availablePx: Int,
        correction: ErrorCorrectionLevel = ErrorCorrectionLevel.L,
    ): Bitmap? = runCatching {
        val matrix = matrix(payload, correction)
        val modules = matrix.width
        val scale = scaleFor(modules, availablePx)
        val size = modules * scale
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            val my = y / scale
            val row = y * size
            for (x in 0 until size) {
                pixels[row + x] = if (matrix[x / scale, my]) Color.BLACK else Color.WHITE
            }
        }
        Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
    }.getOrNull()
}
