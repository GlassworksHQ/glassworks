package dev.glassworks.avtransport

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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One HTTP request. Header names are lower case. */
internal class HttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    /** Who sent it: the address GENA callbacks are checked against. Null only for requests parsed in tests. */
    var remote: InetAddress? = null

    fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]
}

/** One HTTP response. [after] runs once it's been written: GENA's first event goes out only after its SID. */
internal class HttpResponse(
    val status: Int,
    val headers: List<Pair<String, String>> = emptyList(),
    val body: ByteArray = ByteArray(0),
    val after: (() -> Unit)? = null,
) {
    companion object {
        fun xml(status: Int, xml: String) =
            HttpResponse(status, listOf("CONTENT-TYPE" to "text/xml; charset=\"utf-8\""), xml.toByteArray(Charsets.UTF_8))

        fun empty(status: Int) = HttpResponse(status)
    }
}

/** An HTTP error to answer with before the request was read in full. */
internal class HttpError(val status: Int) : IOException("HTTP $status")

/**
 * A small HTTP/1.1 server for the device and service descriptions, SOAP control and GENA subscriptions: one request
 * per connection, bounded sizes, a timeout on each read and a deadline for the whole request, and a few worker
 * threads. A connection beyond what the workers and their queue hold is closed at once instead of waiting, and
 * [stop] closes every connection it accepted, queued or being served.
 */
internal class HttpServer(private val handler: (HttpRequest) -> HttpResponse) {
    private val lock = Any()
    private var server: ServerSocket? = null
    private var acceptor: Thread? = null
    private var workers: ThreadPoolExecutor? = null
    private val open = HashSet<Socket>() // accepted and not yet closed, guarded by lock

    /** How long a client has to send its whole request, however slowly it trickles in. */
    var requestDeadlineMs: Long = REQUEST_DEADLINE_MS

    /** Listens on [bind]:[port] (0 picks one) and returns the port. */
    fun start(bind: InetAddress, port: Int): Int = synchronized(lock) {
        check(server == null) { "already started" }
        val s = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bind, port), 16)
        }
        server = s
        val pool = ThreadPoolExecutor(WORKERS, WORKERS, 30, TimeUnit.SECONDS, ArrayBlockingQueue(QUEUE)) { r ->
            Thread(r, "avtransport-http").apply { isDaemon = true }
        }
        pool.allowCoreThreadTimeOut(true)
        workers = pool
        acceptor = Thread({ accept(s, pool) }, "avtransport-accept").apply { isDaemon = true; start() }
        s.localPort
    }

    /** Stops listening and closes every connection: those being served and those still queued. */
    fun stop() {
        val (s, a, w) = synchronized(lock) {
            Triple(server.also { server = null }, acceptor.also { acceptor = null }, workers.also { workers = null })
        }
        try { s?.close() } catch (_: IOException) {}
        if (a != null && a !== Thread.currentThread()) {
            try { a.join(1_000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        w?.shutdownNow()
        val sockets = synchronized(lock) { open.toList().also { open.clear() } }
        for (socket in sockets) closeQuietly(socket)
    }

    private fun accept(s: ServerSocket, pool: ThreadPoolExecutor) {
        while (!s.isClosed) {
            val socket = try { s.accept() } catch (_: IOException) { return }
            val current = synchronized(lock) { (server === s).also { if (it) open += socket } }
            if (!current) { closeQuietly(socket); return }
            try {
                pool.execute { serve(s, socket) }
            } catch (_: RejectedExecutionException) {
                release(socket)
            }
        }
    }

    private fun serve(s: ServerSocket, socket: Socket) {
        try {
            socket.soTimeout = READ_TIMEOUT_MS
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(requestDeadlineMs)
            val input = BufferedInputStream(DeadlineInputStream(socket, deadline))
            val output = socket.getOutputStream()
            val response = try {
                val request = read(input) { output.write(CONTINUE); output.flush() }
                request.remote = socket.inetAddress
                // A request that finished arriving after stop() is dropped, never handed to a renderer started since.
                if (synchronized(lock) { server !== s }) return
                try {
                    handler(request).let { if (request.method == "HEAD") HttpResponse(it.status, it.headers) else it }
                } catch (e: RuntimeException) {
                    HttpResponse.empty(500)
                }
            } catch (e: HttpError) {
                HttpResponse.empty(e.status)
            }
            write(output, response)
            response.after?.invoke()
        } catch (_: IOException) {
        } finally {
            release(socket)
        }
    }

    private fun release(socket: Socket) {
        synchronized(lock) { open -= socket }
        closeQuietly(socket)
    }

    /**
     * The socket's input, with a deadline for everything read from it: each read waits at most until then (and at
     * most [READ_TIMEOUT_MS]), so a client that sends one byte at a time can't hold a worker past the deadline.
     */
    private class DeadlineInputStream(private val socket: Socket, private val deadlineNanos: Long) : InputStream() {
        private val input = socket.getInputStream()

        private fun arm() {
            val left = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
            if (left <= 0) throw SocketTimeoutException("request deadline")
            socket.soTimeout = left.coerceAtMost(READ_TIMEOUT_MS.toLong()).toInt().coerceAtLeast(1)
        }

        override fun read(): Int { arm(); return input.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int { arm(); return input.read(b, off, len) }
        override fun available(): Int = input.available()
        override fun close() = input.close()
    }

    internal companion object {
        const val WORKERS = 4
        const val QUEUE = 16
        const val READ_TIMEOUT_MS = 10_000
        const val REQUEST_DEADLINE_MS = 15_000L
        const val MAX_HEAD = 16 * 1024
        const val MAX_HEADERS = 64
        const val MAX_BODY = 128 * 1024
        private val CONTINUE = "HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.ISO_8859_1)

        /**
         * Reads one request: the request line, headers, and a body by Content-Length or chunked. [continue100] is
         * called when the client waits for `100 Continue` before it sends the body.
         */
        fun read(input: InputStream, continue100: () -> Unit = {}): HttpRequest {
            var budget = MAX_HEAD
            fun line(): String? {
                val out = ByteArrayOutputStream()
                while (true) {
                    val b = input.read()
                    if (b == -1) return if (out.size() == 0) null else throw HttpError(400)
                    if (--budget < 0) throw HttpError(431)
                    if (b == '\n'.code) break
                    out.write(b)
                }
                return out.toString("ISO-8859-1").removeSuffix("\r")
            }
            val requestLine = line() ?: throw IOException("closed")
            val parts = requestLine.split(' ')
            if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) throw HttpError(400)
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val l = line() ?: throw HttpError(400)
                if (l.isEmpty()) break
                if (headers.size >= MAX_HEADERS) throw HttpError(431)
                val colon = l.indexOf(':')
                if (colon <= 0) throw HttpError(400)
                val name = l.substring(0, colon).trim().lowercase(Locale.ROOT)
                val value = l.substring(colon + 1).trim()
                headers[name] = headers[name]?.let { "$it, $value" } ?: value
            }
            val chunked = headers["transfer-encoding"]?.lowercase(Locale.ROOT)?.contains("chunked") == true
            val length = headers["content-length"]?.let { it.toLongOrNull() ?: throw HttpError(400) }
            if (length != null && (length < 0 || length > MAX_BODY)) throw HttpError(413)
            if (headers["expect"].equals("100-continue", ignoreCase = true) && (chunked || (length ?: 0) > 0)) continue100()
            val body = when {
                chunked -> readChunked(input, ::line)
                length != null -> ByteArray(length.toInt()).also { readFully(input, it) }
                else -> ByteArray(0)
            }
            val target = parts[1]
            val path = (if (target.startsWith("http://", ignoreCase = true)) "/" + target.substringAfter("://").substringAfter('/', "") else target)
                .substringBefore('?').substringBefore('#')
            return HttpRequest(parts[0].uppercase(Locale.ROOT), path, headers, body)
        }

        private fun readChunked(input: InputStream, line: () -> String?): ByteArray {
            val out = ByteArrayOutputStream()
            while (true) {
                val size = line()?.substringBefore(';')?.trim()?.toIntOrNull(16) ?: throw HttpError(400)
                if (size < 0 || size > MAX_BODY - out.size()) throw HttpError(413) // no Int overflow
                if (size == 0) {
                    while (true) { if ((line() ?: break).isEmpty()) break } // trailers
                    return out.toByteArray()
                }
                val chunk = ByteArray(size)
                readFully(input, chunk)
                out.write(chunk)
                line() // the CRLF after the chunk
            }
        }

        private fun readFully(input: InputStream, into: ByteArray) {
            var off = 0
            while (off < into.size) {
                val n = input.read(into, off, into.size - off)
                if (n < 0) throw HttpError(400)
                off += n
            }
        }

        fun write(output: OutputStream, response: HttpResponse) {
            val head = StringBuilder()
            head.append("HTTP/1.1 ").append(response.status).append(' ').append(reason(response.status)).append("\r\n")
            for ((k, v) in response.headers) head.append(k).append(": ").append(v).append("\r\n")
            head.append("DATE: ").append(httpDate()).append("\r\n")
            head.append("CONTENT-LENGTH: ").append(response.body.size).append("\r\n")
            head.append("CONNECTION: close\r\n\r\n")
            output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
            output.write(response.body)
            output.flush()
        }

        fun reason(status: Int): String = when (status) {
            100 -> "Continue"
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            412 -> "Precondition Failed"
            413 -> "Payload Too Large"
            415 -> "Unsupported Media Type"
            431 -> "Request Header Fields Too Large"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Status"
        }

        /** RFC 1123, in GMT. */
        fun httpDate(now: Date = Date()): String =
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }.format(now)

        fun closeQuietly(socket: Socket) {
            try { socket.close() } catch (_: IOException) {}
        }
    }
}
