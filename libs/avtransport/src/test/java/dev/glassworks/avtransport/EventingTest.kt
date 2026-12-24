package dev.glassworks.avtransport

import dev.glassworks.avtransport.Loopback.Subscriber
import dev.glassworks.avtransport.Loopback.soap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GENA: subscriptions, the first event, LastChange, renewals and unsubscribing. */
class EventingTest {
    private val renderer = AvTransportRenderer("Events", "4a6f8a3e-0c5d-4b1e-9f00-000000000003", NoopListener(), maxSubscriptions = 3)
        .apply { joinGroup = false; eventDelayMs = 50 }
    private var port = 0
    private val subscribers = ArrayList<Subscriber>()

    @Before fun start() { port = renderer.start(Loopback.HOST, httpPort = 0, ssdpPort = 0) }
    @After fun stop() { renderer.stop(); subscribers.forEach { it.close() } }

    private fun subscriber(status: Int = 200, delayMs: Long = 0) = Subscriber(status, delayMs).also { subscribers += it }

    private fun subscribe(service: Service, sub: Subscriber, timeout: String = "Second-300", p: Int = port): Loopback.Response =
        Loopback.http(p, "SUBSCRIBE", service.eventPath, mapOf("CALLBACK" to "<${sub.url}>", "NT" to "upnp:event", "TIMEOUT" to timeout))

    @Test fun firstEventCarriesEveryVariable() {
        val sub = subscriber()
        val r = subscribe(Service.AV_TRANSPORT, sub)
        assertEquals(200, r.status)
        val sid = r.header("sid")!!
        assertTrue(sid.startsWith("uuid:"))
        assertEquals("Second-300", r.header("timeout"))
        assertNotNull(r.header("server"))

        val e = sub.next()
        assertEquals(sid, e.sid)
        assertEquals(0L, e.seq)
        assertEquals("upnp:event", e.headers["nt"])
        assertEquals("upnp:propchange", e.headers["nts"])
        val lc = e.lastChange
        assertEquals("NO_MEDIA_PRESENT", lc["TransportState"])
        assertEquals("OK", lc["TransportStatus"])
        assertEquals("", lc["CurrentTransportActions"])
        assertEquals("NORMAL", lc["CurrentPlayMode"])
        assertTrue(sub.none())
    }

    @Test fun changesArriveAsLastChangeEscapedTwice() {
        val sub = subscriber()
        subscribe(Service.AV_TRANSPORT, sub)
        sub.next()
        val title = "Rock & Roll <Live> \"1975\""
        val didl = """<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/"><item><dc:title>${Xml.escape(title)}</dc:title><res protocolInfo="http-get:*:audio/mpeg:*">http://192.0.2.10/a.mp3?x=1&amp;y=2</res></item></DIDL-Lite>"""
        soap(port, Service.AV_TRANSPORT, "SetAVTransportURI", "InstanceID" to "0", "CurrentURI" to "http://192.0.2.10/a.mp3?x=1&y=2", "CurrentURIMetaData" to didl)
        val e = sub.next()
        assertEquals(1L, e.seq)
        // The raw body escapes the LastChange document; the document escapes the metadata in its val attributes.
        assertTrue(e.body.contains("&lt;Event xmlns=&quot;urn:schemas-upnp-org:metadata-1-0/AVT/&quot;&gt;"))
        assertTrue(e.body.contains("&amp;lt;DIDL-Lite"))
        val lc = e.lastChange
        assertEquals("STOPPED", lc["TransportState"])
        assertEquals("http://192.0.2.10/a.mp3?x=1&y=2", lc["AVTransportURI"])
        assertEquals(didl, lc["CurrentTrackMetaData"])
        assertEquals(title, Didl.parse(lc.getValue("CurrentTrackMetaData"), null)!!.title)
        assertEquals("Play", lc["CurrentTransportActions"])
        assertFalse("only what changed", "CurrentPlayMode" in lc)

        // Changes close together go out as one event.
        renderer.transportChanged(TransportState.TRANSITIONING)
        renderer.transportChanged(TransportState.PLAYING, positionMs = 0, durationMs = 61_000)
        val e2 = sub.next()
        assertEquals(2L, e2.seq)
        assertEquals("PLAYING", e2.lastChange["TransportState"])
        assertEquals("0:01:01", e2.lastChange["CurrentTrackDuration"])
        assertEquals("Pause,Stop,Seek", e2.lastChange["CurrentTransportActions"])
        assertTrue(sub.none())

        renderer.error()
        assertEquals("ERROR_OCCURRED", sub.next().lastChange["TransportStatus"])
    }

    @Test fun renderingControlEventsVolumeOnTheMasterChannel() {
        val sub = subscriber()
        subscribe(Service.RENDERING_CONTROL, sub)
        val first = sub.next()
        assertEquals("50", first.lastChange["Volume"])
        assertEquals("0", first.lastChange["Mute"])
        assertTrue(first.properties.getValue("LastChange").contains("<Volume channel=\"Master\" val=\"50\"/>"))
        renderer.volumeChanged(20, muted = true)
        val e = sub.next()
        assertEquals(mapOf("Volume" to "20", "Mute" to "1"), e.lastChange)
        // A transport change isn't RenderingControl's to tell.
        renderer.transportChanged(TransportState.STOPPED)
        assertTrue(sub.none())
    }

    @Test fun connectionManagerSendsItsProtocolInfo() {
        val sub = subscriber()
        subscribe(Service.CONNECTION_MANAGER, sub)
        val p = sub.next().properties
        assertEquals(AvTransportRenderer.DEFAULT_SINK_PROTOCOL_INFO.joinToString(","), p["SinkProtocolInfo"])
        assertEquals("", p["SourceProtocolInfo"])
        assertEquals("0", p["CurrentConnectionIDs"])
    }

    @Test fun renewAndUnsubscribe() {
        val sub = subscriber()
        val sid = subscribe(Service.AV_TRANSPORT, sub).header("sid")!!
        sub.next()
        val renew = Loopback.http(port, "SUBSCRIBE", Service.AV_TRANSPORT.eventPath, mapOf("SID" to sid, "TIMEOUT" to "Second-9999"))
        assertEquals(200, renew.status)
        assertEquals(sid, renew.header("sid"))
        assertEquals("Second-1800", renew.header("timeout")) // capped
        assertTrue("a renewal sends no event", sub.none())

        // A SID belongs to the service it subscribed to.
        assertEquals(412, Loopback.http(port, "SUBSCRIBE", Service.RENDERING_CONTROL.eventPath, mapOf("SID" to sid)).status)
        assertEquals(412, Loopback.http(port, "UNSUBSCRIBE", Service.RENDERING_CONTROL.eventPath, mapOf("SID" to sid)).status)

        assertEquals(200, Loopback.http(port, "UNSUBSCRIBE", Service.AV_TRANSPORT.eventPath, mapOf("SID" to sid)).status)
        renderer.transportChanged(TransportState.STOPPED)
        assertTrue(sub.none())
        assertEquals(412, Loopback.http(port, "UNSUBSCRIBE", Service.AV_TRANSPORT.eventPath, mapOf("SID" to sid)).status)
        assertEquals(412, Loopback.http(port, "SUBSCRIBE", Service.AV_TRANSPORT.eventPath, mapOf("SID" to sid)).status)
    }

    @Test fun badSubscriptionsAreRefused() {
        val path = Service.AV_TRANSPORT.eventPath
        fun sub(headers: Map<String, String>) = Loopback.http(port, "SUBSCRIBE", path, headers).status
        assertEquals(412, sub(mapOf("NT" to "upnp:event")))
        assertEquals(412, sub(mapOf("CALLBACK" to "<http://127.0.0.1:9/>")))
        assertEquals(412, sub(mapOf("CALLBACK" to "<http://127.0.0.1:9/>", "NT" to "upnp:other")))
        assertEquals(412, sub(mapOf("CALLBACK" to "<https://127.0.0.1:9/>", "NT" to "upnp:event")))
        assertEquals(412, sub(mapOf("CALLBACK" to "http://127.0.0.1:9/", "NT" to "upnp:event"))) // no angle brackets
        assertEquals(412, sub(mapOf("CALLBACK" to "<ftp://127.0.0.1/>", "NT" to "upnp:event")))
        assertEquals(400, sub(mapOf("SID" to "uuid:x", "NT" to "upnp:event")))
        assertEquals(400, Loopback.http(port, "UNSUBSCRIBE", path, mapOf("SID" to "uuid:x", "CALLBACK" to "<http://127.0.0.1:9/>")).status)
        assertEquals(412, Loopback.http(port, "UNSUBSCRIBE", path).status)
        assertEquals(405, Loopback.http(port, "GET", path).status)
        assertEquals(405, Loopback.http(port, "SUBSCRIBE", Service.AV_TRANSPORT.controlPath).status)
        assertEquals(0, renderer.subscriptionCount)
    }

    @Test fun theNextCallbackIsTriedWhenTheFirstFails() {
        val sub = subscriber()
        val r = Loopback.http(
            port, "SUBSCRIBE", Service.AV_TRANSPORT.eventPath,
            mapOf("CALLBACK" to "<http://127.0.0.1:1/dead><${sub.url}>", "NT" to "upnp:event"),
        )
        assertEquals(200, r.status)
        assertEquals("Second-1800", r.header("timeout"))
        assertEquals(0L, sub.next().seq)
    }

    @Test fun aSubscriberThatForgotItsSidIsDropped() {
        val sub = subscriber(status = 412)
        subscribe(Service.AV_TRANSPORT, sub)
        sub.next()
        Thread.sleep(200)
        assertEquals(0, renderer.subscriptionCount)
    }

    @Test fun aDeadSubscriberIsDroppedAfterThreeFailures() {
        val sub = subscriber()
        subscribe(Service.AV_TRANSPORT, sub)
        sub.next()
        sub.close() // gone without unsubscribing
        repeat(3) {
            renderer.volumeChanged(it, muted = false)
            renderer.transportChanged(if (it % 2 == 0) TransportState.STOPPED else TransportState.NO_MEDIA)
            Thread.sleep(250)
        }
        assertEquals(0, renderer.subscriptionCount)
    }

    @Test fun oneSubscriptionTooManyReplacesTheOldest() {
        val subs = (1..4).map { subscriber() }
        // Each first event before the next SUBSCRIBE (#3422): the 4th replaces the 1st, and a replaced subscription gets
        // no more events, its first one included when that hadn't gone out yet.
        val sids = subs.map { sub -> subscribe(Service.AV_TRANSPORT, sub).header("sid")!!.also { sub.next() } }
        assertEquals(3, renderer.subscriptionCount)
        assertEquals(412, Loopback.http(port, "SUBSCRIBE", Service.AV_TRANSPORT.eventPath, mapOf("SID" to sids[0])).status)
        assertEquals(200, Loopback.http(port, "SUBSCRIBE", Service.AV_TRANSPORT.eventPath, mapOf("SID" to sids[3])).status)
    }

    @Test fun timeoutHeaders() {
        assertEquals(1800, Gena.timeout(null, 30, 1800))
        assertEquals(1800, Gena.timeout("infinite", 30, 1800))
        assertEquals(300, Gena.timeout("Second-300", 30, 1800))
        assertEquals(30, Gena.timeout("Second-1", 30, 1800))
        assertEquals(1800, Gena.timeout("Second-99999999999999999999", 30, 1800))
        assertEquals(1800, Gena.timeout("Minute-5", 30, 1800))
        assertEquals(1L, Gena.nextSeq(4294967295L))
        assertEquals(5L, Gena.nextSeq(4L))
    }

    @Test fun callbackUrls() {
        val cbs = Callback.parseHeader("<http://192.0.2.5:8080/a/b?x=1><https://192.0.2.5/><http://[2001:db8::1]:9000/c><http://user@192.0.2.5/>")
        assertEquals(listOf("192.0.2.5:8080 /a/b?x=1", "2001:db8:0:0:0:0:0:1:9000 /c"), cbs.map { "${it.host}:${it.port} ${it.path}" })
        assertEquals("[2001:db8:0:0:0:0:0:1]:9000", cbs[1].hostHeader)
        assertEquals("192.0.2.5", Callback.parse("http://192.0.2.5")!!.hostHeader)
        assertEquals("/", Callback.parse("http://192.0.2.5")!!.path)
        // Names are refused: the renderer never looks one up.
        assertEquals(null, Callback.parse("http://localhost:8080/"))
        assertEquals(null, Callback.parse("http://homeassistant.local:8123/"))
        assertEquals(null, Callback.parse("http://192.0.2/"))
    }

    @Test fun callbackPolicy() {
        val peer = java.net.InetAddress.getByName("192.0.2.20")
        fun allowed(url: String, other: Boolean) = Callback.allowed(Callback.parse(url)!!, peer, other)
        assertTrue(allowed("http://192.0.2.20:8000/", other = false)) // the subscriber itself
        assertFalse(allowed("http://192.0.2.21:8000/", other = false))
        assertFalse(allowed("http://127.0.0.1:8000/", other = false))
        assertTrue(allowed("http://192.0.2.21:8000/", other = true)) // NAT or a container's callback override
        for (local in listOf("127.0.0.1", "127.0.0.2", "0.0.0.0", "169.254.10.1", "239.255.255.250", "[::1]", "[fe80::1]")) {
            assertFalse(local, allowed("http://$local:8000/", other = true))
        }
        // A subscriber on loopback may have its events on loopback, its own address.
        val lo = java.net.InetAddress.getByName("127.0.0.1")
        assertTrue(Callback.allowed(Callback.parse("http://127.0.0.1:9/")!!, lo, otherHosts = false))
        assertFalse(Callback.allowed(Callback.parse("http://127.0.0.2:9/")!!, lo, otherHosts = false))
    }

    @Test fun eventsGoOnlyToTheSubscribersOwnAddress() {
        fun sub(callback: String, p: Int = port) =
            Loopback.http(p, "SUBSCRIBE", Service.AV_TRANSPORT.eventPath, mapOf("CALLBACK" to callback, "NT" to "upnp:event")).status
        // The subscriber is 127.0.0.1: other hosts, names and the device's other loopback addresses are refused.
        assertEquals(412, sub("<http://192.0.2.10:8000/notify>"))
        assertEquals(412, sub("<http://localhost:8000/notify>"))
        assertEquals(412, sub("<http://127.0.0.2:8000/notify>"))
        // Only the allowed URL of a list is kept.
        val own = subscriber()
        assertEquals(200, sub("<http://192.0.2.10:8000/notify><${own.url}>"))
        assertEquals(0L, own.next().seq)

        val open = AvTransportRenderer("Open", "4a6f8a3e-0c5d-4b1e-9f00-000000000006", NoopListener(), allowCallbacksToOtherHosts = true)
            .apply { joinGroup = false }
        val p = open.start(Loopback.HOST, httpPort = 0, ssdpPort = 0)
        try {
            assertEquals(200, sub("<http://192.0.2.10:8000/notify>", p)) // another host: allowed now
            assertEquals(412, sub("<http://127.0.0.2:8000/notify>", p)) // never the device's own loopback
            assertEquals(412, sub("<http://169.254.1.1:8000/notify>", p))
            assertEquals(412, sub("<http://localhost:8000/notify>", p))
        } finally {
            open.stop()
        }
    }

    @Test fun replacedSubscriptionsDontCrowdOutTheFirstEventOfTheNext() {
        // One notify thread and room for 2 waiting tasks; every new subscription replaces the last one.
        val r = AvTransportRenderer("Queue", "4a6f8a3e-0c5d-4b1e-9f00-000000000007", NoopListener(), maxSubscriptions = 1)
            .apply { joinGroup = false; eventDelayMs = 50; notifyThreads = 1 }
        val p = r.start(Loopback.HOST, httpPort = 0, ssdpPort = 0)
        try {
            val slow = subscriber(delayMs = 2_000)
            assertEquals(200, subscribe(Service.AV_TRANSPORT, slow, p = p).status)
            slow.next() // its reply takes 2 s, holding the only thread
            val subs = (1..5).map { subscriber() }
            for (sub in subs) assertEquals(200, subscribe(Service.AV_TRANSPORT, sub, p = p).status)
            // The replaced ones' tasks left the queue with them, so the last one's first event still goes out.
            assertEquals(0L, subs.last().next(6_000).seq)
            for (sub in subs.dropLast(1)) assertTrue("a replaced subscription got an event", sub.none(200))
            assertEquals(1, r.subscriptionCount)
        } finally {
            r.stop()
        }
    }

    @Test fun aFirstEventTheFullQueueTurnedAwayGoesOutOnceAThreadIsFree() {
        // One notify thread and room for 1 waiting task: the third subscriber finds the queue full.
        val r = AvTransportRenderer("Full", "4a6f8a3e-0c5d-4b1e-9f00-000000000008", NoopListener())
            .apply { joinGroup = false; eventDelayMs = 50; notifyThreads = 1; notifyQueue = 1 }
        val p = r.start(Loopback.HOST, httpPort = 0, ssdpPort = 0)
        try {
            val slow = subscriber(delayMs = 1_500)
            subscribe(Service.AV_TRANSPORT, slow, p = p)
            slow.next()
            val queued = subscriber()
            val turnedAway = subscriber()
            subscribe(Service.CONNECTION_MANAGER, queued, p = p)
            subscribe(Service.CONNECTION_MANAGER, turnedAway, p = p) // nothing changes after this: no flush will retry it
            assertEquals(0L, queued.next(6_000).seq)
            val e = turnedAway.next(6_000)
            assertEquals(0L, e.seq)
            assertEquals("0", e.properties["CurrentConnectionIDs"])
        } finally {
            r.stop()
        }
    }

    @Test fun aSlowSubscriberDoesntHoldUpTheOthers() {
        val slow = subscriber(delayMs = 1_500)
        val fast = subscriber()
        subscribe(Service.AV_TRANSPORT, slow)
        subscribe(Service.AV_TRANSPORT, fast)
        fast.next()
        slow.next()
        val changedAt = ArrayList<Long>()
        for (i in 1..4) {
            changedAt += System.nanoTime()
            renderer.transportChanged(TransportState.STOPPED, durationMs = i * 60_000L)
            Thread.sleep(300)
        }
        // The fast one hears every change about as it happens, while the slow one is still answering its first.
        val got = (1..4).map { fast.next(2_000) }
        assertEquals((1..4).map { "0:0$it:00" }, got.map { it.lastChange["CurrentTrackDuration"] })
        for ((i, e) in got.withIndex()) {
            val lag = (e.receivedAtNanos - changedAt[i]) / 1_000_000
            assertTrue("event ${i + 1} came $lag ms after its change", lag < 1_000)
        }
        // The slow one gets what changed merged into fewer events, in order, ending on the latest state.
        val slowEvents = generateSequence { slow.events.poll(4_000, java.util.concurrent.TimeUnit.MILLISECONDS) }.toList()
        assertTrue("slow got ${slowEvents.size} events", slowEvents.size in 1..3)
        assertEquals(slowEvents.indices.map { it + 1L }, slowEvents.map { it.seq })
        assertEquals("0:04:00", slowEvents.last().lastChange["CurrentTrackDuration"])
    }
}
