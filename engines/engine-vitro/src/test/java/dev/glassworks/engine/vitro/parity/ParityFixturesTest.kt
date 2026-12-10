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
    }
}
