package com.kryptos.android.signal

import com.kryptos.android.core.CachePurge
import com.kryptos.android.core.CipherException
import com.kryptos.android.core.Deflate
import com.kryptos.android.core.FileFormat
import com.kryptos.android.core.FilePointer
import com.kryptos.android.core.LetterStego
import com.kryptos.android.core.SmartTextStego
import com.kryptos.android.core.StegoChain
import com.kryptos.android.core.StegoMode
import com.kryptos.android.core.StegoLanguage
import com.kryptos.android.core.TextStego
import com.kryptos.android.core.WireFormat
import com.kryptos.android.core.sha256Hex
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.state.SignalProtocolStore

object SignalWire {

    class Sealed(val armored: String, val hidden: Boolean) {
        override fun toString(): String = "Sealed(hidden=$hidden, chars=${armored.length})"
    }

    init {
        CachePurge.register { forgetStegoMemo() }
    }

    const val MAX_MESSAGE_BYTES = 1 shl 20

    fun fitsMessage(text: String): Boolean =
        text.length <= MAX_MESSAGE_BYTES && text.toByteArray(Charsets.UTF_8).size <= MAX_MESSAGE_BYTES

    fun pairSecret(store: SignalProtocolStore, myFingerprint: String, peerFingerprint: String): ByteArray {
        val peer = SignalFormat.bytes(peerFingerprint)?.let { runCatching { ECPublicKey(it) }.getOrNull() }
            ?: throw CipherException(CipherException.Kind.INVALID_INPUT)
        val agreement = store.identityKeyPair.privateKey.calculateAgreement(peer)
        return try {
            WireFormat.pairSecret(agreement, myFingerprint, peerFingerprint)
        } finally {
            agreement.fill(0)
        }
    }

    fun encrypt(
        text: String,
        toFingerprint: String,
        myFingerprint: String,
        store: SessionVault,
        stego: StegoLanguage? = null,
        mode: StegoMode = StegoMode.WORDS,
        pad: Boolean = false,
    ): Sealed {
        if (!fitsMessage(text)) throw CipherException(CipherException.Kind.INVALID_INPUT)
        val addr = SignalProtocolAddress(toFingerprint, 1)
        val myAddr = SignalProtocolAddress(myFingerprint, 1)
        val cipher = SessionCipher(store, myAddr, addr)
        val secret = pairSecret(store, myFingerprint, toFingerprint)

        val body = Deflate.body(text)
        PeerSessions.ensure(store, addr, myAddr)
        val ct = cipher.encrypt(body.bytes)
        val serialized = ct.serialize()
        return armor(serialized.size, stego, mode, pad) { padded ->
            WireFormat.seal(serialized, ct.type, body.deflated, padded, secret)
        }
    }

    fun armor(size: Int, stego: StegoLanguage?, mode: StegoMode, pad: Boolean, seal: (padded: Boolean) -> ByteArray): Sealed {
        if (stego != null) {
            val padded = pad && WireFormat.fitsStego(size, true)
            val payload = seal(padded)
            if (payload.size <= TextStego.MAX_PAYLOAD_BYTES) {
                val cover = when (mode) {
                    StegoMode.WORDS -> TextStego.encode(payload, stego)
                    StegoMode.SMART -> SmartTextStego.encode(payload, stego)
                    StegoMode.LETTERS -> LetterStego.encode(payload, stego)
                }
                if (cover != null) return Sealed(cover, true)
            }
        }
        return Sealed(WireFormat.token(seal(pad)), false)
    }

    fun sealFile(pointer: FilePointer, toFingerprint: String, myFingerprint: String, store: SessionVault): ByteArray {
        val addr = SignalProtocolAddress(toFingerprint, 1)
        val myAddr = SignalProtocolAddress(myFingerprint, 1)
        val secret = pairSecret(store, myFingerprint, toFingerprint)
        PeerSessions.ensure(store, addr, myAddr)
        val plain = pointer.encode()
        try {
            val ct = SessionCipher(store, myAddr, addr).encrypt(plain)
            return FileFormat.sealHeader(secret, pointer.id, myFingerprint < toFingerprint, ct.type, ct.serialize())
        } finally {
            plain.fill(0)
        }
    }

    class FileMatch(val opened: FileFormat.Opened, val mine: Boolean)

    fun matchFile(header: ByteArray, peerFingerprint: String, myFingerprint: String, store: SignalProtocolStore): FileMatch? {
        val opened = FileFormat.openHeader(pairSecret(store, myFingerprint, peerFingerprint), header)
        if (opened is FileFormat.Opened.Absent) return null
        val mine = opened is FileFormat.Opened.Found && opened.fromLower == myFingerprint < peerFingerprint
        return FileMatch(opened, mine)
    }

    fun <T> openFile(
        found: FileFormat.Opened.Found,
        fromFingerprint: String,
        myFingerprint: String,
        store: SessionVault,
        accepted: (FilePointer) -> T,
    ): T {
        val addr = SignalProtocolAddress(fromFingerprint, 1)
        val myAddr = SignalProtocolAddress(myFingerprint, 1)
        return PeerSessions.open(store, addr, myAddr, found.type, found.message) { plain ->
            val pointer = try {
                FilePointer.decode(plain)
            } finally {
                plain.fill(0)
            }
            if (!pointer.id.contentEquals(found.id)) throw CipherException(CipherException.Kind.MALFORMED)
            accepted(pointer)
        }
    }

    class Decrypted(val text: String, val payload: ByteArray) {
        override fun toString(): String = "Decrypted(chars=${text.length})"
    }

    fun decrypt(
        armored: String,
        fromFingerprint: String,
        myFingerprint: String,
        store: SessionVault,
        seen: (ByteArray) -> Boolean,
    ): Decrypted {
        val secret = pairSecret(store, myFingerprint, fromFingerprint)
        return WireFormat.firstMessage(probe(armored).candidates, secret) { raw, type, deflate, body ->
            attempt(raw, type, deflate, body, fromFingerprint, myFingerprint, store, seen)
        }
    }

    fun attempt(
        raw: ByteArray,
        type: Int,
        deflate: Boolean,
        body: ByteArray,
        fromFingerprint: String,
        myFingerprint: String,
        store: SessionVault,
        seen: (ByteArray) -> Boolean,
    ): WireFormat.Attempt<Decrypted> {
        if (seen(raw)) return WireFormat.Attempt.Failed(CipherException(CipherException.Kind.DECRYPTION_FAILED))
        var accepted = false
        return try {
            val text = PeerSessions.open(
                store, SignalProtocolAddress(fromFingerprint, 1), SignalProtocolAddress(myFingerprint, 1), type, body,
            ) { plain ->
                accepted = true
                inflate(plain, deflate)
            }
            WireFormat.Attempt.Done(Decrypted(text, raw))
        } catch (e: Exception) {
            if (accepted) WireFormat.Attempt.Fatal(e) else WireFormat.Attempt.Failed(e)
        }
    }

    fun candidates(armored: String): List<ByteArray> = probe(armored).candidates

    fun mightHoldMessage(text: String): Boolean =
        WireFormat.isToken(text) || (text.length in STEGO_WINDOW && probe(text).stego.isNotEmpty())

    fun stegoFrame(text: String): ByteArray? = probe(text).stego.firstOrNull()?.copyOf()

    private val STEGO_WINDOW = 40..64_000

    private class Probe(val stego: List<ByteArray>, val candidates: List<ByteArray>)

    private val memoLock = Any()
    private var memoKey: String? = null
    private var memoProbe: Probe? = null

    private fun forgetStegoMemo() = synchronized(memoLock) {
        memoKey = null
        memoProbe = null
    }

    private fun probe(armored: String): Probe {
        val key = sha256Hex(armored.toByteArray(Charsets.UTF_8))
        synchronized(memoLock) {
            if (key == memoKey) memoProbe?.let { return it }
        }
        val stego = StegoChain.scan(armored).frames
        val probe = Probe(stego, WireFormat.candidates(armored, stego))
        synchronized(memoLock) {
            memoKey = key
            memoProbe = probe
        }
        return probe
    }

    private fun inflate(raw: ByteArray, deflate: Boolean): String =
        Deflate.text(raw, deflate, MAX_MESSAGE_BYTES) ?: throw CipherException(CipherException.Kind.DECRYPTION_FAILED)
}
