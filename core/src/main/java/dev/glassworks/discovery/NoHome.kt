/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import dev.glassworks.auth.HttpPoster
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.Platform
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathBuilderException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException

private val T = Catalog("onboarding")

/**
 * Why Home Assistant isn't at an address somebody typed. The one that says least comes first: when several addresses were
 * tried for what they typed, the last of these is what they hear.
 */
enum class NoHome {
    /** No such name. */
    NAME,

    /** Nothing answered in time, or nothing there can be reached. */
    SILENT,

    /** Something is there, and takes no connection on that port. */
    REFUSED,

    /** Something answered, and not as Home Assistant does. */
    OTHER,

    /** The server or a gateway may be temporarily unavailable. */
    UNAVAILABLE,

    /** The server refused this Android's TLS version. */
    TLS_VERSION,

    /** From here on it's the certificate: nobody this device trusts has signed it. */
    UNTRUSTED,

    /** It's for another name. */
    ANOTHER_NAME,

    /** It ran out, by this device's clock. */
    EXPIRED,

    /** It starts later, by this device's clock: that is behind, nearly always. */
    NOT_YET;

    /** What went wrong, and the one thing to do about it. */
    val text: String get() = when (this) {
        NAME -> T("onboarding.address.name")
        SILENT -> T("onboarding.address.silent")
        REFUSED -> T("onboarding.address.refused")
        OTHER -> T("onboarding.address.other")
        UNAVAILABLE -> T("onboarding.address.unavailable")
        TLS_VERSION -> T("onboarding.address.tls_version")
        UNTRUSTED -> T("onboarding.address.untrusted")
        ANOTHER_NAME -> T("onboarding.address.another_name")
        EXPIRED -> T("onboarding.address.expired")
        NOT_YET -> T("onboarding.address.not_yet")
    }

    companion object {
        /** Null when Home Assistant answers at [url], else why it doesn't. [status] hears the HTTP status there was. */
        fun at(url: String, http: HttpPoster, status: (Int) -> Unit = {}): NoHome? = try {
            val (code, body) = http.getOrThrow("$url/manifest.json", 32 * 1024)
            status(code)
            of(code, body)
        } catch (e: IOException) {
            of(e)
        }

        /** Null for a Home Assistant manifest. A gateway failure alone can't tell us whether it's starting. */
        fun of(status: Int, body: String): NoHome? = when {
            status in 502..504 -> UNAVAILABLE
            HaUrls.looksLikeHaManifest(status, body) -> null
            else -> OTHER
        }

        /** What kept a request from its answer. Android and the JVM wrap the reason, so all that [e] carries counts. */
        fun of(e: IOException): NoHome {
            val all = everything(e).let { it + it.mapNotNull(::outOfDate) }
            fun any(such: (Throwable) -> Boolean) = all.any(such)
            return when {
                any { it is CertificateNotYetValidException } -> NOT_YET
                any { it is CertificateExpiredException } -> EXPIRED
                any { it is SSLPeerUnverifiedException } -> ANOTHER_NAME
                any { it is CertificateException || it is CertPathValidatorException || it is CertPathBuilderException } -> UNTRUSTED
                any(::versionMismatch) && !Platform.hasTls13 -> TLS_VERSION
                any(::refused) -> REFUSED
                any { it is SocketTimeoutException } -> SILENT
                any { it is SSLException || it is EOFException || it is ProtocolException || cutOff(it) } -> OTHER
                any { it is UnknownHostException } -> NAME
                else -> SILENT
            }
        }

        /**
         * What's wrong with the dates of the server's certificate that [e] is about. Android tries several chains and tells of
         * the last: where the server sent its root too, that one only says nobody knows it, even when the date was the trouble.
         */
        private fun outOfDate(e: Throwable): CertificateException? {
            val its = (e as? CertPathValidatorException)?.certPath?.certificates?.firstOrNull() as? X509Certificate ?: return null
            return try { its.checkValidity(); null } catch (x: CertificateException) { x }
        }

        /**
         * Conscrypt wraps BoringSSL's alert 70 in a protocol exception. Other providers spell the reason with spaces.
         * A closed connection or WRONG_VERSION_NUMBER (often plain HTTP) doesn't identify the server's TLS versions.
         */
        private fun versionMismatch(e: Throwable): Boolean {
            if (e !is SSLHandshakeException && e !is SSLProtocolException) return false
            val reason = e.message?.uppercase()?.replace(' ', '_') ?: return false
            return "TLSV1_ALERT_PROTOCOL_VERSION" in reason ||
                reason == "RECEIVED_FATAL_ALERT:_PROTOCOL_VERSION" || reason == "NO_PROTOCOLS"
        }

        /** Android throws a [ConnectException] for a host that's out of reach as well: only its message tells them apart. */
        private fun refused(e: Throwable) = e is ConnectException && e.message.orEmpty().let { "refused" in it || "ECONNREFUSED" in it }

        /** It was connected, and the other side hung up. */
        private fun cutOff(e: Throwable) = e is SocketException && e.message.orEmpty().let { "reset" in it || "ECONNRESET" in it || "EPIPE" in it || "pipe" in it }

        /** [e], its causes, and what each of them left out ([Throwable.getSuppressed]): each once. */
        private fun everything(e: Throwable): List<Throwable> {
            val seen = ArrayList<Throwable>()
            val next = ArrayDeque(listOf(e))
            while (next.isNotEmpty() && seen.size < MOST) {
                val t = next.removeFirst()
                if (seen.any { it === t }) continue
                seen += t
                t.cause?.let { next.add(it) }
                next.addAll(t.suppressed)
            }
            return seen
        }

        private const val MOST = 50
    }
}
