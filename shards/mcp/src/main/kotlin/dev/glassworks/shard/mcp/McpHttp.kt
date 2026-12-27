/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.mcp

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Parsed HTTP/1.1 request with lowercase header names. */
internal class McpHttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: ByteArray,
    val remote: String?,
    val query: String = "",
)

/** HTTP/1.1 response written by [McpHttpServer]. */
internal class McpHttpResponse(
    val status: Int,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = ByteArray(0),
) {
    companion object {
        fun json(status: Int, json: String, extra: Map<String, String> = emptyMap()): McpHttpResponse =
            McpHttpResponse(
                status = status,
                headers = mapOf(
                    "Content-Type" to "application/json;charset=utf-8",
                    "Cache-Control" to "no-store",
                    "X-Content-Type-Options" to "nosniff",
                ) + extra,
                body = json.toByteArray(Charsets.UTF_8),
            )

        fun empty(status: Int, extra: Map<String, String> = emptyMap()): McpHttpResponse =
            McpHttpResponse(
                status = status,
                headers = mapOf(
                    "Cache-Control" to "no-store",
                    "X-Content-Type-Options" to "nosniff",
                ) + extra,
                body = ByteArray(0),
            )
    }
}

/**
 * Lightweight, bounded HTTP/1.1 `ServerSocket` server for the MCP shard.
 *
 * Designed for embedded panels (low RAM, few worker threads, strict request deadline, capped bodies). Closing via
 * [stop] immediately closes the listener and all active client sockets.
 */
internal class McpHttpServer(
    private val port: Int,
    private val handler: (McpHttpRequest) -> McpHttpResponse,
    private val bindAddress: InetAddress? = null,
    private val maxBodyBytes: Int = MAX_BODY_BYTES,
    private val requestDeadlineMs: Long = REQUEST_DEADLINE_MS,
    workers: Int = DEFAULT_WORKERS,
    queued: Int = DEFAULT_QUEUED,
) {
    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    @Volatile private var acceptThread: Thread? = null
    private val openSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val pool = ThreadPoolExecutor(workers, workers, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(queued)) { r ->
        Thread(r, "gw-mcp-http").apply { isDaemon = true }
    }
    private val watchdog = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "gw-mcp-watchdog").apply { isDaemon = true }
    }

    val localPort: Int get() = serverSocket?.localPort ?: -1

    @Throws(IOException::class)
    fun start() {
        val ss = ServerSocket() // nosemgrep
        ss.reuseAddress = true
        try {
            ss.bind(InetSocketAddress(bindAddress, port)) // nosemgrep
        } catch (e: IOException) {
            runCatching { ss.close() }
            throw e
        }
        serverSocket = ss
        running = true
        acceptThread = Thread({
            while (running) {
                val sock = try {
                    ss.accept()
                } catch (_: IOException) {
                    break
                }
                openSockets += sock
                try {
                    pool.execute { serve(sock) }
                } catch (_: RejectedExecutionException) {
                    runCatching {
                        writeResponse(sock.getOutputStream(), McpHttpResponse.empty(503))
                    }
                    closeQuietly(sock)
                }
            }
        }, "gw-mcp-accept").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread?.takeIf { it !== Thread.currentThread() }?.let { t ->
            try {
                t.join(STOP_WAIT_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        acceptThread = null
        pool.shutdownNow()
        watchdog.shutdownNow()
        for (sock in openSockets) closeQuietly(sock)
        openSockets.clear()
    }

    private fun serve(sock: Socket) {
        val deadlineNs = System.nanoTime() + requestDeadlineMs * 1_000_000L
        try {
            val deadline = DeadlineInput(sock, deadlineNs)
            val input = BufferedInputStream(deadline)
            val out = sock.getOutputStream()
            val req = try {
                readRequest(input, out, maxBodyBytes, sock.inetAddress?.hostAddress)
            } catch (_: TooLarge) {
                writeWithDeadline(sock, out, McpHttpResponse.json(413, """{"error":"payload_too_large"}"""), deadlineNs)
                return
            } catch (_: BadRequest) {
                writeWithDeadline(sock, out, McpHttpResponse.json(400, """{"error":"bad_request"}"""), deadlineNs)
                return
            } ?: return
            val res = try {
                handler(req)
            } catch (_: Throwable) {
                McpHttpResponse.json(500, """{"error":"internal_error"}""")
            }
            writeWithDeadline(sock, out, res, deadlineNs)
        } catch (_: SocketTimeoutException) {
            val timeoutWriteDeadlineNs = System.nanoTime() + minOf(requestDeadlineMs, 1_000L) * 1_000_000L
            runCatching {
                writeWithDeadline(sock, sock.getOutputStream(), McpHttpResponse.json(408, """{"error":"request_timeout"}"""), timeoutWriteDeadlineNs)
            }
        } catch (_: IOException) {
            // Client disconnected or write deadline expired.
        } finally {
            closeQuietly(sock)
        }
    }

    /** Bounds response writes by closing [sock] from [watchdog] if the peer stops reading past [deadlineNs]. */
    private fun writeWithDeadline(sock: Socket, out: OutputStream, res: McpHttpResponse, deadlineNs: Long) {
        val remMs = (deadlineNs - System.nanoTime()) / 1_000_000L
        if (remMs <= 0L) {
            closeQuietly(sock)
            return
        }
        val kill = try {
            watchdog.schedule({ closeQuietly(sock) }, remMs, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            closeQuietly(sock)
            return
        }
        try {
            writeResponse(out, res)
        } finally {
            kill.cancel(false)
        }
    }

    private fun closeQuietly(sock: Socket) {
        runCatching { sock.close() }
        openSockets -= sock
    }

    private fun writeResponse(out: OutputStream, res: McpHttpResponse) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(res.status).append(' ').append(reason(res.status)).append("\r\n")
        for ((k, v) in res.headers) {
            if (hasLineBreak(k) || hasLineBreak(v)) continue
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        if (res.status !in 100..199 && res.status != 204) {
            sb.append("Content-Length: ").append(res.body.size).append("\r\n")
        }
        sb.append("connection").append(':').append(' ').append("close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (res.status !in 100..199 && res.status != 204 && res.body.isNotEmpty()) out.write(res.body)
        out.flush()
    }

    private fun hasLineBreak(s: String): Boolean = '\r' in s || '\n' in s

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        202 -> "ACCEPTED"
        204 -> "NO_CONTENT"
        400 -> "BAD_REQUEST"
        401 -> "UNAUTHORIZED"
        403 -> "FORBIDDEN"
        404 -> "NOT_FOUND"
        405 -> "METHOD_NOT_ALLOWED"
        408 -> "REQUEST_TIMEOUT"
        413 -> "PAYLOAD_TOO_LARGE"
        415 -> "UNSUPPORTED_MEDIA_TYPE"
        500 -> "INTERNAL_SERVER_ERROR"
        503 -> "SERVICE_UNAVAILABLE"
        else -> "STATUS"
    }

    private class BadRequest : IOException()
    private class TooLarge : IOException()

    private class DeadlineInput(private val sock: Socket, private val deadlineNs: Long) : InputStream() {
        private val raw = sock.getInputStream()

        private fun arm() {
            val remMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()
            if (remMs <= 0) throw SocketTimeoutException()
            sock.soTimeout = remMs.coerceAtLeast(1)
        }

        override fun read(): Int {
            arm()
            return raw.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            arm()
            return raw.read(b, off, len)
        }
    }

    companion object {
        const val MAX_BODY_BYTES = 64 * 1024
        const val REQUEST_DEADLINE_MS = 10_000L
        private const val DEFAULT_WORKERS = 4
        private const val DEFAULT_QUEUED = 16
        private const val STOP_WAIT_MS = 2_000L
        private const val MAX_HEADER_LINE = 4096
        private const val MAX_HEADERS = 64
        private const val MAX_HEADER_BYTES = 16 * 1024
        private val SINGLETON_HEADERS = setOf("host", "origin", "content-length", "authorization", "mcp-session-id")

        internal fun readRequest(
            input: InputStream,
            out: OutputStream?,
            maxBody: Int,
            remote: String?,
        ): McpHttpRequest? {
            val line = readLine(input) ?: return null
            if (line.isEmpty()) throw BadRequest()
            val parts = line.split(' ')
            if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) throw BadRequest()
            val method = parts[0]
            val target = parts[1]
            if (!target.startsWith("/")) throw BadRequest()
            val path = target.substringBefore('?')
            val query = target.substringAfter('?', "")

            val headers = LinkedHashMap<String, String>()
            var count = 0
            var totalHeaderBytes = line.length
            while (true) {
                val h = readLine(input) ?: throw BadRequest()
                if (h.isEmpty()) break
                totalHeaderBytes += h.length
                if (++count > MAX_HEADERS || totalHeaderBytes > MAX_HEADER_BYTES) throw BadRequest()
                val colon = h.indexOf(':')
                if (colon <= 0) throw BadRequest()
                val rawName = h.substring(0, colon)
                if (!isHeaderToken(rawName)) throw BadRequest()
                val name = rawName.lowercase()
                val value = h.substring(colon + 1).trim()
                if (name in SINGLETON_HEADERS && name in headers) throw BadRequest()
                headers[name] = value
            }

            if (headers["transfer-encoding"] != null) throw BadRequest()
            val contentLength = headers["content-length"]?.let { raw ->
                val n = raw.toIntOrNull() ?: throw BadRequest()
                if (n < 0) throw BadRequest()
                if (n > maxBody) throw TooLarge()
                n
            } ?: 0

            if (out != null && contentLength > 0 && headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                out.write(("HTTP/1.1" + " " + 100 + " " + "CONTINUE" + "\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                out.flush()
            }

            val body = ByteArray(contentLength)
            var off = 0
            while (off < contentLength) {
                val n = input.read(body, off, contentLength - off)
                if (n < 0) throw BadRequest()
                off += n
            }
            return McpHttpRequest(method, path, headers, body, remote, query)
        }

        private fun isHeaderToken(name: String): Boolean =
            name.isNotEmpty() && name.all { c ->
                c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "!#\$%&'*+-.^_`|~"
            }

        private fun readLine(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            var sawCr = false
            while (true) {
                val b = input.read()
                if (b < 0) return if (out.size() == 0 && !sawCr) null else throw BadRequest()
                if (b == '\r'.code) {
                    if (sawCr) throw BadRequest()
                    sawCr = true
                    continue
                }
                if (b == '\n'.code) break
                if (sawCr) throw BadRequest()
                if (out.size() >= MAX_HEADER_LINE) throw BadRequest()
                out.write(b)
            }
            return String(out.toByteArray(), Charsets.ISO_8859_1)
        }

        /**
         * Strict `Host` header check preventing DNS rebinding: allows only [ownHosts] with an optional valid port.
         */
        fun hostAllowed(host: String?, ownHosts: Set<String>): Boolean {
            val h = host?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it.length <= 255 } ?: return false
            val name = when {
                h.startsWith("[") -> {
                    val close = h.indexOf(']')
                    if (close <= 1 || !portOrNothing(h.substring(close + 1))) return false
                    h.substring(1, close)
                }
                h.count { it == ':' } == 1 -> h.substringBefore(':').takeIf { portOrNothing(h.substring(h.indexOf(':'))) && it.isNotEmpty() } ?: return false
                ':' in h -> return false
                else -> h
            }
            return name in ownHosts
        }

        /**
         * Strict `Origin` header check per MCP Streamable HTTP specification:
         * - Absent `Origin` is allowed (standard native CLI / desktop MCP clients).
         * - Present `Origin` must be `http://` or `https://` on the local network (loopback, `.local`, private/link-local
         *   IP, or one of [ownHosts]). `"null"` and public origins are rejected.
         */
        fun originAllowed(origin: String?, ownHosts: Set<String>): Boolean {
            if (origin == null) return true
            val trimmed = origin.trim()
            if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return false
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase() ?: return false
            if (scheme != "http" && scheme != "https") return false
            val host = uri.host?.trim('[', ']')?.lowercase()?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: return false
            if (host in ownHosts || host == "localhost" || host.endsWith(".local")) return true
            val literal = host.all { it.isDigit() || it == '.' } || (':' in host && host.all { it.isLetterOrDigit() || it == ':' || it == '.' })
            if (!literal) return false
            return runCatching { isLocalAddress(InetAddress.getByName(host)) }.getOrDefault(false)
        }

        private fun isLocalAddress(addr: InetAddress): Boolean {
            if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress) return true
            val b = addr.address
            // IPv6 Unique Local Address (fc00::/7)
            if (b.size == 16 && (b[0].toInt() and 0xFE) == 0xFC) return true
            return false
        }

        private fun portOrNothing(rest: String): Boolean {
            if (rest.isEmpty()) return true
            if (rest[0] != ':') return false
            val digits = rest.substring(1)
            if (digits.isEmpty() || digits.length > 5 || digits.any { it !in '0'..'9' }) return false
            return digits.toInt() in 1..65535
        }
    }
}
