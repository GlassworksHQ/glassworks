/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.shard.format.ShardPackage
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * A shard's link (#940): a `.gwp` someone pasted on the Manage page, fetched to install it and, later, to check it for
 * a newer version ([ShardUpdates]). HTTPS only, redirects included, with the app update's timeouts
 * ([dev.glassworks.update.UpdateManager]); a body larger than [ShardPackage.MAX_ZIP] is refused, and [ShardStore.stage]
 * stops reading at that size whatever the server says.
 */
fun interface ShardLinks {
    /** What a fetch got: the package, or that it hasn't changed since [etag]/[lastModified] (`304`). */
    class Fetched(
        /** The `.gwp`, or null when it hasn't changed. */
        val body: InputStream?,
        /** The server's `ETag` and `Last-Modified`, to send next time. */
        val etag: String?,
        val lastModified: String?,
        private val done: () -> Unit = {},
    ) : Closeable {
        override fun close() {
            runCatching { body?.close() }
            done()
        }
    }

    /**
     * Fetches [url], conditionally when [etag] or [lastModified] is given. Throws [IOException] for anything but a
     * `200` or a `304`, a link that isn't HTTPS, or a body too large.
     */
    fun fetch(url: String, etag: String?, lastModified: String?): Fetched

    companion object {
        /** The longest link the Manage page takes. */
        const val MAX_LINK = 2048

        /** [raw] as a link the panel fetches: `https://` with a host, trimmed, or null. */
        fun checked(raw: String): String? {
            val url = raw.trim()
            if (url.length > MAX_LINK || url.any { it.isWhitespace() || it.code < 0x20 }) return null
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrEmpty() || uri.rawUserInfo != null) return null
            return url
        }

        /** The panel's own fetch, over [HttpURLConnection], saying who asks with [userAgent]. */
        fun https(userAgent: String): ShardLinks = ShardLinks { url, etag, lastModified ->
            if (checked(url) == null) throw IOException("not an HTTPS link")
            // The link a Home Assistant administrator gave on Manage, checked above (https, a host, no user info): fetching
            // where they point is the feature. Redirects stay on HTTPS, and the body is capped.
            val c = URL(url).openConnection() as HttpURLConnection // nosemgrep
            try {
                c.connectTimeout = CONNECT_TIMEOUT_MS
                c.readTimeout = READ_TIMEOUT_MS
                c.instanceFollowRedirects = true // https -> https only (HttpURLConnection never switches protocol)
                c.setRequestProperty("User-Agent", userAgent)
                c.setRequestProperty("accept", "application/octet-stream")
                etag?.let { c.setRequestProperty("If-None-Match", it) }
                lastModified?.let { c.setRequestProperty("If-Modified-Since", it) }
                val code = c.responseCode
                if (c.url.protocol != "https") throw IOException("redirected to ${c.url.protocol}")
                when (code) {
                    HttpURLConnection.HTTP_NOT_MODIFIED -> {
                        c.disconnect()
                        Fetched(null, etag, lastModified)
                    }
                    HttpURLConnection.HTTP_OK -> {
                        val length = c.getHeaderField("content-length")?.toLongOrNull() ?: -1L
                        if (length > ShardPackage.MAX_ZIP) throw IOException("the package is $length bytes")
                        Fetched(c.inputStream, c.getHeaderField("etag"), c.getHeaderField("Last-Modified")) { c.disconnect() }
                    }
                    else -> throw IOException("HTTP $code")
                }
            } catch (e: IOException) {
                c.disconnect()
                throw e
            }
        }

        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
    }
}
