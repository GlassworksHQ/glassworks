/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** The host's oversized fixture (#1783) is the fake HA's and the capture's, byte for byte. */
class ParityFixturesTest {
    private val fixtures = File("src/test/parity/fixtures")

    @Test fun anOversizedFixtureIsItsPicturePaddedAsTheFakeHaMakesIt() {
        val big = ParityFixtures.oversized(fixtures, "images/banner.oversized.png")!!
        assertEquals(ParityFixtures.OVERSIZED_BYTES, big.size)
        // fakehome.py's and lib/fixtures.mjs's hash (test_fakehome.py, fixtures.test.mjs).
        assertEquals("731eb2ecca7d38c194bb85a6b1d0ea937e8753a9626d88bf67228d6fa3fd5f03", MessageDigest.getInstance("SHA-256").digest(big).joinToString("") { "%02x".format(it) })
        val png = File(fixtures, "images/banner.png").readBytes()
        assertArrayEquals("its own chunks first", png.copyOfRange(0, png.size - 12), big.copyOfRange(0, png.size - 12))
        assertNull(ParityFixtures.oversized(fixtures, "images/nothing.oversized.png"))
        assertNull(ParityFixtures.oversized(fixtures, "images/banner.png"))
        assertNull(ParityFixtures.oversized(fixtures, "../fixtures/images/../../banner.oversized.png"))

        // Streaming plan writes the exact same bytes without allocating a 13 MiB buffer (#3576).
        val plan = ParityFixtures.oversizedPlan(fixtures, "images/banner.oversized.png")!!
        assertEquals(ParityFixtures.OVERSIZED_BYTES, plan.size)
        val sha = MessageDigest.getInstance("SHA-256")
        var total = 0
        plan.writeTo(object : java.io.OutputStream() {
            override fun write(b: Int) { sha.update(b.toByte()); total++ }
            override fun write(b: ByteArray, off: Int, len: Int) { sha.update(b, off, len); total += len }
        })
        assertEquals(ParityFixtures.OVERSIZED_BYTES, total)
        assertEquals("731eb2ecca7d38c194bb85a6b1d0ea937e8753a9626d88bf67228d6fa3fd5f03", sha.digest().joinToString("") { "%02x".format(it) })
    }

    @Test fun fixtureHttpFlagsOversizedFixturesOnlyWhenServed() {
        val assets = File("src/test/parity/assets")
        FixtureHttp(assets, fixtures = fixtures).use { http ->
            org.junit.Assert.assertFalse(http.servedOversized.get())
            java.net.URL("${http.base}${ParityCase.FIXTURE_PREFIX}images/album.png").openStream().use { it.readBytes() }
            org.junit.Assert.assertFalse("normal fixture does not raise oversized flag", http.servedOversized.get())

            val conn = java.net.URL("${http.base}${ParityCase.FIXTURE_PREFIX}images/album.oversized.png").openConnection() as java.net.HttpURLConnection
            assertEquals(200, conn.responseCode)
            assertEquals(ParityFixtures.OVERSIZED_BYTES.toLong(), conn.contentLengthLong)
            var count = 0
            val buf = ByteArray(64 shl 10)
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    count += n
                }
            }
            assertEquals(ParityFixtures.OVERSIZED_BYTES, count)
            org.junit.Assert.assertTrue("oversized fixture sets servedOversized flag", http.servedOversized.get())
        }
    }
}
