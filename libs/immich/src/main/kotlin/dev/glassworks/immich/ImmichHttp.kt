/* SPDX-License-Identifier: MIT */

package dev.glassworks.immich

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * How [ImmichClient] reaches the server: one request, one answer. [urlConnection] is the real one; tests pass recorded
 * answers. It never follows a redirect: a 3xx comes back as it is, and the client refuses it.
 */
public fun interface ImmichHttp {
    /**
     * One request.
     *
     * @property method `GET` or `POST`.
     * @property url The whole URL, the API's root and the path.
     * @property headers Sent as given: `x-api-key`, `accept`, `content-type`, `range`, `accept-encoding`.
     * @property body JSON, or null for none.
     */
    public class Request(
        public val method: String,
        public val url: String,
        public val headers: Map<String, String>,
        public val body: ByteArray? = null,
    )

    /**
     * One answer, which [close] releases.
     *
     * @property status The HTTP status: a 3xx is never followed.
     * @property headers By lowercase name, the last value of each.
     * @property body What the server sent, read once.
     */
    public class Response(
        public val status: Int,
        public val headers: Map<String, String>,
        public val body: InputStream,
        private val done: () -> Unit = {},
    ) : Closeable {
        private val cut = AtomicBoolean()

        /**
         * Releases the connection and leaves [body] alone, so another thread may call it while one reads: on Android the
         * read then fails at once, elsewhere it may wait for its timeout. [close] is still due, after that read.
         */
        public fun disconnect() {
            if (!cut.getAndSet(true)) done()
        }

        /**
         * Releases the connection, then closes [body]: the other way round, Android first reads on in a body that isn't
         * at its end. Not while another thread reads [body].
         */
        override fun close() {
            try {
                disconnect()
            } finally {
                try { body.close() } catch (_: IOException) {}
            }
        }
    }

    /** Sends [request]. Throws [IOException] when the server can't be reached. */
    public fun send(request: Request): Response

    /** The real transport. */
    public companion object {
        /**
         * The real transport, over [HttpURLConnection]: no redirects followed, no caches, [userAgent] saying who asks,
         * and timeouts so a server that stalls frees the caller.
         */
        public fun urlConnection(userAgent: String, connectTimeoutMs: Int = 15_000, readTimeoutMs: Int = 30_000): ImmichHttp =
            ImmichHttp { r ->
                val c = URL(r.url).openConnection() as HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.useCaches = false
                    c.connectTimeout = connectTimeoutMs
                    c.readTimeout = readTimeoutMs
                    c.requestMethod = r.method
                    c.setRequestProperty("user-agent", userAgent)
                    for ((k, v) in r.headers) c.setRequestProperty(k, v)
                    if (r.body != null) {
                        c.doOutput = true
                        c.setFixedLengthStreamingMode(r.body.size)
                        c.outputStream.use { it.write(r.body) }
                    }
                    val status = c.responseCode
                    val headers = c.headerFields.orEmpty().entries
                        .filter { it.key != null && it.value.isNotEmpty() }
                        .associate { it.key.lowercase() to it.value.last() }
                    val body = (if (status >= 400) c.errorStream else c.inputStream) ?: java.io.ByteArrayInputStream(ByteArray(0))
                    Response(status, headers, body) { c.disconnect() }
                } catch (e: IOException) {
                    c.disconnect()
                    throw e
                }
            }
    }
}
