/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import org.bouncycastle.crypto.params.ParametersWithContext
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAParameters
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAPublicKeyParameters
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSASigner
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException

class ShardKeysTest {
    @Test fun `Ed25519 is RFC 8032's`() {
        // RFC 8032 section 7.1, TEST 2.
        val pub = unhex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c")
        val sig = unhex(
            "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
                "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
        )
        assertTrue(verifyEd25519(pub, byteArrayOf(0x72), sig))
        assertFalse(verifyEd25519(pub, byteArrayOf(0x73), sig))
    }

    @Test fun `SLH-DSA-SHA2-128s is FIPS 205's`() {
        // A NIST ACVP case (pure, external interface). It has a context, which packages never use: verifying it shows
        // Bouncy Castle builds FIPS 205's pure message (0, the context's length, the context, the message), the
        // encoding a package's empty context goes through too.
        val v = JSONObject(javaClass.getResource("slh-dsa-sha2-128s-acvp.json")!!.readText())
        val pub = SLHDSAPublicKeyParameters(SLHDSAParameters.sha2_128s, unhex(v.getString("pk")))
        val message = unhex(v.getString("message"))
        val sig = unhex(v.getString("signature"))
        fun verifies(m: ByteArray, s: ByteArray) = SLHDSASigner().run {
            init(false, ParametersWithContext(pub, unhex(v.getString("context"))))
            verifySignature(m, s)
        }
        assertEquals(ShardKey.SLH_SIG, sig.size)
        assertTrue(verifies(message, sig))
        assertFalse(verifies(message + 0, sig))
        assertFalse(verifies(message, sig.copyOf().also { it[100] = (it[100] + 1).toByte() }))
        // Without the context it's another message, so an empty-context verifier refuses it.
        assertFalse(verifySlhDsa(unhex(v.getString("pk")), message, sig))
    }

    @Test fun `a key pair signs and verifies, and both halves must hold`() {
        val key = Packages.key
        val message = "file 1 00 a\n".toByteArray()
        val (ed, pq) = key.sign(message)
        assertEquals(ShardKey.ED25519_SIG, ed.size)
        assertEquals(ShardKey.SLH_SIG, pq.size)
        assertTrue(key.publicKey.verify(message, ed, pq))
        val other = Packages.otherKey.sign(message)
        assertFalse(key.publicKey.verify(message, other.first, pq))
        assertFalse(key.publicKey.verify(message, ed, other.second))
        assertFalse(key.publicKey.verify(message + 1, ed, pq))
        assertFalse(key.publicKey.verify(message, ed.copyOf(63), pq))
        // Deterministic: the same message signs the same.
        val again = key.sign(message)
        assertTrue(ed.contentEquals(again.first) && pq.contentEquals(again.second))
    }

    @Test fun `the public pair reads and writes as a keyring line, and has a fingerprint`() {
        val k = Packages.key.publicKey
        assertEquals(k, ShardKey.parse(k.toString()))
        assertTrue(Regex("^[0-9a-f]{64} [0-9a-f]{64}$").matches(k.toString()))
        assertTrue(Regex("^([0-9a-f]{4} ){7}[0-9a-f]{4}$").matches(k.fingerprint))
        assertNull(ShardKey.parse(k.toString().uppercase()))
        assertNull(ShardKey.parse(k.toString() + " "))
    }

    @Test fun `the key file round-trips, is owner-only, and is never overwritten`() {
        val dir = Packages.tempDir()
        val file = File(dir, "keys/shard-signing.key")
        val key = Packages.key
        key.write(file)
        val back = ShardSigningKey.read(file)
        assertEquals(key.publicKey, back.publicKey)
        val message = "x".toByteArray()
        assertTrue(back.sign(message).first.contentEquals(key.sign(message).first))
        assertTrue(file.readText().startsWith("GLASSWORKS-SHARD-KEY 1\ned25519 "))
        if (File.separatorChar == '/') {
            val mode = java.nio.file.Files.getPosixFilePermissions(file.toPath())
            assertEquals(setOf(java.nio.file.attribute.PosixFilePermission.OWNER_READ, java.nio.file.attribute.PosixFilePermission.OWNER_WRITE), mode)
        }
        try {
            Packages.otherKey.write(file)
            fail("overwrote a key")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("never replaced"))
        }
        assertEquals(key.publicKey, ShardSigningKey.read(file).publicKey)
        assertFalse(key.toString().contains(file.readText().lines()[1].removePrefix("ed25519 ")))
    }

    @Test fun `a file that isn't a key is refused`() {
        for (text in listOf("", "GLASSWORKS-SHARD-KEY 2\n", "-----BEGIN PRIVATE KEY-----\n")) {
            try {
                ShardSigningKey.decode(text)
                fail("accepted: $text")
            } catch (_: IllegalArgumentException) {
            }
        }
    }
}
