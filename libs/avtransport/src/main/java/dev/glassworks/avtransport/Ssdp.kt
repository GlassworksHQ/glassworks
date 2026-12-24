package dev.glassworks.avtransport

import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketAddress
import java.util.Locale
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** One SSDP message: its start line and headers (names upper case). */
internal class SsdpMessage(val startLine: String, val headers: Map<String, String>) {
    fun header(name: String): String? = headers[name.uppercase(Locale.ROOT)]

    companion object {
        /** Reads a datagram as SSDP, or null when it isn't one. */
        fun parse(data: ByteArray, length: Int = data.size): SsdpMessage? {
            if (length <= 0 || length > MAX_DATAGRAM) return null
            val lines = String(data, 0, length, Charsets.UTF_8).split('\n').map { it.removeSuffix("\r") }
            val start = lines.first().trim()
            if (start.isEmpty()) return null
            val headers = LinkedHashMap<String, String>()
            for (line in lines.drop(1)) {
                if (line.isBlank()) break
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                if (headers.size >= 64) return null
                val name = line.substring(0, colon).trim().uppercase(Locale.ROOT)
                if (name !in headers) headers[name] = line.substring(colon + 1).trim()
            }
            return SsdpMessage(start, headers)
        }

        const val MAX_DATAGRAM = 8 * 1024
    }
}

/**
 * SSDP for one root device: answers M-SEARCH, announces `ssdp:alive` on start and again well within its max-age,
 * and says `ssdp:byebye` on stop. Answers go to whoever asked, from the multicast socket; announcements go to
 * [notifyTarget], the SSDP multicast group unless a test points it elsewhere.
 */
internal class Ssdp(
    private val udn: String,
    private val location: String,
    private val server: String,
    private val timer: ScheduledExecutorService,
    private val notifyTarget: InetSocketAddress,
) {
    private val lock = Any()
    private var socket: MulticastSocket? = null
    private var receiver: Thread? = null

    /** The (ST or NT, USN) pairs this device advertises: the root device, the device itself, its type, its services. */
    val targets: List<Pair<String, String>> = buildList {
        add("upnp:rootdevice" to "$udn::upnp:rootdevice")
        add(udn to udn)
        add(AvTransportRenderer.DEVICE_TYPE to "$udn::${AvTransportRenderer.DEVICE_TYPE}")
        for (s in Service.entries) add(s.type to "$udn::${s.type}")
    }

    /**
     * Opens the SSDP socket on [port] (0 picks one, for tests) and joins the multicast group on [networkInterface].
     * A join that fails throws when the app named the interface; without one (loopback tests), unicast still works.
     */
    fun start(port: Int, networkInterface: NetworkInterface?, joinGroup: Boolean): Int = synchronized(lock) {
        check(socket == null) { "already started" }
        val s = MulticastSocket(null as SocketAddress?).apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
            timeToLive = 4
            if (networkInterface != null) this.networkInterface = networkInterface
        }
        if (joinGroup) {
            try {
                s.joinGroup(InetSocketAddress(GROUP, s.localPort), networkInterface)
            } catch (e: IOException) {
                if (networkInterface != null) { s.close(); throw e }
            }
        }
        socket = s
        receiver = Thread({ receive(s) }, "avtransport-ssdp").apply { isDaemon = true; start() }
        announce("ssdp:alive")
        timer.schedule({ announce("ssdp:alive") }, 1, TimeUnit.SECONDS) // UDP drops: say it twice
        timer.scheduleWithFixedDelay({ announce("ssdp:alive") }, ANNOUNCE_S, ANNOUNCE_S, TimeUnit.SECONDS)
        s.localPort
    }

    fun stop() {
        val (s, r) = synchronized(lock) { (socket to receiver).also { socket = null; receiver = null } }
        if (s != null) announce("ssdp:byebye", s)
        s?.close()
        if (r != null && r !== Thread.currentThread()) {
            try { r.join(1_000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
    }

    private fun receive(s: MulticastSocket) {
        val buf = ByteArray(SsdpMessage.MAX_DATAGRAM)
        while (!s.isClosed) {
            val packet = DatagramPacket(buf, buf.size)
            try { s.receive(packet) } catch (_: IOException) { return }
            val message = SsdpMessage.parse(packet.data, packet.length) ?: continue
            val from = packet.socketAddress
            val answers = answers(message)
            if (answers.isEmpty()) continue
            // A multicast search waits a random part of MX (at most 5 s) so devices don't all answer at once; a
            // unicast search (HOST isn't the group) is answered at once.
            val multicast = message.header("HOST")?.startsWith(GROUP_HOST) != false
            val delayMs = if (multicast) Random.nextLong((message.header("MX")?.toIntOrNull()?.coerceIn(1, 5) ?: 1) * 1000L) else 0
            try {
                timer.schedule({ for (a in answers) send(s, a, from) }, delayMs, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {}
        }
    }

    /** The answers to an M-SEARCH, one per matching target, or none when it isn't a search or nothing matches. */
    fun answers(message: SsdpMessage): List<String> {
        if (!message.startLine.startsWith("M-SEARCH ", ignoreCase = true)) return emptyList()
        if (message.header("MAN")?.trim('"', ' ') != "ssdp:discover") return emptyList()
        val st = message.header("ST")?.trim() ?: return emptyList()
        val matches = when (st) {
            "ssdp:all" -> targets
            else -> targets.filter { (target, _) -> matches(st, target) }.map { (_, usn) -> st to usn }
        }
        return matches.map { (target, usn) ->
            "HTTP/1.1 200 OK\r\n" +
                "CACHE-CONTROL: max-age=$MAX_AGE\r\n" +
                "DATE: ${HttpServer.httpDate()}\r\n" +
                "EXT:\r\n" +
                "LOCATION: $location\r\n" +
                "SERVER: $server\r\n" +
                "ST: $target\r\n" +
                "USN: $usn\r\n" +
                "CONTENT-LENGTH: 0\r\n\r\n"
        }
    }

    /** An ST matches a target when it's the same, or the same type at an older version: `…:MediaRenderer:1`. */
    private fun matches(st: String, target: String): Boolean {
        if (st.equals(target, ignoreCase = st.startsWith("uuid:"))) return true
        if (!st.startsWith("urn:")) return false
        val want = st.substringBeforeLast(':')
        val version = st.substringAfterLast(':').toIntOrNull() ?: return false
        return target.startsWith("urn:") && target.substringBeforeLast(':') == want &&
            (target.substringAfterLast(':').toIntOrNull() ?: 0) >= version
    }

    /** The NOTIFY messages for [nts] (`ssdp:alive` or `ssdp:byebye`), one per target. */
    fun notifies(nts: String): List<String> = targets.map { (nt, usn) ->
        buildString {
            append("NOTIFY * HTTP/1.1\r\nHOST: $GROUP_HOST:$PORT\r\n")
            if (nts == "ssdp:alive") append("CACHE-CONTROL: max-age=$MAX_AGE\r\nLOCATION: $location\r\nSERVER: $server\r\n")
            append("NT: $nt\r\nNTS: $nts\r\nUSN: $usn\r\n\r\n")
        }
    }

    private fun announce(nts: String, s: MulticastSocket? = synchronized(lock) { socket }) {
        if (s == null) return
        for (m in notifies(nts)) send(s, m, notifyTarget)
    }

    private fun send(s: MulticastSocket, message: String, to: SocketAddress) {
        val bytes = message.toByteArray(Charsets.UTF_8)
        try { s.send(DatagramPacket(bytes, bytes.size, to)) } catch (_: IOException) {}
    }

    companion object {
        val GROUP: InetAddress = InetAddress.getByAddress(byteArrayOf(239.toByte(), 255.toByte(), 255.toByte(), 250.toByte()))
        const val GROUP_HOST = "239.255.255.250"
        const val PORT = 1900
        const val MAX_AGE = 1800

        /** Announce again every 10 minutes: three times within each max-age, as UDA asks. */
        const val ANNOUNCE_S = 600L
    }
}
