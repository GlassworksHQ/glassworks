package dev.glassworks.raop

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigInteger
import java.security.SecureRandom
import java.util.Properties

/**
 * The pieces of HomeKit transient pairing, each against vectors someone else computed: SRP-6a against RFC 5054's own
 * test vectors and against srptools (pyatv's SRP), HKDF against RFC 5869 and pyatv, ChaCha20-Poly1305 against RFC
 * 8439, and the frame cipher against pyatv's HAP session. `src/test/resources/hap/make-hap-vectors.py` makes
 * `hap-vectors.properties`. Then [TransientPairing]'s M1 to M4, with a client written from RFC 5054.
 */
class HapPairingTest {
    private val vectors = Properties().apply { load(HapPairingTest::class.java.classLoader!!.getResourceAsStream("hap/hap-vectors.properties")!!) }
    private fun v(key: String) = hex(vectors.getProperty(key) ?: error("no vector $key"))
    private fun n(key: String) = BigInteger(1, v(key))

    @Test fun tlv8SplitsAndJoinsLongValues() {
        val long = ByteArray(600) { it.toByte() }
        val b = Tlv8.encode(Tlv8.STATE to byteArrayOf(1), Tlv8.PUBLIC_KEY to long, Tlv8.PROOF to ByteArray(0))
        // 600 bytes take three items (255 + 255 + 90); the empty proof is one item of length 0.
        assertEquals(3 + (2 + 255) + (2 + 255) + (2 + 90) + 2, b.size)
        assertEquals(255, b[4].toInt() and 0xFF)
        val back = Tlv8.decode(b)
        assertEquals(listOf(Tlv8.STATE, Tlv8.PUBLIC_KEY, Tlv8.PROOF), back.keys.toList())
        assertArrayEquals(long, back[Tlv8.PUBLIC_KEY])
        assertArrayEquals(ByteArray(0), back[Tlv8.PROOF])
    }

    @Test fun tlv8SkipsSeparatorsAndRefusesBrokenInput() {
        assertArrayEquals(byteArrayOf(9), Tlv8.decode(byteArrayOf(0x06, 1, 9, 0xFF.toByte(), 0))[Tlv8.STATE])
        for (bad in listOf(byteArrayOf(0x06), byteArrayOf(0x06, 2, 1), byteArrayOf(0x06, 1, 1, 0x07, 1, 1, 0x06, 1, 2))) {
            try { Tlv8.decode(bad); fail("decoded ${bad.toList()}") } catch (_: IOException) {}
        }
    }

    @Test fun srpMatchesRfc5054sTestVectors() {
        val g = SrpGroup.RFC5054_1024_SHA1
        assertEquals(BigInteger("7556AA045AEF2CDD07ABAF0F665C3E818913186F", 16), g.k)
        val server = SrpServer(g, "alice", "password123", hex("BEB25379D1A8581EB5A727673A2441EE"), BigInteger(RFC_B, 16))
        assertEquals(BigInteger(RFC_V, 16), server.verifier)
        assertEquals(BigInteger(RFC_BIG_B, 16), server.serverPublic)
        val a = BigInteger(RFC_BIG_A, 16)
        assertEquals(BigInteger("CE38B9593487DA98554ED47D70A7AE5F462EF019", 16), server.scrambler(a))
        assertEquals(BigInteger(RFC_PREMASTER, 16), server.premasterSecret(a))
        // And the client side of the test below, from RFC 5054's own a.
        assertEquals(a, SrpClient(g, "alice", "password123", BigInteger(RFC_A, 16)).public)
    }

    @Test fun srpMatchesSrptoolsInHomeKitsGroup() {
        for (name in listOf("srp1", "srp2")) {
            val server = SrpServer(SrpGroup.RFC5054_3072_SHA512, "Pair-Setup", "3939", v("$name.salt"), n("$name.b"))
            assertEquals(name, n("$name.B"), server.serverPublic)
            assertEquals(384, server.publicKey.size)
            assertArrayEquals(name, v("$name.M2"), server.verifyClient(v("$name.A"), v("$name.M1")))
            assertArrayEquals(name, v("$name.K"), server.sessionKey)
            val client = SrpClient(SrpGroup.RFC5054_3072_SHA512, "Pair-Setup", "3939", n("$name.a"))
            assertEquals(name, n("$name.A"), client.public)
            val (m1, k) = client.respond(v("$name.salt"), server.publicKey)
            assertArrayEquals(name, v("$name.M1"), m1)
            assertArrayEquals(name, v("$name.K"), k)
        }
    }

    @Test fun srpRefusesAWrongProofAndUnsafePublicValues() {
        val g = SrpGroup.RFC5054_3072_SHA512
        fun server() = SrpServer(g, "Pair-Setup", "3939", v("srp1.salt"), n("srp1.b"))
        val wrong = v("srp1.M1").also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertNull(server().verifyClient(v("srp1.A"), wrong))
        assertNull(server().verifyClient(ByteArray(1), v("srp1.M1"))) // A = 0
        assertNull(server().verifyClient(g.pad(g.n), v("srp1.M1"))) // A = N
        assertNull(server().verifyClient(ByteArray(0), v("srp1.M1")))
        assertNull(server().verifyClient(ByteArray(385) { 1 }, v("srp1.M1"))) // wider than N
        assertTrue(g.n.isProbablePrime(32))
    }

    @Test fun hkdfMatchesRfc5869AndPyatv() {
        val okm = Hkdf.derive(
            hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"), hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"),
            42, SHA256Digest(),
        )
        assertArrayEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"), okm)
        val keys = HapKeys.control(v("srp1.K"))
        assertArrayEquals(v("control.write"), keys.decryptKey)
        assertArrayEquals(v("control.read"), keys.encryptKey)
    }

    @Test fun chaCha20Poly1305MatchesRfc8439() {
        // The construction the frame cipher uses, with RFC 8439's section 2.8.2 inputs.
        val plain = ("Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, " +
            "sunscreen would be it.").toByteArray()
        val aead = ChaCha20Poly1305()
        aead.init(true, AEADParameters(KeyParameter(hex("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")), 128,
            hex("070000004041424344454647"), hex("50515253c0c1c2c3c4c5c6c7")))
        val out = ByteArray(plain.size + 16)
        aead.doFinal(out, aead.processBytes(plain, 0, plain.size, out, 0))
        assertArrayEquals(hex(RFC8439_CIPHERTEXT + "1ae10b594f09e26a7e902ecbd0600691"), out)
    }

    @Test fun framesMatchPyatvsHapSession() {
        val key = v("frames.key")
        val out = ByteArrayOutputStream()
        HapOutputStream(out, key).apply {
            for (i in 0..1) { write(v("frames.plain$i")); flush() }
        }
        assertArrayEquals(v("frames.sealed0") + v("frames.sealed1"), out.toByteArray())
        // Two frames for 1500 bytes: 1024, then 476.
        assertEquals(2 + 31 + 16 + 2 + 1024 + 16 + 2 + 476 + 16, out.size())

        val back = HapInputStream(ByteArrayInputStream(out.toByteArray()), key).readBytes()
        assertArrayEquals(v("frames.plain0") + v("frames.plain1"), back)
    }

    @Test fun aForgedOrBrokenFrameIsRefused() {
        val key = v("frames.key")
        val sealed = v("frames.sealed0")
        for (bad in listOf(
            sealed.copyOf().also { it[5] = (it[5].toInt() xor 1).toByte() }, // ciphertext
            sealed.copyOf().also { it[0] = (it[0] - 1).toByte() }, // the length, which is the additional data
            sealed.copyOf(sealed.size - 1), // cut short
            byteArrayOf(0x01, 0x04) + ByteArray(1025 + 16), // longer than a frame may be
            v("frames.sealed1"), // the right key, but the first frame's nonce
        )) {
            try {
                HapInputStream(ByteArrayInputStream(bad), key).readBytes()
                fail("read a broken frame")
            } catch (_: IOException) {}
        }
        // Nonces count per direction: the second frame opens only after the first.
        assertArrayEquals(v("frames.plain0"), HapInputStream(ByteArrayInputStream(sealed), key).readBytes())
    }

    @Test fun transientPairingRunsM1ToM4() {
        val pairing = TransientPairing(SecureRandom())
        val m2 = Tlv8.decode(pairing.handle(m1()))
        assertArrayEquals(byteArrayOf(2), m2[Tlv8.STATE])
        assertEquals(16, m2.getValue(Tlv8.SALT).size)
        assertEquals(384, m2.getValue(Tlv8.PUBLIC_KEY).size)

        val client = SrpClient(SrpGroup.RFC5054_3072_SHA512, "Pair-Setup", "3939", BigInteger(1, ByteArray(32).also { SecureRandom().nextBytes(it) }))
        val (proof, key) = client.respond(m2.getValue(Tlv8.SALT), m2.getValue(Tlv8.PUBLIC_KEY))
        assertNull(pairing.keys)
        val m4 = Tlv8.decode(pairing.handle(Tlv8.encode(Tlv8.STATE to byteArrayOf(3), Tlv8.PUBLIC_KEY to client.publicBytes, Tlv8.PROOF to proof)))
        assertArrayEquals(byteArrayOf(4), m4[Tlv8.STATE])
        assertNull(m4[Tlv8.ERROR])
        assertArrayEquals(client.serverProof(proof, key), m4[Tlv8.PROOF])
        val keys = pairing.keys
        assertNotNull(keys)
        keys!!
        assertArrayEquals(HapKeys.control(key).decryptKey, keys.decryptKey)
        assertArrayEquals(HapKeys.control(key).encryptKey, keys.encryptKey)
    }

    @Test fun theWrongPinGetsAnAuthenticationErrorAndOneTry() {
        val pairing = TransientPairing(SecureRandom())
        val m2 = Tlv8.decode(pairing.handle(m1()))
        val client = SrpClient(SrpGroup.RFC5054_3072_SHA512, "Pair-Setup", "1234", BigInteger.valueOf(123456789))
        val (proof, _) = client.respond(m2.getValue(Tlv8.SALT), m2.getValue(Tlv8.PUBLIC_KEY))
        val m3 = Tlv8.encode(Tlv8.STATE to byteArrayOf(3), Tlv8.PUBLIC_KEY to client.publicBytes, Tlv8.PROOF to proof)
        val m4 = Tlv8.decode(pairing.handle(m3))
        assertArrayEquals(byteArrayOf(4), m4[Tlv8.STATE])
        assertArrayEquals(byteArrayOf(Tlv8.ERROR_AUTHENTICATION.toByte()), m4[Tlv8.ERROR])
        assertNull(pairing.keys)
        // Trying M3 again without a new M1 gets nowhere.
        assertArrayEquals(byteArrayOf(Tlv8.ERROR_UNKNOWN.toByte()), Tlv8.decode(pairing.handle(m3))[Tlv8.ERROR])
    }

    @Test fun onlyTransientPairSetupIsTaken() {
        val pairing = TransientPairing(SecureRandom())
        // Full pairing (no transient flag), M3 before M1, and a state that doesn't exist.
        val full = Tlv8.decode(pairing.handle(Tlv8.encode(Tlv8.METHOD to byteArrayOf(0), Tlv8.STATE to byteArrayOf(1))))
        assertArrayEquals(byteArrayOf(Tlv8.ERROR_UNAVAILABLE.toByte()), full[Tlv8.ERROR])
        assertArrayEquals(byteArrayOf(Tlv8.ERROR_UNKNOWN.toByte()), Tlv8.decode(pairing.handle(Tlv8.encode(Tlv8.STATE to byteArrayOf(3))))[Tlv8.ERROR])
        assertArrayEquals(byteArrayOf(2), Tlv8.decode(pairing.handle(Tlv8.encode(Tlv8.STATE to byteArrayOf(5))))[Tlv8.STATE])
        try { pairing.handle(byteArrayOf(0x06)); fail() } catch (_: IOException) {}
        assertNull(pairing.keys)
    }

    private fun m1() = Tlv8.encode(Tlv8.METHOD to byteArrayOf(0), Tlv8.STATE to byteArrayOf(1), Tlv8.FLAGS to byteArrayOf(Tlv8.FLAG_TRANSIENT.toByte()))

    companion object {
        fun hex(s: String): ByteArray = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        // RFC 5054, appendix B.
        const val RFC_V = "7E273DE8696FFC4F4E337D05B4B375BEB0DDE1569E8FA00A9886D8129BADA1F1822223CA1A605B530E379BA4729FDC59" +
            "F105B4787E5186F5C671085A1447B52A48CF1970B4FB6F8400BBF4CEBFBB168152E08AB5EA53D15C1AFF87B2B9DA6E04E058AD51" +
            "CC72BFC9033B564E26480D78E955A5E29E7AB245DB2BE315E2099AFB"
        const val RFC_A = "60975527035CF2AD1989806F0407210BC81EDC04E2762A56AFD529DDDA2D4393"
        const val RFC_B = "E487CB59D31AC550471E81F00F6928E01DDA08E974A004F49E61F5D105284D20"
        const val RFC_BIG_A = "61D5E490F6F1B79547B0704C436F523DD0E560F0C64115BB72557EC44352E8903211C04692272D8B2D1A5358A2CF1B6E" +
            "0BFCF99F921530EC8E39356179EAE45E42BA92AEACED825171E1E8B9AF6D9C03E1327F44BE087EF06530E69F66615261EEF54073" +
            "CA11CF5858F0EDFDFE15EFEAB349EF5D76988A3672FAC47B0769447B"
        const val RFC_BIG_B = "BD0C61512C692C0CB6D041FA01BB152D4916A1E77AF46AE105393011BAF38964DC46A0670DD125B95A981652236F99D9" +
            "B681CBF87837EC996C6DA04453728610D0C6DDB58B318885D7D82C7F8DEB75CE7BD4FBAA37089E6F9C6059F388838E7A00030B33" +
            "1EB76840910440B1B27AAEAEEB4012B7D7665238A8E3FB004B117B58"
        const val RFC_PREMASTER = "B0DC82BABCF30674AE450C0287745E7990A3381F63B387AAF271A10D233861E359B48220F7C4693C9AE12B0A6F67809F" +
            "0876E2D013800D6C41BB59B6D5979B5C00A172B4A2A5903A0BDCAF8A709585EB2AFAFA8F3499B200210DCC1F10EB33943CD67FC8" +
            "8A2F39A4BE5BEC4EC0A3212DC346D7E474B29EDE8A469FFECA686E5A"

        // RFC 8439, section 2.8.2.
        const val RFC8439_CIPHERTEXT = "d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d63dbea45e8ca9671282fafb69da92728b" +
            "1a71de0a9e060b2905d6a5b67ecd3b3692ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc3ff4def08e" +
            "4b7a9de576d26586cec64b6116"
    }
}

/**
 * The client half of SRP-6a, written from RFC 5054 with HomeKit's conventions (see [SrpServer]), to drive the
 * receiver in tests. The srptools vectors check it.
 */
internal class SrpClient(private val group: SrpGroup, private val username: String, private val password: String, private val secret: BigInteger) {
    val public: BigInteger = group.g.modPow(secret, group.n)
    val publicBytes: ByteArray get() = SrpGroup.bytes(public)

    /** The client's proof M1 and the session key K, for the server's [salt] and public value [serverPublic]. */
    fun respond(salt: ByteArray, serverPublic: ByteArray): Pair<ByteArray, ByteArray> {
        val b = BigInteger(1, serverPublic)
        val x = BigInteger(1, group.digest(salt, group.digest("$username:$password".toByteArray())))
        val u = BigInteger(1, group.digest(group.pad(public), group.pad(b)))
        val base = b.subtract(group.k.multiply(group.g.modPow(x, group.n))).mod(group.n)
        val s = base.modPow(secret.add(u.multiply(x)), group.n)
        val k = group.digest(SrpGroup.bytes(s))
        val hi = SrpGroup.bytes(BigInteger(1, group.digest(username.toByteArray())))
        val m1 = group.digest(group.hnXorHg, hi, salt, publicBytes, SrpGroup.bytes(b), k)
        return m1 to k
    }

    /** The proof the server should answer [m1] with: M2 = H(A | M1 | K). */
    fun serverProof(m1: ByteArray, k: ByteArray): ByteArray = group.digest(publicBytes, m1, k)
}
