/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.island

import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import dev.glassworks.web.WebSocketStreams
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/**
 * Home Assistant's ingress (an add-on's pages, `/api/hassio_ingress/…`) for the islands, on a loopback origin of its
 * own (#1923): scrypted-camera-card reaches Scrypted through it by default.
 *
 * Ingress is never served from the island origin, which holds the capability and whose proxy adds the panel's token:
 * an add-on's page there could read the island page or its address, and call HA's API with that token. The island
 * server answers an ingress path with a redirect here ([redirect]), where:
 * - only `/api/hassio_ingress/…` is served, by its raw and its decoded path alike; anything else is a 404;
 * - HA hears the page's `ingress_session` cookie alone (which is what HA lets ingress in by), never another cookie,
 *   and never the panel's token: this server has none, and knows no capability;
 * - the island origin, and it alone, may read the answers (CORS with credentials), so the card's own requests work.
 *
 * The card sets its cookie for `/api/hassio_ingress/` on the island origin; a cookie isn't bound to a port, so the
 * browser sends it here too. An add-on's page loaded here (an iframe) loads its own files here, with the cookie.
 */
internal class IslandIngressServer(
    /** The island server's origin: the one other origin allowed to read the answers. */
    private val islandOrigin: () -> String?,
    /** Home Assistant's origin. */
    private val haOrigin: () -> String?,
    private val log: (String) -> Unit = {},
) {
    private var server: HttpServer? = null

    /** An add-on's WebSockets through ingress (Scrypted's engine.io). */
    private val sockets = IngressSockets(log)

    val port: Int get() = server?.localPort ?: -1
    val origin: String? get() = port.takeIf { it > 0 }?.let { "http://127.0.0.1:$it" }

    /** Closed with its owner ([stop]): a request still in flight then can't start it again; [reopen] lets it. */
    private var closed = false

    /** Starts this origin once, and gives it. Throws while it is closed ([stop]), until [reopen]. */
    @Synchronized
    fun ensureStarted(): String {
        origin?.let { return it }
        if (closed) throw IOException("the ingress origin is closed")
        val s = HttpServer(
            port = 0,
            handler = { req -> handle(req).with(mapOf("Referrer-Policy" to "same-origin")) },
            bindAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)),
            log = { log(islandHttpLog(it)) },
            maxBody = 256 * 1024,
            workers = 8,
            queued = 64,
            // Sockets on threads of their own, so they never hold the workers the requests need.
            upgradeThreads = IngressSockets.MAX_SOCKETS,
        )
        s.start()
        server = s
        return "http://127.0.0.1:${s.localPort}"
    }

    /** Stops this origin and closes it: nothing starts it again until [reopen]. */
    @Synchronized
    fun stop() {
        closed = true
        sockets.closeAll()
        server?.stop()
        server = null
    }

    /** Lets [ensureStarted] start this origin again: its owner started again. */
    @Synchronized
    fun reopen() {
        closed = false
    }

    /** The island server's answer for an ingress [target] (path and query, without the capability): here, instead. */
    fun redirect(target: String): HttpResponse {
        val here = runCatching { ensureStarted() }.getOrElse { return HttpResponse.text(503, "Ingress isn't available") }
        return HttpResponse(307, mapOf("Location" to here + target, "Cache-Control" to "no-store"), ByteArray(0))
    }

    private fun handle(req: HttpRequest): HttpResponse {
        if (req.headers["host"]?.trim()?.lowercase() != "127.0.0.1:$port") return HttpResponse.text(421, "Misdirected request")
        // The target as the client wrote it, too: an absolute `http://host/…` or `//host/…` one names another host.
        if (!servable(req.path) || req.rawTarget?.startsWith(PREFIX) != true) {
            log("ingress: refused a path that isn't ingress (${req.method})")
            return HttpResponse.text(404, "Not found")
        }
        WebSocketStreams.key(req)?.let { key -> return socket(req, key) }
        val cors = cors(req)
        if (req.method == "OPTIONS") {
            if ("Access-Control-Allow-Origin" !in cors) return HttpResponse.text(403, "Not allowed")
            val asked = req.headers["access-control-request-headers"]?.trim().orEmpty()
            val allowed = if (TOKENS.matches(asked)) mapOf("Access-Control-Allow-Headers" to asked) else emptyMap()
            return HttpResponse(
                204,
                cors + allowed + mapOf("Access-Control-Allow-Methods" to METHODS.joinToString(", "), "Access-Control-Max-Age" to "600"),
                ByteArray(0),
            )
        }
        if (req.method !in METHODS) return HttpResponse.text(405, "Method not allowed")
        return proxy(req).with(cors)
    }

    /**
     * An ingress WebSocket: from a page of the island origin (the card's) or of this one (an add-on's page here) alone,
     * as the browser writes its Origin, so a page of another site can't ride the cookie; with the session cookie, which
     * is all HA hears, and no token. A socket has no CORS: the Origin is the check.
     */
    private fun socket(req: HttpRequest, key: String): HttpResponse {
        val from = req.headers["origin"]?.trim()
        if (from == null || (from != islandOrigin() && from != origin)) {
            log("ingress: refused a socket from another origin")
            return HttpResponse.text(403, "Not allowed")
        }
        val cookie = ingressCookie(req.headers["cookie"]) ?: return HttpResponse.text(403, "Not allowed")
        val home = haHome(haOrigin()) ?: return HttpResponse.text(503, "Home Assistant not configured")
        return sockets.open(req, key, home, req.rawTarget ?: req.target, cookie)
    }

    /** CORS for the island origin, the one other origin allowed to read an answer; nothing for any other. */
    private fun cors(req: HttpRequest): Map<String, String> {
        val island = islandOrigin() ?: return emptyMap()
        if (req.headers["origin"]?.trim() != island) return mapOf("Vary" to "Origin")
        return mapOf("Access-Control-Allow-Origin" to island, "Access-Control-Allow-Credentials" to "true", "Vary" to "Origin")
    }

    private fun proxy(req: HttpRequest): HttpResponse {
        val home = haHome(haOrigin()) ?: return HttpResponse.text(503, "Home Assistant not configured")
        val base = "${home.protocol}://${home.authority}"
        val cookie = ingressCookie(req.headers["cookie"])
        // Only the path and query come from the request, as the client wrote them (a key given twice stays twice) and
        // checked as ingress above ([servable]): the scheme, host and port are Home Assistant's own, on every hop.
        var file = req.rawTarget ?: req.target
        var hops = 0
        return try {
            while (true) {
                val url = URL(home.protocol, home.host, home.port, file)
                // Home Assistant's own origin on every hop, whatever the path holds (an `@`, say).
                if (url.protocol != home.protocol || url.host != home.host || url.port != home.port) {
                    return HttpResponse.text(502, "Proxy error: not Home Assistant")
                }
                val conn = url.openConnection() as HttpURLConnection
                try {
                    conn.requestMethod = req.method
                    conn.connectTimeout = 8_000
                    conn.readTimeout = 15_000
                    conn.instanceFollowRedirects = false
                    // The session cookie alone: never another cookie, never a token (this server has none).
                    cookie?.let { conn.setRequestProperty("Cookie", "$INGRESS_COOKIE=$it") }
                    req.headers["content-type"]?.let { conn.setRequestProperty("Content-Type", it) }
                    req.headers["accept"]?.let { conn.setRequestProperty("Accept", it) }
                    req.headers["x-requested-with"]?.let { conn.setRequestProperty("X-Requested-With", it) }
                    if (req.body.isNotEmpty() && req.method in BODY_METHODS) {
                        conn.doOutput = true
                        conn.outputStream.use { it.write(req.body) }
                    }
                    val code = conn.responseCode
                    val location = conn.getHeaderField("Location")
                    if (code in REDIRECTS && location != null) {
                        // Only within HA's ingress: an add-on can't send its cookie anywhere else.
                        val next = VitroIslandServer.sameOriginRedirect(base, url.toString(), location)?.let(::URL)
                        if (next == null || !servable(next.path.ifEmpty { "/" }) || ++hops > MAX_REDIRECTS) {
                            log("ingress: refused a redirect out of ingress")
                            return HttpResponse.text(502, "Proxy error: redirect out of ingress")
                        }
                        // A GET or HEAD is followed here. Another method's redirect goes back to the page, as HA gave it,
                        // to the same path on this origin: the browser decides how to go on (a 303 as a GET).
                        if (req.method != "GET" && req.method != "HEAD") {
                            val here = origin ?: return HttpResponse.text(503, "Ingress isn't available")
                            return HttpResponse(code, mapOf("Location" to here + next.file, "Cache-Control" to "no-store"), ByteArray(0))
                        }
                        file = next.file
                        continue
                    }
                    val headers = mapOf(
                        "Cache-Control" to "no-store",
                        "Content-Type" to (conn.contentType ?: "application/octet-stream"),
                        "X-Content-Type-Options" to "nosniff",
                    )
                    if (code == 204 || code == 205 || req.method == "HEAD") return HttpResponse(code, headers, ByteArray(0))
                    val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                    val bytes = stream?.use {
                        VitroIslandServer.readCapped(it, VitroIslandServer.MAX_PROXY_BODY, expected = conn.contentLength.toLong()) // an Int: getContentLengthLong is API 24
                    } ?: ByteArray(0)
                    return HttpResponse(code, headers, bytes)
                } finally {
                    conn.disconnect()
                }
            }
            @Suppress("UNREACHABLE_CODE")
            HttpResponse.text(502, "Proxy error")
        } catch (e: IOException) {
            HttpResponse.text(502, "Proxy error: ${e.message}")
        }
    }

    companion object {
        private const val PREFIX = "/api/hassio_ingress/"

        /** HA's ingress cookie: an add-on's pages let a request in by it (`hassio/ingress.py`). */
        private const val INGRESS_COOKIE = "ingress_session"

        /** What HA makes one of (hex), with room: anything else (a quote, a comma, another cookie) isn't one. */
        private val INGRESS_SESSION = Regex("[A-Za-z0-9_-]{1,1024}")

        private val METHODS = listOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")
        private val BODY_METHODS = setOf("POST", "PUT", "PATCH", "DELETE")
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private const val MAX_REDIRECTS = 5

        /** `Access-Control-Request-Headers`: header names, comma-separated. */
        private val TOKENS = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+(\\s*,\\s*[!#$%&'*+.^_`|~0-9A-Za-z-]+)*")

        /**
         * True when [path] (raw) names HA's ingress as HA would route it: decoded, with runs of slashes as one. The
         * island server sends every such path here, so it never goes from there with the panel's token, however it
         * is written.
         */
        internal fun ingressPath(path: String): Boolean {
            val routed = percentDecoded(path).replace(Regex("/{2,}"), "/")
            return routed.startsWith(PREFIX) || routed == PREFIX.dropLast(1)
        }

        /**
         * What this server serves: a path under ingress, written plainly. Its raw form under [PREFIX], with no dot
         * segment (escaped or not), backslash or escaped slash or backslash ([VitroIslandServer.safePath]) and no empty
         * segment: what escapes remain can't change its segments, so HA routes it where it says.
         */
        internal fun servable(path: String): Boolean =
            path.startsWith(PREFIX) && VitroIslandServer.safePath(path) && "//" !in path

        /**
         * The `ingress_session` value in a request's [cookie] header: the first one, as a browser lists the most
         * specific path first. Null when there's none, or it isn't a plain token. Every other cookie stays behind.
         */
        internal fun ingressCookie(cookie: String?): String? {
            val value = cookie?.split(';')?.map { it.trim() }
                ?.firstOrNull { it.startsWith("$INGRESS_COOKIE=") }?.removePrefix("$INGRESS_COOKIE=")
                ?: return null
            return value.takeIf { INGRESS_SESSION.matches(it) }
        }

        /**
         * The configured Home Assistant [origin], parsed once for a request: `http` or `https`, a host and maybe a
         * port, nothing else (no user, path, query or fragment). Null for anything else: nothing is asked of it. The
         * request never names the host; plain `http` (HA on the LAN, as the user configured it) is plain only to it.
         */
        internal fun haHome(origin: String?): URL? {
            val u = runCatching { URL(origin?.trimEnd('/') ?: return null) }.getOrNull() ?: return null
            if (u.protocol != "http" && u.protocol != "https") return null
            if (u.host.isNullOrEmpty() || u.userInfo != null || u.path.isNotEmpty() || u.query != null || u.ref != null) return null
            if (u.port != -1 && u.port !in 1..65535) return null
            return u
        }

        /** [path] with its `%XX` escapes decoded as UTF-8 (a malformed one is kept as it is). */
        private fun percentDecoded(path: String): String {
            if ('%' !in path) return path
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < path.length) {
                val c = path[i]
                val hex = if (c == '%' && i + 3 <= path.length) path.substring(i + 1, i + 3).toIntOrNull(16) else null
                if (hex != null) {
                    out.write(hex)
                    i += 3
                } else {
                    out.write(c.toString().toByteArray(Charsets.UTF_8))
                    i++
                }
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        }
    }
}
