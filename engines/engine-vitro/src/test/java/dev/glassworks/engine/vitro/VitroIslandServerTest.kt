/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [VitroIslandServer] over real loopback sockets: a tiny [HttpServer] plays Home Assistant (the island server proxies
 * to it), the island's WebSocket is a minimal RFC 6455 client ([Bridge]). Tokens are made up; every address is loopback.
 */
class VitroIslandServerTest {
    private val loopback = InetAddress.getByName("127.0.0.1")

    /** What the fake Home Assistant saw: path with query, and the `Authorization` header (null when absent). */
    private class Seen(
        val target: String,
        val method: String,
        val authorization: String?,
        val body: String,
        val requestedWith: String? = null,
        val cookie: String? = null,
        /** The target as the request line wrote it. */
        val raw: String? = null,
    )

    private val haSeen = CopyOnWriteArrayList<Seen>()
    private lateinit var ha: HttpServer
    private lateinit var haOrigin: String
    @Volatile private var token: String? = "fake-token-0001"
    @Volatile private var haBase: String? = null
    private lateinit var island: VitroIslandServer

    /** A slot that records what it hears and answers a `watch` / `callWs` / `callService` line with one JSON line. */
    private class RecordingSlot(override val html: String = "<html><body>island</body></html>") : VitroIslandServer.SlotHandler {
        val connected = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val received = CopyOnWriteArrayList<JSONObject>()
        val gotMessage = CountDownLatch(3)

        override fun onConnected(send: (JSONObject) -> Unit) {
            send(JSONObject().put("type", "init").put("states", JSONObject().put("light.lounge_lamp", "on")))
            connected.countDown()
        }

        override fun onMessage(msg: JSONObject, send: (JSONObject) -> Unit) {
            received += msg
            send(JSONObject().put("type", "ack").put("for", msg.optString("type")))
            gotMessage.countDown()
        }

        override fun onDisconnected(send: (JSONObject) -> Unit) {
            disconnected.countDown()
        }
    }

    @Before
    fun setUp() {
        ha = HttpServer(0, ::fakeHa, bindAddress = loopback, workers = 4)
        ha.start()
        haOrigin = "http://127.0.0.1:${ha.localPort}"
        haBase = haOrigin
        island = VitroIslandServer(haBase = { haBase }, accessToken = { token })
    }

    @After
    fun tearDown() {
        island.stop()
        ha.stop()
    }

    private fun fakeHa(req: HttpRequest): HttpResponse {
        haSeen += Seen(req.target, req.method, req.headers["authorization"], String(req.body, Charsets.UTF_8), req.headers["x-requested-with"], req.headers["cookie"], req.rawTarget)
        val wsKey = dev.glassworks.web.WebSocketStreams.key(req)
        return when {
            // An add-on's WebSocket through ingress (Scrypted's engine.io), or one of HA's API: each line comes back
            // as "echo:" and it.
            wsKey != null && (req.path == "/api/hassio_ingress/fake-ingress-token/ws" || req.path == "/api/echo_ws") ->
                HttpResponse(
                    101,
                    mapOf(
                        "Upgrade" to "websocket", "Connection" to "Upgrade",
                        "Sec-WebSocket-Accept" to dev.glassworks.web.WebSocketStreams.accept(wsKey),
                    ) + (req.headers["sec-websocket-protocol"]?.let { mapOf("Sec-WebSocket-Protocol" to it.substringBefore(',').trim()) } ?: emptyMap()),
                    ByteArray(0),
                    HttpResponse.Upgrade(10_000) { i, o ->
                        val ws = dev.glassworks.web.WebSocketStreams(i, o)
                        val input = java.io.BufferedInputStream(ws.input)
                        while (true) {
                            val line = generateSequence { input.read().takeIf { it >= 0 && it != '\n'.code } }
                                .map { it.toChar() }.joinToString("")
                            if (line.isEmpty()) break
                            ws.output.write("echo:$line\n".toByteArray()); ws.output.flush()
                        }
                    },
                )
            req.path == "/local/custom-card.js" ->
                HttpResponse(200, mapOf("Content-Type" to "application/javascript; charset=utf-8"), "customElements.define('x-card', class {});".toByteArray())
            // The page moves to another Home Assistant while this request is on its way, then HA redirects.
            req.path == "/local/hop" -> {
                token = "other-origin-token"
                HttpResponse(302, mapOf("Location" to "/local/custom-card.js"), ByteArray(0))
            }
            req.path == "/local/cached.js" ->
                HttpResponse(200, mapOf("Content-Type" to "application/javascript", "Cache-Control" to "max-age=3600"), "1".toByteArray())
            req.path == "/api/private" ->
                HttpResponse(200, mapOf("Content-Type" to "application/json", "Cache-Control" to "private, max-age=60"), "{}".toByteArray())
            // A redirect to a path the proxy would refuse on a direct request.
            req.path == "/local/away" -> HttpResponse(302, mapOf("Location" to "/some/other/thing"), ByteArray(0))
            req.path == "/local/to-resource" -> HttpResponse(302, mapOf("Location" to "/my_integration_card/chunk.js"), ByteArray(0))
            // An integration's own frontend (a StaticPathConfig at /<domain>/), served as a module (#840).
            req.path == "/dreame_vacuum/frontend.js" ->
                HttpResponse(200, mapOf("Content-Type" to "text/javascript"), "import './cards/map.js';".toByteArray())
            req.path == "/dreame_vacuum/cards/map.js" ->
                HttpResponse(200, mapOf("Content-Type" to "text/javascript"), "export {};".toByteArray())
            req.path == "/my_integration_card/chunk.js" ->
                HttpResponse(200, mapOf("Content-Type" to "application/javascript"), "export {};".toByteArray())
            // A public path that redirects to a token-bearing one.
            req.path == "/local/to-api" -> HttpResponse(302, mapOf("Location" to "/api/private"), ByteArray(0))
            // HA accepts only the renewed token here (a token that expired under the island).
            req.path == "/api/expiring" ->
                if (req.headers["authorization"] == "Bearer renewed-token") HttpResponse(200, mapOf("Content-Type" to "application/json"), "{\"ok\":true}".toByteArray())
                else HttpResponse.text(401, "401: Unauthorized")
            // An add-on's page through HA's ingress (Scrypted's, for scrypted-camera-card): HA lets it by the session cookie.
            req.path == "/api/hassio_ingress/fake-ingress-token/hop" ->
                HttpResponse(302, mapOf("Location" to "/api/hassio_ingress/fake-ingress-token/x"), ByteArray(0))
            req.path == "/api/hassio_ingress/fake-ingress-token/away" -> HttpResponse(302, mapOf("Location" to "/api/private"), ByteArray(0))
            req.path == "/api/hassio_ingress/fake-ingress-token/app.js" ->
                HttpResponse(200, mapOf("Content-Type" to "text/javascript"), "export {};".toByteArray())
            req.path.startsWith("/api/hassio_ingress/fake-ingress-token/") ->
                HttpResponse(200, mapOf("Content-Type" to "application/json"), "{\"addon\":true}".toByteArray())
            req.path == "/api/camera_proxy/cam" ->
                HttpResponse(200, mapOf("Content-Type" to "image/jpeg"), byteArrayOf(1, 2, 3, 4))
            req.path == "/api/services/light/turn_on" && req.method == "POST" ->
                HttpResponse(200, mapOf("Content-Type" to "application/json"), "[]".toByteArray())
            req.path == "/api/shopping_list/item/fake-item-1" && req.method == "DELETE" ->
                HttpResponse(204, emptyMap(), ByteArray(0))
            else -> HttpResponse.text(404, "nope")
        }
    }

    private class Reply(
        val code: Int,
        val contentType: String?,
        val body: ByteArray,
        val setCookie: String? = null,
        val location: String? = null,
        val cacheControl: String? = null,
        val referrerPolicy: String? = null,
        /** Every header of the answer, by lowercase name. */
        val all: Map<String, String> = emptyMap(),
    ) {
        val text get() = String(body, Charsets.UTF_8)
    }

    /**
     * [url] on [server] under that server's capability ([VitroIslandServer.capPath]), as the island page builds its
     * addresses; a URL already under it, or on another origin, is as it is.
     */
    private fun inside(url: String, server: VitroIslandServer = island): String {
        val o = server.origin ?: return url
        if (!url.startsWith("$o/")) return url
        val path = url.removePrefix(o)
        return if (path.startsWith(server.capPath + "/")) url else o + server.capPath + path
    }

    /** [capability]: ask under the island server's capability, as the island page does ([inside]). */
    private fun get(
        url: String,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
        capability: Boolean = true,
    ): Reply {
        val conn = URL(if (capability) inside(url) else url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.instanceFollowRedirects = false
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.connectTimeout = 5_000
            conn.readTimeout = 10_000
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            return Reply(
                code, conn.contentType, stream?.use { it.readBytes() } ?: ByteArray(0),
                conn.getHeaderField("Set-Cookie"), conn.getHeaderField("Location"), conn.getHeaderField("Cache-Control"),
                conn.getHeaderField("Referrer-Policy"),
                conn.headerFields.filterKeys { it != null }.map { (k, v) -> k.lowercase() to v.joinToString(", ") }.toMap(),
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun await(latch: CountDownLatch, what: String) =
        assertTrue("timed out waiting for $what", latch.await(5, TimeUnit.SECONDS))

    /**
     * An island page's bridge: the upgrade (under the island server's capability, as the page opens it, unless
     * [inside] is false) with [headers], then RFC 6455 text frames. A refused upgrade throws an [IOException] naming
     * the status.
     */
    private inner class Bridge(id: String, headers: Map<String, String> = emptyMap(), inside: Boolean = true) {
        private val sock = java.net.Socket(loopback, island.ensureStarted().substringAfterLast(':').toInt()).apply { soTimeout = 5_000 }
        private val input = java.io.BufferedInputStream(sock.getInputStream())
        private val out = sock.getOutputStream()

        init {
            val req = StringBuilder("GET ${if (inside) island.capPath else ""}/__vitro/ws/$id HTTP/1.1\r\nHost: 127.0.0.1:${island.port}\r\n")
                .append("Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n")
                .append("Sec-WebSocket-Version: 13\r\n")
            headers.forEach { (k, v) -> req.append(k).append(": ").append(v).append("\r\n") }
            out.write(req.append("\r\n").toString().toByteArray()); out.flush()
            val status = readLine()
            if (!status.startsWith("HTTP/1.1 101")) { sock.close(); throw IOException("upgrade refused: $status") }
            while (readLine().isNotEmpty()) Unit
        }

        private fun readLine(): String {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0 || c == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(c.toChar())
            }
        }

        /** The next text message, or null once the server closed. */
        fun receive(): String? {
            while (true) {
                val b0 = input.read(); if (b0 < 0) return null
                val b1 = input.read(); if (b1 < 0) return null
                var len = (b1 and 0x7f).toLong()
                if (len == 126L) len = ((input.read() shl 8) or input.read()).toLong()
                else if (len == 127L) { len = 0; repeat(8) { len = (len shl 8) or input.read().toLong() } }
                val payload = ByteArray(len.toInt())
                var got = 0
                while (got < payload.size) { val n = input.read(payload, got, payload.size - got); if (n < 0) return null; got += n }
                when (b0 and 0x0f) {
                    0x1 -> return String(payload, Charsets.UTF_8)
                    0x8 -> return null
                }
            }
        }

        fun line(): JSONObject = JSONObject((receive() ?: throw AssertionError("socket closed")).trim())

        fun say(obj: JSONObject) {
            val payload = (obj.toString() + "\n").toByteArray()
            val mask = byteArrayOf(1, 2, 3, 4)
            val head = java.io.ByteArrayOutputStream().apply {
                write(0x81)
                if (payload.size < 126) write(0x80 or payload.size) else { write(0x80 or 126); write(payload.size shr 8); write(payload.size and 0xff) }
                write(mask)
            }
            out.write(head.toByteArray())
            out.write(ByteArray(payload.size) { (payload[it].toInt() xor mask[it and 3].toInt()).toByte() })
            out.flush()
        }

        fun abort() = runCatching { sock.close() }
    }

    /** [ws] was closed by the server: EOF, a close frame or a reset. A read that times out means it is still open. */
    private fun assertClosed(ws: Bridge) {
        val after = try {
            ws.receive()
        } catch (e: java.net.SocketTimeoutException) {
            throw AssertionError("the socket is still open (the read timed out)", e)
        } catch (_: java.net.SocketException) {
            null // reset by the server
        }
        assertNull("the socket is closed", after)
    }

    // ---- Lifecycle ----

    // ---- A token that expired (401) ----

    @Test
    fun aRefusedTokenIsRenewedAndTheRequestTriedOnceMore() {
        island.stop()
        val renewals = java.util.concurrent.atomic.AtomicInteger()
        island = VitroIslandServer(
            session = { haBase to token },
            renewSession = { done -> renewals.incrementAndGet(); token = "renewed-token"; done(haBase to token) },
        )
        val reply = get(island.ensureStarted() + "/api/expiring", method = "POST", body = "{\"a\":1}")
        assertEquals(200, reply.code)
        assertEquals("{\"ok\":true}", reply.text)
        assertEquals(1, renewals.get())
        val asked = haSeen.filter { it.target == "/api/expiring" }
        assertEquals(listOf("Bearer fake-token-0001", "Bearer renewed-token"), asked.map { it.authorization })
        assertEquals("the body goes again with the retry", listOf("{\"a\":1}", "{\"a\":1}"), asked.map { it.body })

        // Already renewed by another request: no second forced refresh, the current token is used.
        token = "renewed-token"
        assertEquals(200, get(island.ensureStarted() + "/api/expiring").code)
        assertEquals(1, renewals.get())
    }

    /** A GET of [path] on [server] under that server's own capability (each server has its own). */
    private fun getOn(server: VitroIslandServer, path: String): Reply =
        get(server.ensureStarted() + server.capPath + path, capability = false)

    @Test
    fun aRefusalStaysARefusalWhenNothingBetterComes() {
        island.stop()
        val renewals = java.util.concurrent.atomic.AtomicInteger()
        // Renewed, but HA refuses that one too: one retry only, and the page gets HA's 401.
        island = VitroIslandServer(session = { haBase to token }, renewSession = { done ->
            renewals.incrementAndGet()
            token = "still-bad-${renewals.get()}"
            done(haBase to token)
        })
        assertEquals(401, getOn(island, "/api/expiring").code)
        assertEquals(1, renewals.get())
        assertEquals(2, haSeen.count { it.target == "/api/expiring" })
        island.stop()

        // A renewal for another Home Assistant, or none in time: no retry with it.
        haSeen.clear()
        island = VitroIslandServer(session = { haBase to token }, renewSession = { done -> done("http://192.0.2.20:8123" to "renewed-token") })
        assertEquals(401, getOn(island, "/api/expiring").code)
        assertEquals(1, haSeen.count { it.target == "/api/expiring" })
        island.stop()
        haSeen.clear()
        island = VitroIslandServer(session = { haBase to token }, renewSession = { _ -> }, renewTimeoutMs = 200)
        assertEquals(401, getOn(island, "/api/expiring").code)
        assertEquals(1, haSeen.count { it.target == "/api/expiring" })
    }

    @Test
    fun proxiedPost401AfterSignOutAndNewUserNeverRetriesAsUserB() {
        island.stop()
        val inFlight = java.util.concurrent.CountDownLatch(1)
        val releaseA = java.util.concurrent.CountDownLatch(1)
        val seenAuths = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val backend = HttpServer(0, { req ->
            seenAuths += req.headers["authorization"]
            if (req.headers["authorization"] == "Bearer token-A") {
                inFlight.countDown()
                releaseA.await(5, java.util.concurrent.TimeUnit.SECONDS)
                HttpResponse.text(401, "401: Unauthorized")
            } else {
                HttpResponse.text(200, """{"ok":true}""")
            }
        }, InetAddress.getLoopbackAddress()).also { it.start() }
        try {
            val base = "http://127.0.0.1:${backend.localPort}"
            var curToken: String? = "token-A"
            var curSignIn: Long? = 1L
            val renewals = java.util.concurrent.atomic.AtomicInteger(0)
            island = VitroIslandServer(
                session = { base to curToken },
                sessionId = { Triple(base, curToken, curSignIn) },
                renewSessionId = { done -> renewals.incrementAndGet(); done(Triple(base, curToken, curSignIn)) },
            )
            val url = island.ensureStarted() + island.capPath + "/api/services/lock/unlock"
            val result = java.util.concurrent.CompletableFuture<Reply>()
            Thread { result.complete(get(url, method = "POST", body = """{"entity_id":"lock.front"}""", capability = false)) }.start()
            assertTrue("user A POST reached HA", inFlight.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // User A signs out, then User B signs in with a new sign-in generation while A's POST is pending.
            curToken = null; curSignIn = null
            curToken = "token-B"; curSignIn = 2L
            releaseA.countDown()
            val reply = result.get(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("user A's POST receives the 401 instead of replaying as B", 401, reply.code)
            assertEquals("no token was sent as user B", listOf("Bearer token-A"), seenAuths.toList())
            assertEquals("renewSession was not invoked across sign-ins", 0, renewals.get())

            // Same sign-in generation (user B refreshing B's own token) still retries once as expected.
            seenAuths.clear()
            curToken = "token-B-old"; curSignIn = 2L
            val sameUserServer = VitroIslandServer(
                session = { base to curToken },
                sessionId = { Triple(base, curToken, curSignIn) },
                renewSessionId = { done -> curToken = "token-B-fresh"; done(Triple(base, curToken, 2L)) },
            )
            try {
                // Force first request with token-A on signIn=2 so backend returns 401, then renew keeps signIn=2.
                curToken = "token-A"
                val sameUrl = sameUserServer.ensureStarted() + sameUserServer.capPath + "/api/services/light/turn_on"
                val sameReply = get(sameUrl, method = "POST", body = """{"entity_id":"light.lamp"}""", capability = false)
                assertEquals(200, sameReply.code)
                assertEquals(listOf("Bearer token-A", "Bearer token-B-fresh"), seenAuths.toList())
            } finally {
                sameUserServer.stop()
            }
        } finally {
            releaseA.countDown()
            backend.stop()
        }
    }

    @Test
    fun theServerListensOnLoopbackAndKeepsItsPort() {
        assertEquals(-1, island.port)
        assertNull(island.origin)
        val origin = island.ensureStarted()
        assertTrue(origin, Regex("http://127\\.0\\.0\\.1:\\d+").matches(origin))
        assertEquals("the same origin every time: a locked-down engine is told it once", origin, island.ensureStarted())
        assertEquals(origin, island.origin)
    }

    // ---- Island page and icons ----

    @Test
    fun islandPageIsTheSlotsHtmlAndAnUnknownSlotIs404() {
        val slot = RecordingSlot("<html><body>lounge card</body></html>")
        val (id, url) = island.registerSlot(slot)
        assertEquals(island.ensureStarted() + island.capPath + "/__vitro/island/" + id, url)
        assertTrue(island.capPath, Regex("/[0-9a-f]{32}").matches(island.capPath))

        val page = get(url)
        assertEquals(200, page.code)
        assertTrue(page.contentType, page.contentType!!.startsWith("text/html"))
        assertEquals("<html><body>lounge card</body></html>", page.text)

        assertEquals(404, get(island.ensureStarted() + "/__vitro/island/s999").code)
        assertTrue("the fake Home Assistant was never asked", haSeen.isEmpty())
    }

    @Test
    fun iconsAreServedAsSvgPaths() {
        val icon = get(island.ensureStarted() + "/__vitro/icon/mdi:lightbulb")
        assertEquals(200, icon.code)
        assertTrue(icon.contentType, icon.contentType!!.startsWith("image/svg+xml"))
        assertTrue(icon.text, icon.text.contains("<svg"))
        assertTrue(icon.text, icon.text.contains("<path"))
        assertTrue("never proxied", haSeen.isEmpty())
        // Nothing secret: the page asks for them outside the capability, so the browser keeps them across app starts.
        assertEquals(200, get(island.ensureStarted() + "/__vitro/icon/mdi:lightbulb", capability = false).code)
    }

    /**
     * The Inter Vitro bundles, for the island page's `@font-face` ([WebIslandCardView.INTER_FONT_FACE]): a Glass theme
     * names it, Android has none, and an island without it drew Roboto, 7 CSS px narrower in a lock card's name than
     * HA's page (#1349). Read once, served as a font, never proxied; any other name is a 404, and so is Inter on a
     * server that has no fonts (the page then falls to the next family, as before).
     */
    @Test
    fun interIsServedFromTheBundleForTheIslandsFontFace() {
        island.stop()
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val bytes = byteArrayOf(0, 1, 0, 0, 7, 7, 7)
        island = VitroIslandServer(session = { haBase to token }, fonts = { name -> reads.incrementAndGet(); if (name == "inter.ttf") bytes else null })
        val base = island.ensureStarted()
        val font = get("$base/__vitro/font/inter.ttf", capability = false)
        assertEquals(200, font.code)
        assertEquals("font/ttf", font.contentType)
        assertTrue(font.body.contentEquals(bytes))
        assertEquals(200, get("$base/__vitro/font/inter.ttf").code) // under the capability too: the same file
        assertEquals("read once", 1, reads.get())
        assertEquals(404, get("$base/__vitro/font/roboto.ttf", capability = false).code)
        assertTrue(get("$base/__vitro/font/../island/x", capability = false).code >= 400)
        assertTrue("never proxied", haSeen.isEmpty())
        // The default server (tests, a build with no context yet) has none to give.
        island.stop()
        island = VitroIslandServer(haBase = { haBase }, accessToken = { token })
        assertEquals(404, get(island.ensureStarted() + "/__vitro/font/inter.ttf", capability = false).code)
    }

    /**
     * A page that reads slowly never has megabytes of spills queued for it (batch 7 review): each spill line takes the
     * place of the one still waiting, so the queue holds the newest, written where the first was queued, among the other
     * messages, which keep their order. The count cap still drops a page that reads nothing at all.
     */
    @Test
    fun aBridgeKeepsOnlyTheNewestSpillItHasntWritten() {
        val box = VitroIslandServer.Outbox(8)
        fun spill(n: Int) = VitroIslandServer.Line("spill", "{\"type\":\"spill\",\"n\":$n,\"url\":\"data:image/png;base64,${"A".repeat(1000)}\"}\n".toByteArray(), coalesce = true)
        assertTrue(box.offer(JSONObject().put("type", "conn")))
        for (n in 1..100) assertTrue(box.offer(spill(n)))
        assertTrue(box.offer(JSONObject().put("type", "patch")))
        assertEquals("three messages queued, one of them the spill", 3, box.size())
        fun next() = box.poll(0)?.let { JSONObject(String(it).trimEnd('\n')) }
        assertEquals("conn", next()!!.getString("type"))
        val written = next()!!
        assertEquals("spill", written.getString("type"))
        assertEquals("the newest", 100, written.getInt("n"))
        assertEquals("patch", next()!!.getString("type"))
        assertNull(next())
        // One more after it was written: queued again, and a "no spill" takes its place too.
        assertTrue(box.offer(spill(101)))
        assertTrue(box.offer(dev.glassworks.engine.vitro.cards.WebIslandCardView.NO_SPILL))
        assertTrue(next()!!.isNull("url"))
        assertNull(next())
        // A page that reads nothing still fills it and is dropped.
        val full = VitroIslandServer.Outbox(2)
        assertTrue(full.offer(JSONObject().put("type", "a")))
        assertTrue(full.offer(spill(1)))
        assertTrue(full.offer(spill(2)))
        assertFalse(full.offer(JSONObject().put("type", "b")))
    }

    // ---- Reverse proxy ----

    @Test
    fun customCardScriptIsProxiedWithTheBearerToken() {
        val reply = get(island.ensureStarted() + "/local/custom-card.js")
        assertEquals(200, reply.code)
        assertTrue(reply.contentType, reply.contentType!!.startsWith("application/javascript"))
        assertEquals("customElements.define('x-card', class {});", reply.text)

        val seen = haSeen.single()
        assertEquals("/local/custom-card.js", seen.target)
        assertEquals("Bearer fake-token-0001", seen.authorization)
    }

    @Test
    fun aRedirectHopKeepsTheTokenReadWithItsOrigin() {
        val reply = get(island.ensureStarted() + "/local/hop")
        assertEquals(200, reply.code)
        assertEquals(listOf("/local/hop", "/local/custom-card.js"), haSeen.map { it.target })
        // Both hops carry the token read with the origin, never the one published for the next origin meanwhile.
        assertEquals(listOf("Bearer fake-token-0001", "Bearer fake-token-0001"), haSeen.map { it.authorization })
    }

    @Test
    fun cameraProxyKeepsItsQueryAndGetsTheToken() {
        val reply = get(island.ensureStarted() + "/api/camera_proxy/cam?token=abc")
        assertEquals(200, reply.code)
        assertEquals("image/jpeg", reply.contentType)
        assertEquals(listOf<Byte>(1, 2, 3, 4), reply.body.toList())

        val seen = haSeen.single()
        assertEquals("/api/camera_proxy/cam?token=abc", seen.target)
        assertEquals("Bearer fake-token-0001", seen.authorization)
    }

    @Test
    fun aPostGoesThroughWithItsBody() {
        val reply = get(island.ensureStarted() + "/api/services/light/turn_on", "POST", """{"entity_id":"light.lounge_lamp"}""")
        assertEquals(200, reply.code)
        val seen = haSeen.single()
        assertEquals("POST", seen.method)
        assertEquals("""{"entity_id":"light.lounge_lamp"}""", seen.body)
        assertEquals("Bearer fake-token-0001", seen.authorization)
    }

    @Test
    fun aDeleteGoesThroughWithTheTokenAndA204ComesBackEmpty() {
        val reply = get(island.ensureStarted() + "/api/shopping_list/item/fake-item-1", "DELETE")
        assertEquals(204, reply.code)
        assertEquals(0, reply.body.size)
        val seen = haSeen.single()
        assertEquals("DELETE", seen.method)
        assertEquals("/api/shopping_list/item/fake-item-1", seen.target)
        assertEquals("Bearer fake-token-0001", seen.authorization)
    }

    @Test
    fun aDeleteForwardsItsBodyAndXRequestedWith() {
        val reply = get(
            island.ensureStarted() + "/api/shopping_list/item/fake-item-1",
            "DELETE",
            """{"reason":"done"}""",
            mapOf("X-Requested-With" to "XMLHttpRequest"),
        )
        assertEquals(204, reply.code)
        assertEquals(0, reply.body.size)
        val seen = haSeen.single()
        assertEquals("DELETE", seen.method)
        assertEquals("""{"reason":"done"}""", seen.body)
        assertEquals("XMLHttpRequest", seen.requestedWith)
        assertEquals("Bearer fake-token-0001", seen.authorization)
    }

    @Test
    fun aRefusedRequestDoesNotLogTheConfiguredPath() {
        island.stop()
        val logs = CopyOnWriteArrayList<String>()
        island = VitroIslandServer(session = { null to null }, log = { logs += it })
        val base = island.ensureStarted()
        // Exercise the local island origin with the same HTTP client as the proxy refusal tests.
        for (path in listOf("/private-room/private-picture", "/favicon.ico?private")) {
            assertEquals(403, get(base + path, capability = false).code)
        }
        // IslandEndToEndTest distinguishes the browser's favicon request from a refused resource.
        assertTrue(logs.toString(), "refused: no capability (GET /favicon.ico)" in logs)
        assertTrue(logs.toString(), "refused: no capability (GET /…)" in logs)
        assertEquals(logs.toString(), 2, logs.count { "GET /… -> 403" in it })
        assertTrue(logs.toString(), logs.none { "private" in it })
    }

    @Test
    fun theProxyRefusesACallerWithoutTheCapability() {
        // Any app on the device can reach loopback: without the capability it never gets the panel's token spent for it.
        val base = island.ensureStarted()
        val other = "/" + "0".repeat(32)
        assertEquals(403, get("$base/api/services/light/turn_on", "POST", "{}", capability = false).code)
        assertEquals(403, get("$base/api/states", capability = false).code)
        assertEquals(403, get("$base/local/custom-card.js", capability = false).code)
        // Another capability (a guess, another server's): refused as no capability.
        assertEquals(403, get("$base$other/api/states", capability = false).code)
        assertEquals(403, get("$base$other/local/custom-card.js", capability = false).code)
        // The capability as a path segment further in, or a part of it, isn't the capability.
        assertEquals(403, get("$base/api${island.capPath}/states", capability = false).code)
        assertEquals(403, get("$base${island.capPath.dropLast(1)}/api/states", capability = false).code)
        assertEquals(403, get("$base${island.capPath}x/api/states", capability = false).code)
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
        assertEquals(200, get("$base${island.capPath}/local/custom-card.js", capability = false).code)
    }

    /**
     * #799 (Greptile): the old capability, a cookie set on 127.0.0.1, went to every server on 127.0.0.1 whatever its
     * port, where another app could take it and replay it here. A cookie of that name, whatever its value, opens nothing.
     */
    @Test
    fun theOldHostWideCookieAloneOpensNothing() {
        val base = island.ensureStarted()
        val (id, url) = island.registerSlot(RecordingSlot())
        val page = get(url, capability = false)
        assertEquals(200, page.code)
        assertNull("the island page sets no cookie: one on 127.0.0.1 would go to every port there", page.setCookie)
        for (value in listOf("guess", island.capPath.removePrefix("/"), "0".repeat(64))) {
            val cookie = mapOf("Cookie" to "vitro_cap=$value")
            assertEquals(value, 403, get("$base/api/states", headers = cookie, capability = false).code)
            assertEquals(value, 403, get("$base/local/custom-card.js", headers = cookie, capability = false).code)
            assertEquals(value, 403, get("$base/__vitro/island/$id", headers = cookie, capability = false).code)
            try {
                Bridge(id, headers = cookie + ("Origin" to "http://127.0.0.1:${island.port}"), inside = false).abort()
                throw AssertionError("a bridge outside the capability should be refused, cookie and Origin or not")
            } catch (e: IOException) {
                assertTrue(e.message, e.message.orEmpty().contains("403"))
            }
        }
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
    }

    @Test
    fun anIslandPageIsOnlyAtItsAddressUnderTheCapability() {
        val (id, url) = island.registerSlot(RecordingSlot("<html><body>lounge card</body></html>"))
        val base = island.ensureStarted()
        assertEquals(200, get(url, capability = false).code)
        assertEquals(403, get("$base/__vitro/island/$id", capability = false).code)
        assertEquals(403, get("$base/${"0".repeat(32)}/__vitro/island/$id", capability = false).code)
        // A page's own requests name its address as their Referer: the island page's alone doesn't open the page.
        assertEquals(403, get("$base/__vitro/island/$id", headers = mapOf("Referer" to url), capability = false).code)

        // The old entry route for Home Assistant's pages is gone: those load from Home Assistant itself.
        val entry = get("$base/__vitro/enter?c=guess&to=%2Fconfig", capability = false)
        assertEquals(403, entry.code)
        assertNull(entry.setCookie)
        assertEquals(404, get("$base${island.capPath}/__vitro/enter?c=guess&to=%2Fconfig", capability = false).code)
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
    }

    /**
     * Every answer keeps the browser from naming this server's addresses, which hold the capability, to another origin
     * (another app's port on 127.0.0.1 above all): the island page, what the proxy brings and the refusals alike.
     */
    @Test
    fun everyAnswerKeepsTheCapabilityFromOtherOrigins() {
        val (_, url) = island.registerSlot(RecordingSlot())
        val base = island.ensureStarted()
        for (reply in listOf(
            get(url, capability = false),
            get("$base/local/custom-card.js"),
            get("$base/api/camera_proxy/cam"),
            get("$base/__vitro/icon/mdi:lightbulb"),
            get("$base/local/custom-card.js", capability = false),
            get("$base/local/custom-card.js", headers = mapOf("Referer" to url), capability = false),
        )) {
            assertEquals("${reply.code}", "same-origin", reply.referrerPolicy)
        }
    }

    /**
     * What a card builds from an absolute path itself (an entity picture's `/api/…`, `import('/hacsfiles/…')`) has no
     * capability in its address, but the island page's address as its Referer: a GET goes into the capability by a
     * redirect, so the browser holds a module at an address under it (its own imports carry it on); a POST goes
     * through as it is. A Referer from anywhere else opens nothing.
     */
    @Test
    fun aCardsAbsolutePathFromTheIslandPageGoesIntoTheCapability() {
        val (_, url) = island.registerSlot(RecordingSlot())
        val base = island.ensureStarted()
        val fromPage = mapOf("Referer" to url)

        val picture = get("$base/api/camera_proxy/cam?token=abc", headers = fromPage, capability = false)
        assertEquals(307, picture.code)
        assertEquals("${island.capPath}/api/camera_proxy/cam?token=abc", picture.location)
        assertEquals("no-store", picture.cacheControl)
        assertTrue("a redirect asks Home Assistant nothing", haSeen.isEmpty())
        assertEquals(200, get(base + picture.location, capability = false).code)
        assertEquals("/api/camera_proxy/cam?token=abc", haSeen.single().target)
        haSeen.clear()

        // A module the island holds under the capability names its own address: its absolute imports go in too.
        val module = mapOf("Referer" to "$base${island.capPath}/hacsfiles/a/card.js")
        val imported = get("$base/local/custom-card.js", headers = module, capability = false)
        assertEquals(307, imported.code)
        assertEquals("${island.capPath}/local/custom-card.js", imported.location)

        // `hass.callApi('POST', …)` with an absolute path of a card's own: through, with its body, no redirect.
        val post = get("$base/api/services/light/turn_on", "POST", "{\"a\":1}", headers = fromPage, capability = false)
        assertEquals(200, post.code)
        assertEquals("{\"a\":1}", haSeen.single().body)
        haSeen.clear()

        // A path the proxy doesn't forward stays refused, Referer or not.
        assertEquals(404, get("$base/config/dashboard", headers = fromPage, capability = false).code)
        assertEquals(404, get("$base/auth/token", "POST", "{}", headers = fromPage, capability = false).code)

        // A Referer that isn't an island address of this server: another port, another host, no capability, a guess,
        // the capability further in the path.
        for (referer in listOf(
            "http://127.0.0.1:1${island.capPath}/__vitro/island/s1",
            "http://localhost:${island.port}${island.capPath}/__vitro/island/s1",
            "http://evil.example${island.capPath}/",
            "$base/__vitro/island/s1",
            "$base/${"0".repeat(32)}/__vitro/island/s1",
            "$base/x${island.capPath}/",
            "$base${island.capPath}",
            "$base${island.capPath.dropLast(1)}/",
            "",
        )) {
            assertEquals(referer, 403, get("$base/api/camera_proxy/cam", headers = mapOf("Referer" to referer), capability = false).code)
            assertEquals(referer, 403, get("$base/api/services/light/turn_on", "POST", "{}", headers = mapOf("Referer" to referer), capability = false).code)
        }
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
    }

    /** A capability is per server: another server's (an earlier app start's) opens nothing here. */
    @Test
    fun eachServerHasItsOwnCapability() {
        val second = VitroIslandServer(session = { haBase to token })
        try {
            second.ensureStarted()
            assertFalse(second.capPath == island.capPath)
            val base = island.ensureStarted()
            assertEquals(403, get("$base${second.capPath}/local/custom-card.js", capability = false).code)
            assertEquals(200, getOn(second, "/local/custom-card.js").code)
        } finally {
            second.stop()
        }
    }

    @Test
    fun theCapabilityStaysOffWhatGoesToHomeAssistant() {
        val base = island.ensureStarted()
        val (_, url) = island.registerSlot(RecordingSlot())
        assertTrue(island.isIslandPage(url))
        assertFalse(island.isIslandPage(url.replace(island.capPath, "")))
        assertFalse(island.isIslandPage("$base${island.capPath}/local/x.html"))
        assertEquals("/local/help.html?x=1", island.haPath("$base${island.capPath}/local/help.html?x=1"))
        assertEquals("/local/help.html", island.haPath("$base/local/help.html"))
        assertEquals("/", island.haPath("$base${island.capPath}"))
        assertNull(island.haPath("http://127.0.0.1:1/local/help.html"))
        assertEquals("/lovelace/1", island.withoutCap("${island.capPath}/lovelace/1"))
        assertEquals("/lovelace/1", island.withoutCap("/lovelace/1"))
    }

    // ---- Loopback hardening ----

    /** One raw request with [host] as its Host header: the status line's code. */
    private fun statusWithHost(path: String, host: String): Int {
        java.net.Socket(loopback, island.ensureStarted().substringAfterLast(':').toInt()).use { sock ->
            sock.soTimeout = 5_000
            sock.getOutputStream().write("GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
            val status = sock.getInputStream().bufferedReader().readLine().orEmpty()
            return status.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
        }
    }

    @Test
    fun aRequestNamingAnotherHostIsRefused() {
        // DNS rebinding: a page on evil.example that resolves to 127.0.0.1 sends its own name, even with the capability.
        val (_, url) = island.registerSlot(RecordingSlot())
        val path = url.substringAfter(island.ensureStarted())
        assertEquals(421, statusWithHost("${island.capPath}/local/custom-card.js", "evil.example:${island.port}"))
        assertEquals(421, statusWithHost(path, "localhost:${island.port}"))
        assertEquals(421, statusWithHost(path, "127.0.0.1:1"))
        assertEquals(200, statusWithHost(path, "127.0.0.1:${island.port}"))
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
    }

    @Test
    fun theProxyForwardsOnlyThePathsTheIslandsUse() {
        val base = island.ensureStarted()
        assertEquals(404, get("$base/some/other/thing").code)
        assertEquals(404, get("$base/.well-known/x").code)
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
        for (p in listOf("/api/states", "/local/x.js", "/hacsfiles/a/b.js", "/static/icons/x.png", "/frontend_latest/app.js",
            "/frontend_es5/app.js", "/media/local/x.jpg")) {
            assertTrue(p, VitroIslandServer.proxied(p))
        }
        // Home Assistant's pages, sign-in and root files load from Home Assistant itself, never with the panel's token.
        for (p in listOf("/", "/auth/authorize", "/auth/token", "/manifest.json", "/sw-modern.js", "/config/dashboard",
            "/history", "/developer-tools/state", "/mirror-home/wall", "/profile", "/hacs/dashboard", "/x", "/some/thing",
            "/robots.txt.bak", "/a.b-c")) {
            assertFalse(p, VitroIslandServer.proxied(p))
        }
        for (p in listOf("/config/dashboard", "/auth/token", "/history", "/")) assertEquals(p, 404, get("$base$p").code)
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
    }

    @Test
    fun aRedirectIntoTheDashboardsResourceFolderIsFollowed() {
        val withResources = VitroIslandServer(session = { haBase to token }, resources = { listOf("/my_integration_card/card.js") })
        try {
            val b = withResources.ensureStarted()
            // The same hop the plain proxy refuses (aRedirectToAPathTheProxyRefusesIsNotFollowed) is followed into a
            // resource folder, and only there.
            val reply = get("$b${withResources.capPath}/local/to-resource", capability = false)
            assertEquals(200, reply.code)
            assertEquals(listOf("/local/to-resource", "/my_integration_card/chunk.js"), haSeen.map { it.target })
        } finally {
            withResources.stop()
        }
    }

    @Test
    fun aTokenAnswerIsNeverCachedWhilePublicFilesKeepTheirCaching() {
        val base = island.ensureStarted()
        assertEquals("no-store", get("$base/api/private").cacheControl)
        assertEquals("no-store", get("$base/api/camera_proxy/cam").cacheControl)
        assertEquals("max-age=3600", get("$base/local/cached.js").cacheControl)
        // The path the answer came from decides: a public file that redirects to the API answers no-store.
        assertEquals("no-store", get("$base/local/to-api").cacheControl)
    }

    @Test
    fun aRedirectToAPathTheProxyRefusesIsNotFollowed() {
        val reply = get(island.ensureStarted() + "/local/away")
        assertEquals(502, reply.code)
        assertEquals(listOf("/local/away"), haSeen.map { it.target })
    }

    @Test
    fun aBodyOfDeclaredLengthIsReadIntoOneArrayOfThatSize() {
        val body = ByteArray(100_000) { (it % 251).toByte() }
        assertTrue(body.contentEquals(VitroIslandServer.readCapped(java.io.ByteArrayInputStream(body), 1 shl 20, expected = body.size.toLong())))
        // Shorter than declared: what came. Longer: all of it, still under the cap.
        assertEquals(40, VitroIslandServer.readCapped(java.io.ByteArrayInputStream(ByteArray(40)), 1 shl 20, expected = 100).size)
        val long = ByteArray(5_000) { 7 }
        assertTrue(long.contentEquals(VitroIslandServer.readCapped(java.io.ByteArrayInputStream(long), 1 shl 20, expected = 1_000)))
        // A declared length over the cap reads as an unknown one, and fails at the cap.
        try {
            VitroIslandServer.readCapped(java.io.ByteArrayInputStream(ByteArray(3_000)), 2_048, expected = 3_000)
            org.junit.Assert.fail("over the cap")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("over"))
        }
        try {
            VitroIslandServer.readCapped(java.io.ByteArrayInputStream(ByteArray(3_000)), 2_048, expected = 1_000)
            org.junit.Assert.fail("longer than declared and over the cap")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("over"))
        }
    }

    @Test
    fun proxiedBodiesShareOneMemoryBudget() {
        // 32 KiB of room: a 64 KiB body can't be read while it's taken, and what was taken is reported to release.
        val budget = java.util.concurrent.Semaphore(32)
        val held = IntArray(1)
        try {
            VitroIslandServer.readCapped(java.io.ByteArrayInputStream(ByteArray(64 * 1024)), 1 shl 20, budget, held, waitMs = 50)
            org.junit.Assert.fail("the budget should run out")
        } catch (e: IOException) {
            assertEquals("proxy busy", e.message)
        }
        assertEquals(32, held[0])
        assertEquals(0, budget.availablePermits())
        // Within the budget it reads whole.
        val roomy = java.util.concurrent.Semaphore(128)
        val held2 = IntArray(1)
        assertEquals(64 * 1024, VitroIslandServer.readCapped(java.io.ByteArrayInputStream(ByteArray(64 * 1024)), 1 shl 20, roomy, held2).size)
        assertEquals(64, held2[0])
        // Short reads are charged for the bytes they bring, not a whole buffer each: 6 KiB in 1 KiB reads fit in 8.
        val trickle = object : java.io.InputStream() {
            var left = 6 * 1024
            override fun read(): Int = if (left-- > 0) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) return -1
                val n = minOf(1024, len, left); left -= n; return n
            }
        }
        val small = java.util.concurrent.Semaphore(8)
        val held3 = IntArray(1)
        assertEquals(6 * 1024, VitroIslandServer.readCapped(trickle, 1 shl 20, small, held3, waitMs = 50).size)
        assertEquals(6, held3[0])
    }

    @Test
    fun aPathThatLeavesItsPrefixIsNeverForwarded() {
        val base = island.ensureStarted()
        for (p in listOf("/local/../auth/token", "/local/%2e%2e/auth/token", "/local/%2E./auth/token", "/api/./states",
            "/local/a%2fb.js", "/local/a%5Cb.js", "/hacsfiles/x/../../auth/token")) {
            assertFalse(p, VitroIslandServer.proxied(p))
        }
        assertEquals(404, get("$base/local/%2e%2e/auth/token").code)
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
    }

    /** An integration serves its card at a folder of its own (`/<integration>/card.js`), listed as a Lovelace resource. */
    @Test
    fun theDashboardsOwnResourceFoldersAreForwarded() {
        assertEquals(
            setOf("/my_integration_card/", "/root-card.js", "/other_frontend/"),
            VitroIslandServer.resourcePaths(
                listOf(
                    "/my_integration_card/card.js?v=3", "/root-card.js", "$haOrigin/other_frontend/x/y.js",
                    "/local/z.js", // under /local/ already, and listed as its folder like any other
                    "https://cdn.example.com/card.js", "//cdn.example.com/card.js", "http://192.0.2.99:8123/elsewhere/a.js",
                    "/auth/x.js", "/__vitro/island/x.js", "/my_integration_card/../auth/token", "data:text/javascript,1",
                ),
                haOrigin,
            ) - "/local/",
        )

        // The same origin with its default port written, or left out, on either side (RFC 5737 / example names).
        assertEquals(setOf("/a_card/", "/b_card/"), VitroIslandServer.resourcePaths(
            listOf("https://ha.example:443/a_card/x.js", "HTTPS://HA.example/b_card/y.js", "https://ha.example:8443/c_card/z.js",
                "http://ha.example/d_card/w.js"),
            "https://ha.example",
        ))
        assertEquals(setOf("/a_card/", "/b_card/"), VitroIslandServer.resourcePaths(
            listOf("http://192.0.2.10/a_card/x.js", "http://192.0.2.10:80/b_card/y.js", "http://192.0.2.10:8123/c_card/z.js"),
            "http://192.0.2.10:80/",
        ))
        assertEquals(setOf("/c_card/"), VitroIslandServer.resourcePaths(
            listOf("http://192.0.2.10:8123/c_card/z.js", "http://192.0.2.10/a_card/x.js"), "http://192.0.2.10:8123",
        ))

        val resources = listOf("/my_integration_card/card.js?v=3")
        val withResources = VitroIslandServer(session = { haBase to token }, resources = { resources })
        try {
            val b = withResources.ensureStarted()
            fun status(path: String) = get("$b${withResources.capPath}$path", capability = false).code
            assertEquals("forwarded (the fake HA has no such file)", 404, status("/my_integration_card/chunk-1.js"))
            assertEquals(listOf("/my_integration_card/chunk-1.js"), haSeen.map { it.target })
            assertEquals("fake-token-0001".let { "Bearer $it" }, haSeen.single().authorization)
            haSeen.clear()
            for (p in listOf("/my_integration_card", "/other_frontend/a.js", "/my_integration_card/../auth/token",
                "/my_integration_card/%2e%2e/auth/token")) {
                assertEquals(p, 404, status(p))
            }
            assertTrue("Home Assistant heard none of those", haSeen.isEmpty())
        } finally {
            withResources.stop()
        }
    }

    /**
     * #840: a registered resource at an integration's own path, with HA's cache-busting query, loads as a module, and so
     * does what it imports beside it. Another integration's folder, one no resource names, stays refused.
     */
    @Test
    fun aRegisteredResourceAtAnIntegrationsOwnPathLoads() {
        val withResources = VitroIslandServer(session = { haBase to token }, resources = { listOf("/dreame_vacuum/frontend.js?v=1.0.0") })
        try {
            val b = withResources.ensureStarted()
            fun fetch(path: String) = get("$b${withResources.capPath}$path", capability = false)
            val module = fetch("/dreame_vacuum/frontend.js?v=1.0.0")
            assertEquals(200, module.code)
            assertEquals("text/javascript", module.contentType)
            assertEquals(200, fetch("/dreame_vacuum/cards/map.js").code)
            assertEquals(listOf("/dreame_vacuum/frontend.js?v=1.0.0", "/dreame_vacuum/cards/map.js"), haSeen.map { it.target })
            haSeen.clear()
            assertEquals(404, fetch("/other_vacuum/frontend.js").code)
            assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
        } finally {
            withResources.stop()
        }
    }

    @Test
    fun aBridgeNeedsTheCapability() {
        val slot = RecordingSlot()
        val (id, url) = island.registerSlot(slot)
        // Outside the capability: refused, whatever Origin or Referer it writes (anyone can write those).
        for (headers in listOf(
            emptyMap(),
            mapOf("Origin" to "http://evil.example"),
            mapOf("Origin" to "http://127.0.0.1:${island.port}"),
            mapOf("Referer" to url),
        )) {
            try {
                Bridge(id, headers = headers, inside = false).abort()
                throw AssertionError("a bridge outside the capability should be refused ($headers)")
            } catch (e: IOException) {
                assertTrue(e.message, e.message.orEmpty().contains("403"))
            }
        }
        val inside = Bridge(id, headers = mapOf("Origin" to "http://127.0.0.1:${island.port}"))
        try {
            assertEquals("init", inside.line().getString("type"))
        } finally {
            inside.abort()
        }
    }

    @Test
    fun theTokenAndOriginAreReadOnEveryRequest() {
        val base = island.ensureStarted()
        get("$base/local/custom-card.js")
        token = "fake-token-0002"
        get("$base/local/custom-card.js")
        token = null
        get("$base/local/custom-card.js")
        assertEquals(listOf("Bearer fake-token-0001", "Bearer fake-token-0002", null), haSeen.map { it.authorization })

        haBase = null
        assertEquals("no Home Assistant yet", 503, get("$base/local/custom-card.js").code)
        assertEquals(3, haSeen.size)
    }

    @Test
    fun anUpstreamErrorStatusIsPassedOn() {
        assertEquals(404, get(island.ensureStarted() + "/local/missing.js").code)
    }

    @Test
    fun anUnreachableHomeAssistantIs502() {
        haBase = "http://127.0.0.1:1" // nothing listens there
        assertEquals(502, get(island.ensureStarted() + "/local/custom-card.js").code)
    }

    // ---- WebSocket bridge ----

    @Test
    fun webSocketSendsTheInitialPayloadAndRoundTripsLines() {
        val slot = RecordingSlot()
        val (id, _) = island.registerSlot(slot)
        val ws = Bridge(id)
        try {
            val init = ws.line()
            assertEquals("init", init.getString("type"))
            assertEquals("on", init.getJSONObject("states").getString("light.lounge_lamp"))
            await(slot.connected, "onConnected")

            ws.say(JSONObject().put("type", "watch").put("ids", org.json.JSONArray().put("light.lounge_lamp")))
            assertEquals("watch", ws.line().getString("for"))
            ws.say(JSONObject().put("type", "callWs").put("id", 7).put("msg", JSONObject().put("type", "ping")))
            assertEquals("callWs", ws.line().getString("for"))
            ws.say(JSONObject().put("type", "callService").put("domain", "light").put("service", "turn_on"))
            assertEquals("callService", ws.line().getString("for"))

            await(slot.gotMessage, "three messages")
            assertEquals(listOf("watch", "callWs", "callService"), slot.received.map { it.getString("type") })
            assertEquals("light.lounge_lamp", slot.received[0].getJSONArray("ids").getString(0))
            assertEquals(7, slot.received[1].getInt("id"))
            assertEquals("turn_on", slot.received[2].getString("service"))
        } finally {
            ws.abort()
        }
        await(slot.disconnected, "onDisconnected after the client dropped")
    }

    @Test
    fun webSocketToAnUnknownSlotIsRefused() {
        island.ensureStarted()
        try {
            Bridge("s999").abort()
            throw AssertionError("the upgrade should have been refused")
        } catch (e: IOException) {
            // 404 instead of 101; a refused or timed-out connection is a different failure.
            assertTrue("expected a 404, got: ${e.message}", e.message.orEmpty().contains("404"))
        }
    }

    @Test
    fun unregisteringASlotClosesItsSocketAndForgetsThePage() {
        val slot = RecordingSlot()
        val (id, url) = island.registerSlot(slot)
        val ws = Bridge(id)
        try {
            ws.line()
            await(slot.connected, "onConnected")

            island.unregisterSlot(id)

            await(slot.disconnected, "onDisconnected after unregisterSlot")
            assertClosed(ws)
            assertEquals(404, get(url).code)
        } finally {
            ws.abort()
        }
    }

    @Test
    fun stopTearsDownSocketsAndTheListener() {
        val slot = RecordingSlot()
        val (id, _) = island.registerSlot(slot)
        val ws = Bridge(id)
        try {
            ws.line()
            await(slot.connected, "onConnected")

            island.stop()

            await(slot.disconnected, "onDisconnected after stop")
            assertClosed(ws)
            assertEquals(-1, island.port)
            assertNull(island.origin)
            // No request to the old port: another island server in a parallel test can be given the same ephemeral
            // port and serve a slot with the same id and page. That the slot is cleared is checked after the restart below.
        } finally {
            ws.abort()
        }
        // It can start again (on a new port), with no slots left.
        val again = island.ensureStarted()
        assertFalse(get("$again/__vitro/island/$id").code == 200)
    }

    /** An address on the island server's ingress origin ([VitroIslandServer.ingressOrigin]), started by a redirect there. */
    private fun ingressOrigin(): String {
        island.ensureStarted()
        island.ingressOrigin?.let { return it }
        val moved = get(island.ensureStarted() + "/api/hassio_ingress/fake-ingress-token/", capability = false)
        assertEquals(307, moved.code)
        return island.ingressOrigin!!
    }

    /**
     * scrypted-camera-card's route to Scrypted (#1923): HA's ingress, an add-on's pages. Never served from the island
     * origin, which holds the capability and whose proxy adds the panel's token: any path HA would route to ingress
     * (however it is written) goes to an origin of its own, by a redirect that names no capability. HA hears nothing
     * from the island origin for it.
     */
    @Test
    fun ingressOnTheIslandOriginMovesToItsOwn() {
        val base = island.ensureStarted()
        val target = "/api/hassio_ingress/fake-ingress-token/endpoint/@scrypted/core/public/?q=1"
        val moved = get(base + target, capability = false)
        assertEquals(307, moved.code)
        val ingress = island.ingressOrigin!!
        assertTrue(ingress, Regex("http://127\\.0\\.0\\.1:\\d+").matches(ingress))
        assertFalse("its own origin", ingress == base)
        assertEquals(ingress + target, moved.location)
        assertEquals("same-origin", moved.referrerPolicy)
        assertEquals("no-store", moved.cacheControl)

        // From an island page (the capability), with any method: the same, and the address names no capability.
        assertEquals(ingress + target, get(base + target).location)
        val post = get(base + target, "POST", "{}")
        assertEquals(307, post.code)
        assertEquals(ingress + target, post.location)

        // Written another way that HA routes to ingress all the same: never proxied here with the token.
        for (path in listOf(
            "/api/%68assio_ingress/fake-ingress-token/x",
            "/api//hassio_ingress/fake-ingress-token/x",
            "/api/hassio_ingress%2Ffake-ingress-token/x",
            "/api/hassio_ingress/..%2F..%2Fapi/private",
        )) {
            val reply = get(base + path)
            assertEquals(path, 307, reply.code)
            assertFalse(path, reply.location!!.contains(island.capPath))
        }
        assertTrue("Home Assistant heard nothing from the island origin", haSeen.isEmpty())
    }

    /** On its own origin, ingress goes to HA with the page's `ingress_session` cookie alone, and never a token. */
    @Test
    fun theIngressOriginCarriesTheSessionCookieAloneAndNoToken() {
        val ingress = ingressOrigin()
        val cookies = mapOf("Cookie" to "other=1; ingress_session=0123abcdef; x=2")
        val path = "/api/hassio_ingress/fake-ingress-token/endpoint/@scrypted/core/public/?q=1"

        val reply = get(ingress + path, headers = cookies, capability = false)
        assertEquals(200, reply.code)
        assertEquals("{\"addon\":true}", reply.text)
        assertEquals("no-store", reply.cacheControl)
        assertEquals("nosniff", reply.all["x-content-type-options"])
        assertNull("no cookie comes back from HA", reply.setCookie)
        val seen = haSeen.single()
        assertEquals(path, seen.target)
        assertEquals("ingress_session=0123abcdef", seen.cookie)
        assertNull("an add-on never gets the panel's token", seen.authorization)
        haSeen.clear()

        // engine.io's polling POSTs too, with their bodies.
        val post = get(ingress + path, "POST", "{\"a\":1}", headers = cookies, capability = false)
        assertEquals(200, post.code)
        assertEquals("ingress_session=0123abcdef", haSeen.single().cookie)
        assertEquals("{\"a\":1}", haSeen.single().body)
        assertNull(haSeen.single().authorization)
    }

    /** An add-on's page loaded there (an iframe) loads its own files from there, with the cookie. */
    @Test
    fun aPageOnTheIngressOriginLoadsItsOwnFiles() {
        val ingress = ingressOrigin()
        val reply = get(
            "$ingress/api/hassio_ingress/fake-ingress-token/app.js",
            headers = mapOf("Cookie" to "ingress_session=0123abcdef", "Referer" to "$ingress/api/hassio_ingress/fake-ingress-token/"),
            capability = false,
        )
        assertEquals(200, reply.code)
        assertEquals("export {};", reply.text)
        assertEquals("ingress_session=0123abcdef", haSeen.single().cookie)
        assertNull(haSeen.single().authorization)
    }

    /**
     * What a page on the ingress origin can't do: reach anything there but ingress (HA's API, the island's pages, the
     * capability), however the path is written, or the island origin's proxy with its address as the Referer. HA
     * hears nothing of it, and never a token.
     */
    @Test
    fun aPageOnTheIngressOriginReachesNothingElse() {
        val ingress = ingressOrigin()
        val (_, url) = island.registerSlot(RecordingSlot())
        val base = island.ensureStarted()
        val page = mapOf("Cookie" to "ingress_session=0123abcdef", "Referer" to "$ingress/api/hassio_ingress/fake-ingress-token/")
        for (path in listOf(
            "/api/private",
            "/api/camera_proxy/cam",
            "/local/custom-card.js",
            "${island.capPath}/api/private",
            url.removePrefix(base),
            "/__vitro/icon/mdi:home",
            "/api/hassio_ingress/..%2F..%2Fapi/private",
            "/api/hassio_ingress/%2e%2e/%2e%2e/api/private",
            "/api/hassio_ingress/fake-ingress-token/../../private",
            "/api/%68assio_ingress/fake-ingress-token/x",
            "/api//hassio_ingress/fake-ingress-token/x",
            "/api/hassio_ingress/fake-ingress-token%2F..%2F..%2Fprivate",
            "/api/hassio_ingress/fake-ingress-token\\..\\..\\private",
        )) {
            for (method in listOf("GET", "POST")) {
                val reply = get(ingress + path, method, if (method == "POST") "{}" else null, headers = page, capability = false)
                assertTrue("$method $path: ${reply.code}", reply.code in 400..499)
                assertFalse("$method $path", reply.text.contains(island.capPath))
            }
        }
        // The island origin's proxy, asked from there: refused.
        assertEquals(403, get("$base/api/private", headers = page, capability = false).code)
        assertEquals(403, get("$base/api/services/light/turn_on", "POST", "{}", headers = page, capability = false).code)
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
    }

    /** HA's redirects are followed within ingress only, with the cookie; one out of it is refused, never with a token. */
    @Test
    fun theIngressOriginFollowsRedirectsWithinIngressOnly() {
        val ingress = ingressOrigin()
        val cookies = mapOf("Cookie" to "ingress_session=0123abcdef")
        assertEquals(200, get("$ingress/api/hassio_ingress/fake-ingress-token/hop", headers = cookies, capability = false).code)
        assertEquals(listOf("/api/hassio_ingress/fake-ingress-token/hop", "/api/hassio_ingress/fake-ingress-token/x"), haSeen.map { it.target })
        assertEquals(listOf<String?>("ingress_session=0123abcdef", "ingress_session=0123abcdef"), haSeen.map { it.cookie })
        assertEquals(listOf<String?>(null, null), haSeen.map { it.authorization })
        haSeen.clear()

        assertEquals(502, get("$ingress/api/hassio_ingress/fake-ingress-token/away", headers = cookies, capability = false).code)
        assertEquals(listOf("/api/hassio_ingress/fake-ingress-token/away"), haSeen.map { it.target })
    }

    /**
     * A request as a browser writes it, on a socket: `Origin` and the preflight's headers are ones HttpURLConnection
     * won't send. Gives the status code and the answer's headers by lowercase name.
     */
    private fun raw(origin: String, method: String, path: String, headers: Map<String, String>): Pair<Int, Map<String, String>> {
        val port = origin.substringAfterLast(':').toInt()
        java.net.Socket(loopback, port).use { s ->
            s.soTimeout = 5_000
            val req = StringBuilder("$method $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n")
            headers.forEach { (k, v) -> req.append(k).append(": ").append(v).append("\r\n") }
            s.getOutputStream().write(req.append("\r\n").toString().toByteArray())
            val lines = s.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
            val code = lines.first().split(' ')[1].toInt()
            return code to lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        }
    }

    /** The island origin, and it alone, reads the ingress origin's answers: the card's own requests, with credentials. */
    @Test
    fun onlyTheIslandOriginReadsIngressAnswers() {
        val ingress = ingressOrigin()
        val base = island.ensureStarted()
        val path = "/api/hassio_ingress/fake-ingress-token/x"
        val (code, mine) = raw(ingress, "GET", path, mapOf("Origin" to base, "Cookie" to "ingress_session=0123abcdef"))
        assertEquals(200, code)
        assertEquals(base, mine["access-control-allow-origin"])
        assertEquals("true", mine["access-control-allow-credentials"])
        assertEquals("ingress_session=0123abcdef", haSeen.single().cookie)

        val (pre, preflight) = raw(
            ingress, "OPTIONS", path,
            mapOf("Origin" to base, "Access-Control-Request-Method" to "POST", "Access-Control-Request-Headers" to "content-type, x-requested-with"),
        )
        assertEquals(204, pre)
        assertEquals(base, preflight["access-control-allow-origin"])
        assertEquals("content-type, x-requested-with", preflight["access-control-allow-headers"])
        assertTrue(preflight["access-control-allow-methods"].orEmpty().contains("POST"))
        assertEquals("a preflight asks HA nothing", 1, haSeen.size)

        for (other in listOf("http://evil.example", "http://127.0.0.1:1", "null", ingress)) {
            assertNull(other, raw(ingress, "GET", path, mapOf("Origin" to other)).second["access-control-allow-origin"])
            assertEquals(other, 403, raw(ingress, "OPTIONS", path, mapOf("Origin" to other, "Access-Control-Request-Method" to "POST")).first)
        }
    }

    /** An ingress_session that isn't a plain token (another cookie smuggled in its value) isn't sent. */
    @Test
    fun aMalformedIngressSessionIsDropped() {
        val path = "${ingressOrigin()}/api/hassio_ingress/fake-ingress-token/x"
        for (cookie in listOf(
            "ingress_session=a,b=c",
            "ingress_session=\"abc\"",
            "ingress_session=",
            "ingress_session=${"a".repeat(1025)}",
            "Ingress_Session=abc",
            "other=1",
        )) {
            assertEquals(cookie, 200, get(path, headers = mapOf("Cookie" to cookie), capability = false).code)
            assertNull(cookie, haSeen.single().cookie)
            assertNull(cookie, haSeen.single().authorization)
            haSeen.clear()
        }
        // Two of them: the first is what a browser sends for the most specific path; only it goes.
        get(path, headers = mapOf("Cookie" to "ingress_session=abc1; ingress_session=abc2"), capability = false)
        assertEquals("ingress_session=abc1", haSeen.single().cookie)
    }

    /** Every other path of the island origin still hears no cookie, ingress_session included, and keeps its token. */
    @Test
    fun noOtherPathCarriesACookie() {
        val (_, url) = island.registerSlot(RecordingSlot())
        val base = island.ensureStarted()
        val cookies = mapOf("Cookie" to "ingress_session=0123abcdef; other=1")
        assertEquals(200, get("$base/api/camera_proxy/cam", headers = cookies).code)
        assertEquals(200, get("$base/local/custom-card.js", headers = cookies).code)
        assertEquals(200, get("$base/api/services/light/turn_on", "POST", "{}", headers = cookies + ("Referer" to url), capability = false).code)
        assertEquals(listOf<String?>(null, null, null), haSeen.map { it.cookie })
        assertEquals(listOf<String?>("Bearer fake-token-0001", "Bearer fake-token-0001", "Bearer fake-token-0001"), haSeen.map { it.authorization })
    }

    /** The ingress origin answers only its own name, as the island origin does (DNS rebinding). */
    @Test
    fun theIngressOriginAnswersOnlyItsOwnHost() {
        val port = ingressOrigin().substringAfterLast(':').toInt()
        java.net.Socket(loopback, port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write("GET /api/hassio_ingress/fake-ingress-token/x HTTP/1.1\r\nHost: rebound.example:$port\r\n\r\n".toByteArray())
            val status = s.getInputStream().bufferedReader().readLine()
            assertTrue(status, status.startsWith("HTTP/1.1 421"))
        }
        assertTrue(haSeen.isEmpty())
    }

    /**
     * A request that names another host (an absolute target, a `//host` one) is refused on the ingress origin, and one
     * whose path holds an `@` goes to Home Assistant, at that path: the scheme, host and port are always HA's.
     */
    @Test
    fun theIngressOriginOnlyEverAsksHomeAssistant() {
        val ingress = ingressOrigin()
        for (target in listOf(
            "http://evil.example/api/hassio_ingress/fake-ingress-token/x",
            "http://127.0.0.1:1/api/hassio_ingress/fake-ingress-token/x",
            "//evil.example/api/hassio_ingress/fake-ingress-token/x",
            "/api/hassio_ingress@evil.example/x",
        )) {
            val (code, _) = raw(ingress, "GET", target, mapOf("Cookie" to "ingress_session=0123abcdef"))
            assertTrue("$target: $code", code in 400..499)
        }
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())

        val (code, _) = raw(ingress, "GET", "/api/hassio_ingress/fake-ingress-token/x@evil.example/y", mapOf("Cookie" to "ingress_session=0123abcdef"))
        assertEquals(200, code)
        assertEquals("/api/hassio_ingress/fake-ingress-token/x@evil.example/y", haSeen.single().target)
    }

    /** A WebSocket client for [origin] (the island's or the ingress one), at the raw [target]. [status] is the answer's first line. */
    private inner class WsClient(origin: String, target: String, headers: Map<String, String> = emptyMap(), protocol: String? = null) {
        private val port = origin.substringAfterLast(':').toInt()
        private val sock = java.net.Socket(loopback, port).apply { soTimeout = 5_000 }
        private val input = java.io.BufferedInputStream(sock.getInputStream())
        private val out = sock.getOutputStream()
        val status: String
        val answer = HashMap<String, String>()

        init {
            val req = StringBuilder("GET $target HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n")
                .append("Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n")
                .append("Sec-WebSocket-Version: 13\r\n")
            protocol?.let { req.append("Sec-WebSocket-Protocol: ").append(it).append("\r\n") }
            headers.forEach { (k, v) -> req.append(k).append(": ").append(v).append("\r\n") }
            out.write(req.append("\r\n").toString().toByteArray()); out.flush()
            status = readLine()
            while (true) {
                val h = readLine()
                if (h.isEmpty()) break
                answer[h.substringBefore(':').trim().lowercase()] = h.substringAfter(':').trim()
            }
        }

        val upgraded get() = status.startsWith("HTTP/1.1 101")

        private fun readLine(): String {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0 || c == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(c.toChar())
            }
        }

        /** The next text message, or null once the other end closed. */
        fun receive(): String? {
            while (true) {
                val b0 = input.read(); if (b0 < 0) return null
                val b1 = input.read(); if (b1 < 0) return null
                var len = (b1 and 0x7f).toLong()
                if (len == 126L) len = ((input.read() shl 8) or input.read()).toLong()
                val payload = ByteArray(len.toInt())
                var got = 0
                while (got < payload.size) { val n = input.read(payload, got, payload.size - got); if (n < 0) return null; got += n }
                when (b0 and 0x0f) {
                    0x1 -> return String(payload, Charsets.UTF_8)
                    0x8 -> return null
                }
            }
        }

        fun say(text: String) {
            val payload = text.toByteArray()
            val mask = byteArrayOf(9, 8, 7, 6)
            out.write(byteArrayOf(0x81.toByte(), (0x80 or payload.size).toByte()) + mask)
            out.write(ByteArray(payload.size) { (payload[it].toInt() xor mask[it and 3].toInt()).toByte() })
            out.flush()
        }

        fun close() = runCatching { sock.close() }
    }

    /**
     * scrypted-camera-card's engine.io socket through HA's ingress (#1923, part 3): on the ingress origin, from the
     * island page (its Origin the island's) or an add-on's page there, it's tunneled to HA with the page's
     * `ingress_session` cookie alone and never a token, its frames both ways untouched.
     */
    @Test
    fun anIngressWebSocketIsTunneledWithItsSessionCookieAlone() {
        val ingress = ingressOrigin()
        val base = island.ensureStarted()
        val target = "/api/hassio_ingress/fake-ingress-token/ws?EIO=4&transport=websocket"
        for (origin in listOf(base, ingress)) {
            val ws = WsClient(ingress, target, mapOf("Origin" to origin, "Cookie" to "other=1; ingress_session=0123abcdef"), protocol = "chat, other")
            try {
                assertTrue("$origin: ${ws.status}", ws.upgraded)
                assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", ws.answer["sec-websocket-accept"])
                assertEquals("the protocol HA chose", "chat", ws.answer["sec-websocket-protocol"])
                ws.say("2probe\n")
                assertEquals("echo:2probe\n", ws.receive())
                ws.say("again\n")
                assertEquals("echo:again\n", ws.receive())
            } finally {
                ws.close()
            }
            val seen = haSeen.single()
            assertEquals(target, seen.target)
            assertEquals("ingress_session=0123abcdef", seen.cookie)
            assertNull("an add-on never gets the panel's token", seen.authorization)
            haSeen.clear()
        }
    }

    /**
     * What gets no socket on the ingress origin: a page of another origin (a cross-site page can't ride the cookie), a
     * socket without a session, a target naming another host, a path that isn't ingress. HA hears nothing of them.
     */
    @Test
    fun anIngressWebSocketFromAnotherOriginOrWithoutASessionIsRefused() {
        val ingress = ingressOrigin()
        val base = island.ensureStarted()
        val target = "/api/hassio_ingress/fake-ingress-token/ws"
        val session = "ingress_session=0123abcdef"
        val refusals = listOf(
            target to mapOf("Cookie" to session),
            target to mapOf("Cookie" to session, "Origin" to "http://evil.example"),
            target to mapOf("Cookie" to session, "Origin" to "http://127.0.0.1:1"),
            target to mapOf("Cookie" to session, "Origin" to "null"),
            target to mapOf("Origin" to base),
            target to mapOf("Origin" to base, "Cookie" to "ingress_session=a,b"),
            "http://evil.example$target" to mapOf("Cookie" to session, "Origin" to base),
            "//evil.example$target" to mapOf("Cookie" to session, "Origin" to base),
            "/api/echo_ws" to mapOf("Cookie" to session, "Origin" to base),
            "${island.capPath}/api/echo_ws" to mapOf("Cookie" to session, "Origin" to base),
            "/api/hassio_ingress/..%2F..%2Fapi/echo_ws" to mapOf("Cookie" to session, "Origin" to base),
        )
        for ((t, headers) in refusals) {
            val ws = WsClient(ingress, t, headers)
            ws.close()
            assertFalse("$t $headers: ${ws.status}", ws.upgraded)
            assertTrue("$t $headers: ${ws.status}", Regex("HTTP/1.1 4\\d\\d .*").matches(ws.status))
        }
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
    }

    /** A socket HA turns down: the page hears HA's answer, never a 101. */
    @Test
    fun anIngressWebSocketHomeAssistantRefusesIsNotUpgraded() {
        val ingress = ingressOrigin()
        val ws = WsClient(ingress, "/api/hassio_ingress/other-token/ws", mapOf("Origin" to island.ensureStarted(), "Cookie" to "ingress_session=0123abcdef"))
        ws.close()
        assertEquals("HTTP/1.1 404 Not Found", ws.status)
        assertEquals("/api/hassio_ingress/other-token/ws", haSeen.single().target)
    }

    /**
     * The island origin tunnels no WebSocket to Home Assistant: one to ingress is sent to the ingress origin (which a
     * socket doesn't follow: the island page opens it there itself), and one to HA's API, with the capability or not,
     * is refused rather than asked of HA as a plain request.
     */
    @Test
    fun theIslandOriginTunnelsNoWebSocket() {
        val (_, url) = island.registerSlot(RecordingSlot())
        val base = island.ensureStarted()
        val ingressWs = WsClient(base, "/api/hassio_ingress/fake-ingress-token/ws", mapOf("Origin" to base, "Cookie" to "ingress_session=0123abcdef"))
        ingressWs.close()
        assertTrue(ingressWs.status, ingressWs.status.startsWith("HTTP/1.1 307"))
        for ((t, headers) in listOf(
            "${island.capPath}/api/echo_ws" to mapOf("Origin" to base),
            "/api/echo_ws" to mapOf("Origin" to base, "Referer" to url),
            "${island.capPath}/local/echo_ws" to emptyMap(),
        )) {
            val ws = WsClient(base, t, headers)
            ws.close()
            assertFalse("$t: ${ws.status}", ws.upgraded)
            assertTrue("$t: ${ws.status}", Regex("HTTP/1.1 4\\d\\d .*").matches(ws.status))
        }
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
    }

    /**
     * The ingress origin asks only the configured Home Assistant, parsed once: `http` or `https`, a host and a port.
     * An address that is anything else (another scheme, a user, a path, a query) gets nothing asked of it, by a
     * request or a socket; plain `http` is plain only to the address configured as such.
     */
    @Test
    fun theIngressOriginAsksNothingOfAnAddressThatIsntHomeAssistants() {
        val ingress = ingressOrigin()
        val base = island.ensureStarted()
        val port = ha.localPort
        for (bad in listOf(
            "ftp://127.0.0.1:$port", "file:///etc", "jar:http://127.0.0.1:$port/x!/", "http://user@127.0.0.1:$port",
            "http://127.0.0.1:$port/some/path", "http://127.0.0.1:$port?x=1", "http://127.0.0.1:$port#f", "http://:$port", "not a url",
        )) {
            haBase = bad
            val reply = get("$ingress/api/hassio_ingress/fake-ingress-token/x", headers = mapOf("Cookie" to "ingress_session=0123abcdef"), capability = false)
            assertEquals(bad, 503, reply.code)
            val ws = WsClient(ingress, "/api/hassio_ingress/fake-ingress-token/ws", mapOf("Origin" to base, "Cookie" to "ingress_session=0123abcdef"))
            ws.close()
            assertTrue("$bad: ${ws.status}", ws.status.startsWith("HTTP/1.1 503"))
        }
        assertTrue("Home Assistant heard nothing", haSeen.isEmpty())
        // As configured, http or https, with or without its trailing slash.
        for (good in listOf("http://127.0.0.1:$port", "http://127.0.0.1:$port/", "https://homeassistant.local:8123", "http://homeassistant.local")) {
            assertEquals(good, good.trimEnd('/'), dev.glassworks.engine.vitro.island.IslandIngressServer.haHome(good).toString())
        }
    }

    /**
     * An ingress query reaches HA as the page sent it: a key given twice stays twice, an escape stays as written. So does
     * the island origin's redirect there.
     */
    @Test
    fun anIngressQueryGoesAsItWasSent() {
        val ingress = ingressOrigin()
        val target = "/api/hassio_ingress/fake-ingress-token/x?item=a&item=b&q=a%20b&e="
        assertEquals(200, get(ingress + target, headers = mapOf("Cookie" to "ingress_session=0123abcdef"), capability = false).code)
        assertEquals(target, haSeen.single().raw)
        val base = island.ensureStarted()
        assertEquals(ingress + target, get(base + target, capability = false).location)
        assertEquals(ingress + target, get(base + island.capPath + target, capability = false).location)
    }

    /**
     * HA's redirect of a POST within ingress goes back to the page, at the same path on the ingress origin: the browser
     * goes on. One out of ingress is refused, as a GET's is.
     */
    @Test
    fun aPostsRedirectWithinIngressGoesBackToThePage() {
        val ingress = ingressOrigin()
        val cookies = mapOf("Cookie" to "ingress_session=0123abcdef")
        val hop = get("$ingress/api/hassio_ingress/fake-ingress-token/hop", "POST", "{}", headers = cookies, capability = false)
        assertEquals(302, hop.code)
        assertEquals("$ingress/api/hassio_ingress/fake-ingress-token/x", hop.location)
        assertEquals("not followed here", listOf("/api/hassio_ingress/fake-ingress-token/hop"), haSeen.map { it.target })
        assertEquals(502, get("$ingress/api/hassio_ingress/fake-ingress-token/away", "POST", "{}", headers = cookies, capability = false).code)
    }

    /**
     * Stopped with its owner, the ingress origin stays stopped: a request still in flight can't start it again (it gets
     * a 503). The owner starting again reopens it.
     */
    @Test
    fun theIngressOriginStaysStoppedWithItsOwner() {
        val alone = dev.glassworks.engine.vitro.island.IslandIngressServer({ null }, { haBase })
        alone.ensureStarted()
        alone.stop()
        assertEquals(503, alone.redirect("/api/hassio_ingress/fake-ingress-token/x").status)
        assertNull("not started again", alone.origin)
        alone.reopen()
        assertEquals(307, alone.redirect("/api/hassio_ingress/fake-ingress-token/x").status)
        alone.stop()

        ingressOrigin()
        island.stop()
        assertNull(island.ingressOrigin)
        val base = island.ensureStarted()
        assertEquals(307, get("$base/api/hassio_ingress/fake-ingress-token/x", capability = false).code)
        assertNotNull("started again with its owner", island.ingressOrigin)
    }

    /**
     * A queued island POST accepted during user A's sign-in must never execute with user B's token after
     * a sign-in replacement while all workers were busy (#4789).
     */
    @Test
    fun aQueuedIslandPostNeverRunsAsTheReplacementUser() {
        val slowEntered = CountDownLatch(1)
        val releaseSlow = CountDownLatch(1)
        val postSeen = CopyOnWriteArrayList<String?>()
        val fakeHa = HttpServer(0, { req ->
            when {
                req.path == "/api/slow" -> {
                    slowEntered.countDown()
                    releaseSlow.await(10, TimeUnit.SECONDS)
                    HttpResponse.text(200, "ok")
                }
                req.path == "/api/services/lock/unlock" -> {
                    postSeen += req.headers["authorization"]
                    HttpResponse.text(200, "[]")
                }
                else -> HttpResponse.text(404, "not found")
            }
        }, bindAddress = loopback, workers = 2)
        fakeHa.start()
        val origin = "http://127.0.0.1:${fakeHa.localPort}"
        val sessionRef = java.util.concurrent.atomic.AtomicReference(Triple<String?, String?, Long?>(origin, "tok-A", 1L))
        val acceptedCount = java.util.concurrent.atomic.AtomicInteger(0)
        val postAccepted = CountDownLatch(1)
        val oneWorker = VitroIslandServer(
            session = { sessionRef.get().let { it.first to it.second } },
            sessionId = {
                val s = sessionRef.get()
                if (acceptedCount.incrementAndGet() >= 3) postAccepted.countDown()
                s
            },
            workers = 1,
        )
        try {
            val base = oneWorker.ensureStarted()
            // 1. Occupy the single worker with a slow GET for user A.
            val slowDone = CountDownLatch(1)
            val tSlow = Thread {
                val r = get("$base${oneWorker.capPath}/api/slow", capability = false)
                assertEquals(200, r.code)
                slowDone.countDown()
            }.apply { isDaemon = true; start() }
            assertTrue("slow GET entered HA", slowEntered.await(5, TimeUnit.SECONDS))

            // 2. While the single worker is busy, user A sends a POST: HttpServer accepts it with acceptedTag = 1L and queues it.
            val postCode = java.util.concurrent.atomic.AtomicInteger(-1)
            val postDone = CountDownLatch(1)
            val tPost = Thread {
                val r = get("$base${oneWorker.capPath}/api/services/lock/unlock", method = "POST", body = "{}", capability = false)
                postCode.set(r.code)
                postDone.countDown()
            }.apply { isDaemon = true; start() }
            assertTrue("POST was accepted under user A's sign-in", postAccepted.await(5, TimeUnit.SECONDS))

            // 3. Before the worker picks up A's queued POST, user B replaces user A.
            sessionRef.set(Triple(origin, "tok-B", 2L))
            releaseSlow.countDown()

            assertTrue(slowDone.await(5, TimeUnit.SECONDS))
            assertTrue(postDone.await(5, TimeUnit.SECONDS))
            tSlow.join(2_000); tPost.join(2_000)
            assertEquals("queued POST from A must be rejected with 401 after switch to B", 401, postCode.get())
            assertTrue("queued POST must never reach HA with B's token: $postSeen", postSeen.isEmpty())
        } finally {
            releaseSlow.countDown()
            oneWorker.stop()
            fakeHa.stop()
        }
    }

    @Test
    fun rangeAndIfRangeHeadersReturn206And416WithoutLeakingExtraHeaders() {
        val seenHeaders = CopyOnWriteArrayList<Map<String, String>>()
        val mediaHa = HttpServer(0, { req ->
            seenHeaders += req.headers
            val data = "0123456789".toByteArray(Charsets.US_ASCII)
            when (req.headers["range"]) {
                "bytes=2-5" -> HttpResponse(
                    206,
                    mapOf(
                        "Content-Type" to "video/mp4",
                        "Content-Range" to "bytes 2-5/10",
                        "Accept-Ranges" to "bytes",
                        "Set-Cookie" to "secret=1",
                        "X-Upstream-Secret" to "leak",
                    ),
                    data.copyOfRange(2, 6),
                )
                "bytes=99-120" -> HttpResponse(
                    416,
                    mapOf(
                        "Content-Type" to "text/plain",
                        "Content-Range" to "bytes */10",
                        "Set-Cookie" to "secret=2",
                    ),
                    ByteArray(0),
                )
                else -> HttpResponse(200, mapOf("Content-Type" to "video/mp4", "Accept-Ranges" to "bytes"), data)
            }
        }, bindAddress = loopback, workers = 2)
        mediaHa.start()
        val mediaServer = VitroIslandServer(haBase = { "http://127.0.0.1:${mediaHa.localPort}" }, accessToken = { "fake-tok" })
        try {
            val base = mediaServer.ensureStarted()
            val c206 = (URL("$base${mediaServer.capPath}/api/media/clip.mp4").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=2-5")
                setRequestProperty("If-Range", "\"v1\"")
            }
            try {
                assertEquals(206, c206.responseCode)
                assertEquals("2345", String(c206.inputStream.readBytes(), Charsets.US_ASCII))
                assertEquals("bytes 2-5/10", c206.getHeaderField("Content-Range"))
                assertEquals("bytes", c206.getHeaderField("Accept-Ranges"))
                assertEquals("no-store", c206.getHeaderField("Cache-Control"))
                assertEquals("same-origin", c206.getHeaderField("Referrer-Policy"))
                assertNull("must not forward Set-Cookie", c206.getHeaderField("Set-Cookie"))
                assertNull("must not forward arbitrary upstream headers", c206.getHeaderField("X-Upstream-Secret"))
                assertNull("must not echo Authorization", c206.getHeaderField("Authorization"))
            } finally {
                c206.disconnect()
            }
            assertEquals("bytes=2-5", seenHeaders.last()["range"])
            assertEquals("\"v1\"", seenHeaders.last()["if-range"])
            assertEquals("Bearer fake-tok", seenHeaders.last()["authorization"])

            val full = get("$base${mediaServer.capPath}/api/media/clip.mp4", capability = false,
                headers = mapOf("Range" to "bytes=1-", "If-Range" to "\"old\""))
            assertEquals("a stale If-Range returns the whole file", 200, full.code)
            assertEquals("0123456789", String(full.body, Charsets.US_ASCII))

            get("$base${mediaServer.capPath}/api/media/clip.mp4", method = "HEAD", capability = false,
                headers = mapOf("Range" to "bytes=2-5", "If-Range" to "\"v1\""))
            assertNull(seenHeaders.last()["range"])
            assertNull(seenHeaders.last()["if-range"])

            val c416 = (URL("$base${mediaServer.capPath}/api/media/clip.mp4").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=99-120")
            }
            try {
                assertEquals(416, c416.responseCode)
                assertEquals("bytes */10", c416.getHeaderField("Content-Range"))
                assertNull(c416.getHeaderField("Set-Cookie"))
            } finally {
                c416.disconnect()
            }
        } finally {
            mediaServer.stop()
            mediaHa.stop()
        }
    }

    @Test
    fun openEndedRangeLargerThanTheProxyBudgetStreamsWithItsLength() {
        val block = ByteArray(64 * 1024) { 42 }
        val blocks = VitroIslandServer.MAX_PROXY_BODY * 2 / block.size + 1
        val length = block.size * blocks
        val media = HttpServer(0, { req ->
            val partial = req.headers["range"] == "bytes=1-" && req.headers["if-range"] == null
            // A stale If-Range must also work when HA doesn't identify the file as video.
            val type = if ("if-range" in req.headers) "application/octet-stream" else "video/mp4"
            val headers = mutableMapOf("Content-Type" to type, "Connection" to "close")
            headers["Content-Length"] = (if (partial) length else length + 1).toString()
            if (partial) headers["Content-Range"] = "bytes 1-$length/${length + 1}"
            HttpResponse(if (partial) 206 else 200, headers, ByteArray(0), HttpResponse.Upgrade(0) { _, out ->
                if (!partial) out.write(0)
                repeat(blocks) { out.write(block) }
            })
        }, bindAddress = loopback)
        media.start()
        haBase = "http://127.0.0.1:${media.localPort}"
        val url = URL("${island.ensureStarted()}${island.capPath}/api/media/movie")
        fun checkVideo(range: Boolean, stale: Boolean, status: Int, size: Int) {
            val c = url.openConnection() as HttpURLConnection
            try {
                c.readTimeout = 10_000
                if (range) c.setRequestProperty("Range", "bytes=1-")
                if (stale) c.setRequestProperty("If-Range", "\"old\"")
                assertEquals(status, c.responseCode)
                assertEquals(size, c.contentLength)
                assertEquals(if (status == 206) "bytes 1-$length/${length + 1}" else null, c.getHeaderField("Content-Range"))
                c.inputStream.use { input ->
                    var received = 0
                    val buffer = ByteArray(block.size)
                    while (true) {
                        val n = input.read(buffer)
                        if (n == -1) break
                        received += n
                    }
                    assertEquals(size, received)
                }
            } finally {
                c.disconnect()
            }
        }
        try {
            checkVideo(range = true, stale = false, status = 206, size = length)
            checkVideo(range = true, stale = true, status = 200, size = length + 1)
            checkVideo(range = false, stale = false, status = 200, size = length + 1)
        } finally {
            media.stop()
        }
    }

    @Test
    fun audioWithoutALengthReachesThePageBeforeUpstreamFinishes() {
        val finish = CountDownLatch(1)
        val media = HttpServer(0, {
            HttpResponse(200, mapOf("Content-Type" to "audio/ogg", "Connection" to "close"),
                ByteArray(0), HttpResponse.Upgrade(0) { _, out ->
                    out.write(42)
                    out.flush()
                    finish.await(10, TimeUnit.SECONDS)
                })
        }, bindAddress = loopback)
        media.start()
        haBase = "http://127.0.0.1:${media.localPort}"
        val c = URL("${island.ensureStarted()}${island.capPath}/api/media/live").openConnection() as HttpURLConnection
        try {
            c.readTimeout = 3_000
            assertEquals(200, c.responseCode)
            assertEquals(-1, c.contentLength)
            assertEquals(42, c.inputStream.read())
        } finally {
            finish.countDown()
            c.disconnect()
            media.stop()
        }
    }

    @Test
    fun mjpegStreamDeliversFramesWithoutBufferingSurvivesSlowTimeoutsAndClosesUpstreamOnClientClose() {
        val sendFrame2 = CountDownLatch(1)
        val upstreamClosed = CountDownLatch(1)
        val streamHa = HttpServer(0, { req ->
            if (req.path != "/api/camera_proxy_stream/cam") return@HttpServer HttpResponse.text(404, "no")
            HttpResponse(
                200,
                mapOf(
                    "Content-Type" to "multipart/x-mixed-replace; boundary=frame",
                    "Set-Cookie" to "secret=1",
                    "X-Secret" to "nope",
                    "Connection" to "close",
                ),
                ByteArray(0),
                HttpResponse.Upgrade(0) { inp, out ->
                    try {
                        out.write("--frame\r\nContent-Type: image/jpeg\r\n\r\nFRAME1\r\n".toByteArray(Charsets.US_ASCII))
                        out.flush()
                        assertTrue("client read frame 1 before frame 2 was sent", sendFrame2.await(5, TimeUnit.SECONDS))
                        // Pause longer than the server's proxy readTimeout (120 ms) to verify slow alive streams stay open.
                        Thread.sleep(360)
                        out.write("--frame\r\nContent-Type: image/jpeg\r\n\r\nFRAME2\r\n".toByteArray(Charsets.US_ASCII))
                        out.flush()
                        // Stay silent until the proxy disconnects upstream when the client closes.
                        while (inp.read() >= 0) {}
                    } catch (_: IOException) {
                    } finally {
                        upstreamClosed.countDown()
                    }
                },
            )
        }, bindAddress = loopback, workers = 2, upgradeThreads = 4)
        streamHa.start()
        val srv = VitroIslandServer(
            session = { "http://127.0.0.1:${streamHa.localPort}" to "fake-tok" },
            proxyReadTimeoutMs = 120,
        )
        try {
            val base = srv.ensureStarted()
            val conn = (URL("$base${srv.capPath}/api/camera_proxy_stream/cam").openConnection() as HttpURLConnection).apply {
                readTimeout = 5_000
            }
            assertEquals(200, conn.responseCode)
            assertEquals("multipart/x-mixed-replace; boundary=frame", conn.contentType)
            assertEquals("no-store", conn.getHeaderField("Cache-Control"))
            assertEquals("same-origin", conn.getHeaderField("Referrer-Policy"))
            assertNull("must not forward Set-Cookie", conn.getHeaderField("Set-Cookie"))
            assertNull("must not forward extra headers", conn.getHeaderField("X-Secret"))
            assertEquals("stream must not buffer with Content-Length", -1, conn.contentLength)

            val reader = conn.inputStream.bufferedReader(Charsets.US_ASCII)
            val firstLines = buildString {
                repeat(4) { append(reader.readLine()).append('\n') }
            }
            assertTrue("frame 1 arrived immediately while stream is still open: $firstLines", "FRAME1" in firstLines)
            sendFrame2.countDown()

            val secondLines = buildString {
                repeat(4) { append(reader.readLine()).append('\n') }
            }
            assertTrue("frame 2 arrived after >3x readTimeout pause: $secondLines", "FRAME2" in secondLines)

            // Client closes while upstream is completely silent -> upstream must be disconnected promptly.
            conn.disconnect()
            assertTrue("upstream closed promptly after client closed", upstreamClosed.await(3, TimeUnit.SECONDS))
        } finally {
            sendFrame2.countDown()
            srv.stop()
            streamHa.stop()
        }
    }

    @Test
    fun mjpegStreamCapsConcurrencyAndClosesUpstreamOnSignOutAndStop() {
        val activeUpstreams = java.util.concurrent.atomic.AtomicInteger(0)
        val cameraRequests = java.util.concurrent.atomic.AtomicInteger()
        val allClosedAfterSignOut = CountDownLatch(8)
        val stopClosed = CountDownLatch(1)
        val phase = java.util.concurrent.atomic.AtomicInteger(0)
        val streamHa = HttpServer(0, { req ->
            when (req.path) {
                "/api/states" -> HttpResponse.text(200, "[]")
                "/hacsfiles/card.js" -> HttpResponse(
                    200, mapOf("Content-Type" to "application/javascript", "Connection" to "close"), ByteArray(0),
                    HttpResponse.Upgrade(0) { _, out -> out.write("export default 42".toByteArray()) },
                )
                "/api/camera_proxy_stream/away" -> HttpResponse(302, mapOf("Location" to "http://192.0.2.99:9999/stream"), ByteArray(0))
                "/api/camera_proxy_stream/cam" -> HttpResponse(
                    200,
                    mapOf("Content-Type" to "multipart/x-mixed-replace; boundary=f", "Connection" to "close"),
                    ByteArray(0),
                    HttpResponse.Upgrade(0) { inp, out ->
                        cameraRequests.incrementAndGet()
                        activeUpstreams.incrementAndGet()
                        try {
                            out.write("--f\r\n\r\nOK\r\n".toByteArray(Charsets.US_ASCII))
                            out.flush()
                            while (inp.read() >= 0) {}
                        } catch (_: IOException) {
                        } finally {
                            activeUpstreams.decrementAndGet()
                            if (phase.get() == 0) allClosedAfterSignOut.countDown() else stopClosed.countDown()
                        }
                    },
                )
                else -> HttpResponse.text(404, "no")
            }
        }, bindAddress = loopback, workers = 4, upgradeThreads = 16)
        streamHa.start()
        val origin = "http://127.0.0.1:${streamHa.localPort}"
        val srv = VitroIslandServer(haBase = { origin }, accessToken = { "tok-1" })
        val openConns = ArrayList<HttpURLConnection>()
        try {
            val base = srv.ensureStarted()
            // Cross-origin redirect to a stream is still refused with 502.
            assertEquals(502, get("$base${srv.capPath}/api/camera_proxy_stream/away", capability = false).code)

            // Open MAX_STREAMS concurrent streams.
            repeat(8) {
                val c = (URL("$base${srv.capPath}/api/camera_proxy_stream/cam").openConnection() as HttpURLConnection).apply { readTimeout = 5_000 }
                assertEquals(200, c.responseCode)
                assertEquals("--f", c.inputStream.bufferedReader(Charsets.US_ASCII).readLine())
                openConns += c
            }

            // Next concurrent stream is rejected with 503 immediately.
            val over = (URL("$base${srv.capPath}/api/camera_proxy_stream/cam").openConnection() as HttpURLConnection).apply { readTimeout = 3_000 }
            try {
                assertEquals(503, over.responseCode)
            } finally {
                over.disconnect()
            }

            assertEquals("ordinary requests still work", 200, get("$base${srv.capPath}/api/states", capability = false).code)

            // Android strips Content-Length when it transparently decompresses a script.
            val script = get("$base${srv.capPath}/hacsfiles/card.js", capability = false)
            assertEquals("a script without Content-Length must not use a stream slot", 200, script.code)
            assertEquals("export default 42", script.text)
            assertEquals(script.body.size.toString(), script.all["content-length"])

            assertEquals("camera nine never starts upstream", 8, cameraRequests.get())
            // Keep the same session and a 15 s read timeout: only explicit cancellation can close the streams.
            srv.closeStreams()
            assertTrue("all upstreams closed on sign-out", allClosedAfterSignOut.await(3, TimeUnit.SECONDS))
            assertEquals(0, activeUpstreams.get())
            openConns.forEach { it.disconnect() }
            openConns.clear()

            // A fresh stream succeeds after slots are freed, and stop() closes its upstream.
            phase.set(1)
            val after = (URL("$base${srv.capPath}/api/camera_proxy_stream/cam").openConnection() as HttpURLConnection).apply { readTimeout = 5_000 }
            openConns += after
            assertEquals(200, after.responseCode)
            assertEquals("--f", after.inputStream.bufferedReader(Charsets.US_ASCII).readLine())
            srv.stop()
            assertTrue("active upstream closed on stop()", stopClosed.await(3, TimeUnit.SECONDS))
            assertEquals(0, activeUpstreams.get())
        } finally {
            openConns.forEach { runCatching { it.disconnect() } }
            srv.stop()
            streamHa.stop()
        }
    }
}
