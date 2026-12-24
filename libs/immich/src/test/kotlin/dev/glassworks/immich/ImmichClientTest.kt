/* SPDX-License-Identifier: MIT */

package dev.glassworks.immich

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/** The client against answers shaped as Immich 2.0.0 to 4.0 give them (open-api/immich-openapi-specs.json). */
class ImmichClientTest {
    private val server = ImmichServer.parse("https://photos.example.com")!!
    private val sent = ArrayList<ImmichHttp.Request>()
    private val answers = HashMap<String, () -> ImmichHttp.Response>()

    private fun fixture(name: String): ByteArray = javaClass.getResourceAsStream("/dev/glassworks/immich/$name")!!.readBytes()
    private fun ok(name: String, status: Int = 200) = { ImmichHttp.Response(status, mapOf("content-type" to "application/json"), ByteArrayInputStream(fixture(name))) }
    private fun status(code: Int, headers: Map<String, String> = emptyMap()) = { ImmichHttp.Response(code, headers, ByteArrayInputStream(ByteArray(0))) }
    private fun client(key: String = "k3y-abc") = ImmichClient(server, key) { r ->
        sent += r
        val path = r.url.removePrefix(server.api)
        (answers["${r.method} $path"] ?: answers["${r.method} ${path.substringBefore('?')}"] ?: status(404)).invoke()
    }

    private fun refused(reason: ImmichException.Reason, block: () -> Unit) {
        try {
            block()
            fail("not refused")
        } catch (e: ImmichException) {
            assertEquals(e.message, reason, e.reason)
            assertFalse("never the key in a message", e.message.orEmpty().contains("k3y-abc"))
        }
    }

    @Test fun `the version needs no key, and connect checks it then the key`() {
        answers["GET /server/version"] = ok("server-version-3.4.2.json")
        answers["GET /albums"] = ok("albums.json")
        assertEquals("3.4.2", client().connect().toString())
        assertNull("no key for the version", sent[0].headers["x-api-key"])
        assertEquals("the key for albums", "k3y-abc", sent[1].headers["x-api-key"])
        assertEquals("https://photos.example.com/api/server/version", sent[0].url)
    }

    @Test fun `the oldest supported version connects, an older one is refused`() {
        answers["GET /server/version"] = ok("server-version-2.0.0.json")
        answers["GET /albums"] = ok("albums.json")
        assertEquals(ImmichClient.MIN_VERSION, client().connect())
        answers["GET /server/version"] = ok("server-version-1.142.1.json")
        refused(ImmichException.Reason.TOO_OLD) { client().connect() }
    }

    @Test fun `something that isn't Immich says so`() {
        refused(ImmichException.Reason.NOT_IMMICH) { client().version() }
        answers["GET /server/version"] = { ImmichHttp.Response(200, emptyMap(), ByteArrayInputStream("<html>router</html>".toByteArray())) }
        refused(ImmichException.Reason.NOT_IMMICH) { client().version() }
    }

    @Test fun `a refused key, a missing permission, a redirect and no answer each say why`() {
        answers["GET /albums"] = status(401)
        refused(ImmichException.Reason.BAD_KEY) { client().albums() }
        answers["GET /albums"] = status(403)
        refused(ImmichException.Reason.MISSING_PERMISSION) { client().albums() }
        answers["GET /albums"] = status(302, mapOf("location" to "https://elsewhere.example.net/api/albums"))
        refused(ImmichException.Reason.REDIRECTED) { client().albums() }
        val offline = ImmichClient(server, "k3y-abc") { throw IOException("connect timed out") }
        refused(ImmichException.Reason.UNREACHABLE) { offline.albums() }
    }

    @Test fun `albums keep their ids, names, counts and covers, and leave out what isn't an id`() {
        answers["GET /albums"] = ok("albums.json")
        val albums = client().albums()
        assertEquals(listOf("Trips", "Empty"), albums.map { it.name })
        assertEquals(2, albums[0].assetCount)
        assertEquals("6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f60", albums[0].coverAssetId)
        assertNull(albums[1].coverAssetId)
    }

    @Test fun `an album's images page through the search, videos left out`() {
        answers["POST /search/metadata"] = ok("search-page-1.json")
        val pages = ArrayList<String>()
        val c = ImmichClient(server, "k3y-abc") { r ->
            sent += r
            val body = String(r.body!!)
            pages += body
            if ("\"page\":1" in body) ok("search-page-1.json")() else ok("search-page-2.json")()
        }
        val ids = c.albumImages("9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f")
        assertEquals(listOf("6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f60", "8b3e4c1a-5d0f-4e3a-9c99-3d4e5f607182"), ids)
        assertEquals(2, pages.size)
        assertTrue(pages[0].contains("\"albumIds\":[\"9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f\"]"))
        assertTrue(pages[0].contains("\"type\":\"IMAGE\""))
        assertEquals("application/json", sent[0].headers["content-type"])
        assertEquals("at most max", 1, c.albumImages("9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f", max = 1).size)
    }

    @Test fun `a server whose next page never moves on is let go`() {
        var calls = 0
        val c = ImmichClient(server, "k3y-abc") { calls++; ok("search-stuck.json")() }
        assertEquals("only a video, and the same page again", emptyList<String>(), c.albumImages("9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f"))
        assertEquals("one page: its nextPage isn't later", 1, calls)
        // And however a server pages, never more pages than max needs, and a few more.
        var page = 0
        val endless = ImmichClient(server, "k3y-abc") {
            page++
            val body = """{"assets":{"items":[{"id":"7a2d3b0f-4c9e-4d2f-8b88-2c3d4e5f6071","type":"VIDEO"}],"nextPage":"${page + 1}"}}"""
            ImmichHttp.Response(200, emptyMap(), ByteArrayInputStream(body.toByteArray()))
        }
        assertEquals(emptyList<String>(), endless.albumImages("9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f", max = 300))
        assertTrue("bounded: $page pages", page <= 2 + 4)
    }

    @Test fun `a unicode escape takes four hex digits, not a sign`() {
        val signed = """[{"id":"9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f","albumName":"\u-001"}]"""
        answers["GET /albums"] = { ImmichHttp.Response(200, emptyMap(), ByteArrayInputStream(signed.toByteArray())) }
        refused(ImmichException.Reason.BAD_RESPONSE) { client().albums() }
        val good = """[{"id":"9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f","albumName":"Café"}]"""
        answers["GET /albums"] = { ImmichHttp.Response(200, emptyMap(), ByteArrayInputStream(good.toByteArray())) }
        assertEquals("Café", client().albums().single().name)
    }

    @Test fun `a preview is the server's resized rendition, capped`() {
        val jpeg = ByteArray(5000) { (it % 251).toByte() }
        answers["GET /assets/6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f60/thumbnail"] = { ImmichHttp.Response(200, mapOf("content-type" to "image/jpeg"), ByteArrayInputStream(jpeg)) }
        val out = ByteArrayOutputStream()
        assertEquals(5000L, client().preview("6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f60", out))
        assertArrayEquals(jpeg, out.toByteArray())
        assertTrue("the preview size, never the original", sent.last().url.endsWith("/thumbnail?size=preview"))
        refused(ImmichException.Reason.TOO_LARGE) { client().preview("6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f60", ByteArrayOutputStream(), maxBytes = 4000) }
        answers["GET /assets/6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f60/thumbnail"] =
            { ImmichHttp.Response(200, mapOf("content-length" to "999999999"), ByteArrayInputStream(jpeg)) }
        refused(ImmichException.Reason.TOO_LARGE) { client().preview("6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f60", ByteArrayOutputStream()) }
    }

    @Test fun `an album's photos and videos come together, in its order`() {
        val c = ImmichClient(server, "k3y-abc") { r ->
            sent += r
            if ("\"page\":1" in String(r.body!!)) ok("search-page-1.json")() else ok("search-page-2.json")()
        }
        val assets = c.albumAssets("9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f")
        assertEquals(listOf("6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f60" to false, "7a2d3b0f-4c9e-4d2f-8b88-2c3d4e5f6071" to true,
            "8b3e4c1a-5d0f-4e3a-9c99-3d4e5f607182" to false), assets.map { it.id to it.video })
        assertFalse("no filter by type", String(sent[0].body!!).contains("type"))
    }

    @Test fun `sound recordings and other files in an album never count`() {
        val c = ImmichClient(server, "k3y-abc") {
            val items = listOf("AUDIO", "OTHER", "VIDEO").mapIndexed { i, type -> """{"id":"6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f6$i","type":"$type"}""" }
            ImmichHttp.Response(200, emptyMap(), ByteArrayInputStream("""{"assets":{"items":$items,"nextPage":null}}""".toByteArray()))
        }
        assertEquals(listOf("6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f62"), c.albumAssets("9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f").map { it.id })
    }

    @Test fun `an answer lets go of the connection before its body, and once`() {
        val order = ArrayList<String>()
        val body = object : ByteArrayInputStream(ByteArray(10)) { override fun close() { order += "body" } }
        val answer = ImmichHttp.Response(200, emptyMap(), body) { order += "connection" }
        answer.disconnect()
        assertEquals("the body is its reader's", listOf("connection"), order)
        answer.close()
        assertEquals(listOf("connection", "body"), order)
    }

    @Test fun `a video opens at any byte, and says its whole size`() {
        val path = "GET /assets/7a2d3b0f-4c9e-4d2f-8b88-2c3d4e5f6071/video/playback"
        var closed = 0
        fun answer(status: Int, vararg headers: Pair<String, String>) {
            answers[path] = { ImmichHttp.Response(status, mapOf(*headers), ByteArrayInputStream(ByteArray(10))) { closed++ } }
        }
        val id = "7a2d3b0f-4c9e-4d2f-8b88-2c3d4e5f6071"
        answer(206, "content-range" to "bytes 500-509/510", "content-length" to "10")
        client().video(id, from = 500).use { assertEquals(510L, it.length); assertEquals(10, it.body.readBytes().size) }
        assertEquals("bytes=500-", sent.last().headers["range"])
        assertEquals("not packed, or a proxy sends no ranges", "identity", sent.last().headers["accept-encoding"])
        assertEquals("k3y-abc", sent.last().headers["x-api-key"])
        assertEquals("closed with the video", 1, closed)
        answer(206, "content-range" to "bytes 0-9/*")
        assertEquals("a size it doesn't know", -1L, client().video(id).length)
        answer(200, "content-length" to "10")
        assertEquals("the whole video, from its start", 10L, client().video(id).length)
        closed = 0
        refused(ImmichException.Reason.BAD_RESPONSE) { client().video(id, from = 500) }
        answer(302, "location" to "https://elsewhere.example.net/")
        refused(ImmichException.Reason.REDIRECTED) { client().video(id) }
        answer(403)
        refused(ImmichException.Reason.MISSING_PERMISSION) { client().video(id) }
        assertEquals("a refused answer is closed", 3, closed)
        answer(206, "content-range" to "bytes 0-9/510")
        refused(ImmichException.Reason.BAD_RESPONSE) { client().video(id, from = 500) }
        answer(206)
        refused(ImmichException.Reason.BAD_RESPONSE) { client().video(id) }
        answer(204)
        refused(ImmichException.Reason.BAD_RESPONSE) { client().video(id) }
    }

    @Test fun `only an Immich id goes into a path`() {
        for (bad in listOf("../server/version", "abc", "6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f60/../x")) {
            try {
                client().preview(bad, ByteArrayOutputStream())
                fail(bad)
            } catch (_: IllegalArgumentException) {
            }
        }
        assertTrue(sent.isEmpty())
    }

    @Test fun `versions compare as numbers`() {
        assertTrue(ImmichVersion(2, 10, 0) > ImmichVersion(2, 9, 9))
        assertTrue(ImmichVersion(10, 0, 0) > ImmichVersion(9, 99, 99))
        assertEquals(ImmichVersion(2, 0, 0), ImmichVersion(2, 0, 0))
    }
}
