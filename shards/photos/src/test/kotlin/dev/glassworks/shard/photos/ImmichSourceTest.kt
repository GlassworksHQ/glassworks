/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import dev.glassworks.immich.ImmichException
import dev.glassworks.immich.ImmichHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream

/** The Immich source: one list per quarter hour, paced calls, previews only, quiet failures. */
class ImmichSourceTest {
    @get:Rule val temp = TemporaryFolder()

    private val album = "9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f"
    private val a = "6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f60"
    private val b = "8b3e4c1a-5d0f-4e3a-9c99-3d4e5f607182"
    private val v = "7a2d3b0f-4c9e-4d2f-8b88-2c3d4e5f6071"
    private var clock = 1_000_000L
    private val slept = ArrayList<Long>()
    private val asked = ArrayList<String>()
    private val previews = ArrayList<String>()
    private var version = """{"major":3,"minor":4,"patch":2}"""
    private var status = 200

    private fun json(s: String) = ImmichHttp.Response(status, emptyMap(), ByteArrayInputStream(s.toByteArray()))
    private val source = ImmichSource(
        http = { server -> ImmichHttp { r ->
            val path = r.url.removePrefix(server.api)
            asked += "${r.method} ${path.substringBefore('?')}"
            when {
                path == "/server/version" -> json(version)
                path == "/albums" -> json("""[{"id":"$album","albumName":"Trips","assetCount":2,"albumThumbnailAssetId":null}]""")
                path == "/search/metadata" -> json("""{"assets":{"items":[{"id":"$a","type":"IMAGE"},{"id":"$v","type":"VIDEO"},{"id":"$b","type":"IMAGE"}],"nextPage":null}}""")
                path.startsWith("/assets/") -> { previews += path; ImmichHttp.Response(status, emptyMap(), ByteArrayInputStream(path.substringBefore('?').toByteArray())) }
                else -> json("{}")
            }
        } },
        resolve = { emptyList() },
        now = { clock },
        sleep = { slept += it; clock += it },
    )

    private fun photo(position: Int) =
        source.photo("https://photos.example.com", "k3y", album, temp.root, position) { file, _ -> file.readText() }

    @Test fun `connecting gives the version and the albums, and says when the key travels unencrypted`() {
        val s = source.connect("https://photos.example.com", "k3y") as ImmichSource.Status.Connected
        assertEquals("3.4.2", s.version.toString())
        assertEquals(listOf("Trips"), s.albums.map { it.name })
        val plain = source.connect("http://10.0.0.20:2283", "k3y") as ImmichSource.Status.Connected
        assertTrue(plain.plainHttp)
    }

    @Test fun `nothing set, a bad address, an old server and a refused key each say so`() {
        assertEquals(ImmichSource.Status.NotSet, source.connect("", "k3y"))
        assertEquals(ImmichSource.Status.NotSet, source.connect("https://photos.example.com", null))
        assertEquals(ImmichSource.Status.BadAddress, source.connect("http://photos.example.com", "k3y"))
        version = """{"major":1,"minor":142,"patch":1}"""
        val old = source.connect("https://photos.example.com", "k3y") as ImmichSource.Status.Failed
        assertEquals(ImmichException.Reason.TOO_OLD, old.reason)
        assertEquals("1.142.1", old.version.toString())
        version = """{"major":3,"minor":4,"patch":2}"""
        status = 401
        assertEquals(ImmichException.Reason.BAD_KEY, (source.connect("https://other.example.com", "k3y") as ImmichSource.Status.Failed).reason)
    }

    @Test fun `the album is listed once a quarter hour, and each slide is one preview`() {
        assertEquals("/assets/$a/thumbnail", photo(0))
        assertEquals("/assets/$b/thumbnail", photo(1))
        assertEquals("wraps", "/assets/$a/thumbnail", photo(2))
        assertEquals(1, asked.count { it == "POST /search/metadata" })
        clock += ImmichSource.LIST_EVERY_MS
        photo(3)
        assertEquals("listed again after 15 minutes", 2, asked.count { it == "POST /search/metadata" })
        assertTrue("previews only", previews.isNotEmpty() && previews.all { it.endsWith("/thumbnail?size=preview") })
        assertEquals("no temp file left", 0, temp.root.listFiles()!!.size)
    }

    @Test fun `a screensaver closed while it waited for the source makes no call`() {
        assertNull(source.photo("https://photos.example.com", "k3y", album, temp.root, 0, cancelled = { true }) { file, _ -> file.readText() })
        assertTrue(asked.isEmpty())
        // Closed after the list came: the list is kept, and no preview comes down.
        var closed = false
        assertNull(source.photo("https://photos.example.com", "k3y", album, temp.root, 0, cancelled = { closed.also { closed = true } }) { file, _ -> file.readText() })
        assertEquals(listOf("POST /search/metadata"), asked)
    }

    @Test fun `videos come with the photos only when asked for, as stills that say so`() {
        fun slide(position: Int, videos: Boolean) =
            source.photo("https://photos.example.com", "k3y", album, temp.root, position, videos) { file, asset -> file.readText() to asset.video }
        assertEquals("/assets/$b/thumbnail" to false, slide(1, videos = false))
        assertEquals("the album is listed again for them", "/assets/$v/thumbnail" to true, slide(1, videos = true))
        assertEquals("/assets/$b/thumbnail" to false, slide(2, videos = true))
        assertEquals(2, asked.count { it == "POST /search/metadata" })
    }

    @Test fun `a video is asked for once it's opened, with the album's server and key`() {
        val bytes = source.video("https://photos.example.com", "k3y", v)!!
        assertTrue(asked.isEmpty())
        bytes.open()
        assertEquals(listOf("GET /assets/$v/video/playback"), asked)
        bytes.close()
        assertNull(source.video("https://photos.example.com", null, v))
        assertNull("not an address Photos uses", source.video("http://photos.example.com", "k3y", v))
    }

    @Test fun `it says why there's no picture, and whether only this one is at fault`() {
        fun why(key: String? = "k3y", of: String = album, url: String = "https://photos.example.com", decodes: Boolean = true): Missing? {
            var said: Missing? = null
            source.photo(url, key, of, temp.root, 0, missing = { said = it }) { file, _ -> file.readText().takeIf { decodes } }
            return said
        }
        assertNull(why())
        assertEquals(Missing.NotSet, why(key = null))
        assertEquals(Missing.NoAlbum, why(of = ""))
        assertEquals(Missing.BadAddress, why(url = "http://photos.example.com"))
        assertEquals(Missing.Broken, why(decodes = false))
        status = 404
        assertEquals("deleted in Immich since the list came", Missing.Broken, why())
        status = 401
        assertEquals(ImmichException.Reason.BAD_KEY, (why() as Missing.Immich).reason)
        assertEquals(0, temp.root.listFiles()!!.size)
    }

    @Test fun `a name that can't be looked up yet is worth another try, and isn't a bad address`() {
        var up = false
        val late = ImmichSource(
            http = { ImmichHttp { r -> json(if (r.url.endsWith("/server/version")) version else "[]") } },
            resolve = { if (up) listOf(java.net.InetAddress.getByName("10.0.0.20")) else throw java.net.UnknownHostException(it) },
            now = { clock }, sleep = { clock += it },
        )
        val status = late.connect("http://immich:2283", "k3y")
        assertEquals(ImmichException.Reason.UNREACHABLE, (status as ImmichSource.Status.Failed).reason)
        var said: Missing? = null
        late.photo("http://immich:2283", "k3y", album, temp.root, 0, missing = { said = it }) { file, _ -> file }
        assertEquals(ImmichException.Reason.UNREACHABLE, (said as Missing.Immich).reason)
        up = true
        assertTrue(late.connect("http://immich:2283", "k3y") is ImmichSource.Status.Connected)
        assertEquals("one that's looked up and isn't here", ImmichSource.Status.BadAddress, source.connect("http://photos.example.com", "k3y"))
    }

    @Test fun `asked to, it lists the album again`() {
        photo(0)
        photo(1)
        source.listAgain()
        photo(0)
        photo(1)
        assertEquals("once more, and once", 2, asked.count { it == "POST /search/metadata" })
    }

    @Test fun `at most twelve calls a minute`() {
        repeat(20) { photo(it) }
        assertTrue("it waited", slept.isNotEmpty())
        // The calls of any 60 seconds: never more than twelve.
        assertTrue(slept.sum() >= 60_000L)
    }

    @Test fun `a failure is quiet, and no album or key shows nothing`() {
        status = 500
        assertNull(photo(0))
        assertNull(source.photo("https://photos.example.com", "k3y", "", temp.root, 0) { file, _ -> file })
        assertNull(source.photo("https://photos.example.com", null, album, temp.root, 0) { file, _ -> file })
        assertEquals(0, temp.root.listFiles()!!.size)
    }
}
