/* SPDX-License-Identifier: MIT */

package dev.glassworks.immich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * The client against a real Immich, from pr.yml's immich-contract job: a pinned release (server, Postgres and Redis,
 * machine learning off) with an API key holding exactly [ImmichClient.PERMISSIONS], two uploaded JPEGs and an album of
 * them (libs/immich/contract/setup.py). Skipped without IMMICH_URL, so it never runs on a developer's machine by chance.
 */
class ImmichContractTest {
    private val url: String? = System.getenv("IMMICH_URL")

    @Test fun `the client reads a real server with the permissions it documents`() {
        assumeTrue("set by the immich-contract job", url != null)
        val client = ImmichClient(ImmichServer.parse(url!!)!!, System.getenv("IMMICH_API_KEY")!!)
        val version = client.connect()
        assertEquals("the release the job started", System.getenv("IMMICH_VERSION")!!.removePrefix("v"), version.toString())

        val album = client.albums().single { it.id == System.getenv("IMMICH_ALBUM") }
        assertEquals(2, album.assetCount)
        val images = client.albumImages(album.id)
        assertEquals(2, images.size)

        for (id in images) {
            val out = ByteArrayOutputStream()
            val n = client.preview(id, out)
            val bytes = out.toByteArray()
            assertTrue("a preview came back", n > 0)
            // A JPEG or a WebP, as the server's image settings say: never the original's size here (they're small).
            val jpeg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
            val webp = String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP"
            assertTrue("an image", jpeg || webp)
        }
    }
}
