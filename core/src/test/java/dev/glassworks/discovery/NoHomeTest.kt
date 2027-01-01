/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.i18n.Languages
import dev.glassworks.net.HappyEyeballs
import dev.glassworks.platform.HttpsTrust
import dev.glassworks.testing.Certificates.certificate
import dev.glassworks.testing.Certificates.keys
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateFactory
import java.security.cert.CertificateNotYetValidException
import java.security.cert.X509Certificate
import javax.net.ServerSocketFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/** Why nobody was found at an address (#4954): from real connections to a server on this machine, then as Android words it. */
class NoHomeTest {
    private val factory = HttpsURLConnection.getDefaultSSLSocketFactory()
    private val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
    private val closing = ArrayList<() -> Unit>()

    @After fun tearDown() {
        closing.forEach { it() }
        HttpsURLConnection.setDefaultSSLSocketFactory(factory)
        HttpsURLConnection.setDefaultHostnameVerifier(verifier)
    }

    private val here = InetAddress.getLoopbackAddress()

    /** What the app's own client makes of [url]; every name leads to this machine. */
    private fun why(url: String, timeoutMs: Int = 5_000, resolve: (String) -> List<InetAddress> = { listOf(here) }): NoHome {
        val http = UrlConnectionPoster(timeoutMs, HappyEyeballs(resolve))
        val answer = try { http.getOrThrow("$url/manifest.json", 1024) } catch (e: IOException) {
            assertEquals("get says no more than that it failed", -1, http.get("$url/manifest.json", 1024).first)
            return NoHome.of(e)
        }
        return NoHome.of(answer.first, answer.second) ?: throw AssertionError("Unexpected Home Assistant manifest")
    }

    // ---- certificates

    private val ca = keys()
    private val authority = certificate("Made-up Authority", ca, "Made-up Authority", ca, -10, 30, ca = true)

    /** An https server with a certificate for [name], good from [from] to [to] days from now, signed by the authority the client trusts, or by itself. */
    private fun https(name: String = NAME, from: Long = -1, to: Long = 10, selfSigned: Boolean = false): String {
        val k = keys()
        val leaf = if (selfSigned) certificate(name, k, name, k, from, to) else certificate(name, k, "Made-up Authority", ca, from, to)
        val store = KeyStore.getInstance("PKCS12").apply { load(null, null); setKeyEntry("it", k.private, PASS, if (selfSigned) arrayOf(leaf) else arrayOf(leaf, authority)) }
        val mine = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, PASS) }
        val server = SSLContext.getInstance("TLSv1.2").apply { init(mine.keyManagers, null, null) }.serverSocketFactory
        HttpsURLConnection.setDefaultSSLSocketFactory(SSLContext.getInstance("TLSv1.2").apply { init(null, arrayOf(HttpsTrust.trustManager(listOf(authority))), null) }.socketFactory)
        // The JVM's own refuses every name: it leaves that to HttpURLConnection. Android's compares them, as this does.
        HttpsURLConnection.setDefaultHostnameVerifier { host, session -> (session.peerCertificates[0] as X509Certificate).subjectAlternativeNames.any { it[1] == host } }
        return "https://$NAME:${serve(server, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok")}"
    }

    /** A server made by [by] that reads a request, says [raw] and hangs up; its port. [greets]: it says so to whatever comes first. */
    private fun serve(by: ServerSocketFactory, raw: String, greets: Boolean = false): Int {
        val server = by.createServerSocket(0, 5, InetAddress.getLoopbackAddress())
        closing += { server.close() }
        Thread {
            while (!server.isClosed) runCatching {
                server.accept().use { s ->
                    s.soTimeout = 5_000
                    if (greets) s.getInputStream().read(ByteArray(16 * 1024))
                    else s.getInputStream().bufferedReader().let { lines -> generateSequence { lines.readLine() }.takeWhile { it.isNotEmpty() }.count() }
                    s.getOutputStream().apply { write(raw.toByteArray()); flush() }
                }
            }
        }.apply { isDaemon = true; start() }
        return server.localPort
    }

    /** Sockets without TLS: what these servers get wrong is that, or comes before it. */
    private val plain = ServerSocketFactory.getDefault()

    @Test fun aCertificateNobodySigned() = assertEquals(NoHome.UNTRUSTED, why(https(selfSigned = true)))
    @Test fun aCertificateForAnotherName() = assertEquals(NoHome.ANOTHER_NAME, why(https(name = "elsewhere.example")))
    @Test fun aCertificateThatRanOut() = assertEquals(NoHome.EXPIRED, why(https(from = -9, to = -1)))
    @Test fun aCertificateOfTomorrow() = assertEquals(NoHome.NOT_YET, why(https(from = 1, to = 9)))

    @Test fun aGoodOneIsNoTrouble() {
        assertEquals(200, UrlConnectionPoster(5_000, HappyEyeballs({ listOf(here) })).getOrThrow("${https()}/manifest.json").first)
    }

    @Test fun httpsWhereOnlyHttpIsSpoken() {
        https() // for the trust alone
        assertEquals(NoHome.OTHER, why("https://$NAME:${serve(plain, "HTTP/1.1 400 Bad Request\r\n\r\n", greets = true)}"))
    }

    // ---- the network

    @Test fun aNameNobodyKnows() = assertEquals(NoHome.NAME, why("http://$NAME:8123") { throw UnknownHostException(it) })

    @Test fun aPortNobodyListensOn() {
        val port = plain.createServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertEquals(NoHome.REFUSED, why("http://$NAME:$port"))
    }

    @Test fun oneThatConnectsAndSaysNothing() {
        val silent = plain.createServerSocket(0, 5, InetAddress.getLoopbackAddress()).also { s -> closing += { s.close() } }
        assertEquals(NoHome.SILENT, why("http://$NAME:${silent.localPort}", timeoutMs = 300))
    }

    private fun saying(raw: String) = "http://$NAME:${serve(plain, raw)}"

    @Test fun aGatewayMayAnswerWhileHomeAssistantStarts() {
        for (status in 502..504) {
            assertEquals(NoHome.UNAVAILABLE, why(saying("HTTP/1.1 $status Unavailable\r\nContent-Length: 0\r\n\r\n")))
        }
    }

    @Test fun aLoginPageIsNotAHomeAssistantManifest() {
        val page = "<html>Sign in</html>"
        for (status in listOf(200, 404, 500, 505)) {
            assertEquals(NoHome.OTHER, why(saying("HTTP/1.1 $status Page\r\nContent-Length: ${page.length}\r\n\r\n$page")))
        }
    }

    @Test fun oneThatHangsUp() = assertEquals(NoHome.OTHER, why(saying("")))
    @Test fun oneThatSpeaksSomethingElse() = assertEquals(NoHome.OTHER, why(saying("SSH-2.0-example\r\n")))
    @Test fun oneThatStopsMidway() = assertEquals(NoHome.OTHER, why(saying("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nno")))

    // ---- as Android words it

    @Test fun androidsOwnErrors() {
        fun handshake(cause: Throwable) = SSLHandshakeException(cause.message).apply { initCause(cause) }
        val anchor = CertPathValidatorException("Trust anchor for certification path not found.")
        val from = "failed to connect to $NAME/192.0.2.10 (port 8123) from /192.0.2.20 (port 40000) after 5000ms"
        for ((e, is_) in listOf(
            UnknownHostException("Unable to resolve host \"$NAME\": No address associated with hostname") to NoHome.NAME,
            ConnectException("$from: isConnected failed: ECONNREFUSED (Connection refused)") to NoHome.REFUSED,
            ConnectException("$from: isConnected failed: EHOSTUNREACH (No route to host)") to NoHome.SILENT,
            ConnectException("$from: connect failed: ENETUNREACH (Network is unreachable)") to NoHome.SILENT,
            NoRouteToHostException("Host unreachable") to NoHome.SILENT,
            SocketTimeoutException(from) to NoHome.SILENT,
            SocketTimeoutException(from).apply { addSuppressed(ConnectException("$from: isConnected failed: ECONNREFUSED (Connection refused)")) } to NoHome.REFUSED,
            SocketException("Connection reset") to NoHome.OTHER,
            SocketException("sendto failed: EPIPE (Broken pipe)") to NoHome.OTHER,
            EOFException() to NoHome.OTHER,
            SSLHandshakeException("Handshake failed").apply { initCause(SSLProtocolException("SSL handshake aborted: WRONG_VERSION_NUMBER")) } to NoHome.OTHER,
            handshake(CertificateException(anchor)) to NoHome.UNTRUSTED,
            handshake(CertificateException("Chain validation failed", CertPathValidatorException("timestamp check failed", CertificateExpiredException("Certificate expired at Thu Jan 01 2026")))) to NoHome.EXPIRED,
            handshake(CertificateException("Chain validation failed", CertPathValidatorException("timestamp check failed", CertificateNotYetValidException("Certificate not valid until Thu Jan 01 2026")))) to NoHome.NOT_YET,
            // Below Android 7.1 two stores are asked, and only the second may know the authority (SystemPlusRoots).
            handshake(CertificateException(anchor).apply { addSuppressed(CertificateExpiredException()) }) to NoHome.EXPIRED,
            SSLPeerUnverifiedException("the certificate doesn't match $NAME") to NoHome.ANOTHER_NAME,
            IOException("too_late") to NoHome.SILENT,
        )) assertEquals("$e", is_, NoHome.of(e))
    }

    /** Android tells of the last chain it tried, which may be another than the one with the wrong date: the certificate itself still says it. */
    @Test fun theDatesCountAlsoWhereAndroidOnlyMissesTheRoot() {
        fun missing(from: Long, to: Long): IOException {
            val path = CertificateFactory.getInstance("X.509").generateCertPath(listOf(certificate(NAME, keys(), "Made-up Authority", ca, from, to), authority))
            return SSLHandshakeException("no").apply { initCause(CertificateException(CertPathValidatorException("Trust anchor for certification path not found.", null, path, -1))) }
        }
        assertEquals(NoHome.EXPIRED, NoHome.of(missing(-9, -1)))
        assertEquals(NoHome.NOT_YET, NoHome.of(missing(1, 9)))
        assertEquals(NoHome.UNTRUSTED, NoHome.of(missing(-1, 9)))
    }

    @Test fun anErrorThatIsItsOwnCauseEnds() {
        val (a, b) = IOException("a") to IOException("b")
        a.initCause(b); b.initCause(a)
        assertEquals(NoHome.SILENT, NoHome.of(a))
    }

    /** Whatever [dev.glassworks.auth.HttpPoster] only says that it failed still throws. */
    @Test fun aPosterWithoutAReasonStillFails() {
        val poster = object : dev.glassworks.auth.HttpPoster {
            override fun postForm(url: String, body: String) = -1 to ""
            override fun get(url: String, maxBytes: Int) = -1 to "no"
        }
        try { poster.getOrThrow("http://$NAME"); fail() } catch (e: IOException) { assertEquals("no", e.message) }
    }

    @Test fun eachSaysSomethingElse() = assertEquals(NoHome.values().size, NoHome.values().map { it.text }.toSet().size)

    private companion object {
        const val NAME = "homeassistant.local"
        val PASS = "test".toCharArray()
    }

    /**
     * All that finding Home Assistant can say went wrong calls this machine the same: the reasons show on a phone too, in
     * Glassworks Pocket, so it's "this device", and never a panel in one line and a device in the next.
     */
    @Test fun everyReasonCallsThisMachineADevice() {
        val t = Catalog("onboarding")
        val panel = Regex("panel|panneau|paneel|pannello|painel", RegexOption.IGNORE_CASE)
        try {
            for (language in Languages.tags) {
                Language.setProfile(language)
                val said = NoHome.entries.map { it.text } + t("onboarding.find.nothing.body", "network" to "Example") + t("onboarding.find.nothing.body_no_name")
                assertEquals(language, emptyList<String>(), said.filter { panel.containsMatchIn(it) })
            }
        } finally { Language.reset() }
    }
}
