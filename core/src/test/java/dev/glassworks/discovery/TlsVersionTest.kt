/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import android.app.Application
import dev.glassworks.testing.Certificates.certificate
import dev.glassworks.testing.Certificates.keys
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class TlsVersionTest {
    private fun alert() = SSLHandshakeException("Handshake failed").apply {
        initCause(SSLProtocolException("SSL handshake aborted: Failure in SSL library, usually a protocol error\n" +
            "error:1000042e:SSL routines:OPENSSL_internal:TLSV1_ALERT_PROTOCOL_VERSION (external/boringssl/src/ssl/tls_record.cc:592)"))
    }

    @Test fun theAlertCanBeInAnotherConnectionAttempt() {
        val e = IOException("failed").apply { addSuppressed(alert()) }
        assertEquals(NoHome.TLS_VERSION, NoHome.of(e))
        assertEquals(NoHome.TLS_VERSION, NoHome.of(SSLHandshakeException("Received fatal alert: protocol_version")))
        assertEquals(NoHome.TLS_VERSION, NoHome.of(SSLProtocolException("SSL routines:tlsv1 alert protocol version")))
        assertEquals(NoHome.TLS_VERSION, NoHome.of(SSLHandshakeException("No protocols")))
    }

    @Test @Config(sdk = [29]) fun aDeviceThatSpeaksTls13GetsNoAdviceToChangeTheProfile() {
        assertEquals(NoHome.OTHER, NoHome.of(alert()))
        assertEquals(NoHome.OTHER, NoHome.of(SSLHandshakeException("No protocols")))
    }

    @Test fun aCertificateSaysMoreThanAProtocolAlert() {
        assertEquals(NoHome.EXPIRED, NoHome.of(alert().apply { addSuppressed(CertificateExpiredException()) }))
        assertEquals(NoHome.UNTRUSTED, NoHome.of(alert().apply { addSuppressed(CertificateException()) }))
        assertEquals(NoHome.ANOTHER_NAME, NoHome.of(alert().apply { addSuppressed(SSLPeerUnverifiedException("another name")) }))
    }

    @Test fun aFailedHandshakeAloneDoesNotIdentifyTheServersProfile() {
        for (message in listOf("Connection closed by peer", "WRONG_VERSION_NUMBER", "handshake_failure",
            "UNSUPPORTED_PROTOCOL", "No appropriate protocol (protocol is disabled or cipher suites are inappropriate)",
            "certificate_unknown", "protocol_version")) {
            assertEquals(message, NoHome.OTHER, NoHome.of(SSLHandshakeException(message)))
        }
        assertEquals(NoHome.SILENT, NoHome.of(IOException("Received fatal alert: protocol_version")))
    }

    /** Robolectric supplies desktop Conscrypt. Limit the client as Android 9 does. Version negotiation precedes certificates. */
    @Test @ConscryptMode(ConscryptMode.Mode.ON) fun aTls13OnlyServerRefusesATls12Client() {
        val here = InetAddress.getLoopbackAddress()
        val key = keys()
        val name = "homeassistant.local"
        val leaf = certificate(name, key, name, key, -1, 1)
        val pass = "test".toCharArray()
        val store = KeyStore.getInstance("PKCS12").apply { load(null, null); setKeyEntry("it", key.private, pass, arrayOf(leaf)) }
        val mine = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, pass) }
        val server = SSLContext.getInstance("TLS", "Conscrypt").apply { init(mine.keyManagers, null, null) }
        val client = SSLContext.getInstance("TLS", "Conscrypt").apply { init(null, null, null) }
        (server.serverSocketFactory.createServerSocket(0, 1, here) as SSLServerSocket).use { listener ->
            listener.enabledProtocols = arrayOf("TLSv1.3")
            val peer = thread(isDaemon = true) {
                try {
                    (listener.accept() as SSLSocket).use { it.soTimeout = 5000; it.startHandshake() }
                } catch (_: IOException) { /* The client offers no version the server can use. */ }
            }
            (client.socketFactory.createSocket(here, listener.localPort) as SSLSocket).use { socket ->
                socket.soTimeout = 5000
                socket.enabledProtocols = arrayOf("TLSv1.2")
                val e = assertThrows(IOException::class.java) { socket.startHandshake() }
                assertEquals("$e, ${e.cause}", NoHome.TLS_VERSION, NoHome.of(e))
            }
            peer.join(5000)
        }
    }
}
