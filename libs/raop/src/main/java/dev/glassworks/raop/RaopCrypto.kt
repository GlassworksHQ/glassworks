package dev.glassworks.raop

import java.math.BigInteger
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AirPlay 1's two uses of RSA, and its audio encryption.
 *
 * Senders check that a receiver holds the RSA key Apple put in the AirPort Express: they send a random
 * `Apple-Challenge`, and the receiver signs it with that key (PKCS#1 v1.5 type 1 padding, no digest). They
 * also wrap the session's AES key with its public half (OAEP, SHA-1). The private key has been public since
 * 2011 (James Laird's ShairPort) and every open AirPlay 1 receiver carries it; this is the copy in
 * shairport-sync's `common.c`.
 *
 * Plain [BigInteger] RSA, so Android's and the JVM's providers can't disagree about padding modes.
 */
internal object RaopCrypto {
    private const val AIRPORT_KEY =
        "MIIEpQIBAAKCAQEA59dE8qLieItsH1WgjrcFRKj6eUWqi+bGLOX1HL3U3GhC/j0Qg90u3sG/1CUt" +
            "wC5vOYvfDmFI6oSFXi5ELabWJmT2dKHzBJKa3k9ok+8t9ucRqMd6DZHJ2YCCLlDRKSKv6kDqnw4U" +
            "wPdpOMXziC/AMj3Z/lUVX1G7WSHCAWKf1zNS1eLvqr+boEjXuBOitnZ/bDzPHrTOZz0Dew0uowxf" +
            "/+sG+NCK3eQJVxqcaJ/vEHKIVd2M+5qL71yJQ+87X6oV3eaYvt3zWZYD6z5vYTcrtij2VZ9Zmni/" +
            "UAaHqn9JdsBWLUEpVviYnhimNVvYFZeCXg/IdTQ+x4IRdiXNv5hEewIDAQABAoIBAQDl8Axy9XfW" +
            "BLmkzkEiqoSwF0PsmVrPzH9KsnwLGH+QZlvjWd8SWYGN7u1507HvhF5N3drJoVU3O14nDY4TFQAa" +
            "LlJ9VM35AApXaLyY1ERrN7u9ALKd2LUwYhM7Km539O4yUFYikE2nIPscEsA5ltpxOgUGCY7b7ez5" +
            "NtD6nL1ZKauw7aNXmVAvmJTcuPxWmoktF3gDJKK2wxZuNGcJE0uFQEG4Z3BrWP7yoNuSK3dii2jm" +
            "lpPHr0O/KnPQtzI3eguhe0TwUem/eYSdyzMyVx/YpwkzwtYL3sR5k0o9rKQLtvLzfAqdBxBurciz" +
            "aaA/L0HIgAmOit1GJA2saMxTVPNhAoGBAPfgv1oeZxgxmotiCcMXFEQEWflzhWYTsXrhUIuz5jFu" +
            "a39GLS99ZEErhLdrwj8rDDViRVJ5skOp9zFvlYAHs0xh92ji1E7V/ysnKBfsMrPkk5KSKPrnjndM" +
            "oPdevWnVkgJ5jxFuNgxkOLMuG9i53B4yMvDTCRiIPMQ++N2iLDaRAoGBAO9v//mU8eVkQaoANf0Z" +
            "oMjW8CN4xwWA2cSEIHkd9AfFkftuv8oyLDCG3ZAf0vrhrrtkrfa7ef+AUb69DNggq4mHQAYBp7L+" +
            "k5DKzJrKuO0r+R0YbY9pZD1+/g9dVt91d6LQNepUE/yY2PP5CNoFmjedpLHMOPFdVgqDzDFxU8hL" +
            "AoGBANDrr7xAJbqBjHVwIzQ4To9pb4BNeqDndk5Qe7fT3+/H1njGaC0/rXE0Qb7q5ySgnsCb3DvA" +
            "cJyRM9SJ7OKlGt0FMSdJD5KG0XPIpAVNwgpXXH5MDJg09KHeh0kXo+QA6viFBi21y340NonnEfdf" +
            "54PX4ZGS/Xac1UK+pLkBB+zRAoGAf0AY3H3qKS2lMEI4bzEFoHeK3G895pDaK3TFBVmD7fV0Zhov" +
            "17fegFPMwOII8MisYm9ZfT2Z0s5Ro3s5rkt+nvLAdfC/PYPKzTLalpGSwomSNYJcB9HNMlmhkGzc" +
            "1JnLYT4iyUyx6pcZBmCd8bD0iwY/FzcgNDaUmbX9+XDvRA0CgYEAkE7pIPlE71qvfJQgoA9em0gI" +
            "LAuE4Pu13aKiJnfft7hIjbK+5kyb3TysZvoyDnb3HOKvInK7vXbKuU4ISgxB2bB3HcYzQMGsz1qJ" +
            "2gG0N5hvJpzwwhbhXqFKA4zaaSrw622wDniAK5MlIE0tIAKKP4yxNGjoD2QYjhBGuhvkWKY="

    /** The key's modulus and private exponent (PKCS#1 `RSAPrivateKey`: version, n, e, d, ...). */
    private val key: Pair<BigInteger, BigInteger> by lazy {
        val der = Base64.decode(AIRPORT_KEY)
        val ints = Der.sequenceOfIntegers(der)
        ints[1] to ints[3]
    }

    val modulusBytes: Int get() = (key.first.bitLength() + 7) / 8

    /**
     * The `Apple-Response` for an `Apple-Challenge`: the challenge, the address the sender reached us on (4 or
     * 16 bytes) and our 6-byte hardware id, zero-padded to 32 bytes, signed. Base64 without `=` padding.
     * Null for a challenge that isn't base64 or is longer than 16 bytes.
     */
    fun challengeResponse(challengeB64: String, localAddress: ByteArray, hardwareId: ByteArray): String? {
        val challenge = Base64.decodeOrNull(challengeB64) ?: return null
        if (challenge.size > 16) return null
        val msg = ByteArray(maxOf(32, challenge.size + localAddress.size + hardwareId.size))
        System.arraycopy(challenge, 0, msg, 0, challenge.size)
        System.arraycopy(localAddress, 0, msg, challenge.size, localAddress.size)
        System.arraycopy(hardwareId, 0, msg, challenge.size + localAddress.size, hardwareId.size)
        return Base64.encode(sign(msg)).trimEnd('=')
    }

    /** PKCS#1 v1.5 type 1 (`00 01 FF.. 00 msg`), raised to the private exponent. */
    fun sign(msg: ByteArray): ByteArray {
        val k = modulusBytes
        require(msg.size <= k - 11) { "message too long" }
        val em = ByteArray(k)
        em[1] = 1
        for (i in 2 until k - msg.size - 1) em[i] = 0xFF.toByte()
        System.arraycopy(msg, 0, em, k - msg.size, msg.size)
        return toBytes(BigInteger(1, em).modPow(key.second, key.first), k)
    }

    /** Unwraps the AES key from `a=rsaaeskey` (RSA-OAEP with SHA-1 and MGF1-SHA-1). Null if it doesn't decode. */
    fun unwrapAesKey(wrapped: ByteArray): ByteArray? {
        val k = modulusBytes
        if (wrapped.size != k) return null
        val c = BigInteger(1, wrapped)
        if (c >= key.first) return null
        val em = toBytes(c.modPow(key.second, key.first), k)
        return oaepDecode(em)
    }

    /** OAEP decoding with an empty label (RFC 8017 7.1.2, steps 3 b-g), SHA-1. */
    internal fun oaepDecode(em: ByteArray): ByteArray? {
        val hLen = 20
        val k = em.size
        if (k < 2 * hLen + 2 || em[0] != 0.toByte()) return null
        val maskedSeed = em.copyOfRange(1, 1 + hLen)
        val maskedDb = em.copyOfRange(1 + hLen, k)
        val seed = xor(maskedSeed, mgf1(maskedDb, hLen))
        val db = xor(maskedDb, mgf1(seed, k - hLen - 1))
        val lHash = MessageDigest.getInstance("SHA-1").digest(ByteArray(0))
        for (i in 0 until hLen) if (db[i] != lHash[i]) return null
        var i = hLen
        while (i < db.size && db[i] == 0.toByte()) i++
        if (i >= db.size || db[i] != 1.toByte()) return null
        return db.copyOfRange(i + 1, db.size)
    }

    /** The public half of [oaepDecode]'s key, for tests that play the sender. */
    internal fun publicKey(): Pair<BigInteger, BigInteger> = key.first to BigInteger.valueOf(65537)

    private fun mgf1(seed: ByteArray, len: Int): ByteArray {
        val out = ByteArray(len)
        var counter = 0
        var o = 0
        val md = MessageDigest.getInstance("SHA-1")
        while (o < len) {
            md.update(seed)
            md.update(byteArrayOf((counter ushr 24).toByte(), (counter ushr 16).toByte(), (counter ushr 8).toByte(), counter.toByte()))
            val h = md.digest()
            val n = minOf(h.size, len - o)
            System.arraycopy(h, 0, out, o, n)
            o += n
            counter++
        }
        return out
    }

    private fun xor(a: ByteArray, b: ByteArray) = ByteArray(a.size) { (a[it].toInt() xor b[it].toInt()).toByte() }

    private fun toBytes(v: BigInteger, len: Int): ByteArray {
        val raw = v.toByteArray()
        return when {
            raw.size == len -> raw
            raw.size > len -> raw.copyOfRange(raw.size - len, raw.size)
            else -> ByteArray(len - raw.size) + raw
        }
    }
}

/**
 * AirPlay 1 audio decryption: each RTP payload is AES-128-CBC with the session's key and IV, restarted for
 * every packet. Only whole 16-byte blocks are encrypted; the tail is sent in the clear.
 */
internal class AudioDecryptor(key: ByteArray, private val iv: ByteArray) {
    private val keySpec = SecretKeySpec(key, "AES")
    private val cipher = Cipher.getInstance("AES/CBC/NoPadding")

    /** Decrypts [len] bytes of [buf] from [off] in place. */
    fun decrypt(buf: ByteArray, off: Int, len: Int) {
        val whole = len and 15.inv()
        if (whole == 0) return
        cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv))
        cipher.doFinal(buf, off, whole, buf, off)
    }
}

/** Just enough DER to read an RSA private key: a SEQUENCE of INTEGERs. */
internal object Der {
    fun sequenceOfIntegers(der: ByteArray): List<BigInteger> {
        var p = 0
        fun length(): Int {
            val first = der[p++].toInt() and 0xFF
            if (first < 0x80) return first
            var len = 0
            repeat(first and 0x7F) { len = (len shl 8) or (der[p++].toInt() and 0xFF) }
            return len
        }
        require(der[p++] == 0x30.toByte()) { "not a SEQUENCE" }
        val end = length() + p
        val out = ArrayList<BigInteger>()
        while (p < end) {
            require(der[p++] == 0x02.toByte()) { "not an INTEGER" }
            val len = length()
            out += BigInteger(der.copyOfRange(p, p + len))
            p += len
        }
        return out
    }
}
