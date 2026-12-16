package com.kryptos.android.core

import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object SealedBlob {
    private val MAGIC = byteArrayOf(0x4B, 0x53, 0x42, 0x02)
    private const val NONCE_LENGTH = 12
    private const val TAG_BITS = 128
    private const val HEADER = 4 + NONCE_LENGTH

    fun isSealed(blob: ByteArray): Boolean =
        blob.size >= HEADER + TAG_BITS / 8 && MAGIC.indices.all { blob[it] == MAGIC[it] }

    fun seal(key: SecretKey, data: ByteArray, context: ByteArray): ByteArray {
        val nonce = randomBytes(NONCE_LENGTH)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(MAGIC)
        cipher.updateAAD(context)
        val out = ByteArray(HEADER + cipher.getOutputSize(data.size))
        MAGIC.copyInto(out, 0)
        nonce.copyInto(out, MAGIC.size)
        val written = cipher.doFinal(data, 0, data.size, out, HEADER)
        return if (written == out.size - HEADER) out else out.copyOf(HEADER + written)
    }

    fun open(key: SecretKey, blob: ByteArray, context: ByteArray): ByteArray? {
        if (!isSealed(blob)) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, blob, MAGIC.size, NONCE_LENGTH))
            cipher.updateAAD(MAGIC)
            cipher.updateAAD(context)
            cipher.doFinal(blob, HEADER, blob.size - HEADER)
        } catch (e: Exception) {
            null
        }
    }
}
