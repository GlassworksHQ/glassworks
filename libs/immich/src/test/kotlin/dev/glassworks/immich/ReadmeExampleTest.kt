/* SPDX-License-Identifier: MIT */

package dev.glassworks.immich

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

/** The README's example, compiled and run against recorded answers. Keep it in sync with README.md (readmeSnippets). */
class ReadmeExampleTest {
    private val cacheDir: File = Files.createTempDirectory("immich-readme").toFile()
    private val preview = ByteArray(1234) { it.toByte() }

    private fun fixture(name: String) = javaClass.getResourceAsStream("/dev/glassworks/immich/$name")!!.readBytes()

    /** The example's client, on recorded answers instead of the network: a member wins over the constructor. */
    @Suppress("FunctionName")
    private fun ImmichClient(server: ImmichServer, apiKey: String) = dev.glassworks.immich.ImmichClient(server, apiKey) { r ->
        val path = r.url.removePrefix(server.api).substringBefore('?')
        val body = when {
            path == "/server/version" -> fixture("server-version-3.4.2.json")
            path == "/albums" -> fixture("albums.json")
            path == "/search/metadata" -> fixture(if ("\"page\":1" in String(r.body!!)) "search-page-1.json" else "search-page-2.json")
            path.endsWith("/thumbnail") || path.endsWith("/video/playback") -> preview
            else -> return@ImmichClient ImmichHttp.Response(404, emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
        ImmichHttp.Response(200, emptyMap(), ByteArrayInputStream(body))
    }

    fun example(apiKey: String): String {
        val server = ImmichServer.parse("https://photos.example.com") ?: error("not an address this client uses")
        val immich = ImmichClient(server, apiKey)

        val version = immich.connect()                 // "2.1.0"; refuses Immich older than 2.0.0, then checks the key
        val albums = immich.albums()                   // id, name, asset count, cover asset
        val ids = immich.albumImages(albums[0].id)     // images only, videos left out
        File(cacheDir, "next.jpg").outputStream().use { immich.preview(ids[0], it) }   // at most 20 MiB
        return "$version ${albums[0].name} ${ids.size}"
    }

    @Test fun `the video example reads from its start`() {
        val immich = ImmichClient(ImmichServer.parse("https://photos.example.com")!!, "k3y-abc")
        val id = immich.albumAssets("9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f").first { it.video }.id
        val buffer = ByteArray(64)
        immich.video(id).use { video -> video.body.read(buffer) }   // video.length is the whole size, or -1
        assertArrayEquals(preview.copyOf(64), buffer)
    }

    @Test fun `the example connects, lists, pages and copies a preview`() {
        assertEquals("3.4.2 Trips 2", example("k3y-abc"))
        assertArrayEquals(preview, File(cacheDir, "next.jpg").readBytes())
    }
}
