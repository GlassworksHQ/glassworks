/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.app.Application
import dev.glassworks.net.HappyEyeballs
import dev.glassworks.net.HttpClient
import dev.glassworks.platform.HttpsTrust
import dev.glassworks.platform.PlatformApi
import dev.glassworks.testing.Certificates.certificate
import dev.glassworks.testing.Certificates.keys
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Home Assistant behind a Let's Encrypt certificate on Android 6 and 7.0, whose own store lacks its root: signing in goes over
 * [HttpClient], everything live over [WsHaSocket], and both have to trust it. Made-up authorities stand in for the store's
 * roots and for the one the app adds ([HttpsTrust]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 24], application = Application::class)
class WebSocketRootTest {
    private class Authority(val name: String) {
        val keys = keys()
        val root = certificate(name, keys, name, keys, -10, 30, ca = true)
    }

    private val store = Authority("Made-up Store Root")
    private val added = Authority("Made-up Added Root")
    private val stranger = Authority("Made-up Unknown Root")
    private val factory = HttpsURLConnection.getDefaultSSLSocketFactory()
    private val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
    private val closing = ArrayList<() -> Unit>()

    /** What reached a server once the handshake was over: a request line each. */
    private val asked = CopyOnWriteArrayList<String>()

    @Before fun setUp() {
        // The JVM's own refuses every name. Android's compares them, as this does.
        HttpsURLConnection.setDefaultHostnameVerifier { host, session -> (session.peerCertificates[0] as X509Certificate).subjectAlternativeNames.any { it[1] == host } }
    }

    @After fun tearDown() {
        closing.forEach { it() }
        HttpsTrust.install(PlatformApi(34))
        HttpsURLConnection.setDefaultSSLSocketFactory(factory)
        HttpsURLConnection.setDefaultHostnameVerifier(verifier)
    }

    /** As the app starts on [api]. */
    private fun start(api: Int) = HttpsTrust.install(PlatformApi(api), factory = {
        HttpsTrust.socketFactory(HttpsTrust.trustManager(listOf(store.root)), listOf(added.root))
    })

    /** A Home Assistant that answers a request, or opens a websocket; its port. */
    private fun server(by: Authority, name: String = NAME, from: Long = -1, to: Long = 10): Int {
        val k = keys()
        val chain = KeyStore.getInstance("PKCS12").apply { load(null, null); setKeyEntry("it", k.private, PASS, arrayOf(certificate(name, k, by.name, by.keys, from, to))) }
        val mine = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(chain, PASS) }
        val listen = SSLContext.getInstance("TLSv1.2").apply { init(mine.keyManagers, null, null) }.serverSocketFactory.createServerSocket(0, 10, LOCAL) as SSLServerSocket
        closing += { listen.close() }
        Thread {
            while (!listen.isClosed) runCatching {
                listen.accept().use { s ->
                    s.soTimeout = 5_000
                    val lines = s.getInputStream().bufferedReader()
                    val head = generateSequence { lines.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                    asked += head.first()
                    val key = head.firstOrNull { it.startsWith("Sec-WebSocket-Key: ") }?.substringAfter(": ")
                    val answer = if (key == null) "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok" else "HTTP/1.1 101 Switching Protocols\r\nSec-WebSocket-Accept: " + accept(key) + "\r\n\r\n"
                    s.getOutputStream().apply { write(answer.toByteArray()); flush() }
                    if (key != null) lines.read()
                }
            }
        }.apply { isDaemon = true; start() }
        return listen.localPort
    }

    private fun accept(key: String): String =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))

    private val here = HappyEyeballs({ listOf(LOCAL) })
    private fun http(port: Int) = HttpClient(here, 5_000, 5_000).request("GET", "https://$NAME:$port/manifest.json").status
    private fun websocket(port: Int) = WsHaSocket.connect("wss://$NAME:$port/api/websocket", here, 5_000, 5_000).close()

    /** Both refuse it, and neither had said anything by then. */
    private fun refused(what: String, port: Int) {
        assertThrows("$what, over HTTP", IOException::class.java) { http(port) }
        assertThrows("$what, over the websocket", IOException::class.java) { websocket(port) }
        assertEquals("$what: nothing was sent", emptyList<String>(), asked.toList())
    }

    @Test fun whatSigningInTrustsTheWebSocketTrusts() {
        start(24)
        for (by in listOf(added, store)) {
            asked.clear()
            val port = server(by)
            assertEquals(200, http(port))
            websocket(port)
            assertEquals(listOf("GET /manifest.json HTTP/1.1", "GET /api/websocket HTTP/1.1"), asked.toList())
        }
    }

    @Test fun nothingElseIsTrusted() {
        start(24)
        refused("an authority nobody knows", server(stranger))
        refused("an expired certificate", server(added, from = -9, to = -1))
        refused("one of tomorrow", server(added, from = 1, to = 9))
    }

    /** Android 7.0 checks names in the handshake only with a trust manager of its own, and this isn't one. */
    @Test fun aCertificateForAnotherNameIsRefused() {
        start(24)
        refused("another name, on the added root", server(added, name = "elsewhere.example"))
        refused("another name, on the store's", server(store, name = "elsewhere.example"))
    }

    @Test fun whereAndroidHasTheRootNothingChanges() {
        val port = server(added)
        start(23)
        assertThrows("the system's own default still doesn't know the root", IOException::class.java) {
            (SSLSocketFactory.getDefault().createSocket(LOCAL, port) as SSLSocket).use { it.startHandshake() }
        }
        assertSame(HttpsURLConnection.getDefaultSSLSocketFactory(), HttpsTrust.sockets)
        start(25)
        assertNull(HttpsTrust.sockets)
        HttpsURLConnection.setDefaultSSLSocketFactory(factory)
        refused("a root only the app would add", port)
    }

    private companion object {
        const val NAME = "homeassistant.local"
        val LOCAL: InetAddress = InetAddress.getLoopbackAddress()
        val PASS = "test".toCharArray()
    }
}
