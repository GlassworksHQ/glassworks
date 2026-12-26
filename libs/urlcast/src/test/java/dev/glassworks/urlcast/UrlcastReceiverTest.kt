package dev.glassworks.urlcast

import org.json.JSONException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class UrlcastReceiverTest {
    private val calls = LinkedBlockingQueue<String>()
    private val plays = LinkedBlockingQueue<PlayRequest>()
    private val sendersSeen = LinkedBlockingQueue<List<Sender>>()
    private var onPlayHook: (PlayRequest) -> Unit = {}

    private val listener = object : UrlcastReceiver.Listener {
        override fun onPlay(request: PlayRequest) { plays += request; onPlayHook(request) }
        override fun onPause() { calls += "pause" }
        override fun onResume() { calls += "resume" }
        override fun onStop() { calls += "stop" }
        override fun onSeek(seconds: Double) { calls += "seek $seconds" }
        override fun onSetVolume(volume: Double) { calls += "volume $volume" }
        override fun onSetSpeed(speed: Double) { calls += "speed $speed" }
        override fun onSetPlaylistItem(index: Int) { calls += "item $index" }
        override fun onSendersChanged(senders: List<Sender>) { sendersSeen += senders }
    }
    private var receiver = UrlcastReceiver("Kitchen panel", listener, appName = "Test", appVersion = "1.0")
    private var port = 0
    private val open = ArrayList<FakeSender>()

    private fun start(r: UrlcastReceiver = receiver) {
        receiver = r
        port = r.start(0, InetAddress.getLoopbackAddress())
    }

    @After fun tearDown() {
        open.forEach { it.close() }
        receiver.stop()
    }

    /** A sender written from the spec, on a loopback socket. */
    private inner class FakeSender {
        val socket = Socket(InetAddress.getLoopbackAddress(), port).apply { soTimeout = 3000 }
        private val input = DataInputStream(socket.getInputStream())

        init { open += this }

        fun send(opcode: Int, body: String? = null) = raw(UrlcastReceiver.frame(opcode, body?.let(::JSONObject))!!)

        fun raw(bytes: ByteArray) = socket.getOutputStream().run { write(bytes); flush() }

        /** The next packet: its opcode and body (null when empty). */
        fun next(): Pair<Int, JSONObject?> {
            val header = ByteArray(5)
            input.readFully(header)
            val size = ByteBuffer.wrap(header, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val body = ByteArray(size - 1).also { input.readFully(it) }
            return (header[4].toInt() and 0xff) to (if (body.isEmpty()) null else JSONObject(String(body, Charsets.UTF_8)))
        }

        fun expect(opcode: Int): JSONObject? = next().let { (op, body) -> assertEquals("opcode, body $body", opcode, op); body }

        /** Nothing arrives for a moment. */
        fun quiet() {
            socket.soTimeout = 300
            try {
                val got = next()
                throw AssertionError("expected nothing, got $got")
            } catch (_: SocketTimeoutException) {
            } finally {
                socket.soTimeout = 3000
            }
        }

        /** The receiver closed the connection. */
        fun closedByReceiver(): Boolean = try {
            while (input.read() != -1) Unit
            true
        } catch (_: SocketTimeoutException) {
            false
        } catch (_: SocketException) {
            !socket.isClosed // a reset by the peer
        }

        /** Connects as a version 3 sender, through Initial and the first PlaybackUpdate. */
        fun handshake(version: Int = 3): FakeSender {
            assertEquals(3, expect(UrlcastReceiver.VERSION)!!.getInt("version"))
            send(UrlcastReceiver.VERSION, """{"version":$version}""")
            if (version >= 3) {
                expect(UrlcastReceiver.INITIAL)
                expect(UrlcastReceiver.PLAYBACK_UPDATE)
            }
            return this
        }

        fun close() = try { socket.close() } catch (_: IOException) {}
    }

    private fun call() = calls.poll(3, TimeUnit.SECONDS)

    private fun play() = plays.poll(3, TimeUnit.SECONDS)!!

    /** Waits for the listener to see [n] senders. */
    private fun awaitSenders(n: Int): List<Sender> {
        while (true) {
            val s = sendersSeen.poll(3, TimeUnit.SECONDS) ?: throw AssertionError("never saw $n senders")
            if (s.size == n) return s
        }
    }

    @Test fun aVersion3SenderGetsVersionFirstThenInitialAndPlayback() {
        start()
        receiver.volumeChanged(0.4)
        val s = FakeSender()
        assertEquals(3, s.expect(UrlcastReceiver.VERSION)!!.getInt("version"))
        s.send(UrlcastReceiver.VERSION, """{"version":4}""") // newer than ours: we speak 3
        val initial = s.expect(UrlcastReceiver.INITIAL)!!
        assertEquals("Kitchen panel", initial.getString("displayName"))
        assertEquals("Test", initial.getString("appName"))
        assertEquals("1.0", initial.getString("appVersion"))
        assertFalse("nothing is playing", initial.has("playData"))
        assertEquals(0, s.expect(UrlcastReceiver.PLAYBACK_UPDATE)!!.getInt("state"))
        assertEquals(0.4, s.expect(UrlcastReceiver.VOLUME_UPDATE)!!.getDouble("volume"), 0.0)

        s.send(UrlcastReceiver.INITIAL, """{"displayName":"Pixel","appName":"Grayjay","appVersion":"300"}""")
        while (true) {
            val sender = awaitSenders(1).single()
            if (sender.appName == null) continue
            assertEquals(Sender(sender.id, "127.0.0.1", 3, "Pixel", "Grayjay", "300"), sender)
            break
        }
        assertEquals("Grayjay", receiver.senders.single().appName)
    }

    @Test fun aSenderThatNeverSendsAVersionHearsVersion2() {
        start()
        val s = FakeSender()
        s.expect(UrlcastReceiver.VERSION)
        s.send(UrlcastReceiver.PLAY, """{"container":"video/mp4","url":"http://192.0.2.10/a.mp4"}""")
        assertEquals("http://192.0.2.10/a.mp4", play().url)
        s.quiet() // no PlayUpdate: that's version 3
        receiver.playbackChanged(Playback(PlaybackState.PLAYING, time = 12.5, duration = 60.0, itemIndex = 2))
        val u = s.expect(UrlcastReceiver.PLAYBACK_UPDATE)!!
        assertEquals(1, u.getInt("state"))
        assertEquals(12.5, u.getDouble("time"), 0.0)
        assertEquals(60.0, u.getDouble("duration"), 0.0)
        assertEquals(1.0, u.getDouble("speed"), 0.0)
        assertTrue(u.getLong("generationTime") > 0)
        assertFalse("version 2 has no item index", u.has("itemIndex"))
        assertEquals(2, receiver.senders.single().version)
    }

    @Test fun playReachesTheListenerAndEveryVersion3Sender() {
        start()
        val a = FakeSender().handshake()
        val b = FakeSender().handshake()
        val old = FakeSender().handshake(version = 2)
        a.send(
            UrlcastReceiver.PLAY,
            """{"container":"application/x-mpegURL","url":"https://example.com/live.m3u8","time":5,"volume":0.5,"speed":1.25,
               "headers":{"Referer":"https://example.com/"},"metadata":{"type":0,"title":"Clip","thumbnailUrl":null}}""",
        )
        val p = play()
        assertEquals(
            PlayRequest("application/x-mpegURL", "https://example.com/live.m3u8", null, 5.0, 0.5, 1.25, mapOf("Referer" to "https://example.com/"), Metadata("Clip", null)),
            p,
        )
        assertNull(p.playlist)
        for (s in listOf(a, b)) {
            val data = s.expect(UrlcastReceiver.PLAY_UPDATE)!!.getJSONObject("playData")
            assertEquals("https://example.com/live.m3u8", data.getString("url"))
            assertEquals("Clip", data.getJSONObject("metadata").getString("title"))
        }
        old.quiet()

        // Someone who connects later hears what's playing in Initial.
        val late = FakeSender()
        late.expect(UrlcastReceiver.VERSION)
        late.send(UrlcastReceiver.VERSION, """{"version":3}""")
        assertEquals("https://example.com/live.m3u8", late.expect(UrlcastReceiver.INITIAL)!!.getJSONObject("playData").getString("url"))
    }

    @Test fun controlsReachTheListenerInOrder() {
        start()
        val s = FakeSender().handshake()
        s.send(UrlcastReceiver.PAUSE)
        s.send(UrlcastReceiver.RESUME)
        s.send(UrlcastReceiver.SEEK, """{"time":42.5}""")
        s.send(UrlcastReceiver.SET_VOLUME, """{"volume":1.7}""")
        s.send(UrlcastReceiver.SET_SPEED, """{"speed":2}""")
        s.send(UrlcastReceiver.SET_SPEED, """{"speed":0}""") // not a speed: skipped
        s.send(UrlcastReceiver.SET_PLAYLIST_ITEM, """{"itemIndex":3}""")
        s.send(UrlcastReceiver.STOP)
        for (want in listOf("pause", "resume", "seek 42.5", "volume 1.0", "speed 2.0", "item 3", "stop")) assertEquals(want, call())
        assertNull("stop tells senders nothing plays", s.expect(UrlcastReceiver.PLAY_UPDATE)!!.optJSONObject("playData"))
    }

    @Test fun pingGetsAPong() {
        start()
        val s = FakeSender().handshake()
        s.send(UrlcastReceiver.PING)
        assertNull(s.expect(UrlcastReceiver.PONG))
    }

    @Test fun brokenPacketsAreSkippedAndTheConnectionStays() {
        start()
        val s = FakeSender().handshake()
        s.raw(ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN).putInt(5).put(UrlcastReceiver.PLAY.toByte()).put("{{{{".toByteArray()).array())
        s.send(UrlcastReceiver.PLAY, """{"url":"http://192.0.2.10/no-container"}""")
        s.send(UrlcastReceiver.PLAY, """{"container":7}""")
        s.send(UrlcastReceiver.SEEK, """{"time":"soon"}""")
        s.send(UrlcastReceiver.SEEK)
        s.send(99, """{"anything":true}""")
        s.send(20) // version 4's FlatBuffers: not ours
        s.send(UrlcastReceiver.SEEK, """{"time":1}""")
        assertEquals("seek 1.0", call())
        assertTrue(plays.isEmpty())
    }

    @Test fun aQuietConnectionIsStillOpen() {
        start()
        val s = FakeSender().handshake()
        s.socket.soTimeout = 100
        assertFalse(s.closedByReceiver())
        s.send(UrlcastReceiver.SEEK, """{"time":12}""")
        assertEquals("seek 12.0", call())
    }

    @Test fun nonpositiveSenderLimitsAreRejectedBeforeListening() {
        for (n in listOf(0, -1)) {
            assertThrows(IllegalArgumentException::class.java) { UrlcastReceiver("Kitchen", listener, maxSenders = n) }
        }
    }

    @Test fun playlistNumbersAndEventTypesCannotWrapIntoRange() {
        for (key in listOf("offset", "forwardCache", "backwardCache")) {
            assertNull(key, Playlist.parse("""{"contentType":0,"items":[],"$key":2147483648}"""))
        }
        assertEquals(Int.MAX_VALUE, Playlist.parse("""{"contentType":0,"items":[],"forwardCache":2147483647}""")?.forwardCache)
        assertThrows(JSONException::class.java) { Codec.subscription(JSONObject("""{"event":{"type":4294967296}}""")) }
    }

    @Test fun aPacketWithNoOpcodeOrPastTheLimitClosesTheConnection() {
        start()
        val empty = FakeSender().handshake()
        empty.raw(byteArrayOf(0, 0, 0, 0, 1))
        assertTrue(empty.closedByReceiver())

        val big = FakeSender().handshake()
        big.raw(ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).putInt(32_001).put(UrlcastReceiver.PLAY.toByte()).array())
        assertTrue(big.closedByReceiver())
        awaitSenders(0)
    }

    @Test fun eventsGoOnlyToSendersThatSubscribed() {
        start()
        val s = FakeSender().handshake()
        val other = FakeSender().handshake()
        s.send(UrlcastReceiver.SUBSCRIBE_EVENT, """{"event":{"type":1}}""")
        s.send(UrlcastReceiver.SUBSCRIBE_EVENT, """{"event":{"type":3,"keys":["Enter"]}}""")
        s.send(UrlcastReceiver.PING) // the Pong says both subscriptions are in
        s.expect(UrlcastReceiver.PONG)

        val item = MediaItem("video/mp4", url = "http://192.0.2.10/a.mp4")
        receiver.mediaItemEvent(MediaItemEvent.START, item)
        receiver.mediaItemEvent(MediaItemEvent.END, item)
        val e = s.expect(UrlcastReceiver.EVENT)!!.getJSONObject("event")
        assertEquals(1, e.getInt("type"))
        assertEquals("http://192.0.2.10/a.mp4", e.getJSONObject("item").getString("url"))

        receiver.keyEvent(down = true, key = "ArrowLeft")
        receiver.keyEvent(down = true, key = "Enter", handled = true)
        val k = s.expect(UrlcastReceiver.EVENT)!!.getJSONObject("event")
        assertEquals(3, k.getInt("type"))
        assertEquals("Enter", k.getString("key"))
        assertTrue(k.getBoolean("handled"))
        assertFalse(k.getBoolean("repeat"))

        s.send(UrlcastReceiver.UNSUBSCRIBE_EVENT, """{"event":{"type":1}}""")
        s.send(UrlcastReceiver.PING)
        s.expect(UrlcastReceiver.PONG)
        receiver.mediaItemEvent(MediaItemEvent.END, item)
        s.quiet()
        other.quiet()
    }

    @Test fun oneSenderTooManyReplacesTheOldest() {
        start(UrlcastReceiver("Kitchen panel", listener, maxSenders = 2))
        val first = FakeSender().handshake()
        FakeSender().handshake()
        FakeSender().handshake()
        assertTrue(first.closedByReceiver())
        assertEquals(2, receiver.senders.size)
    }

    @Test fun theListenerMayCallTheReceiver() {
        start()
        onPlayHook = { receiver.playbackChanged(Playback(PlaybackState.PLAYING, duration = 10.0)) }
        val s = FakeSender().handshake()
        s.send(UrlcastReceiver.PLAY, """{"container":"video/mp4","url":"http://192.0.2.10/a.mp4"}""")
        val got = listOf(s.next().first, s.next().first).toSet()
        assertEquals(setOf(UrlcastReceiver.PLAY_UPDATE, UrlcastReceiver.PLAYBACK_UPDATE), got)
    }

    @Test fun aPlaylistInContentIsRead() {
        start()
        val s = FakeSender().handshake()
        s.send(
            UrlcastReceiver.PLAY,
            JSONObject()
                .put("container", "application/json")
                .put(
                    "content",
                    """{"contentType":0,"offset":1,"forwardCache":2,"items":[
                       {"container":"image/jpeg","url":"http://192.0.2.10/1.jpg","showDuration":5,"cache":true},
                       {"container":"video/mp4","url":"http://192.0.2.10/2.mp4","time":3.5}]}""",
                ).toString(),
        )
        val p = play().playlist!!
        assertEquals(1, p.offset)
        assertEquals(2, p.forwardCache)
        assertEquals(MediaItem("image/jpeg", url = "http://192.0.2.10/1.jpg", cache = true, showDuration = 5.0), p.items[0])
        assertEquals(3.5, p.items[1].time!!, 0.0)
        assertNull(Playlist.parse("""{"contentType":1,"items":[]}"""))
        assertNull(Playlist.parse("not json"))
    }

    @Test fun aManifestTooBigToEchoIsLeftOutOfPlayUpdate() {
        start()
        val s = FakeSender().handshake()
        val manifest = "x".repeat(31_930) // fits in Play; with the PlayUpdate's wrapper it doesn't
        s.send(UrlcastReceiver.PLAY, JSONObject().put("container", "application/dash+xml").put("content", manifest).toString())
        assertEquals(manifest, play().content)
        val data = s.expect(UrlcastReceiver.PLAY_UPDATE)!!.getJSONObject("playData")
        assertEquals("application/dash+xml", data.getString("container"))
        assertFalse(data.has("content"))
    }

    @Test fun stopDropsSendersAndFreesThePort() {
        start()
        val s = FakeSender().handshake()
        receiver.stop()
        assertTrue(s.closedByReceiver())
        receiver = UrlcastReceiver("Kitchen panel", listener).also { it.start(port, InetAddress.getLoopbackAddress()) } // the same port
        FakeSender().handshake()
    }
}
