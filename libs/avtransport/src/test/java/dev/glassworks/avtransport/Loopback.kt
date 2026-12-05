package dev.glassworks.avtransport

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Test helpers over 127.0.0.1: a raw HTTP client, SOAP calls, and a GENA subscriber that records its NOTIFYs. */
internal object Loopback {
    val HOST: InetAddress = InetAddress.getByName("127.0.0.1")

    class Response(val status: Int, val headers: Map<String, String>, val body: String) {
        fun header(name: String) = headers[name.lowercase()]
    }

    /** Sends [raw] bytes as they are and reads the whole response (the server closes after one). */
    fun rawHttp(port: Int, raw: ByteArray): Response {
        Socket().use { s ->
            s.connect(InetSocketAddress(HOST, port), 2_000)
            s.soTimeout = 5_000
            s.getOutputStream().apply { write(raw); flush() }
            val out = ByteArrayOutputStream()
            try { s.getInputStream().copyTo(out) } catch (_: java.net.SocketException) {}
            val text = out.toString("UTF-8")
            val head = text.substringBefore("\r\n\r\n")
            val lines = head.split("\r\n")
            val status = lines.first().split(' ').getOrNull(1)?.toIntOrNull() ?: -1
            val headers = lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            return Response(status, headers, text.substringAfter("\r\n\r\n", ""))
        }
    }

    fun http(port: Int, method: String, path: String, headers: Map<String, String> = emptyMap(), body: String = ""): Response {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = StringBuilder("$method $path HTTP/1.1\r\nHOST: 127.0.0.1:$port\r\n")
        for ((k, v) in headers) head.append(k).append(": ").append(v).append("\r\n")
        if (method == "POST") head.append("CONTENT-LENGTH: ${bytes.size}\r\n")
        head.append("\r\n")
        return rawHttp(port, head.toString().toByteArray(Charsets.ISO_8859_1) + bytes)
    }

    fun envelope(serviceType: String, action: String, args: List<Pair<String, String>>): String = buildString {
        append("<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
        append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
        append("<u:$action xmlns:u=\"$serviceType\">")
        for ((k, v) in args) append("<$k>").append(Xml.escape(v)).append("</$k>")
        append("</u:$action></s:Body></s:Envelope>")
    }

    /** Calls [action] on [service] and returns the response. */
    fun soap(port: Int, service: Service, action: String, vararg args: Pair<String, String>): Response =
        http(
            port, "POST", service.controlPath,
            mapOf("CONTENT-TYPE" to "text/xml; charset=\"utf-8\"", "SOAPACTION" to "\"${service.type}#$action\""),
            envelope(service.type, action, args.toList()),
        )

    /** The out arguments of a SOAP response, by name. */
    fun outArgs(r: Response): Map<String, String> {
        val root = Xml.parse(r.body) ?: error("not XML: ${r.body}")
        val action = Xml.children(Xml.child(root, "Body")!!).first()
        return Xml.children(action).associate { Xml.localName(it) to it.textContent }
    }

    /** The UPnP error code of a fault response. */
    fun errorCode(r: Response): Int? {
        val root = Xml.parse(r.body) ?: return null
        val fault = Xml.child(Xml.child(root, "Body") ?: return null, "Fault") ?: return null
        val detail = Xml.child(fault, "detail") ?: return null
        return Xml.childText(Xml.child(detail, "UPnPError") ?: return null, "errorCode")?.toIntOrNull()
    }

    /** One NOTIFY a subscriber got. */
    class Event(val headers: Map<String, String>, val body: String, val receivedAtNanos: Long = System.nanoTime()) {
        val sid get() = headers["sid"]
        val seq get() = headers["seq"]?.toLong()

        /** The event's properties by name, unescaped once. */
        val properties: Map<String, String>
            get() = Xml.children(Xml.parse(body)!!).associate { p -> Xml.children(p).first().let { Xml.localName(it) to it.textContent } }

        /** The LastChange document's variables (`val` attributes) by name. */
        val lastChange: Map<String, String>
            get() {
                val doc = Xml.parse(properties.getValue("LastChange"))!!
                return Xml.children(Xml.child(doc, "InstanceID")!!).associate { Xml.localName(it) to it.getAttribute("val") }
            }
    }

    /** A GENA subscriber: an HTTP server that answers every NOTIFY with [status], [delayMs] late, and keeps what it got. */
    class Subscriber(private val status: Int = 200, private val delayMs: Long = 0) : AutoCloseable {
        private val server = ServerSocket(0, 16, HOST)
        val events = LinkedBlockingQueue<Event>()
        val url = "http://127.0.0.1:${server.localPort}/notify"

        init {
            Thread({
                while (!server.isClosed) {
                    val s = try { server.accept() } catch (_: Exception) { break }
                    s.use {
                        try {
                            val r = HttpServer.read(it.getInputStream())
                            if (r.method == "NOTIFY") events += Event(r.headers, String(r.body, Charsets.UTF_8))
                            if (delayMs > 0) Thread.sleep(delayMs)
                            it.getOutputStream().write("HTTP/1.1 $status X\r\nCONTENT-LENGTH: 0\r\n\r\n".toByteArray())
                        } catch (_: Exception) {}
                    }
                }
            }, "test-subscriber").apply { isDaemon = true; start() }
        }

        fun next(timeoutMs: Long = 3_000): Event = events.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: error("no event in $timeoutMs ms")

        fun none(waitMs: Long = 600): Boolean = events.poll(waitMs, TimeUnit.MILLISECONDS) == null

        override fun close() = server.close()
    }
}
