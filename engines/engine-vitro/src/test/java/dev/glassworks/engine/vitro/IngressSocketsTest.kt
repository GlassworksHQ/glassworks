/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.island.IngressSockets
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import dev.glassworks.web.WebSocketStreams
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.TrustManagerFactory

/**
 * The ingress origin's WebSocket to Home Assistant ([IngressSockets], #1923 part 3), on its own: its TLS (a certificate
 * that isn't for Home Assistant's address is refused before anything is sent, where Android checks the name in the
 * handshake and where it doesn't), what it closes when the server doesn't hand the socket over, and its idle deadline
 * (traffic either way keeps it). Certificates are made for the test by the JDK's keytool; every address is loopback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IngressSocketsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val loopback = InetAddress.getByName("127.0.0.1")
    private val closers = ArrayList<AutoCloseable>()

    @After fun closeAll() = closers.asReversed().forEach { runCatching { it.close() } }

    private val key = "dGhlIHNhbXBsZSBub25jZQ=="

    private fun handshake(origin: String = "http://127.0.0.1:1") = HttpRequest(
        "GET", "/api/hassio_ingress/fake-ingress-token/ws", emptyMap(),
        mapOf("upgrade" to "websocket", "connection" to "Upgrade", "sec-websocket-key" to key, "sec-websocket-version" to "13", "origin" to origin),
    )

    /** A key store holding a key and a certificate for [san] (keytool's `SAN=` syntax), made by the JDK's keytool. */
    private fun keyStore(name: String, san: String): KeyStore {
        val file = File(tmp.root, "$name.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-alias", name, "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
            "-dname", "CN=$name", "-ext", "SAN=$san", "-keystore", file.path, "-storetype", "PKCS12",
            "-storepass", "test-only", "-keypass", "test-only",
        ).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        assertTrue("keytool: $out", p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0)
        return KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, "test-only".toCharArray()) } }
    }

    /** A TLS server on loopback with [store]'s certificate: the request line it read, if a handshake got that far. */
    private class TlsHa(store: KeyStore) {
        // TLS 1.2 or 1.3 only, as Home Assistant serves it: nothing here tests an old protocol.
        val context: SSLContext = SSLContext.getInstance("TLSv1.2").apply {
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, "test-only".toCharArray()) }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            init(kmf.keyManagers, tmf.trustManagers, null)
        }
        val server = (context.serverSocketFactory.createServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) as SSLServerSocket)
            .apply { enabledProtocols = supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray() }
        val heard = AtomicReference<String?>(null)
        val done = CountDownLatch(1)

        init {
            Thread({
                try {
                    server.accept().use { s ->
                        s.soTimeout = 5_000
                        heard.set(s.getInputStream().bufferedReader().readLine())
                    }
                } catch (_: Exception) {
                } finally { done.countDown() }
            }, "test-tls-ha").apply { isDaemon = true; start() }
        }
    }

    /** The certificate names [host] among its subject alternative names (DNS or IP): a stand-in for Android's verifier. */
    private val bySan = HostnameVerifier { host, session ->
        (session.peerCertificates[0] as X509Certificate).subjectAlternativeNames.orEmpty().any { it[1] == host }
    }

    private fun sockets(ha: TlsHa) = IngressSockets(log = {}, tlsFactory = { ha.context.socketFactory }, verifier = { bySan })

    private fun tlsCase(san: String): Pair<HttpResponse, String?> {
        val ha = TlsHa(keyStore("ha", san)).also { closers += it.server }
        val res = sockets(ha).open(handshake(), key, URL("https://127.0.0.1:${ha.server.localPort}"), "/api/hassio_ingress/fake-ingress-token/ws", "0123abcdef")
        assertTrue(ha.done.await(5, TimeUnit.SECONDS))
        return res to ha.heard.get()
    }

    @Test
    fun aCertificateForAnotherNameIsRefusedBeforeAnythingIsSent() {
        val (res, heard) = tlsCase("dns:wrong.example")
        assertEquals(502, res.status)
        assertNull("Home Assistant's end heard no request, no cookie", heard)
    }

    /** Android 6 checks no name in the handshake: the verifier after it refuses the same certificate. */
    @Test
    @Config(sdk = [23])
    fun onAndroid6TheVerifierRefusesIt() {
        val (res, heard) = tlsCase("dns:wrong.example")
        assertEquals(502, res.status)
        assertNull(heard)
    }

    /** A certificate for Home Assistant's address: the handshake goes on to the upgrade, with the cookie. */
    @Test
    fun aCertificateForItsAddressGoesThrough() {
        val (_, heard) = tlsCase("ip:127.0.0.1")
        assertEquals("GET /api/hassio_ingress/fake-ingress-token/ws HTTP/1.1", heard)
    }

    @Test
    @Config(sdk = [23])
    fun andOnAndroid6() {
        val (_, heard) = tlsCase("ip:127.0.0.1")
        assertEquals("GET /api/hassio_ingress/fake-ingress-token/ws HTTP/1.1", heard)
    }

    /** A fake Home Assistant that upgrades the socket and runs [then] on it, telling when its end closed. */
    private class PlainHa(then: (WebSocketStreams) -> Unit) {
        val ended = CountDownLatch(1)
        val server = HttpServer(0, { req: HttpRequest ->
            val k = WebSocketStreams.key(req)!!
            HttpResponse.webSocket(k, idleMs = 0) { ws -> try { then(ws) } finally { ended.countDown() } }
        }, bindAddress = InetAddress.getByName("127.0.0.1"), workers = 2)
        init { server.start() }
        val home get() = URL("http://127.0.0.1:${server.localPort}")
    }

    /** A socket the server doesn't hand over after all (no thread free, the 101 not written): HA's end closes at once. */
    @Test
    fun anAbandonedUpgradeClosesHomeAssistantsEnd() {
        val ha = PlainHa { ws -> ws.input.read() }.also { closers += AutoCloseable { it.server.stop() } }
        val res = IngressSockets(log = {}).open(handshake(), key, ha.home, "/api/hassio_ingress/fake-ingress-token/ws", "0123abcdef")
        assertEquals(101, res.status)
        assertFalse("open until the server says", ha.ended.await(300, TimeUnit.MILLISECONDS))
        res.upgrade!!.abandoned!!()
        assertTrue("Home Assistant's end closed", ha.ended.await(5, TimeUnit.SECONDS))
    }

    /**
     * The page's end of a tunnel: a loopback socket pair, as the server hands the tunnel its connection. Plain on
     * purpose: the island page reaches its loopback server over plain http, and nothing here leaves 127.0.0.1.
     */
    private fun pageEnds(): Pair<Socket, Socket> {
        val ss = ServerSocket(0, 1, loopback).also { closers += it }
        val browser = Socket(loopback, ss.localPort).also { closers += it }
        val server = ss.accept().also { closers += it }
        return browser to server
    }

    /**
     * Nothing either way for the idle time ends a tunnel; what comes down keeps it, though the page sends nothing (a
     * camera's stream only comes down).
     */
    @Test
    fun trafficEitherWayKeepsATunnelAndNoneEndsIt() {
        val flowing = CountDownLatch(1)
        val ha = PlainHa { ws ->
            // 1.2 s of a message every 100 ms, then silence with the socket open.
            repeat(12) { ws.output.write("tick\n".toByteArray()); ws.output.flush(); Thread.sleep(100) }
            flowing.countDown()
            ws.input.read()
        }.also { closers += AutoCloseable { it.server.stop() } }
        val res = IngressSockets(log = {}, idleMs = 400).open(handshake(), key, ha.home, "/api/hassio_ingress/fake-ingress-token/ws", "0123abcdef")
        assertEquals(101, res.status)
        val (browser, server) = pageEnds()
        val started = System.nanoTime()
        val ran = Thread { res.upgrade!!.run(server.getInputStream(), server.getOutputStream()) }.apply { isDaemon = true; start() }
        browser.soTimeout = 5_000
        val got = ArrayList<Byte>()
        Thread { runCatching { val i = browser.getInputStream(); while (true) { val b = i.read(); if (b < 0) break; synchronized(got) { got += b.toByte() } } } }
            .apply { isDaemon = true; start() }
        assertTrue(flowing.await(5, TimeUnit.SECONDS))
        assertTrue("open while it flowed (1.2 s, three times the idle time)", ran.isAlive)
        ran.join(5_000)
        assertFalse("ended once nothing passed", ran.isAlive)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("after the flow and about the idle time: $tookMs ms", tookMs in 1_300..3_500)
        assertTrue("the ticks came down", synchronized(got) { got.size } > 12 * 6)
        assertTrue("Home Assistant's end closed too", ha.ended.await(5, TimeUnit.SECONDS))
    }
}
