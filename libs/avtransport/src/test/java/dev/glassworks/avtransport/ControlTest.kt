package dev.glassworks.avtransport

import dev.glassworks.avtransport.Loopback.errorCode
import dev.glassworks.avtransport.Loopback.outArgs
import dev.glassworks.avtransport.Loopback.soap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The descriptions and every SOAP action, over loopback. */
class ControlTest {
    private val calls = LinkedBlockingQueue<String>()
    private val slowCheck = java.util.concurrent.CountDownLatch(1)
    private val listener = object : AvTransportRenderer.Listener {
        override fun onSetUri(uri: String, metadata: MediaMetadata?) {
            calls += "uri $uri ${metadata?.title}"
            if (uri.endsWith("/refused.mp3")) renderer.error() // what an app does with a URI it won't play
            if (uri.endsWith("/slow-refused.mp3")) { slowCheck.await(5, TimeUnit.SECONDS); renderer.error() } // decides late
        }
        override fun onSetNextUri(uri: String?, metadata: MediaMetadata?) { calls += "next $uri ${metadata?.title}" }
        override fun onPlay() { calls += "play" }
        override fun onPause() { calls += "pause" }
        override fun onStop() { calls += "stop" }
        override fun onSeek(positionMs: Long) { calls += "seek $positionMs" }
        override fun onVolume(volume: Int) { calls += "volume $volume" }
        override fun onMute(muted: Boolean) { calls += "mute $muted" }
    }
    private val renderer: AvTransportRenderer = AvTransportRenderer("Kitchen & <Hall>", "4a6f8a3e-0c5d-4b1e-9f00-000000000002", listener).apply { joinGroup = false }
    private var port = 0

    private val avt = Service.AV_TRANSPORT
    private val rcs = Service.RENDERING_CONTROL
    private val cms = Service.CONNECTION_MANAGER
    private val song = "http://192.0.2.10/song.mp3"
    private val didl = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="1" parentID="0" restricted="1"><dc:title>A &amp; B</dc:title><upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo="http-get:*:audio/mpeg:*" duration="0:02:00">$song</res></item></DIDL-Lite>"""

    @Before fun start() { port = renderer.start(Loopback.HOST, httpPort = 0, ssdpPort = 0) }
    @After fun stop() = renderer.stop()

    private fun call(): String = calls.poll(2, TimeUnit.SECONDS) ?: error("no listener call")

    private fun ok(service: Service, action: String, vararg args: Pair<String, String>): Map<String, String> {
        val r = soap(port, service, action, *args)
        assertEquals("$action: ${r.body}", 200, r.status)
        return outArgs(r)
    }

    private fun fails(code: Int, service: Service, action: String, vararg args: Pair<String, String>) {
        val r = soap(port, service, action, *args)
        assertEquals("$action: ${r.body}", 500, r.status)
        assertEquals(action, code, errorCode(r))
    }

    private val id = "InstanceID" to "0"

    @Test fun servesTheDeviceDescription() {
        val r = Loopback.http(port, "GET", "/description.xml")
        assertEquals(200, r.status)
        assertTrue(r.header("content-type")!!.startsWith("text/xml"))
        val device = Xml.child(Xml.parse(r.body)!!, "device")!!
        assertEquals(AvTransportRenderer.DEVICE_TYPE, Xml.childText(device, "deviceType"))
        assertEquals("Kitchen & <Hall>", Xml.childText(device, "friendlyName"))
        assertEquals(renderer.udn, Xml.childText(device, "UDN"))
        val services = Xml.children(Xml.child(device, "serviceList")!!).map { Xml.childText(it, "serviceType") to Xml.childText(it, "controlURL") }
        assertEquals(Service.entries.map { it.type to it.controlPath }, services)
        assertEquals(200, Loopback.http(port, "HEAD", "/description.xml").status)
        assertEquals(405, Loopback.http(port, "POST", "/description.xml").status)
        assertEquals(404, Loopback.http(port, "GET", "/nothing").status)
    }

    @Test fun servesEachScpdWithEveryRelatedVariable() {
        for (s in Service.entries) {
            val r = Loopback.http(port, "GET", s.scpdPath)
            assertEquals(200, r.status)
            val scpd = Xml.parse(r.body)!!
            val vars = Xml.children(Xml.child(scpd, "serviceStateTable")!!).map { Xml.childText(it, "name")!! }.toSet()
            val actions = Xml.children(Xml.child(scpd, "actionList")!!)
            assertTrue(actions.isNotEmpty())
            for (a in actions) {
                val args = Xml.child(a, "argumentList")?.let { Xml.children(it) }.orEmpty()
                for (arg in args) assertTrue("${s.id} ${Xml.childText(arg, "relatedStateVariable")}", Xml.childText(arg, "relatedStateVariable") in vars)
            }
        }
    }

    @Test fun playsAUriFromLoadToStop() {
        assertEquals("NO_MEDIA_PRESENT", ok(avt, "GetTransportInfo", id)["CurrentTransportState"])
        assertEquals("", ok(avt, "GetCurrentTransportActions", id)["Actions"])

        ok(avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to didl)
        assertEquals("uri $song A & B", call())
        assertEquals("STOPPED", ok(avt, "GetTransportInfo", id)["CurrentTransportState"])
        val media = ok(avt, "GetMediaInfo", id)
        assertEquals(song, media["CurrentURI"])
        assertEquals(didl, media["CurrentURIMetaData"])
        assertEquals("0:02:00", media["MediaDuration"])
        assertEquals("1", media["NrTracks"])
        assertEquals("NETWORK", media["PlayMedium"])
        assertEquals("Play,Seek", ok(avt, "GetCurrentTransportActions", id)["Actions"])

        ok(avt, "Play", id, "Speed" to "1")
        assertEquals("play", call())
        assertEquals("TRANSITIONING", ok(avt, "GetTransportInfo", id)["CurrentTransportState"])
        renderer.transportChanged(TransportState.PLAYING, positionMs = 10_000, durationMs = 120_000)
        assertEquals("PLAYING", ok(avt, "GetTransportInfo", id)["CurrentTransportState"])
        Thread.sleep(1_100)
        val pos = ok(avt, "GetPositionInfo", id)
        assertEquals("1", pos["Track"])
        assertEquals("0:02:00", pos["TrackDuration"])
        assertEquals(song, pos["TrackURI"])
        assertEquals(didl, pos["TrackMetaData"])
        assertTrue(pos["RelTime"], pos["RelTime"] == "0:00:11" || pos["RelTime"] == "0:00:12") // it moved on by itself
        assertEquals("2147483647", pos["RelCount"])
        assertEquals("Pause,Stop,Seek", ok(avt, "GetCurrentTransportActions", id)["Actions"])

        ok(avt, "Seek", id, "Unit" to "REL_TIME", "Target" to "0:01:30")
        assertEquals("seek 90000", call())
        ok(avt, "Pause", id)
        assertEquals("pause", call())
        assertEquals("PAUSED_PLAYBACK", ok(avt, "GetTransportInfo", id)["CurrentTransportState"])
        Thread.sleep(300)
        assertEquals("0:01:30", ok(avt, "GetPositionInfo", id)["RelTime"]) // paused: it stays
        ok(avt, "Pause", id) // again: nothing to do, no call
        ok(avt, "Stop", id)
        assertEquals("stop", call())
        assertEquals("STOPPED", ok(avt, "GetTransportInfo", id)["CurrentTransportState"])
        assertEquals("0:00:00", ok(avt, "GetPositionInfo", id)["RelTime"])
        ok(avt, "Stop", id) // already stopped
        assertEquals(null, calls.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test fun aNewUriWhilePlayingPlaysIt() {
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to "")
        assertEquals("uri $song null", call())
        ok(avt, "Play", id)
        assertEquals("play", call())
        renderer.transportChanged(TransportState.PLAYING)
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to "http://192.0.2.10/two.mp3", "CurrentURIMetaData" to "NOT_IMPLEMENTED")
        assertEquals("uri http://192.0.2.10/two.mp3 null", call())
        assertEquals("play", call())
        assertEquals("", ok(avt, "GetMediaInfo", id)["CurrentURIMetaData"])
        // An empty URI clears it.
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to "", "CurrentURIMetaData" to "")
        assertEquals("stop", call())
        assertEquals("NO_MEDIA_PRESENT", ok(avt, "GetTransportInfo", id)["CurrentTransportState"])
    }

    @Test fun aUriTheAppRefusesDoesntPlayEvenWhileSomethingPlayed() {
        val refused = "http://192.0.2.10/refused.mp3"
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to "")
        call()
        ok(avt, "Play", id)
        assertEquals("play", call())
        renderer.transportChanged(TransportState.PLAYING, 5_000)
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to refused, "CurrentURIMetaData" to "")
        assertEquals("uri $refused null", call())
        assertEquals("no automatic play after error()", null, calls.poll(400, TimeUnit.MILLISECONDS))
        val info = ok(avt, "GetTransportInfo", id)
        assertEquals("STOPPED", info["CurrentTransportState"])
        assertEquals("ERROR_OCCURRED", info["CurrentTransportStatus"])

        // The same when the refused URI is the queued next one.
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to "")
        call()
        ok(avt, "Play", id)
        assertEquals("play", call())
        renderer.transportChanged(TransportState.PLAYING)
        ok(avt, "SetNextAVTransportURI", id, "NextURI" to refused, "NextURIMetaData" to "")
        call()
        renderer.mediaEnded()
        assertEquals("uri $refused null", call())
        assertEquals(null, calls.poll(400, TimeUnit.MILLISECONDS))
        assertEquals(TransportState.STOPPED, renderer.transportState)

        // A URI the app takes still plays on.
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to "")
        call()
        ok(avt, "Play", id)
        assertEquals("play", call())
        renderer.transportChanged(TransportState.PLAYING)
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to "http://192.0.2.10/fine.mp3", "CurrentURIMetaData" to "")
        assertEquals("uri http://192.0.2.10/fine.mp3 null", call())
        assertEquals("play", call())
    }

    @Test fun aSlowRefusalDoesntCancelTheUriThatReplacedIt() {
        val slow = "http://192.0.2.10/slow-refused.mp3"
        val next = "http://192.0.2.10/next.mp3"
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to "")
        call()
        ok(avt, "Play", id)
        assertEquals("play", call())
        renderer.transportChanged(TransportState.PLAYING)
        // A: the app is still deciding about it (onSetUri is busy) when B replaces it, then refuses A.
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to slow, "CurrentURIMetaData" to "")
        assertEquals("uri $slow null", call())
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to next, "CurrentURIMetaData" to "")
        slowCheck.countDown()
        // A doesn't play, and its late error() doesn't cancel B: B loads and plays on, with no error showing.
        assertEquals("uri $next null", call())
        assertEquals("play", call())
        val info = ok(avt, "GetTransportInfo", id)
        assertEquals("OK", info["CurrentTransportStatus"])
        assertEquals("TRANSITIONING", info["CurrentTransportState"])
        assertEquals(next, ok(avt, "GetMediaInfo", id)["CurrentURI"])
    }

    @Test fun theNextUriPlaysWhenTheMediaEnds() {
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to "")
        call()
        ok(avt, "SetNextAVTransportURI", id, "NextURI" to "http://192.0.2.10/next.mp3", "NextURIMetaData" to didl.replace(song, "http://192.0.2.10/next.mp3"))
        assertEquals("next http://192.0.2.10/next.mp3 A & B", call())
        assertEquals("http://192.0.2.10/next.mp3", ok(avt, "GetMediaInfo", id)["NextURI"])
        assertEquals("Play,Next", ok(avt, "GetCurrentTransportActions", id)["Actions"])
        renderer.transportChanged(TransportState.PLAYING)
        renderer.mediaEnded()
        assertEquals("uri http://192.0.2.10/next.mp3 A & B", call())
        assertEquals("play", call())
        val media = ok(avt, "GetMediaInfo", id)
        assertEquals("http://192.0.2.10/next.mp3", media["CurrentURI"])
        assertEquals("", media["NextURI"])
        renderer.mediaEnded()
        assertEquals(TransportState.STOPPED, renderer.transportState)
        fails(701, avt, "Next", id)
        fails(701, avt, "Previous", id)
    }

    @Test fun refusesWhatItCantDo() {
        fails(701, avt, "Play", id) // nothing loaded
        fails(701, avt, "Pause", id)
        fails(701, avt, "Seek", id, "Unit" to "REL_TIME", "Target" to "0:00:10")
        ok(avt, "Stop", id) // stopping nothing is fine
        fails(716, avt, "SetAVTransportURI", id, "CurrentURI" to "file:///etc/passwd", "CurrentURIMetaData" to "")
        fails(716, avt, "SetAVTransportURI", id, "CurrentURI" to "http://192.0.2.10/a\r\nb", "CurrentURIMetaData" to "")
        val pdf = didl.replace("audio/mpeg", "application/pdf")
        fails(714, avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to pdf)
        fails(402, avt, "SetAVTransportURI", id, "CurrentURIMetaData" to "")
        fails(718, avt, "GetTransportInfo", "InstanceID" to "1")
        fails(402, avt, "GetTransportInfo", "InstanceID" to "zero")
        fails(402, avt, "GetTransportInfo")
        fails(401, avt, "Record", id)
        fails(401, avt, "GetVolume", id) // a RenderingControl action sent to AVTransport

        ok(avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to didl)
        fails(717, avt, "Play", id, "Speed" to "2")
        fails(710, avt, "Seek", id, "Unit" to "TRACK_NR", "Target" to "1")
        fails(711, avt, "Seek", id, "Unit" to "REL_TIME", "Target" to "soon")
        fails(711, avt, "Seek", id, "Unit" to "ABS_TIME", "Target" to "0:05:00") // past its 2 minutes
        assertEquals(listOf("uri $song A & B"), generateSequence { calls.poll(300, TimeUnit.MILLISECONDS) }.toList())
    }

    @Test fun mimeTypesOfAKindItPlaysPass() {
        // video/x-msvideo isn't in the sink list, but it's video, which is.
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to didl.replace("audio/mpeg", "video/x-msvideo"))
        ok(avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to didl.replace("audio/mpeg", "application/octet-stream"))
        val audioOnly = AvTransportRenderer("A", "a1", NoopListener(), sinkProtocolInfo = listOf("http-get:*:audio/mpeg:*")).apply { joinGroup = false }
        val p = audioOnly.start(Loopback.HOST, httpPort = 0, ssdpPort = 0)
        try {
            val r = soap(p, avt, "SetAVTransportURI", id, "CurrentURI" to song, "CurrentURIMetaData" to didl.replace("audio/mpeg", "video/mp4"))
            assertEquals(714, errorCode(r))
            assertEquals("http-get:*:audio/mpeg:*", outArgs(soap(p, cms, "GetProtocolInfo"))["Sink"])
        } finally {
            audioOnly.stop()
        }
    }

    @Test fun volumeAndMute() {
        val master = "Channel" to "Master"
        assertEquals("50", ok(rcs, "GetVolume", id, master)["CurrentVolume"])
        ok(rcs, "SetVolume", id, master, "DesiredVolume" to "30")
        assertEquals("volume 30", call())
        assertEquals("30", ok(rcs, "GetVolume", id, master)["CurrentVolume"])
        assertEquals(30, renderer.volume)
        ok(rcs, "SetMute", id, master, "DesiredMute" to "true")
        assertEquals("mute true", call())
        assertEquals("1", ok(rcs, "GetMute", id, master)["CurrentMute"])
        ok(rcs, "SetMute", id, master, "DesiredMute" to "0")
        assertEquals("mute false", call())
        renderer.volumeChanged(72, muted = true)
        assertEquals("72", ok(rcs, "GetVolume", id, master)["CurrentVolume"])
        assertEquals("1", ok(rcs, "GetMute", id, master)["CurrentMute"])

        fails(601, rcs, "SetVolume", id, master, "DesiredVolume" to "101")
        fails(600, rcs, "SetVolume", id, master, "DesiredVolume" to "loud")
        fails(600, rcs, "SetMute", id, master, "DesiredMute" to "maybe")
        fails(402, rcs, "GetVolume", id, "Channel" to "LF")
        fails(702, rcs, "GetVolume", "InstanceID" to "3", master)
        assertEquals("FactoryDefaults", ok(rcs, "ListPresets", id)["CurrentPresetNameList"])
        ok(rcs, "SelectPreset", id, "PresetName" to "FactoryDefaults")
        fails(701, rcs, "SelectPreset", id, "PresetName" to "Loud")
        fails(401, rcs, "SetLoudness", id, master)
    }

    @Test fun connectionManager() {
        val info = ok(cms, "GetProtocolInfo")
        assertEquals("", info["Source"])
        assertEquals(AvTransportRenderer.DEFAULT_SINK_PROTOCOL_INFO.joinToString(","), info["Sink"])
        assertEquals("0", ok(cms, "GetCurrentConnectionIDs")["ConnectionIDs"])
        val conn = ok(cms, "GetCurrentConnectionInfo", "ConnectionID" to "0")
        assertEquals("Input", conn["Direction"])
        assertEquals("-1", conn["PeerConnectionID"])
        assertEquals("OK", conn["Status"])
        fails(706, cms, "GetCurrentConnectionInfo", "ConnectionID" to "7")
        fails(402, cms, "GetCurrentConnectionInfo")
    }

    @Test fun theSoapActionHeaderMustAgreeWithTheBody() {
        val body = Loopback.envelope(avt.type, "GetTransportInfo", listOf(id))
        fun post(header: String?) = Loopback.http(port, "POST", avt.controlPath, if (header == null) emptyMap() else mapOf("SOAPACTION" to header), body)
        assertEquals(200, post(null).status)
        assertEquals(200, post("\"${avt.type}#GetTransportInfo\"").status)
        assertEquals(200, post("${avt.type}#GetTransportInfo").status)
        assertEquals(401, errorCode(post("\"${avt.type}#Play\"")))
        assertEquals(401, errorCode(post("\"${rcs.type}#GetTransportInfo\"")))
        assertEquals(401, errorCode(post("\"urn:schemas-upnp-org:service:AVTransport:2#GetTransportInfo\"")))
        // The body's own namespace must name this service, too.
        val wrongNs = Loopback.envelope(rcs.type, "GetTransportInfo", listOf(id))
        assertEquals(401, errorCode(Loopback.http(port, "POST", avt.controlPath, emptyMap(), wrongNs)))
    }

    @Test fun didlInCdataReads() {
        val body = Loopback.envelope(avt.type, "SetAVTransportURI", listOf(id, "CurrentURI" to song)).replace(
            "</u:SetAVTransportURI>", "<CurrentURIMetaData><![CDATA[$didl]]></CurrentURIMetaData></u:SetAVTransportURI>",
        )
        val r = Loopback.http(port, "POST", avt.controlPath, mapOf("SOAPACTION" to "\"${avt.type}#SetAVTransportURI\""), body)
        assertEquals(200, r.status)
        assertEquals("uri $song A & B", call())
    }

    @Test fun deviceUuidIsStableAndShapedLikeOne() {
        val a = AvTransportRenderer.deviceUuid("install-1")
        assertEquals(a, AvTransportRenderer.deviceUuid("install-1"))
        assertTrue(a != AvTransportRenderer.deviceUuid("install-2"))
        assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-3[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(a))
        assertEquals("uuid:$a", AvTransportRenderer("x", "uuid:$a", NoopListener()).udn)
        assertNotNull(runCatching { AvTransportRenderer("x", "has space", NoopListener()) }.exceptionOrNull())
        assertNotNull(runCatching { AvTransportRenderer("x", "", NoopListener()) }.exceptionOrNull())
    }
}
