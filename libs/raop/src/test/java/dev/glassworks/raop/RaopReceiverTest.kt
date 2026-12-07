package dev.glassworks.raop

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.RSAPublicKeySpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A sender written from the protocol plays to a real [RaopReceiver] over loopback: the challenge, the
 * wrapped AES key, SETUP and RECORD, timing and sync, encrypted ALAC packets with one lost and resent,
 * then volume, metadata and TEARDOWN. The audio must come out sample for sample, at the sender's times.
 */
class RaopReceiverTest {
    // IPv4, as on a panel's network: the challenge's signed message pads a 4-byte address (and getLoopbackAddress may be ::1).
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val hw = byteArrayOf(0x02, 0x11, 0x22, 0x33, 0x44, 0x55)
    private val out = RecordingOutput()
    private val events = CopyOnWriteArrayList<String>()
    private val receiver = RaopReceiver("Test panel", hw, out, object : RaopReceiver.Listener {
        override fun onSessionStarted(sender: String) { events += "started" }
        override fun onSessionEnded() { events += "ended" }
        override fun onVolume(db: Float) { events += "volume $db" }
        override fun onMetadata(metadata: RaopReceiver.Metadata) { events += "meta ${metadata.title}/${metadata.artist}/${metadata.album}" }
        override fun onProgress(positionMs: Long, durationMs: Long) { events += "progress $positionMs/$durationMs" }
    })

    @After fun stop() = receiver.stop()

    @Test fun serviceNameAndTxtRecordAreAirPlay1s() {
        assertEquals("021122334455@Test panel", receiver.serviceName)
        assertEquals("0,1", receiver.txtRecord["cn"])
        assertEquals("0,1", receiver.txtRecord["et"])
        assertEquals("UDP", receiver.txtRecord["tp"])
    }

    @Test fun answersTheAppleChallengeWithTheAirPortKey() {
        val port = receiver.start(0, loopback)
        Rtsp(port).use { rtsp ->
            val challenge = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val r = rtsp.request("OPTIONS", "*", mapOf("Apple-Challenge" to Base64.encode(challenge).trimEnd('=')))
            assertEquals(200, r.code)
            val sig = BigInteger(1, Base64.decode(r.headers.getValue("Apple-Response")))
            val (n, e) = RaopCrypto.publicKey()
            val em = sig.modPow(e, n).toByteArray().let { if (it.size == 256) it else ByteArray(256 - it.size) + it }
            val msg = challenge + loopback.address + hw + ByteArray(32 - 16 - 4 - 6)
            assertEquals(1, em[1].toInt())
            assertArrayEquals(msg, em.copyOfRange(256 - 32, 256))
        }
    }

    @Test fun playsEncryptedAlacAtTheSendersTimeAndResendsALostPacket() {
        val caf = CafFile.read(javaClass.classLoader!!.getResourceAsStream("alac-stereo.caf")!!.readBytes())
        val cfg = AlacConfig.fromCookie(caf.cookie)!!
        val source = javaClass.classLoader!!.getResourceAsStream("alac-source-stereo.s16le")!!.readBytes()
            .let { b -> ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { s -> ShortArray(s.remaining()).also { s.get(it) } } }
        val key = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val (n, e) = RaopCrypto.publicKey()
        val rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding")
        rsa.init(Cipher.ENCRYPT_MODE, KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e)))
        val wrapped = rsa.doFinal(key)
        val fmtp = "96 ${cfg.frameLength} 0 16 ${cfg.pb} ${cfg.mb} ${cfg.kb} ${cfg.channels} ${cfg.maxRun} 0 0 ${cfg.sampleRate}"
        val sdp = "v=0\r\no=iTunes 1 0 IN IP4 127.0.0.1\r\ns=iTunes\r\nc=IN IP4 127.0.0.1\r\nt=0 0\r\n" +
            "m=audio 0 RTP/AVP 96\r\na=rtpmap:96 AppleLossless\r\na=fmtp:$fmtp\r\n" +
            "a=rsaaeskey:${Base64.encode(wrapped).trimEnd('=')}\r\na=aesiv:${Base64.encode(iv).trimEnd('=')}\r\n"

        val control = DatagramSocket(0, loopback)
        val timing = DatagramSocket(0, loopback)
        val audioOut = DatagramSocket(0, loopback)
        try {
            val offsetNs = 5_000_000_000L // the sender's clock runs 5 s ahead of ours
            fun senderNow() = System.nanoTime() + offsetNs
            Thread {
                // Answer timing requests as the sender: echo the request time, add ours.
                val buf = ByteArray(64)
                val p = DatagramPacket(buf, buf.size)
                while (!timing.isClosed) {
                    try { timing.receive(p) } catch (_: Exception) { return@Thread }
                    if ((buf[1].toInt() and 0x7F) != 0x52) continue
                    val reply = ByteArray(32)
                    reply[0] = 0x80.toByte(); reply[1] = 0xD3.toByte(); reply[3] = 7
                    System.arraycopy(buf, 24, reply, 8, 8)
                    putU64(reply, 16, ClockSync.nanosToNtp(senderNow()))
                    putU64(reply, 24, ClockSync.nanosToNtp(senderNow()))
                    timing.send(DatagramPacket(reply, 32, p.address, p.port))
                }
            }.apply { isDaemon = true }.start()

            val port = receiver.start(0, loopback)
            Rtsp(port).use { rtsp ->
                assertEquals(200, rtsp.request("ANNOUNCE", "rtsp://127.0.0.1/1", mapOf("Content-Type" to "application/sdp"), sdp.toByteArray()).code)
                val setup = rtsp.request("SETUP", "rtsp://127.0.0.1/1", mapOf("Transport" to
                    "RTP/AVP/UDP;unicast;interleaved=0-1;mode=record;control_port=${control.localPort};timing_port=${timing.localPort}"))
                assertEquals(200, setup.code)
                val t = setup.headers.getValue("Transport")
                fun portOf(k: String) = Regex("$k=(\\d+)").find(t)!!.groupValues[1].toInt()
                val serverAudio = portOf("server_port")
                val serverControl = portOf("control_port")
                assertEquals(200, rtsp.request("RECORD", "rtsp://127.0.0.1/1", mapOf("RTP-Info" to "seq=0;rtptime=1000")).code)

                // Sync: RTP time 1000 is heard 1 s from now (sender's clock).
                val firstHeardSender = senderNow() + 1_000_000_000L
                val sync = ByteArray(20)
                sync[0] = 0x90.toByte(); sync[1] = 0xD4.toByte(); sync[3] = 7
                putU32(sync, 4, 1000L)
                putU64(sync, 8, ClockSync.nanosToNtp(firstHeardSender))
                putU32(sync, 16, 1000L + 88200)
                control.send(DatagramPacket(sync, 20, loopback, serverControl))

                fun packet(i: Int): ByteArray {
                    val (off, len) = caf.packets[i]
                    val payload = caf.data.copyOfRange(off, off + len)
                    val whole = len and 15.inv()
                    if (whole > 0) Cipher.getInstance("AES/CBC/NoPadding").apply {
                        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                        doFinal(payload, 0, whole, payload, 0)
                    }
                    val rtp = ByteArray(12)
                    rtp[0] = 0x80.toByte(); rtp[1] = if (i == 0) 0xE0.toByte() else 0x60
                    rtp[2] = (i ushr 8).toByte(); rtp[3] = i.toByte()
                    putU32(rtp, 4, 1000L + i.toLong() * cfg.frameLength)
                    return rtp + payload
                }
                val lost = 2
                for (i in caf.packets.indices) if (i != lost) {
                    val p = packet(i)
                    audioOut.send(DatagramPacket(p, p.size, loopback, serverAudio))
                }
                // The receiver asks for the lost packet on the control channel; resend it there.
                val req = ByteArray(64)
                val rp = DatagramPacket(req, req.size)
                control.soTimeout = 5000
                do control.receive(rp) while ((req[1].toInt() and 0x7F) != 0x55)
                assertEquals(lost, ((req[4].toInt() and 0xFF) shl 8) or (req[5].toInt() and 0xFF))
                assertEquals(1, ((req[6].toInt() and 0xFF) shl 8) or (req[7].toInt() and 0xFF))
                val resend = byteArrayOf(0x80.toByte(), 0xD6.toByte(), 0, lost.toByte()) + packet(lost)
                control.send(DatagramPacket(resend, resend.size, rp.address, rp.port))

                assertTrue("all packets out", out.writes.await(caf.packets.size, 10_000))
                val sorted = out.chunks.sortedBy { it.second }
                val pcm = sorted.flatMap { it.first.asList() }.toShortArray()
                assertArrayEquals(source, pcm)
                // Heard at the sender's time, on our clock: within a few ms (loopback, a little rounding).
                val expectFirst = firstHeardSender - offsetNs
                assertTrue("first at ${sorted[0].second - expectFirst} ns off", kotlin.math.abs(sorted[0].second - expectFirst) < 5_000_000)
                val step = sorted[1].second - sorted[0].second
                assertEquals(cfg.frameLength * 1_000_000_000L / 44100, step)

                assertEquals(200, rtsp.request("SET_PARAMETER", "rtsp://127.0.0.1/1", mapOf("Content-Type" to "text/parameters"), "volume: -15.000000\r\n".toByteArray()).code)
                val vol = rtsp.request("GET_PARAMETER", "rtsp://127.0.0.1/1", mapOf("Content-Type" to "text/parameters"), "volume\r\n".toByteArray())
                assertEquals("volume: -15.000000", vol.body.trim())
                val dmap = item("mlit", item("minm", "Song".toByteArray()) + item("asar", "Artist".toByteArray()) + item("asal", "Album".toByteArray()))
                rtsp.request("SET_PARAMETER", "rtsp://127.0.0.1/1", mapOf("Content-Type" to "application/x-dmap-tagged"), dmap)
                rtsp.request("SET_PARAMETER", "rtsp://127.0.0.1/1", mapOf("Content-Type" to "text/parameters"), "progress: 1000/45100/442000\r\n".toByteArray())
                assertEquals(200, rtsp.request("TEARDOWN", "rtsp://127.0.0.1/1").code)
            }
            assertTrue(out.stopped.await(5, TimeUnit.SECONDS))
            // The listener hears it on its own thread, after the output stopped.
            val expected = listOf("started", "volume -15.0", "meta Song/Artist/Album", "progress 1000/10000", "ended")
            val until = System.nanoTime() + 5_000_000_000L
            while (events.size < expected.size && System.nanoTime() < until) Thread.sleep(10)
            assertEquals(expected, events.toList())
        } finally {
            control.close(); timing.close(); audioOut.close()
        }
    }

    @Test fun aSecondSenderTakesOver() {
        val port = receiver.start(0, loopback)
        val sdp = "v=0\r\nm=audio 0 RTP/AVP 96\r\na=rtpmap:96 L16/44100/2\r\n".toByteArray()
        val ctl = DatagramSocket(0, loopback)
        Rtsp(port).use { first ->
            first.request("ANNOUNCE", "rtsp://x/1", mapOf("Content-Type" to "application/sdp"), sdp)
            first.request("SETUP", "rtsp://x/1", mapOf("Transport" to "RTP/AVP/UDP;control_port=${ctl.localPort};timing_port=${ctl.localPort}"))
            assertEquals(200, first.request("RECORD", "rtsp://x/1").code)
            Rtsp(port).use { second ->
                assertEquals(200, second.request("ANNOUNCE", "rtsp://x/2", mapOf("Content-Type" to "application/sdp"), sdp).code)
                assertTrue(out.stopped.await(5, TimeUnit.SECONDS))
                // The first sender's connection is closed.
                assertTrue(first.closedSoon())
            }
        }
        ctl.close()
    }

    @Test fun playsEncryptedPcm() = playsEncryptedPcm(frames = 352)

    // A sender may send longer packets than AirPlay's usual 352 frames: none of it is cut off.
    @Test fun playsLongPcmPacketsWhole() = playsEncryptedPcm(frames = 5000)

    // System.nanoTime() may be negative on a JVM: the receiver's clock still syncs and the audio plays.
    @Test fun playsOnANegativeClock() {
        val shift = System.nanoTime() + 3_600_000_000_000L
        val r = RaopReceiver("Test panel", hw, out, nowNanos = { System.nanoTime() - shift })
        try { playsEncryptedPcm(frames = 352, r) } finally { r.stop() }
    }

    private fun playsEncryptedPcm(frames: Int, r: RaopReceiver = receiver) {
        // L16 is big-endian, encrypted like ALAC (whole 16-byte blocks only): two packets of stereo frames.
        val source = ShortArray(2 * frames * 2) { i -> ((i * 7919) % 65536 - 32768).toShort() }
        val key = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val (n, e) = RaopCrypto.publicKey()
        val rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding")
        rsa.init(Cipher.ENCRYPT_MODE, KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e)))
        val sdp = "v=0\r\nm=audio 0 RTP/AVP 96\r\na=rtpmap:96 L16/44100/2\r\n" +
            "a=rsaaeskey:${Base64.encode(rsa.doFinal(key))}\r\na=aesiv:${Base64.encode(iv)}\r\n"
        val control = DatagramSocket(0, loopback)
        val timing = DatagramSocket(0, loopback)
        val audioOut = DatagramSocket(0, loopback)
        try {
            answerTiming(timing, offsetNs = 0)
            val port = r.start(0, loopback)
            Rtsp(port).use { rtsp ->
                assertEquals(200, rtsp.request("ANNOUNCE", "rtsp://x/1", mapOf("Content-Type" to "application/sdp"), sdp.toByteArray()).code)
                val t = rtsp.request("SETUP", "rtsp://x/1", mapOf("Transport" to
                    "RTP/AVP/UDP;unicast;mode=record;control_port=${control.localPort};timing_port=${timing.localPort}")).headers.getValue("Transport")
                fun portOf(k: String) = Regex("$k=(\\d+)").find(t)!!.groupValues[1].toInt()
                assertEquals(200, rtsp.request("RECORD", "rtsp://x/1").code)
                val sync = ByteArray(20)
                sync[0] = 0x90.toByte(); sync[1] = 0xD4.toByte(); sync[3] = 7
                putU32(sync, 4, 0L)
                putU64(sync, 8, ClockSync.nanosToNtp(System.nanoTime() + 500_000_000L))
                control.send(DatagramPacket(sync, 20, loopback, portOf("control_port")))
                for (i in 0 until 2) {
                    val payload = ByteArray(frames * 4)
                    for (k in 0 until frames * 2) {
                        val v = source[i * frames * 2 + k].toInt()
                        payload[2 * k] = (v shr 8).toByte(); payload[2 * k + 1] = v.toByte()
                    }
                    Cipher.getInstance("AES/CBC/NoPadding").apply {
                        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                        doFinal(payload, 0, payload.size and 15.inv(), payload, 0)
                    }
                    val rtp = ByteArray(12)
                    rtp[0] = 0x80.toByte(); rtp[1] = 0x60; rtp[3] = i.toByte()
                    putU32(rtp, 4, i.toLong() * frames)
                    val p = rtp + payload
                    audioOut.send(DatagramPacket(p, p.size, loopback, portOf("server_port")))
                }
                assertTrue("both packets out", out.writes.await(2, 10_000))
                assertArrayEquals(source, out.chunks.sortedBy { it.second }.flatMap { it.first.asList() }.toShortArray())
            }
        } finally {
            control.close(); timing.close(); audioOut.close()
        }
    }

    @Test fun theListenerMayCallTheReceiverWhenASessionEnds() {
        // The listener hears onSessionEnded from TEARDOWN's thread and stops the receiver from another thread,
        // waiting for it. That only finishes if the receiver doesn't hold its lock while it calls the listener.
        val stopped = CountDownLatch(1)
        lateinit var r: RaopReceiver
        r = RaopReceiver("Test panel", hw, out, object : RaopReceiver.Listener {
            override fun onSessionEnded() {
                val t = Thread { r.stop() }.apply { start() }
                t.join(2_000)
                if (!t.isAlive) stopped.countDown()
            }
        })
        val port = r.start(0, loopback)
        val sdp = "v=0\r\nm=audio 0 RTP/AVP 96\r\na=rtpmap:96 L16/44100/2\r\n".toByteArray()
        val ctl = DatagramSocket(0, loopback)
        try {
            Rtsp(port).use { rtsp ->
                rtsp.request("ANNOUNCE", "rtsp://x/1", mapOf("Content-Type" to "application/sdp"), sdp)
                rtsp.request("SETUP", "rtsp://x/1", mapOf("Transport" to "RTP/AVP/UDP;control_port=${ctl.localPort};timing_port=${ctl.localPort}"))
                assertEquals(200, rtsp.request("RECORD", "rtsp://x/1").code)
                runCatching { rtsp.request("TEARDOWN", "rtsp://x/1") } // the stop may close the connection first
            }
            assertTrue("stop() ran while the listener waited", stopped.await(5, TimeUnit.SECONDS))
        } finally {
            r.stop(); ctl.close()
        }
    }

    @Test fun stopClosesEveryConnection() {
        val port = receiver.start(0, loopback)
        Rtsp(port).use { rtsp ->
            assertEquals(200, rtsp.request("OPTIONS", "*").code)
            receiver.stop()
            assertTrue("a stopped receiver answers nothing more", rtsp.closedSoon())
        }
    }

    @Test fun refusesMoreConnectionsThanItServes() {
        val port = receiver.start(0, loopback)
        val open = List(8) { Rtsp(port).also { c -> assertEquals(200, c.request("OPTIONS", "*").code) } }
        try {
            Rtsp(port).use { assertTrue("the ninth is closed at once", it.closedSoon()) }
            open.first().close()
            Thread.sleep(200) // the receiver sees the first one go
            Rtsp(port).use { assertEquals("room again", 200, it.request("OPTIONS", "*").code) }
        } finally {
            open.forEach { it.close() }
        }
    }

    @Test fun refusesSettingsItCannotPlay() {
        val port = receiver.start(0, loopback)
        fun announce(sdp: String) = Rtsp(port).use { it.request("ANNOUNCE", "rtsp://x/1", mapOf("Content-Type" to "application/sdp"), sdp.toByteArray()).code }
        assertEquals("no frames per packet", 415, announce("v=0\r\na=rtpmap:96 AppleLossless\r\na=fmtp:96 0 0 16 40 10 14 2 255 0 0 44100\r\n"))
        assertEquals("no sample rate", 415, announce("v=0\r\na=rtpmap:96 AppleLossless\r\na=fmtp:96 352 0 16 40 10 14 2 255 0 0 0\r\n"))
        assertEquals("no sample rate", 415, announce("v=0\r\na=rtpmap:96 L16/0/2\r\n"))
        assertEquals("fmtp for another payload type", 415, announce("v=0\r\na=rtpmap:96 AppleLossless\r\na=fmtp:97 352 0 16 40 10 14 2 255 0 0 44100\r\n"))
        assertEquals("no payload type", 415, announce("v=0\r\na=rtpmap:x L16/44100/2\r\n"))
    }

    @Test fun sdpReadsEachFieldWhereItIs() {
        assertEquals("L16 without a count is mono", 1, SdpAudio.parse("v=0\r\na=rtpmap:96 L16/44100\r\n")!!.channels)
        assertEquals("a count that isn't a number", null, SdpAudio.parse("v=0\r\na=rtpmap:96 L16/44100/stereo\r\n"))
        val alac = "v=0\r\na=rtpmap:96 AppleLossless\r\na=fmtp:96 %s 0 16 40 10 14 2 255 0 0 44100\r\n"
        assertEquals(352, SdpAudio.parse(alac.format("352"))!!.alac!!.frameLength)
        assertEquals("2^32 + 352 isn't 352", null, SdpAudio.parse(alac.format("4294967648")))
        assertEquals("a word in a number's place", null, SdpAudio.parse(alac.format("x 352")))
    }

    @Test fun refusesRequestsItCannotRead() {
        val port = receiver.start(0, loopback)
        Rtsp(port).use { rtsp ->
            assertEquals(200, rtsp.request("ANNOUNCE", "rtsp://x/1", mapOf("Content-Type" to "application/sdp"),
                "v=0\r\na=rtpmap:96 L16/44100/2\r\n".toByteArray()).code)
            fun setup(c: String, t: String) = rtsp.request("SETUP", "rtsp://x/1", mapOf("Transport" to "RTP/AVP/UDP;control_port=$c;timing_port=$t")).code
            assertEquals("a port past 65535", 400, setup("70000", "6001"))
            assertEquals("a port past Int", 400, setup("6000", "99999999999"))
            assertEquals("port 0", 400, setup("0", "6001"))
            // A volume that isn't a number is ignored.
            rtsp.request("SET_PARAMETER", "rtsp://x/1", mapOf("Content-Type" to "text/parameters"), "volume: -12.0\r\n".toByteArray())
            rtsp.request("SET_PARAMETER", "rtsp://x/1", mapOf("Content-Type" to "text/parameters"), "volume: NaN\r\n".toByteArray())
            val vol = rtsp.request("GET_PARAMETER", "rtsp://x/1", mapOf("Content-Type" to "text/parameters"), "volume\r\n".toByteArray())
            assertEquals("volume: -12.000000", vol.body.trim())
        }
        Rtsp(port).use { rtsp ->
            // A Content-Length that isn't a number: the connection goes, rather than its body being read as a request.
            rtsp.raw("OPTIONS * RTSP/1.0\r\nCSeq: 1\r\nContent-Length: x\r\n\r\nOPTIONS * RTSP/1.0\r\nCSeq: 2\r\n\r\n")
            assertTrue(rtsp.closedSoon())
        }
        Rtsp(port).use { rtsp ->
            // A bare LF in a header value: refused, never copied into a response.
            rtsp.raw("OPTIONS * RTSP/1.0\r\nCSeq: 1\nX-Injected: yes\r\n\r\n")
            assertTrue(rtsp.closedSoon())
        }
    }

    @Test fun audioFromBeforeAFlushIsDropped() {
        val control = DatagramSocket(0, loopback)
        val timing = DatagramSocket(0, loopback)
        val audioOut = DatagramSocket(0, loopback)
        try {
            answerTiming(timing, offsetNs = 0)
            val port = receiver.start(0, loopback)
            Rtsp(port).use { rtsp ->
                assertEquals(200, rtsp.request("ANNOUNCE", "rtsp://x/1", mapOf("Content-Type" to "application/sdp"),
                    "v=0\r\na=rtpmap:96 L16/44100/2\r\n".toByteArray()).code)
                val t = rtsp.request("SETUP", "rtsp://x/1", mapOf("Transport" to
                    "RTP/AVP/UDP;control_port=${control.localPort};timing_port=${timing.localPort}")).headers.getValue("Transport")
                fun portOf(k: String) = Regex("$k=(\\d+)").find(t)!!.groupValues[1].toInt()
                assertEquals(200, rtsp.request("RECORD", "rtsp://x/1").code)
                val sync = ByteArray(20)
                sync[0] = 0x90.toByte(); sync[1] = 0xD4.toByte(); sync[3] = 7
                putU64(sync, 8, ClockSync.nanosToNtp(System.nanoTime() + 2_000_000_000L))
                control.send(DatagramPacket(sync, 20, loopback, portOf("control_port")))
                fun send(seq: Int, rtpTime: Long) {
                    val rtp = ByteArray(12)
                    rtp[0] = 0x80.toByte(); rtp[1] = 0x60; rtp[3] = seq.toByte()
                    putU32(rtp, 4, rtpTime)
                    val p = rtp + ByteArray(352 * 4)
                    audioOut.send(DatagramPacket(p, p.size, loopback, portOf("server_port")))
                }
                send(0, 0)
                assertTrue(out.writes.await(1, 10_000))
                assertEquals(200, rtsp.request("FLUSH", "rtsp://x/1", mapOf("RTP-Info" to "seq=2;rtptime=44100")).code)
                send(1, 352) // sent before the FLUSH, late
                send(2, 44100)
                assertTrue(out.writes.await(2, 10_000))
                Thread.sleep(200)
                assertEquals("only the audio from the FLUSH on", 2, out.chunks.size)
                // A second of audio after the first packet (the clock estimate may move a hair meanwhile).
                val gap = out.chunks[1].second - out.chunks[0].second
                assertTrue("$gap ns apart", kotlin.math.abs(gap - 1_000_000_000L) < 5_000_000)
            }
        } finally {
            control.close(); timing.close(); audioOut.close()
        }
    }

    @Test fun aSlowListenerGetsTheNewestCoverNotEveryOne() {
        val gate = CountDownLatch(1)
        val covers = CopyOnWriteArrayList<String>()
        val r = RaopReceiver("Test panel", hw, out, object : RaopReceiver.Listener {
            override fun onSessionStarted(sender: String) { gate.await(5, TimeUnit.SECONDS) }
            override fun onArtwork(image: ByteArray?, mimeType: String?) { covers += String(image ?: ByteArray(0)) }
            override fun onSessionEnded() { covers += "ended" }
        })
        val ctl = DatagramSocket(0, loopback)
        try {
            val port = r.start(0, loopback)
            Rtsp(port).use { rtsp ->
                rtsp.request("ANNOUNCE", "rtsp://x/1", mapOf("Content-Type" to "application/sdp"), "v=0\r\na=rtpmap:96 L16/44100/2\r\n".toByteArray())
                rtsp.request("SETUP", "rtsp://x/1", mapOf("Transport" to "RTP/AVP/UDP;control_port=${ctl.localPort};timing_port=${ctl.localPort}"))
                assertEquals(200, rtsp.request("RECORD", "rtsp://x/1").code)
                for (i in 1..5) rtsp.request("SET_PARAMETER", "rtsp://x/1", mapOf("Content-Type" to "image/jpeg"), "cover $i".toByteArray())
                gate.countDown()
                assertEquals(200, rtsp.request("TEARDOWN", "rtsp://x/1").code)
            }
            val until = System.nanoTime() + 5_000_000_000L
            while (covers.size < 2 && System.nanoTime() < until) Thread.sleep(10)
            assertEquals("the newest, and still before the end", listOf("cover 5", "ended"), covers.toList())
        } finally {
            r.stop(); ctl.close()
        }
    }

    @Test fun theSenderNamesItsRemoteControlAfterItStarts() {
        val seen = CopyOnWriteArrayList<String>()
        val r = RaopReceiver("Test panel", hw, out, object : RaopReceiver.Listener {
            override fun onSessionStarted(sender: String) { seen += "started" }
            override fun onRemote(remote: DacpRemote) { seen += "remote ${remote.dacpId} ${remote.activeRemote} ${remote.sender.hostAddress}" }
            override fun onSessionEnded() { seen += "ended" }
        })
        val ctl = DatagramSocket(0, loopback)
        try {
            val port = r.start(0, loopback)
            fun session(headers: Map<String, String>) = Rtsp(port).use { rtsp ->
                // iOS and pyatv send both headers on every request; ANNOUNCE's are the ones kept.
                rtsp.request("ANNOUNCE", "rtsp://x/1", mapOf("Content-Type" to "application/sdp") + headers, "v=0\r\na=rtpmap:96 L16/44100/2\r\n".toByteArray())
                rtsp.request("SETUP", "rtsp://x/1", mapOf("Transport" to "RTP/AVP/UDP;control_port=${ctl.localPort};timing_port=${ctl.localPort}") + headers)
                assertEquals(200, rtsp.request("RECORD", "rtsp://x/1", headers).code)
                assertEquals(200, rtsp.request("TEARDOWN", "rtsp://x/1", headers).code)
            }
            session(mapOf("DACP-ID" to "14D3D7A1E3D4B1E2", "Active-Remote" to "3482910331"))
            session(emptyMap()) // a sender with no remote control: no buttons for it
            session(mapOf("DACP-ID" to "14D3D7A1E3D4B1E2", "Active-Remote" to "not-a-number"))
            val until = System.nanoTime() + 5_000_000_000L
            while (seen.size < 7 && System.nanoTime() < until) Thread.sleep(10)
            assertEquals(
                listOf("started", "remote 14D3D7A1E3D4B1E2 3482910331 127.0.0.1", "ended", "started", "ended", "started", "ended"),
                seen.toList(),
            )
        } finally {
            r.stop(); ctl.close()
        }
    }

    @Test fun sdpKeepsThePayloadTypeTheAudioCarries() {
        assertEquals(98, SdpAudio.parse("v=0\r\na=rtpmap:98 L16/44100/2\r\n")!!.payloadType)
        assertEquals(98, SdpAudio.parse("v=0\r\nm=audio 0 RTP/AVP 98\r\na=rtpmap:98 L16/44100/2\r\n")!!.payloadType)
        assertEquals("the media line offers 96, the map describes 98", null,
            SdpAudio.parse("v=0\r\nm=audio 0 RTP/AVP 96\r\na=rtpmap:98 L16/44100/2\r\n"))
        assertEquals("a format outside 0-127", null, SdpAudio.parse("v=0\r\nm=audio 0 RTP/AVP 98 128\r\na=rtpmap:98 L16/44100/2\r\n"))
    }

    @Test fun dmapSkipsLengthsPastTheEndAndDeepNesting() {
        // A length near Int.MAX_VALUE: start + len would overflow and pass a naive bounds check.
        val huge = "minm".toByteArray() + byteArrayOf(0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xF8.toByte()) + ByteArray(8)
        assertEquals(RaopReceiver.Metadata(null, null, null), Dmap.parse(item("mlit", huge)))
        // Thousands of nested lists: skipped, not followed until the stack runs out.
        var deep = item("minm", "Deep".toByteArray())
        repeat(5000) { deep = item("mlit", deep) }
        assertEquals(RaopReceiver.Metadata(null, null, null), Dmap.parse(deep))
        // Within the depth it reads.
        assertEquals("Song", Dmap.parse(item("mlit", item("mlit", item("minm", "Song".toByteArray())))).title)
    }

    /** Answers the receiver's timing requests as a sender whose clock is [offsetNs] ahead of ours. */
    private fun answerTiming(timing: DatagramSocket, offsetNs: Long) = Thread {
        val buf = ByteArray(64)
        val p = DatagramPacket(buf, buf.size)
        while (!timing.isClosed) {
            try { timing.receive(p) } catch (_: Exception) { return@Thread }
            if ((buf[1].toInt() and 0x7F) != 0x52) continue
            val reply = ByteArray(32)
            reply[0] = 0x80.toByte(); reply[1] = 0xD3.toByte(); reply[3] = 7
            System.arraycopy(buf, 24, reply, 8, 8)
            putU64(reply, 16, ClockSync.nanosToNtp(System.nanoTime() + offsetNs))
            putU64(reply, 24, ClockSync.nanosToNtp(System.nanoTime() + offsetNs))
            timing.send(DatagramPacket(reply, 32, p.address, p.port))
        }
    }.apply { isDaemon = true }.start()

    @Test fun refusesAFormatItDoesNotPlay() {
        val port = receiver.start(0, loopback)
        val aac = "v=0\r\nm=audio 0 RTP/AVP 96\r\na=rtpmap:96 mpeg4-generic/44100/2\r\n".toByteArray()
        Rtsp(port).use { assertEquals(415, it.request("ANNOUNCE", "rtsp://x/1", mapOf("Content-Type" to "application/sdp"), aac).code) }
    }

    @Test fun gainOfIsLinearInDbAndSilentAtTheBottom() {
        assertEquals(0f, RaopReceiver.gainOf(Float.NaN))
        assertEquals(0f, RaopReceiver.gainOf(-144f))
        assertEquals(0f, RaopReceiver.gainOf(-30f))
        assertEquals(1f, RaopReceiver.gainOf(0f))
        assertEquals(0.5f, RaopReceiver.gainOf(-6.0206f), 0.001f)
    }

    private fun item(tag: String, body: ByteArray): ByteArray {
        val h = ByteArray(8)
        System.arraycopy(tag.toByteArray(), 0, h, 0, 4)
        putU32(h, 4, body.size.toLong())
        return h + body
    }

    private class RecordingOutput : RaopReceiver.Output {
        val chunks = CopyOnWriteArrayList<Pair<ShortArray, Long>>()
        val writes = Counter()
        val stopped = CountDownLatch(1)
        override fun start(sampleRate: Int, channels: Int) { assertEquals(44100, sampleRate); assertEquals(2, channels) }
        override fun write(pcm: ShortArray, frames: Int, presentAtNanos: Long) {
            assertEquals(pcm.size, frames * 2)
            chunks += pcm.copyOf() to presentAtNanos
            writes.inc()
        }
        override fun flush() {}
        override fun stop() = stopped.countDown()
    }

    private class Counter {
        private var n = 0
        private val lock = Object()
        fun inc() = synchronized(lock) { n++; lock.notifyAll() }
        fun await(target: Int, ms: Long): Boolean = synchronized(lock) {
            val end = System.currentTimeMillis() + ms
            while (n < target) { val left = end - System.currentTimeMillis(); if (left <= 0) return false; lock.wait(left) }
            true
        }
    }

    private class Response(val code: Int, val headers: Map<String, String>, val body: String)

    /** A minimal RTSP client: one request at a time. */
    private class Rtsp(port: Int) : AutoCloseable {
        // A receiver that accepts but never answers fails the test instead of hanging it.
        private val s = Socket(InetAddress.getByName("127.0.0.1"), port).apply { soTimeout = 5000 }
        private val input = BufferedInputStream(s.getInputStream())
        private var cseq = 0

        fun request(method: String, uri: String, headers: Map<String, String> = emptyMap(), body: ByteArray = ByteArray(0)): Response {
            val sb = StringBuilder("$method $uri RTSP/1.0\r\nCSeq: ${++cseq}\r\n")
            headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
            if (body.isNotEmpty()) sb.append("Content-Length: ${body.size}\r\n")
            sb.append("\r\n")
            s.getOutputStream().write(sb.toString().toByteArray() + body)
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) { val b = input.read(); check(b >= 0) { "closed" }; head.append(b.toChar()) }
            val lines = head.trim().split("\r\n")
            val h = lines.drop(1).associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
            assertEquals(cseq.toString(), h["CSeq"])
            val len = h["Content-Length"]?.toInt() ?: 0
            val b = ByteArray(len).also { var o = 0; while (o < len) o += input.read(it, o, len - o) }
            return Response(lines[0].split(' ')[1].toInt(), h, String(b))
        }

        /** Writes [text] as it is, for requests [request] wouldn't send. */
        fun raw(text: String) = s.getOutputStream().write(text.toByteArray())

        /** The receiver closed the connection: end of stream or a reset within 5 s. Silence isn't closure. */
        fun closedSoon(): Boolean {
            s.soTimeout = 5000
            return try {
                input.read() < 0
            } catch (_: SocketTimeoutException) {
                false
            } catch (e: SocketException) {
                // Only the peer's reset counts; our own socket closing, or any other error, fails the test.
                if (s.isClosed || e.message?.contains("reset", ignoreCase = true) != true) throw e
                true
            }
        }

        override fun close() = s.close()
    }

    private companion object {
        fun putU32(b: ByteArray, o: Int, v: Long) { for (i in 0 until 4) b[o + i] = (v ushr (24 - 8 * i)).toByte() }
        fun putU64(b: ByteArray, o: Int, v: Long) { for (i in 0 until 8) b[o + i] = (v ushr (56 - 8 * i)).toByte() }
    }
}
