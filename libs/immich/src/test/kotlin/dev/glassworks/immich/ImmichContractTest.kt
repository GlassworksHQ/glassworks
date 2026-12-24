/* SPDX-License-Identifier: MIT */

package dev.glassworks.immich

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * The client against a real Immich, from pr.yml's immich-contract job: a pinned release (server, Postgres and Redis,
 * machine learning off) with an API key holding exactly [ImmichClient.PERMISSIONS], two uploaded JPEGs, a video and an
 * album of them (libs/immich/contract/setup.py). Skipped without IMMICH_URL, so it never runs on a developer's machine by chance.
 */
class ImmichContractTest {
    private val url: String? = System.getenv("IMMICH_URL")

    @Test fun `the client reads a real server with the permissions it documents`() {
        assumeTrue("set by the immich-contract job", url != null)
        val client = ImmichClient(ImmichServer.parse(url!!)!!, System.getenv("IMMICH_API_KEY")!!)
        val version = client.connect()
        assertEquals("the release the job started", System.getenv("IMMICH_VERSION")!!.removePrefix("v"), version.toString())

        val album = client.albums().single { it.id == System.getenv("IMMICH_ALBUM") }
        assertEquals(3, album.assetCount)
        val images = client.albumImages(album.id)
        assertEquals(2, images.size)

        val assets = client.albumAssets(album.id)
        assertEquals("the photos and the video", 3, assets.size)
        val video = assets.single { it.video }.id
        assertEquals("the photos are the same ones", images.toSet(), assets.filter { !it.video }.map { it.id }.toSet())

        // A video has a still as its preview, and plays from any byte with the same permissions.
        for (id in images + video) {
            val out = ByteArrayOutputStream()
            val n = client.preview(id, out)
            val bytes = out.toByteArray()
            assertTrue("a preview came back", n > 0)
            // A JPEG or a WebP, as the server's image settings say: never the original's size here (they're small).
            val jpeg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
            val webp = String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP"
            assertTrue("an image", jpeg || webp)
        }
        val whole = client.video(video).use { v -> v.body.readBytes().also { assertEquals("its size", it.size.toLong(), v.length) } }
        assertEquals("an MP4", "ftyp", String(whole, 4, 4, Charsets.US_ASCII))
        client.video(video, from = 100).use { v ->
            assertEquals("the whole size, from anywhere", whole.size.toLong(), v.length)
            assertArrayEquals(whole.copyOfRange(100, whole.size), v.body.readBytes())
        }
    }
}
