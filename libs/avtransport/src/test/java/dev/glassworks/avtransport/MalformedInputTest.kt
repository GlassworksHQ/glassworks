package dev.glassworks.avtransport

import dev.glassworks.avtransport.Loopback.errorCode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.net.Socket

/** What arrives broken, too big or hostile is refused, and the renderer keeps serving. */
class MalformedInputTest {
    private val calls = ArrayList<String>()
    private val renderer = AvTransportRenderer("Hostile", "4a6f8a3e-0c5d-4b1e-9f00-000000000004", object : NoopListener() {
        override fun onSetUri(uri: String, metadata: MediaMetadata?) { synchronized(calls) { calls += uri } }
    }).apply { joinGroup = false }
    private var port = 0
    private val control = Service.AV_TRANSPORT.controlPath

    @Before fun start() { port = renderer.start(Loopback.HOST, httpPort = 0, ssdpPort = 0) }

    @After fun stop() {
        // Whatever came before, it still answers.
        assertEquals(200, Loopback.http(port, "GET", "/description.xml").status)
        renderer.stop()
    }

    private fun raw(text: String) = Loopback.rawHttp(port, text.toByteArray(Charsets.ISO_8859_1))

    @Test fun brokenRequestLinesAndHeaders() {
        assertEquals(400, raw("GARBAGE\r\n\r\n").status)
        assertEquals(400, raw("GET /description.xml SPDY/3\r\n\r\n").status)
        assertEquals(400, raw("GET /description.xml HTTP/1.1\r\nno colon\r\n\r\n").status)
        assertEquals(400, raw("POST $control HTTP/1.1\r\nCONTENT-LENGTH: lots\r\n\r\n").status)
        assertEquals(431, raw("GET / HTTP/1.1\r\nX: ${"a".repeat(HttpServer.MAX_HEAD)}\r\n\r\n").status)
        assertEquals(431, raw("GET / HTTP/1.1\r\n" + (1..100).joinToString("") { "X$it: y\r\n" } + "\r\n").status)
        assertEquals(413, raw("POST $control HTTP/1.1\r\nCONTENT-LENGTH: ${HttpServer.MAX_BODY + 1}\r\n\r\n").status)
        assertEquals(413, raw("POST $control HTTP/1.1\r\nCONTENT-LENGTH: -1\r\n\r\n").status)
        assertEquals(405, raw("DELETE /description.xml HTTP/1.1\r\n\r\n").status)
    }

    @Test fun bodiesThatArentSoap() {
        fun post(body: String) = Loopback.http(port, "POST", control, emptyMap(), body)
        assertEquals(401, errorCode(post("")))
        assertEquals(401, errorCode(post("{\"json\": true}")))
        assertEquals(401, errorCode(post("<s:Envelope><s:Body></s:Body></s:Envelope>")))
        assertEquals(401, errorCode(post("<s:Envelope><s:Body><u:Play>")))
        assertEquals(401, errorCode(post("<root/>")))
    }

    @Test fun xxeAndEntityBombsNeverParse() {
        val xxe = """<?xml version="1.0"?><!DOCTYPE s [<!ENTITY x SYSTEM "file:///etc/hosts">]>""" +
            Loopback.envelope(Service.AV_TRANSPORT.type, "SetAVTransportURI", listOf("InstanceID" to "0", "CurrentURI" to "http://192.0.2.10/&x;", "CurrentURIMetaData" to ""))
                .removePrefix("<?xml version=\"1.0\"?>").replace("&amp;x;", "&x;")
        val r = Loopback.http(port, "POST", control, emptyMap(), xxe)
        assertEquals(500, r.status)
        assertEquals(401, errorCode(r))
        // An escaped DOCTYPE in the metadata is no use either: the metadata is refused as DIDL and the URI still loads.
        val laughs = """<!DOCTYPE l [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;">]><DIDL-Lite><item><dc:title>&b;</dc:title></item></DIDL-Lite>"""
        val ok = Loopback.soap(port, Service.AV_TRANSPORT, "SetAVTransportURI", "InstanceID" to "0", "CurrentURI" to "http://192.0.2.10/a.mp3", "CurrentURIMetaData" to laughs)
        assertEquals(200, ok.status)
        Thread.sleep(200)
        assertEquals(listOf("http://192.0.2.10/a.mp3"), synchronized(calls) { calls.toList() })
    }

    @Test fun chunkedAndExpectContinueBodiesWork() {
        val body = Loopback.envelope(Service.AV_TRANSPORT.type, "GetTransportInfo", listOf("InstanceID" to "0")).toByteArray()
        val chunked = StringBuilder("POST $control HTTP/1.1\r\nTRANSFER-ENCODING: chunked\r\n\r\n")
        body.toList().chunked(50).forEach { c -> chunked.append(Integer.toHexString(c.size)).append("\r\n").append(String(c.toByteArray())).append("\r\n") }
        chunked.append("0\r\n\r\n")
        assertEquals(200, raw(chunked.toString()).status)

        // A client that waits for 100 Continue gets it before it sends the body.
        Socket().use { s ->
            s.connect(InetSocketAddress(Loopback.HOST, port), 2_000)
            s.soTimeout = 3_000
            val out = s.getOutputStream()
            out.write("POST $control HTTP/1.1\r\nEXPECT: 100-continue\r\nCONTENT-LENGTH: ${body.size}\r\n\r\n".toByteArray())
            out.flush()
            val input = s.getInputStream()
            val first = ByteArray(25)
            var n = 0
            while (n < first.size) n += input.read(first, n, first.size - n).also { require(it > 0) }
            assertEquals("HTTP/1.1 100 Continue\r\n\r\n", String(first))
            out.write(body)
            out.flush()
            assertTrue(input.readBytes().toString(Charsets.UTF_8).startsWith("HTTP/1.1 200 OK"))
        }
    }

    @Test fun aFloodIsShedAndTheServerRecoversOnceItsClientsLeave() {
        fun connect() = Socket().also { it.connect(InetSocketAddress(Loopback.HOST, port), 2_000) }
        val silent = (1..HttpServer.WORKERS).map { connect() }
        try {
            // Every worker is busy waiting on a silent client and the queue fills up behind them; the overflow is
            // closed at once instead of piling up.
            val extra = (1..HttpServer.QUEUE + 4).map { connect() }
            Thread.sleep(300)
            val closedAtOnce = extra.count { s -> s.soTimeout = 200; try { s.getInputStream().read() == -1 } catch (_: Exception) { false } }
            assertTrue("overflow closed: $closedAtOnce", closedAtOnce >= 1)
            extra.forEach { it.close() }
        } finally {
            silent.forEach { it.close() }
        }
        // Right after the clients leave, the workers may not have cleared the queue of their closed connections yet,
        // so the next request can still be shed (seen on 1 and 2 CPU Linux runners). It must be served soon, and
        // well before a read timeout: a client that closes frees its worker at once.
        val start = System.nanoTime()
        var status = -1
        while (status != 200 && System.nanoTime() - start < 15_000_000_000L) {
            status = try { Loopback.http(port, "GET", "/description.xml").status } catch (_: java.io.IOException) { -1 }
            if (status != 200) Thread.sleep(50)
        }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals("served again after $ms ms", 200, status)
        assertTrue("took $ms ms to serve again: a worker waited out its read timeout", ms < HttpServer.READ_TIMEOUT_MS)
    }

    @Test fun aClientThatDripsItsRequestIsCutOffAtTheDeadline() {
        val slow = AvTransportRenderer("Slow", "4a6f8a3e-0c5d-4b1e-9f00-000000000005", NoopListener()).apply {
            joinGroup = false
            requestDeadlineMs = 1_000
        }
        val p = slow.start(Loopback.HOST, httpPort = 0, ssdpPort = 0)
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress(Loopback.HOST, p), 2_000)
                s.soTimeout = 50
                val out = s.getOutputStream()
                out.write("GET /description.xml HTTP/1.1\r\nX-Slow: ".toByteArray())
                // One byte every 200 ms: each read is quick, so only the deadline for the whole request ends it.
                val start = System.nanoTime()
                var closed = false
                while (!closed && System.nanoTime() - start < 8_000_000_000L) {
                    try { out.write('a'.code); out.flush() } catch (_: java.io.IOException) { closed = true; break }
                    closed = try { s.getInputStream().read() == -1 } catch (_: java.net.SocketTimeoutException) { false } catch (_: java.io.IOException) { true }
                    if (!closed) Thread.sleep(200)
                }
                val ms = (System.nanoTime() - start) / 1_000_000
                assertTrue("still open after $ms ms of dripping", closed)
                assertTrue("closed after $ms ms, deadline 1000 ms", ms in 800..4_000)
            }
            assertEquals(200, Loopback.http(p, "GET", "/description.xml").status)
        } finally {
            slow.stop()
        }
    }

    @Test fun readerLimits() {
        fun read(text: String) = HttpServer.read(ByteArrayInputStream(text.toByteArray(Charsets.ISO_8859_1)))
        val r = read("SUBSCRIBE http://127.0.0.1:1/AVTransport/event?x=1 HTTP/1.1\r\nSid: a\r\nX: 1\r\nx: 2\r\n\r\n")
        assertEquals("/AVTransport/event", r.path)
        assertEquals("a", r.header("SID"))
        assertEquals("1, 2", r.header("x"))
        val e = runCatching { read("POST / HTTP/1.1\r\nTRANSFER-ENCODING: chunked\r\n\r\nzz\r\n") }.exceptionOrNull() as HttpError
        assertEquals(400, e.status)
        val big = runCatching { read("POST / HTTP/1.1\r\nTRANSFER-ENCODING: chunked\r\n\r\n${Integer.toHexString(HttpServer.MAX_BODY + 1)}\r\n") }.exceptionOrNull() as HttpError
        assertEquals(413, big.status)
        val short = runCatching { read("POST / HTTP/1.1\r\nCONTENT-LENGTH: 10\r\n\r\nabc") }.exceptionOrNull() as HttpError
        assertEquals(400, short.status)
        // One byte in, then a chunk of 0x7fffffff: the limit check must not overflow into a 2 GiB allocation.
        val overflow = runCatching { read("POST / HTTP/1.1\r\nTRANSFER-ENCODING: chunked\r\n\r\n1\r\na\r\n7fffffff\r\n") }.exceptionOrNull() as HttpError
        assertEquals(413, overflow.status)
        val exact = runCatching { read("POST / HTTP/1.1\r\nTRANSFER-ENCODING: chunked\r\n\r\n1\r\na\r\n${Integer.toHexString(HttpServer.MAX_BODY)}\r\n") }.exceptionOrNull() as HttpError
        assertEquals(413, exact.status)
    }
}
