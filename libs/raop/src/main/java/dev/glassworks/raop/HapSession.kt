package dev.glassworks.raop

import org.bouncycastle.crypto.Digest
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** HKDF (RFC 5869), extract then expand, as HomeKit derives its keys. */
internal object Hkdf {
    /** [length] bytes of key from [ikm], with [salt] and [info], over [digest] (SHA-512 unless given). */
    fun derive(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int, digest: Digest = SHA512Digest()): ByteArray {
        val gen = HKDFBytesGenerator(digest)
        gen.init(HKDFParameters(ikm, salt, info))
        return ByteArray(length).also { gen.generateBytes(it, 0, length) }
    }
}

/**
 * The two keys of an encrypted RTSP channel, from the receiver's side.
 *
 * @property decryptKey what the sender encrypts with (`Control-Write-Encryption-Key`): the receiver decrypts with it.
 * @property encryptKey what the receiver encrypts with (`Control-Read-Encryption-Key`).
 */
internal class HapKeys(val decryptKey: ByteArray, val encryptKey: ByteArray) {
    companion object {
        /** The RTSP channel's keys from a pairing's shared secret (the SRP session key, for a transient pairing). */
        fun control(sharedSecret: ByteArray): HapKeys {
            val salt = "Control-Salt".toByteArray(Charsets.US_ASCII)
            return HapKeys(
                decryptKey = Hkdf.derive(sharedSecret, salt, "Control-Write-Encryption-Key".toByteArray(Charsets.US_ASCII), 32),
                encryptKey = Hkdf.derive(sharedSecret, salt, "Control-Read-Encryption-Key".toByteArray(Charsets.US_ASCII), 32),
            )
        }
    }
}

/**
 * One direction of HomeKit's encrypted framing: each frame is a 2-byte little-endian length (at most [MAX_FRAME]),
 * then that many bytes of ChaCha20-Poly1305 ciphertext and a 16-byte tag. The length is the additional data. The
 * 12-byte nonce is four zero bytes and a 64-bit little-endian counter that starts at 0 and counts frames.
 */
internal class HapFrameCipher(key: ByteArray) {
    init { require(key.size == 32) { "ChaCha20-Poly1305 takes a 32-byte key" } }

    private val key = KeyParameter(key)
    private val aead = ChaCha20Poly1305()
    private var counter = 0L

    /** The next frame for [len] bytes of [plain] from [off], length prefix included. */
    fun seal(plain: ByteArray, off: Int = 0, len: Int = plain.size): ByteArray {
        require(len in 0..MAX_FRAME) { "frame too long: $len" }
        val aad = byteArrayOf(len.toByte(), (len shr 8).toByte())
        aead.init(true, AEADParameters(key, TAG * 8, nextNonce(), aad))
        val out = ByteArray(2 + len + TAG)
        aad.copyInto(out)
        val n = aead.processBytes(plain, off, len, out, 2)
        aead.doFinal(out, 2 + n)
        return out
    }

    /** Opens one frame: [length] is its prefix as read, [sealed] the ciphertext and tag. Throws [IOException] if forged. */
    fun open(length: Int, sealed: ByteArray): ByteArray {
        require(length in 0..MAX_FRAME && sealed.size == length + TAG) { "bad frame" }
        val aad = byteArrayOf(length.toByte(), (length shr 8).toByte())
        aead.init(false, AEADParameters(key, TAG * 8, nextNonce(), aad))
        val out = ByteArray(length)
        try {
            val n = aead.processBytes(sealed, 0, sealed.size, out, 0)
            aead.doFinal(out, n)
        } catch (e: InvalidCipherTextException) {
            throw IOException("frame failed authentication", e)
        }
        return out
    }

    private fun nextNonce(): ByteArray {
        val c = counter++
        return ByteArray(12).also { n -> for (i in 0 until 8) n[4 + i] = (c ushr (8 * i)).toByte() }
    }

    companion object {
        /** The longest plaintext in one frame. */
        const val MAX_FRAME = 1024
        /** The Poly1305 tag's length. */
        const val TAG = 16
    }
}

/** Reads the plaintext of an encrypted channel from [source]: frames in, bytes out. A forged frame throws. */
internal class HapInputStream(private val source: InputStream, key: ByteArray) : InputStream() {
    private val cipher = HapFrameCipher(key)
    private var buf = ByteArray(0)
    private var pos = 0

    override fun read(): Int {
        if (!fill()) return -1
        return buf[pos++].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val n = minOf(len, buf.size - pos)
        buf.copyInto(b, off, pos, pos + n)
        pos += n
        return n
    }

    override fun available(): Int = buf.size - pos

    override fun close() = source.close()

    /** Makes sure there's plaintext to hand out; false at the end of the stream, between frames. */
    private fun fill(): Boolean {
        while (pos >= buf.size) {
            val lo = source.read()
            if (lo < 0) return false
            val hi = source.read()
            if (hi < 0) throw EOFException("frame cut off")
            val length = lo or (hi shl 8)
            if (length > HapFrameCipher.MAX_FRAME) throw IOException("frame too long: $length")
            val sealed = ByteArray(length + HapFrameCipher.TAG)
            var o = 0
            while (o < sealed.size) {
                val n = source.read(sealed, o, sealed.size - o)
                if (n < 0) throw EOFException("frame cut off")
                o += n
            }
            buf = cipher.open(length, sealed)
            pos = 0
        }
        return true
    }
}

/**
 * Writes to an encrypted channel: it holds what's written and, on [flush], sends it to [sink] as frames of at
 * most [HapFrameCipher.MAX_FRAME] bytes, then flushes [sink].
 */
internal class HapOutputStream(private val sink: OutputStream, key: ByteArray) : OutputStream() {
    private val cipher = HapFrameCipher(key)
    private val pending = ByteArrayOutputStream()

    override fun write(b: Int) = pending.write(b)

    override fun write(b: ByteArray, off: Int, len: Int) = pending.write(b, off, len)

    override fun flush() {
        val data = pending.toByteArray()
        pending.reset()
        var o = 0
        while (o < data.size) {
            val n = minOf(HapFrameCipher.MAX_FRAME, data.size - o)
            sink.write(cipher.seal(data, o, n))
            o += n
        }
        sink.flush()
    }

    override fun close() {
        try { flush() } finally { sink.close() }
    }
}
