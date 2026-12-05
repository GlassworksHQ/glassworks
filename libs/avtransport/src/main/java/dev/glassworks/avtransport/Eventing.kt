package dev.glassworks.avtransport

import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Locale

/** Where a GENA subscriber wants its events: an `http://` URL whose host is an IP address, never a name. */
internal class Callback(val address: InetAddress, val port: Int, val path: String) {
    val host: String get() = address.hostAddress.substringBefore('%')
    val hostHeader: String get() = (if (address is Inet6Address) "[$host]" else host) + if (port == 80) "" else ":$port"

    companion object {
        private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        /** The URLs of a CALLBACK header, `<http://…><http://…>`, in order. Anything but plain http is skipped. */
        fun parseHeader(header: String): List<Callback> =
            Regex("<([^>]*)>").findAll(header).mapNotNull { parse(it.groupValues[1].trim()) }.take(4).toList()

        /** An `http://` URL with an IP literal for its host, or null. Names are refused: no DNS lookups here. */
        fun parse(url: String): Callback? = try {
            val u = URI(url)
            val host = u.host?.trim('[', ']')
            when {
                !u.scheme.equals("http", ignoreCase = true) || host.isNullOrEmpty() || u.userInfo != null -> null
                !IPV4.matches(host) && ':' !in host -> null // a name, not an address
                else -> Callback(
                    InetAddress.getByName(host), // a literal: parsed, never looked up
                    if (u.port == -1) 80 else u.port,
                    (u.rawPath ?: "").ifEmpty { "/" } + (u.rawQuery?.let { "?$it" } ?: ""),
                )
            }
        } catch (_: Exception) {
            null
        }

        /**
         * Whether events for a subscriber at [peer] may go to [callback]. The subscriber's own address always may.
         * Another address may only with [otherHosts], and never a loopback, link-local, wildcard or multicast one:
         * those would let anyone on the network make the device send requests to its own local services.
         */
        fun allowed(callback: Callback, peer: InetAddress?, otherHosts: Boolean): Boolean {
            val a = callback.address
            if (peer != null && a == peer) return true
            if (!otherHosts) return false
            return !(a.isLoopbackAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || a.isMulticastAddress)
        }
    }
}

/**
 * One GENA subscription to one service. Events for it go out one at a time, in order, from at most one delivery task
 * at once ([busy]); what changes meanwhile is merged into [pending], so a slow subscriber gets fewer, newer events
 * instead of a growing backlog. Guarded by the renderer's lock, except [seq] and [failures], which only its delivery
 * task touches.
 */
internal class Subscription(
    val sid: String,
    val service: Service,
    val callbacks: List<Callback>,
    var expiresAtNanos: Long,
) {
    /** The first event, every variable, hasn't gone out yet. */
    var initialPending: Boolean = true

    /** LastChange variables changed since the last event went out, newest values. */
    val pending: LinkedHashMap<String, String> = LinkedHashMap()

    /** A delivery task is queued or running for it. */
    var busy: Boolean = false

    /** Its delivery task while that waits in the notify queue, so dropping the subscription can take it out. */
    var task: Runnable? = null

    var seq: Long = 0
    var failures: Int = 0
}

/** GENA's event bodies, and sending them. */
internal object Gena {
    /** A propertyset of [properties], each a state variable's name and its (unescaped) value. */
    fun propertySet(properties: List<Pair<String, String>>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<e:propertyset xmlns:e=\"urn:schemas-upnp-org:event-1-0\">")
        for ((name, value) in properties) {
            append("<e:property><").append(name).append('>').append(Xml.escape(value)).append("</").append(name).append("></e:property>")
        }
        append("</e:propertyset>")
    }

    /**
     * A LastChange document for [service]'s instance 0, from its variables: `<Event><InstanceID val="0"><Volume
     * channel="Master" val="40"/>…`. Values are escaped once here; [propertySet] escapes the whole document again.
     */
    fun lastChange(service: Service, vars: Map<String, String>): String = buildString {
        val ns = if (service == Service.AV_TRANSPORT) "urn:schemas-upnp-org:metadata-1-0/AVT/" else "urn:schemas-upnp-org:metadata-1-0/RCS/"
        append("<Event xmlns=\"").append(ns).append("\"><InstanceID val=\"0\">")
        for ((name, value) in vars) {
            val channel = service == Service.RENDERING_CONTROL && (name == "Volume" || name == "Mute")
            append('<').append(name)
            if (channel) append(" channel=\"Master\"")
            append(" val=\"").append(Xml.escape(value)).append("\"/>")
        }
        append("</InstanceID></Event>")
    }

    /** GENA's TIMEOUT header, `Second-1800` or `infinite`, as seconds within [min]..[max]; [max] when absent. */
    fun timeout(header: String?, min: Int, max: Int): Int {
        val v = header?.trim()?.lowercase(Locale.ROOT) ?: return max
        if (!v.startsWith("second-")) return max
        return v.removePrefix("second-").toLongOrNull()?.coerceIn(min.toLong(), max.toLong())?.toInt() ?: max
    }

    /** The outcome of one NOTIFY. */
    enum class Delivery { OK, GONE, FAILED }

    /** Sends one NOTIFY to [callback] and reads the status line. 412 means the subscriber forgot the SID. */
    fun notify(callback: Callback, sid: String, seq: Long, body: String, server: String): Delivery {
        val bytes = body.toByteArray(Charsets.UTF_8)
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(callback.address, callback.port), CONNECT_TIMEOUT_MS)
                s.soTimeout = READ_TIMEOUT_MS
                val head = "NOTIFY ${callback.path} HTTP/1.1\r\n" +
                    "HOST: ${callback.hostHeader}\r\n" +
                    "CONTENT-TYPE: text/xml; charset=\"utf-8\"\r\n" +
                    "NT: upnp:event\r\n" +
                    "NTS: upnp:propchange\r\n" +
                    "SID: $sid\r\n" +
                    "SEQ: $seq\r\n" +
                    "SERVER: $server\r\n" +
                    "CONTENT-LENGTH: ${bytes.size}\r\n" +
                    "CONNECTION: close\r\n\r\n"
                val out = s.getOutputStream()
                out.write(head.toByteArray(Charsets.ISO_8859_1))
                out.write(bytes)
                out.flush()
                val status = StringBuilder()
                val input = s.getInputStream()
                while (status.length < 256) {
                    val b = input.read()
                    if (b == -1 || b == '\n'.code) break
                    status.append(b.toChar())
                }
                val code = status.split(' ').getOrNull(1)?.trim()?.toIntOrNull()
                when {
                    code == null -> Delivery.FAILED
                    code in 200..299 -> Delivery.OK
                    code == 412 -> Delivery.GONE
                    else -> Delivery.FAILED
                }
            }
        } catch (_: IOException) {
            Delivery.FAILED
        } catch (_: IllegalArgumentException) {
            Delivery.FAILED
        }
    }

    /** The SEQ after [seq]: it wraps from 4294967295 to 1, never back to 0. */
    fun nextSeq(seq: Long): Long = if (seq >= 4294967295L) 1 else seq + 1

    const val CONNECT_TIMEOUT_MS = 2_000
    const val READ_TIMEOUT_MS = 3_000
}
