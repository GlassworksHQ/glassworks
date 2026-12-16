/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.fonts

import android.util.Base64
import dev.glassworks.engine.vitro.fonts.WebFonts.Fetched
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

internal object FontRequests {
    /** A plain browser user agent: Google Fonts answers it with TrueType, not WOFF2. Nothing about the panel. */
    private const val USER_AGENT = "Mozilla/5.0"

    /** A `data:` URI's bytes (base64 or percent-encoded), or null past [maxBytes]. */
    fun decodeDataUri(uri: String, maxBytes: Int): ByteArray? {
        val comma = uri.indexOf(',')
        if (comma < 0) return null
        val meta = uri.substring(5, comma)
        val data = uri.substring(comma + 1)
        val bytes = try {
            if (meta.endsWith(";base64", ignoreCase = true)) Base64.decode(data, Base64.DEFAULT)
            else URLDecoder.decode(data.replace("+", "%2B"), "ISO-8859-1").toByteArray(Charsets.ISO_8859_1)
        } catch (_: Exception) {
            return null
        }
        return bytes.takeIf { it.size <= maxBytes }
    }

    /**
     * A plain GET, as the browser's `<link>` and `@font-face` requests are: no Home Assistant token (HA serves
     * `/local/` and `/hacsfiles/` without one, and a third-party host must never see it), and no cookies.
     */
    fun httpFetch(url: String, maxBytes: Int, validators: Map<String, String>): Fetched? = try {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            // A validator belongs to one URL. Never forward it through a redirect.
            instanceFollowRedirects = validators.isEmpty()
            validators.forEach { (name, value) -> setRequestProperty(name, value) }
            setRequestProperty("User-Agent", USER_AGENT)
        }
        // The timeouts bound each wait; this bounds the whole request, so a slow trickle can't hold the one loader
        // thread for minutes. Checked between reads, and enforced while one blocks (connecting, the headers, a body
        // read): at the deadline the connection is closed under it, and the request fails.
        val deadline = System.nanoTime() + REQUEST_DEADLINE_MS * 1_000_000L
        val cutOff = DEADLINES.schedule({ runCatching { conn.disconnect() } }, REQUEST_DEADLINE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        try {
            val status = conn.responseCode
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED && validators.isNotEmpty()) {
                Fetched(ByteArray(0), url, notModified = true)
            } else if (status != HttpURLConnection.HTTP_OK) null
            else if (conn.contentLength > maxBytes) null
            else conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes || System.nanoTime() > deadline) return null
                }
                // conn.url is where the redirects ended.
                val finalUrl = conn.url.toString()
                val next = if (url == finalUrl) FontValidators.headers(conn) else emptyMap()
                Fetched(out.toByteArray(), finalUrl, next)
            }
        } finally {
            cutOff.cancel(false)
            conn.disconnect()
        }
    } catch (_: Exception) {
        null
    }

    /** The longest a stylesheet or font request may take in all. */
    private const val REQUEST_DEADLINE_MS = 30_000L

    /** Closes a request still running at its deadline ([httpFetch]). */
    private val DEADLINES = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "vitro-font-deadline").apply { isDaemon = true }
    }
}
