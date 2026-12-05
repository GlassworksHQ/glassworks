package dev.glassworks.raop

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * An AirPlay 1 (RAOP) audio receiver. iPhones, iPads, Macs and other AirPlay senders find it under
 * [serviceName] (with [txtRecord]) and play to it; it decrypts and decodes their Apple Lossless or PCM audio
 * and hands it to [output] with the time each packet should be heard, so several receivers stay in step.
 *
 * Advertising is the app's job: register `_raop._tcp` with [serviceName], the port [start] returns and
 * [txtRecord] (on Android, `NsdManager`).
 *
 * One sender plays at a time. A new sender takes over from the one playing, as AirPlay speakers do.
 *
 * @param name what the AirPlay menu shows.
 * @param hardwareId 6 bytes that identify this receiver, the same on every start. Senders expect a MAC
 *   address here; any stable random bytes work, and they keep the real MAC private.
 */
public class RaopReceiver(
    private val name: String,
    private val hardwareId: ByteArray,
    output: Output,
    private val listener: Listener = object : Listener {},
    private val nowNanos: () -> Long = System::nanoTime,
) {
    init {
        require(hardwareId.size == 6) { "hardwareId must be 6 bytes" }
        require(name.isNotBlank()) { "name must not be blank" }
    }

    /** Where the decoded audio goes. Called from the receiver's own threads, one at a time. */
    public interface Output {
        /** A sender started (or changed format). Interleaved signed 16-bit PCM follows at this rate and channel count. */
        public fun start(sampleRate: Int, channels: Int)

        /**
         * [frames] frames of interleaved PCM, to be heard at [presentAtNanos] on [System.nanoTime]'s clock.
         * Packets can arrive out of order (a resent one fills a gap late); order them by that time.
         */
        public fun write(pcm: ShortArray, frames: Int, presentAtNanos: Long)

        /** Drop everything queued: the sender skipped, paused or seeked. Audio with new times follows. */
        public fun flush()

        /** The sender stopped. */
        public fun stop()
    }

    /** What senders report. Every callback is optional and runs on a receiver thread. */
    public interface Listener {
        /** A sender started playing; [sender] is its address. */
        public fun onSessionStarted(sender: String) {}
        /** The sender stopped (TEARDOWN), went away, or another sender took over. */
        public fun onSessionEnded() {}
        /** AirPlay volume in dB: -30 (quietest) to 0, or -144 for mute. [gainOf] turns it into a gain. */
        public fun onVolume(db: Float) {}
        /** The track the sender is playing now. */
        public fun onMetadata(metadata: Metadata) {}
        /** The cover image (JPEG or PNG bytes), or null when the track has none. */
        public fun onArtwork(image: ByteArray?, mimeType: String?) {}
        /** Where the track is, and how long it is, in milliseconds. */
        public fun onProgress(positionMs: Long, durationMs: Long) {}
    }

    /**
     * The track the sender is playing, from its DMAP metadata. Each field is null when the sender didn't send it.
     *
     * @property title The track's title.
     * @property artist The track's artist.
     * @property album The track's album.
     */
    public data class Metadata(public val title: String?, public val artist: String?, public val album: String?)

    /** The `_raop._tcp` instance name senders expect: the hardware id in hex, `@`, then the name. */
    public val serviceName: String get() = hardwareId.joinToString("") { "%02X".format(it.toInt() and 0xFF) } + "@" + name

    /** The `_raop._tcp` TXT record: AirPlay 1, Apple Lossless or PCM, RSA-encrypted or clear, UDP, with metadata. */
    public val txtRecord: Map<String, String> = linkedMapOf(
        "txtvers" to "1", "ch" to "2", "cn" to "0,1", "et" to "0,1", "ek" to "1", "sv" to "false",
        "da" to "true", "sr" to "44100", "ss" to "16", "pw" to "false", "vn" to "65537", "tp" to "UDP",
        "md" to "0,1,2", "vs" to "105.1", "am" to "Glassworks", "sf" to "0x4",
    )

    /** [Output] calls come from the RTSP and audio threads; this keeps them one at a time, as promised. */
    private val output: Output = Serialized(output)

    private class Serialized(private val o: Output) : Output {
        @Synchronized override fun start(sampleRate: Int, channels: Int) = o.start(sampleRate, channels)
        @Synchronized override fun write(pcm: ShortArray, frames: Int, presentAtNanos: Long) = o.write(pcm, frames, presentAtNanos)
        @Synchronized override fun flush() = o.flush()
        @Synchronized override fun stop() = o.stop()
    }

    @Volatile private var server: ServerSocket? = null
    private val lock = Any()
    private var session: Session? = null // guarded by lock
    private val connections = HashSet<Socket>() // guarded by lock: open RTSP connections, closed by stop()
    private var timer: ScheduledExecutorService? = null

    /** Listens for senders on [port] (0 for any free port) and returns the port. */
    public fun start(port: Int = 0, bind: InetAddress? = null): Int {
        check(server == null) { "already started" }
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(bind, port))
        server = s
        timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "raop-timing").apply { isDaemon = true } }
        Thread({ acceptLoop(s) }, "raop-accept").apply { isDaemon = true }.start()
        return s.localPort
    }

    /** Stops listening, ends any session and closes every RTSP connection. */
    public fun stop() {
        server?.close()
        server = null
        val (ending, open) = synchronized(lock) {
            (session.also { session = null }) to connections.toList().also { connections.clear() }
        }
        ending?.end()
        for (c in open) try { c.close() } catch (_: IOException) {}
        timer?.shutdownNow()
        timer = null
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try { s.accept() } catch (_: IOException) { return }
            // A sender needs one connection; a few more cover a takeover. Beyond that, refuse: each is a thread.
            val full = synchronized(lock) { (connections.size >= MAX_CONNECTIONS).also { if (!it) connections += c } }
            if (full) { try { c.close() } catch (_: IOException) {}; continue }
            Thread({ serve(c) }, "raop-rtsp").apply { isDaemon = true }.start()
        }
    }

    private fun serve(socket: Socket) {
        socket.tcpNoDelay = true
        // A connection that hasn't started a session gets IDLE_MS between requests; a sender's stays open while it plays.
        socket.soTimeout = IDLE_MS
        val conn = Connection(socket)
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val out = BufferedOutputStream(socket.getOutputStream())
            while (!socket.isClosed) {
                val req = Rtsp.read(input) ?: break
                val resp = RtspResponse()
                val close = handle(conn, req, resp)
                Rtsp.write(out, req.cseq, resp)
                if (close) break
            }
        } catch (_: IOException) {
        } finally {
            val ending = synchronized(lock) { connections -= socket; takeSession(conn) }
            ending?.end()
            try { socket.close() } catch (_: IOException) {}
        }
    }

    /** Handles one request; returns true to close the connection. */
    private fun handle(conn: Connection, req: RtspRequest, resp: RtspResponse): Boolean {
        req.header("Apple-Challenge")?.let { ch ->
            val local = conn.socket.localAddress.address
            RaopCrypto.challengeResponse(ch, local, hardwareId)?.let { resp["Apple-Response"] = it }
        }
        when (req.method) {
            "OPTIONS" -> resp["Public"] = "ANNOUNCE, SETUP, RECORD, PAUSE, FLUSH, TEARDOWN, OPTIONS, GET_PARAMETER, SET_PARAMETER"
            "ANNOUNCE" -> {
                val sdp = SdpAudio.parse(req.bodyText)
                if (sdp == null) { resp.code = 415; resp.reason = "Unsupported Media Type"; return false }
                val old: Session?
                val s = Session(conn, sdp)
                synchronized(lock) { old = session; session = s }
                if (old != null && old.conn !== conn) old.preempt() else old?.end()
                conn.socket.soTimeout = 0
            }
            "SETUP" -> {
                val s = sessionOf(conn) ?: return reject(resp)
                val transport = req.header("Transport") ?: return reject(resp, 400, "Bad Request")
                val cport = Regex("control_port=(\\d+)").find(transport)?.groupValues?.get(1)?.toInt()
                val tport = Regex("timing_port=(\\d+)").find(transport)?.groupValues?.get(1)?.toInt()
                if (cport == null || tport == null) return reject(resp, 400, "Bad Request")
                val ports = s.setup(conn.socket.inetAddress, cport, tport)
                resp["Transport"] = "RTP/AVP/UDP;unicast;interleaved=0-1;mode=record;" +
                    "control_port=${ports[1]};timing_port=${ports[2]};server_port=${ports[0]}"
                resp["Session"] = "1"
                resp["Audio-Jack-Status"] = "connected; type=analog"
            }
            "RECORD" -> {
                val s = sessionOf(conn) ?: return reject(resp)
                s.record(conn.socket.inetAddress.hostAddress ?: "")
                resp["Audio-Latency"] = "11025"
            }
            "FLUSH" -> { sessionOf(conn)?.flush() ?: return reject(resp) }
            "SET_PARAMETER" -> { sessionOf(conn)?.setParameter(req) ?: return reject(resp) }
            "GET_PARAMETER" -> {
                val s = sessionOf(conn) ?: return reject(resp)
                if (req.bodyText.contains("volume")) {
                    resp["Content-Type"] = "text/parameters"
                    resp.body = "volume: %.6f\r\n".format(java.util.Locale.ROOT, s.volumeDb).toByteArray()
                }
            }
            "TEARDOWN" -> {
                takeSession(conn)?.end()
                resp["Connection"] = "close"
                return true
            }
            "PAUSE" -> {}
            else -> { resp.code = 501; resp.reason = "Not Implemented" }
        }
        return false
    }

    private fun sessionOf(conn: Connection): Session? = synchronized(lock) { session?.takeIf { it.conn === conn } }

    /**
     * Removes [conn]'s session, if it's the current one, for the caller to [Session.end] outside the lock: ending it
     * calls the output and the listener, which may block or call back into the receiver.
     */
    private fun takeSession(conn: Connection): Session? = synchronized(lock) {
        session?.takeIf { it.conn === conn }?.also { session = null }
    }

    private fun reject(resp: RtspResponse, code: Int = 455, reason: String = "Method Not Valid in This State"): Boolean {
        resp.code = code; resp.reason = reason
        return false
    }

    private class Connection(val socket: Socket)

    /** One sender's stream: its keys and format, the three UDP sockets and the mapping to our clock. */
    private inner class Session(val conn: Connection, val sdp: SdpAudio) {
        private val decryptor = sdp.aesKey?.let { AudioDecryptor(it, sdp.aesIv!!) }
        private val decoder = sdp.alac?.let { AlacDecoder(it) }
        private val frameCapacity = (sdp.alac?.frameLength ?: 0) * sdp.channels // ALAC's decode buffer
        private val clock = ClockSync()
        private val decodeLock = Any()
        @Volatile var volumeDb = 0f; private set

        private var audio: DatagramSocket? = null
        private var control: DatagramSocket? = null
        private var timing: DatagramSocket? = null
        private var sender: InetAddress? = null
        private var senderControl = 0
        private var senderTiming = 0
        private val endOnce = java.util.concurrent.atomic.AtomicBoolean()
        private val ended get() = endOnce.get()
        @Volatile private var started = false
        private var timingTask: java.util.concurrent.ScheduledFuture<*>? = null

        // Audio state, guarded by `this`.
        private var syncRtp = 0L // the RTP time that plays at syncSenderNs
        private var syncSenderNs = 0L
        private var synced = false
        private var highestSeq = -1
        private val seen = IntArray(SEEN) { -1 }
        private val pending = ArrayList<Pair<Long, ShortArray>>() // decoded before the clock was known
        private var resendSeq = 0

        fun setup(addr: InetAddress, cport: Int, tport: Int): IntArray {
            if (audio == null) {
                sender = addr; senderControl = cport; senderTiming = tport
                audio = DatagramSocket(0); control = DatagramSocket(0); timing = DatagramSocket(0)
                thread("raop-audio") { receive(audio!!) { b, n -> onAudio(b, 0, n) } }
                thread("raop-control") { receive(control!!) { b, n -> onControl(b, n) } }
                thread("raop-timing-rx") { receive(timing!!) { b, n -> onTiming(b, n) } }
                // A burst at first, so the clock is known before the first packet is due; then every 3 s.
                timingTask = timer?.scheduleWithFixedDelay({ requestTiming() }, 0, 3000, TimeUnit.MILLISECONDS)
                repeat(3) { timer?.schedule({ requestTiming() }, 50L * (it + 1), TimeUnit.MILLISECONDS) }
            }
            return intArrayOf(audio!!.localPort, control!!.localPort, timing!!.localPort)
        }

        fun record(senderAddress: String) {
            if (started) return
            started = true
            output.start(sdp.sampleRate, sdp.channels)
            listener.onSessionStarted(senderAddress)
        }

        fun flush() {
            synchronized(this) { pending.clear(); highestSeq = -1; seen.fill(-1) }
            if (started) output.flush()
        }

        fun setParameter(req: RtspRequest) {
            when (req.contentType) {
                "text/parameters" -> for (line in req.bodyText.lineSequence()) {
                    val (k, v) = line.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } ?: continue
                    when (k) {
                        "volume" -> v.toFloatOrNull()?.let { volumeDb = it; listener.onVolume(it) }
                        "progress" -> {
                            val p = v.split('/').mapNotNull { it.trim().toLongOrNull() }
                            if (p.size == 3) {
                                val rate = sdp.sampleRate.toLong()
                                listener.onProgress(((p[1] - p[0]) and 0xFFFFFFFFL) * 1000 / rate, ((p[2] - p[0]) and 0xFFFFFFFFL) * 1000 / rate)
                            }
                        }
                    }
                }
                "application/x-dmap-tagged" -> listener.onMetadata(Dmap.parse(req.body))
                "image/jpeg", "image/png" -> listener.onArtwork(req.body.takeIf { it.isNotEmpty() }, req.contentType)
                "image/none" -> listener.onArtwork(null, null)
            }
        }

        /** Another sender took over: stop quietly, and drop this sender's connection. */
        fun preempt() {
            end()
            try { conn.socket.close() } catch (_: IOException) {}
        }

        /** Ends the session once, from whichever thread gets here first. Never called holding the receiver's lock. */
        fun end() {
            if (!endOnce.compareAndSet(false, true)) return
            timingTask?.cancel(false)
            audio?.close(); control?.close(); timing?.close()
            if (started) { output.stop(); listener.onSessionEnded() }
        }

        private fun thread(name: String, body: () -> Unit) = Thread(body, name).apply { isDaemon = true }.start()

        private fun receive(sock: DatagramSocket, handle: (ByteArray, Int) -> Unit) {
            // AirPlay's packets are about 1.4 kB (352 frames), but a sender may use longer frames: take any datagram.
            val buf = ByteArray(65536)
            val p = DatagramPacket(buf, buf.size)
            while (!ended) {
                p.length = buf.size
                try { sock.receive(p) } catch (_: SocketException) { return } catch (_: IOException) { continue }
                if (p.address != sender) continue // only the sender we're playing for
                try { handle(buf, p.length) } catch (_: AlacException) {} catch (_: RuntimeException) {}
            }
        }

        /** An RTP audio packet: 12-byte header (sequence number, RTP time), then the encrypted payload. */
        private fun onAudio(b: ByteArray, off: Int, n: Int) {
            if (n < off + 12 || (b[off + 1].toInt() and 0x7F) != 0x60) return
            val seq = u16(b, off + 2)
            val rtp = u32(b, off + 4)
            val payloadOff = off + 12
            val len = n - payloadOff
            synchronized(this) {
                if (seen[seq % SEEN] == seq) return // a duplicate (a resend we no longer needed)
                seen[seq % SEEN] = seq
                if (highestSeq >= 0) {
                    val gap = (seq - highestSeq - 1) and 0xFFFF
                    if (gap in 1 until MAX_RESEND) requestResend((highestSeq + 1) and 0xFFFF, gap)
                    if (((seq - highestSeq) and 0xFFFF) < 0x8000) highestSeq = seq
                } else highestSeq = seq
            }
            val payload = b.copyOfRange(payloadOff, payloadOff + len)
            // ALAC decodes to at most its frame length; L16 is as long as the packet, whole frames only.
            val pcm = ShortArray(if (sdp.codec == SdpAudio.Codec.PCM) len / 2 / sdp.channels * sdp.channels else frameCapacity)
            if (pcm.isEmpty()) return
            // Audio comes on the audio thread and resent audio on the control thread; the cipher and the
            // decoder keep state, so one packet at a time.
            val frames = synchronized(decodeLock) {
                decryptor?.decrypt(payload, 0, len)
                when (sdp.codec) {
                SdpAudio.Codec.ALAC -> decoder!!.decode(payload, 0, len, pcm)
                SdpAudio.Codec.PCM -> {
                    // L16 is big-endian.
                    val samples = pcm.size
                    for (i in 0 until samples) pcm[i] = ((payload[2 * i].toInt() shl 8) or (payload[2 * i + 1].toInt() and 0xFF)).toShort()
                    samples / sdp.channels
                }
                }
            }
            val out = if (frames * sdp.channels == pcm.size) pcm else pcm.copyOf(frames * sdp.channels)
            deliver(rtp, out)
        }

        private fun deliver(rtp: Long, pcm: ShortArray) {
            val at: Long
            synchronized(this) {
                if (!synced || !clock.ready) {
                    if (pending.size < MAX_PENDING) pending += rtp to pcm
                    return
                }
                at = presentAt(rtp)
            }
            if (started) output.write(pcm, pcm.size / sdp.channels, at)
        }

        /** When the frame at RTP time [rtp] should be heard, on our clock. */
        private fun presentAt(rtp: Long): Long {
            val frames = (rtp - syncRtp).toInt() // signed: RTP time wraps at 2^32
            return clock.toLocal(syncSenderNs + frames * 1_000_000_000L / sdp.sampleRate)
        }

        private fun flushPending() {
            val ready: List<Pair<Long, Long>>
            val chunks: List<ShortArray>
            synchronized(this) {
                if (!synced || !clock.ready || pending.isEmpty()) return
                ready = pending.map { it.first to presentAt(it.first) }
                chunks = pending.map { it.second }
                pending.clear()
            }
            if (started) for (i in chunks.indices) output.write(chunks[i], chunks[i].size / sdp.channels, ready[i].second)
        }

        /** Control channel: sync packets (0x54) and resent audio (0x56). */
        private fun onControl(b: ByteArray, n: Int) {
            if (n < 4) return
            when (b[1].toInt() and 0x7F) {
                0x54 -> if (n >= 20) {
                    synchronized(this) {
                        // Bytes 4-7: the RTP time that should be heard at the NTP time in bytes 8-15.
                        syncRtp = u32(b, 4)
                        syncSenderNs = ClockSync.ntpToNanos(u64(b, 8))
                        synced = true
                    }
                    flushPending()
                }
                0x56 -> if (n > 4 + 12) onAudio(b, 4, n)
            }
        }

        /** Timing channel: answers to our requests (0x53), and requests from the sender (0x52). */
        private fun onTiming(b: ByteArray, n: Int) {
            if (n < 32) return
            val now = nowNanos()
            when (b[1].toInt() and 0x7F) {
                0x53 -> {
                    val t1 = u64(b, 8) // our request time, echoed (our clock, in NTP form)
                    clock.add(ClockSync.ntpToNanos(t1), ClockSync.ntpToNanos(u64(b, 16)), ClockSync.ntpToNanos(u64(b, 24)), now)
                    flushPending()
                }
                0x52 -> {
                    val reply = ByteArray(32)
                    reply[0] = 0x80.toByte(); reply[1] = 0xD3.toByte(); reply[3] = 0x07
                    System.arraycopy(b, 24, reply, 8, 8)
                    putU64(reply, 16, ClockSync.nanosToNtp(now))
                    putU64(reply, 24, ClockSync.nanosToNtp(nowNanos()))
                    send(timing, reply, senderTiming)
                }
            }
        }

        private fun requestTiming() {
            if (ended || audio == null) return
            val req = ByteArray(32)
            req[0] = 0x80.toByte(); req[1] = 0xD2.toByte(); req[3] = 0x07
            putU64(req, 24, ClockSync.nanosToNtp(nowNanos()))
            send(timing, req, senderTiming)
        }

        private fun requestResend(first: Int, count: Int) {
            val p = ByteArray(8)
            p[0] = 0x80.toByte(); p[1] = 0xD5.toByte()
            val s = resendSeq++ and 0xFFFF
            p[2] = (s ushr 8).toByte(); p[3] = s.toByte()
            p[4] = (first ushr 8).toByte(); p[5] = first.toByte()
            p[6] = (count ushr 8).toByte(); p[7] = count.toByte()
            send(control, p, senderControl)
        }

        private fun send(sock: DatagramSocket?, data: ByteArray, port: Int) {
            val to = sender ?: return
            try { sock?.send(DatagramPacket(data, data.size, to, port)) } catch (_: IOException) {}
        }
    }

    /** Helpers for what the receiver reports. */
    public companion object {
        /** Open RTSP connections at most: the sender playing, one taking over, and a few that only ask OPTIONS. */
        private const val MAX_CONNECTIONS = 8
        /** How long a connection without a session may wait between requests. */
        private const val IDLE_MS = 10_000

        private const val SEEN = 1024
        private const val MAX_RESEND = 256
        /** About 3 seconds of 352-frame packets: what arrives before the clock is known. */
        private const val MAX_PENDING = 400

        /**
         * A gain from 0 to 1 for an AirPlay volume: -144 (or anything at -30 and below) is silent, and the
         * range above is linear in dB, as AirPort speakers do it.
         */
        public fun gainOf(db: Float): Float = if (db <= -30f) 0f else Math.pow(10.0, db.coerceAtMost(0f) / 20.0).toFloat()

        private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
        private fun u32(b: ByteArray, o: Int) = (u16(b, o).toLong() shl 16) or u16(b, o + 2).toLong()
        private fun u64(b: ByteArray, o: Int) = (u32(b, o) shl 32) or u32(b, o + 4)
        private fun putU64(b: ByteArray, o: Int, v: Long) { for (i in 0 until 8) b[o + i] = (v ushr (56 - 8 * i)).toByte() }
    }
}
