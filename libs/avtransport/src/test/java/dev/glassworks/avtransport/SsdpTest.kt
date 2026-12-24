package dev.glassworks.avtransport

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.Executors

class SsdpTest {
    private val uuid = "4a6f8a3e-0c5d-4b1e-9f00-000000000001"
    private val udn = "uuid:$uuid"
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val ssdp = Ssdp(udn, "http://192.0.2.20:49152/description.xml", "Linux/1.0 UPnP/1.0 Test/1.0", timer, InetSocketAddress(Ssdp.GROUP, 1900))
    private var renderer: AvTransportRenderer? = null

    @After fun tearDown() {
        renderer?.stop()
        timer.shutdownNow()
    }

    private fun search(st: String, extra: String = "MX: 2\r\n"): SsdpMessage =
        SsdpMessage.parse("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n${extra}ST: $st\r\n\r\n".toByteArray())!!

    private fun answers(st: String) = ssdp.answers(search(st)).map { SsdpMessage.parse(it.toByteArray())!! }

    @Test fun ssdpAllAnswersForEveryTarget() {
        val got = answers("ssdp:all")
        assertEquals(
            listOf(
                "upnp:rootdevice" to "$udn::upnp:rootdevice",
                udn to udn,
                AvTransportRenderer.DEVICE_TYPE to "$udn::${AvTransportRenderer.DEVICE_TYPE}",
                Service.AV_TRANSPORT.type to "$udn::${Service.AV_TRANSPORT.type}",
                Service.RENDERING_CONTROL.type to "$udn::${Service.RENDERING_CONTROL.type}",
                Service.CONNECTION_MANAGER.type to "$udn::${Service.CONNECTION_MANAGER.type}",
            ),
            got.map { it.header("ST") to it.header("USN") },
        )
        for (a in got) {
            assertEquals("HTTP/1.1 200 OK", a.startLine)
            assertEquals("max-age=1800", a.header("CACHE-CONTROL"))
            assertEquals("http://192.0.2.20:49152/description.xml", a.header("LOCATION"))
            assertEquals("", a.header("EXT"))
            assertEquals("Linux/1.0 UPnP/1.0 Test/1.0", a.header("SERVER"))
        }
    }

    @Test fun eachTargetAnswersAlone() {
        assertEquals(listOf("$udn::upnp:rootdevice"), answers("upnp:rootdevice").map { it.header("USN") })
        assertEquals(listOf(udn), answers(udn).map { it.header("USN") })
        assertEquals(listOf(udn), answers(udn.uppercase().replace("UUID:", "uuid:")).map { it.header("USN") })
        assertEquals(listOf("$udn::${AvTransportRenderer.DEVICE_TYPE}"), answers(AvTransportRenderer.DEVICE_TYPE).map { it.header("USN") })
        assertEquals(1, answers(Service.AV_TRANSPORT.type).size)
        assertEquals(1, answers(Service.RENDERING_CONTROL.type).size)
        assertEquals(1, answers(Service.CONNECTION_MANAGER.type).size)
    }

    @Test fun answersNothingItIsNot() {
        assertEquals(0, answers("urn:schemas-upnp-org:device:MediaServer:1").size)
        assertEquals(0, answers("urn:schemas-upnp-org:device:MediaRenderer:2").size) // newer than we are
        assertEquals(0, answers("uuid:00000000-0000-0000-0000-000000000000").size)
        assertEquals(0, answers("urn:dial-multiscreen-org:service:dial:1").size)
        // Not a search at all, or not ssdp:discover.
        assertEquals(0, ssdp.answers(SsdpMessage.parse("NOTIFY * HTTP/1.1\r\nNT: upnp:rootdevice\r\n\r\n".toByteArray())!!).size)
        assertEquals(0, ssdp.answers(SsdpMessage.parse("M-SEARCH * HTTP/1.1\r\nMAN: \"other\"\r\nST: ssdp:all\r\n\r\n".toByteArray())!!).size)
        assertEquals(0, ssdp.answers(SsdpMessage.parse("M-SEARCH * HTTP/1.1\r\nMAN: \"ssdp:discover\"\r\n\r\n".toByteArray())!!).size)
    }

    @Test fun parsesLenientlyAndRefusesJunk() {
        val m = SsdpMessage.parse("M-SEARCH * HTTP/1.1\nst:ssdp:all\nMan: \"ssdp:discover\"\nno colon here\n\n".toByteArray())!!
        assertEquals("ssdp:all", m.header("ST"))
        assertEquals(6, ssdp.answers(m).size)
        assertNull(SsdpMessage.parse(ByteArray(0)))
        assertNull(SsdpMessage.parse("\r\n\r\n".toByteArray()))
        assertNull(SsdpMessage.parse(ByteArray(SsdpMessage.MAX_DATAGRAM + 1) { 'a'.code.toByte() }))
        val many = "M-SEARCH * HTTP/1.1\r\n" + (1..100).joinToString("") { "X$it: y\r\n" }
        assertNull(SsdpMessage.parse(many.toByteArray()))
    }

    @Test fun notifiesAliveAndByebye() {
        val alive = ssdp.notifies("ssdp:alive").map { SsdpMessage.parse(it.toByteArray())!! }
        assertEquals(6, alive.size)
        for (n in alive) {
            assertEquals("NOTIFY * HTTP/1.1", n.startLine)
            assertEquals("239.255.255.250:1900", n.header("HOST"))
            assertEquals("ssdp:alive", n.header("NTS"))
            assertEquals("max-age=1800", n.header("CACHE-CONTROL"))
            assertEquals("http://192.0.2.20:49152/description.xml", n.header("LOCATION"))
        }
        val bye = ssdp.notifies("ssdp:byebye").map { SsdpMessage.parse(it.toByteArray())!! }
        assertEquals(alive.map { it.header("USN") }, bye.map { it.header("USN") })
        assertTrue(bye.all { it.header("NTS") == "ssdp:byebye" && it.header("LOCATION") == null })
    }

    @Test fun aRunningRendererAnnouncesAnswersAndSaysGoodbye() {
        DatagramSocket(0, Loopback.HOST).use { sink ->
            sink.soTimeout = 3_000
            val r = AvTransportRenderer("Test renderer", uuid, NoopListener()).apply {
                joinGroup = false
                notifyTarget = InetSocketAddress(Loopback.HOST, sink.localPort)
            }
            renderer = r
            val http = r.start(Loopback.HOST, httpPort = 0, ssdpPort = 0)
            val location = "http://127.0.0.1:$http/description.xml"
            assertEquals(location, r.location)

            val alive = (1..6).map { receive(sink) }
            assertTrue(alive.all { it.header("NTS") == "ssdp:alive" && it.header("LOCATION") == location })

            // A unicast search (HOST is the device) is answered at once, from the SSDP port.
            DatagramSocket(0, Loopback.HOST).use { cp ->
                cp.soTimeout = 3_000
                val q = "M-SEARCH * HTTP/1.1\r\nHOST: 127.0.0.1:${r.ssdpPort}\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: ${AvTransportRenderer.DEVICE_TYPE}\r\n\r\n".toByteArray()
                cp.send(DatagramPacket(q, q.size, InetSocketAddress(Loopback.HOST, r.ssdpPort)))
                val a = receive(cp)
                assertEquals(AvTransportRenderer.DEVICE_TYPE, a.header("ST"))
                assertEquals(location, a.header("LOCATION"))
            }

            // Drain the second round of alive (1 s after start), then stop: one byebye per target.
            Thread.sleep(1_300)
            sink.soTimeout = 200
            while (true) try { receive(sink) } catch (_: SocketTimeoutException) { break }
            sink.soTimeout = 3_000
            r.stop()
            val bye = (1..6).map { receive(sink) }
            assertTrue(bye.all { it.header("NTS") == "ssdp:byebye" })
            assertNull(r.location)
        }
    }

    private fun receive(s: DatagramSocket): SsdpMessage {
        val buf = ByteArray(4096)
        val p = DatagramPacket(buf, buf.size)
        s.receive(p)
        return SsdpMessage.parse(p.data, p.length)!!
    }
}

/** A listener that does nothing. */
internal open class NoopListener : AvTransportRenderer.Listener {
    override fun onSetUri(uri: String, metadata: MediaMetadata?) {}
    override fun onPlay() {}
}
