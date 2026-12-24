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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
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
    private val output: Output,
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

    /**
     * What senders report. Every callback is optional. They run on the receiver's event thread, one at a time and
     * in order, with none of the receiver's locks held, so a callback may call [stop].
     */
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
        /**
         * The sender named its remote control ([DacpRemote]): how to pause or skip it. Comes after [onSessionStarted],
         * from a sender that sends `DACP-ID` and `Active-Remote` on its ANNOUNCE; the session's end drops it.
         */
        public fun onRemote(remote: DacpRemote) {}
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

    /**
     * Orders every [Output] call (they come from the RTSP, audio and control threads) and decides which session
     * may make them: only [outputOwner], from its RECORD until it ends. Never held while a [Listener] runs.
     */
    private val outputLock = Any()
    private var outputOwner: Session? = null // guarded by outputLock

    // Lock order: outputLock, then lock, then a run's queue of updates; never the other way round.
    private val lock = Any()
    private var run: Run? = null // guarded by lock: the run that's listening, null once stopped
    private var session: Session? = null // guarded by lock
    private val connections = HashSet<Socket>() // guarded by lock: open RTSP connections, closed by stop()

    /**
     * AirPlay 2 groundwork, off by default and not advertised: when true, the RTSP server also takes HTTP/1.1 request
     * lines and answers `POST /pair-pin-start`, `POST /pair-setup` (HomeKit transient pairing) and `GET /info`, and
     * encrypts a connection once its pairing completes. Tests turn it on; nothing else does yet.
     */
    @Volatile internal var airPlay2Groundwork: Boolean = false

    /**
     * One [start] to [stop]: its server socket and threads. [stop] closes only the run it took, so a [start] that
     * comes in while an old stop still waits on the output keeps its own server, timer and event thread.
     */
    private inner class Run(val server: ServerSocket) {
        val timer: ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "raop-timing").apply { isDaemon = true } }
        val events: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "raop-events").apply { isDaemon = true } }

        /**
         * Updates a newer one replaces (volume, track, artwork, progress), queued for the listener and not yet run:
         * one of each kind at most, so a slow listener can't pile up cover images. Guarded by itself. Cleared by
         * every other event, so an update never moves ahead of a session's start or end.
         */
        private val latest = HashMap<String, Pending>()

        private inner class Pending(var event: Listener.() -> Unit)

        /** Hands [event] to the listener on the event thread, after every event before it. Dropped once stopped. */
        fun emit(event: Listener.() -> Unit) = synchronized(latest) {
            latest.clear()
            submit { listener.event() }
        }

        /** As [emit], but replaces a [kind] update that's still queued instead of queueing another. */
        fun emitLatest(kind: String, event: Listener.() -> Unit) = synchronized(latest) {
            latest[kind]?.let { it.event = event; return@synchronized }
            val p = Pending(event).also { latest[kind] = it }
            submit {
                val e = synchronized(latest) { if (latest[kind] === p) latest.remove(kind); p.event }
                listener.e()
            }
        }

        private fun submit(task: () -> Unit) {
            try { events.execute(task) } catch (_: RejectedExecutionException) {}
        }
    }

    /** Listens for senders on [port] (0 for any free port) and returns the port. */
    public fun start(port: Int = 0, bind: InetAddress? = null): Int {
        val r = synchronized(lock) {
            check(run == null) { "already started" }
            val s = ServerSocket()
            try {
                s.reuseAddress = true
                s.bind(InetSocketAddress(bind, port))
            } catch (t: Throwable) {
                try { s.close() } catch (_: IOException) {}
                throw t
            }
            Run(s).also { run = it }
        }
        Thread({ acceptLoop(r) }, "raop-accept").apply { isDaemon = true }.start()
        return r.server.localPort
    }

    /** Stops listening, ends any session and closes every RTSP connection. */
    public fun stop() {
        val (r, ending, open) = synchronized(lock) {
            Triple(run.also { run = null }, session.also { session = null }, connections.toList().also { connections.clear() })
        }
        try {
            try { r?.server?.close() } catch (_: IOException) {}
            ending?.end()
        } finally {
            for (c in open) try { c.close() } catch (_: IOException) {}
            r?.timer?.shutdownNow()
            r?.events?.shutdown() // what's queued (the session's end) still reaches the listener
        }
    }

    private fun acceptLoop(r: Run) {
        while (!r.server.isClosed) {
            val c = try { r.server.accept() } catch (_: IOException) { return }
            // A sender needs one connection; a few more cover a takeover. Beyond that, refuse: each is a thread.
            // Only while this run still listens: stop() may have taken its snapshot since accept() returned.
            val refused = synchronized(lock) {
                (run !== r || connections.size >= MAX_CONNECTIONS).also { if (!it) connections += c }
            }
            if (refused) { try { c.close() } catch (_: IOException) {}; continue }
            Thread({ serve(c, r) }, "raop-rtsp").apply { isDaemon = true }.start()
        }
    }

    private fun serve(socket: Socket, run: Run) {
        socket.tcpNoDelay = true
        // A connection that hasn't started a session gets IDLE_MS between requests; a sender's stays open while it plays.
        socket.soTimeout = IDLE_MS
        val conn = Connection(socket, run)
        try {
            var input: java.io.InputStream = BufferedInputStream(socket.getInputStream())
            var out: java.io.OutputStream = BufferedOutputStream(socket.getOutputStream())
            while (!socket.isClosed) {
                val req = Rtsp.read(input, allowHttp = airPlay2Groundwork) ?: break
                val resp = RtspResponse()
                val close = handle(conn, req, resp)
                Rtsp.write(out, req.cseq, resp, req.protocol)
                if (close) break
                // A pairing finished with that response, which went out in the clear: everything after it is encrypted.
                conn.pairing?.keys?.takeIf { !conn.encrypted }?.let { keys ->
                    conn.encrypted = true
                    conn.pairing = null
                    input = BufferedInputStream(HapInputStream(input, keys.decryptKey))
                    out = HapOutputStream(out, keys.encryptKey)
                }
            }
        } catch (_: IOException) {
        } finally {
            val ending = synchronized(lock) { connections -= socket; takeSession(conn) }
            try { ending?.end() } finally { try { socket.close() } catch (_: IOException) {} }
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
                val s = Session(conn, sdp)
                s.remote = DacpRemote.of(req.header("DACP-ID"), req.header("Active-Remote"), conn.socket.inetAddress)
                // A connection stop() already closed doesn't start a session.
                val old = synchronized(lock) {
                    if (conn.socket !in connections) return true
                    session.also { session = s }
                }
                if (old != null && old.conn !== conn) old.preempt() else old?.end()
                conn.socket.soTimeout = 0
            }
            "SETUP" -> {
                val s = sessionOf(conn) ?: return reject(resp)
                val transport = req.header("Transport") ?: return reject(resp, 400, "Bad Request")
                fun port(k: String) = Regex("$k=(\\d+)").find(transport)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..65535 }
                val cport = port("control_port") ?: return reject(resp, 400, "Bad Request")
                val tport = port("timing_port") ?: return reject(resp, 400, "Bad Request")
                val ports = s.setup(conn.socket.inetAddress, cport, tport) ?: return reject(resp)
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
            // AirPlay 1 senders pause with FLUSH; a PAUSE drops what's queued the same way, and the audio stops coming.
            "FLUSH", "PAUSE" -> {
                // The sender's RTP-Info names the first RTP time after it: audio from before that is stale.
                val from = req.header("RTP-Info")?.let { Regex("rtptime=(\\d+)").find(it)?.groupValues?.get(1)?.toLongOrNull() }
                sessionOf(conn)?.flush(from?.takeIf { it <= 0xFFFFFFFFL }) ?: return reject(resp)
            }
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
            "POST", "GET" -> if (airPlay2Groundwork) airPlay2(conn, req, resp) else { resp.code = 501; resp.reason = "Not Implemented" }
            else -> { resp.code = 501; resp.reason = "Not Implemented" }
        }
        return false
    }

    /** The AirPlay 2 requests the groundwork answers: transient pairing and `/info`. */
    private fun airPlay2(conn: Connection, req: RtspRequest, resp: RtspResponse) {
        when ("${req.method} ${req.uri.substringBefore('?')}") {
            // Asks a receiver to show a PIN. A transient pairing's PIN is fixed, so there's nothing to show.
            "POST /pair-pin-start" -> {}
            "POST /pair-setup" -> {
                if (conn.encrypted) { reject(resp); return }
                if (req.body.size > MAX_PAIRING_BODY) { reject(resp, 400, "Bad Request"); return }
                val pairing = conn.pairing ?: TransientPairing().also { conn.pairing = it }
                resp.body = try { pairing.handle(req.body) } catch (_: IOException) { reject(resp, 400, "Bad Request"); return }
                resp["Content-Type"] = "application/octet-stream"
            }
            "GET /info" -> {
                resp.body = BinaryPlist.encode(info())
                resp["Content-Type"] = "application/x-apple-binary-plist"
            }
            else -> { resp.code = 404; resp.reason = "Not Found" }
        }
    }

    /** What `GET /info` answers so far: who this receiver is. No feature bits until AirPlay 2 is advertised. */
    private fun info(): Map<String, Any> = linkedMapOf(
        "name" to name,
        "deviceID" to hardwareId.joinToString(":") { "%02X".format(it.toInt() and 0xFF) },
        "model" to "Glassworks",
        "manufacturer" to "Glassworks",
        "protocolVersion" to "1.1",
    )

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

    private class Connection(val socket: Socket, val run: Run) {
        /** The connection's transient pairing, from its first `/pair-setup` until it completes. RTSP thread only. */
        var pairing: TransientPairing? = null
        /** True once the connection is encrypted. RTSP thread only. */
        var encrypted = false
    }

    /** One sender's stream: its keys and format, the three UDP sockets and the mapping to our clock. */
    private inner class Session(val conn: Connection, val sdp: SdpAudio) {
        private val decryptor = sdp.aesKey?.let { AudioDecryptor(it, sdp.aesIv!!) }
        private val decoder = sdp.alac?.let { AlacDecoder(it) }
        private val frameCapacity = (sdp.alac?.frameLength ?: 0) * sdp.channels // ALAC's decode buffer
        private val clock = ClockSync()
        private val decodeLock = Any()
        @Volatile var volumeDb = 0f; private set
        /** The sender's remote control, from its ANNOUNCE's headers, or null when it named none. */
        @Volatile var remote: DacpRemote? = null

        private var audio: DatagramSocket? = null
        private var control: DatagramSocket? = null
        private var timing: DatagramSocket? = null
        private var sender: InetAddress? = null
        private var senderControl = 0
        private var senderTiming = 0
        private val endOnce = java.util.concurrent.atomic.AtomicBoolean()
        private val ended get() = endOnce.get()
        /** Guards the UDP sockets and timing task, so SETUP and end() agree on who closes them. */
        private val socketLock = Any()
        /**
         * Bumped by FLUSH, under `this` and outputLock together; a packet takes it under `this` as it's accepted.
         * Audio accepted before a FLUSH is never written after it.
         */
        @Volatile private var generation = 0
        /** Timing requests we sent and haven't had an answer to: their NTP form, and our time then. Guarded by itself. */
        private val sentTimings = LinkedHashMap<Long, Long>()
        @Volatile private var started = false
        private var timingTask: java.util.concurrent.ScheduledFuture<*>? = null

        // Audio state, guarded by `this`.
        private var syncRtp = 0L // the RTP time that plays at syncSenderNs
        private var syncSenderNs = 0L
        private var synced = false
        private var highestSeq = -1
        private val seen = IntArray(SEEN) { -1 }
        /** Decoded before the clock was known: RTP time, PCM, generation. At most [MAX_PENDING_SECONDS] of it. */
        private val pending = ArrayDeque<Triple<Long, ShortArray, Int>>()
        private var pendingFrames = 0
        private var resendSeq = 0
        /** The RTP time the last FLUSH resumes at: audio before it is dropped, for a while after. Null without one. */
        private var flushedBefore: Long? = null

        /** Opens the session's UDP ports, once; their numbers (audio, control, timing), or null if it has ended. */
        fun setup(addr: InetAddress, cport: Int, tport: Int): IntArray? = synchronized(socketLock) {
            if (ended) return null // end() ran first: it closes nothing opened after it, so open nothing
            if (audio == null) {
                sender = addr; senderControl = cport; senderTiming = tport
                val a = DatagramSocket(0)
                val c = try { DatagramSocket(0) } catch (e: IOException) { a.close(); throw e }
                val t = try { DatagramSocket(0) } catch (e: IOException) { a.close(); c.close(); throw e }
                audio = a; control = c; timing = t
                thread("raop-audio") { receive(a) { b, n -> onAudio(b, 0, n) } }
                thread("raop-control") { receive(c) { b, n -> onControl(b, n) } }
                thread("raop-timing-rx") { receive(t) { b, n -> onTiming(b, n) } }
                // A burst at first, so the clock is known before the first packet is due; then every 3 s.
                try {
                    timingTask = conn.run.timer.scheduleWithFixedDelay({ requestTiming() }, 0, 3000, TimeUnit.MILLISECONDS)
                    repeat(3) { conn.run.timer.schedule({ requestTiming() }, 50L * (it + 1), TimeUnit.MILLISECONDS) }
                } catch (_: RejectedExecutionException) {} // the receiver is stopping
            }
            intArrayOf(audio!!.localPort, control!!.localPort, timing!!.localPort)
        }

        fun record(senderAddress: String) {
            // The output knows the format before any audio reaches it: writes wait for ownership, taken here.
            val now = synchronized(outputLock) {
                // A sender that took over since this RECORD began keeps the output: this session is done.
                if (ended || started || synchronized(lock) { session !== this }) return@synchronized false
                // A sender whose end hasn't run yet still holds the output: retire it first, so its audio is
                // dropped and the listener hears it end before this one starts. Its own end() then finds nothing.
                outputOwner?.let {
                    outputOwner = null
                    emit { onSessionEnded() }
                    output.stop()
                }
                output.start(sdp.sampleRate, sdp.channels)
                outputOwner = this
                started = true
                emit { onSessionStarted(senderAddress) } // in the lock: in order with the end of the session before
                remote?.let { r -> emit { onRemote(r) } }
                true
            }
            if (now) flushPending()
        }

        /** Drops what's queued; audio from before RTP time [from], when the sender names it, is dropped as it comes. */
        fun flush(from: Long?) {
            // `this` then outputLock (the only place both are held, always in that order): no packet is accepted
            // between the new generation and the output's flush.
            synchronized(this) {
                pending.clear(); pendingFrames = 0; highestSeq = -1; seen.fill(-1)
                flushedBefore = from
                synchronized(outputLock) {
                    generation++
                    if (outputOwner === this) output.flush()
                }
            }
        }

        fun setParameter(req: RtspRequest) {
            when (req.contentType) {
                "text/parameters" -> for (line in req.bodyText.lineSequence()) {
                    val (k, v) = line.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } ?: continue
                    when (k) {
                        "volume" -> v.toFloatOrNull()?.takeIf { it.isFinite() }?.let { volumeDb = it; emitLatest("volume") { onVolume(it) } }
                        "progress" -> {
                            val p = v.split('/').mapNotNull { it.trim().toLongOrNull() }
                            if (p.size == 3) {
                                val rate = sdp.sampleRate.toLong()
                                val pos = ((p[1] - p[0]) and 0xFFFFFFFFL) * 1000 / rate
                                val dur = ((p[2] - p[0]) and 0xFFFFFFFFL) * 1000 / rate
                                emitLatest("progress") { onProgress(pos, dur) }
                            }
                        }
                    }
                }
                "application/x-dmap-tagged" -> Dmap.parse(req.body).let { m -> emitLatest("metadata") { onMetadata(m) } }
                "image/jpeg", "image/png" -> {
                    val image = req.body.takeIf { it.isNotEmpty() }; val type = req.contentType
                    emitLatest("artwork") { onArtwork(image, type) }
                }
                "image/none" -> emitLatest("artwork") { onArtwork(null, null) }
            }
        }

        /** Another sender took over: stop quietly, and drop this sender's connection. */
        fun preempt() {
            try { end() } finally { try { conn.socket.close() } catch (_: IOException) {} }
        }

        /**
         * Ends the session once, from whichever thread gets here first. Never called holding the receiver's lock.
         * The output stops only if this session still holds it: a sender that took over since keeps playing.
         */
        fun end() {
            if (!endOnce.compareAndSet(false, true)) return
            synchronized(socketLock) {
                timingTask?.cancel(false)
                audio?.close(); control?.close(); timing?.close()
            }
            synchronized(outputLock) {
                if (outputOwner !== this) return
                outputOwner = null
                emit { onSessionEnded() }
                output.stop()
            }
        }

        private fun emit(event: Listener.() -> Unit) = conn.run.emit(event)
        /** A track update, only while this is still the receiver's session: a replaced sender's go nowhere. */
        private fun emitLatest(kind: String, event: Listener.() -> Unit) = synchronized(lock) {
            if (session === this) conn.run.emitLatest(kind, event)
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
            if (n < off + 12 || (b[off + 1].toInt() and 0x7F) != sdp.payloadType) return
            val seq = u16(b, off + 2)
            val rtp = u32(b, off + 4)
            val payloadOff = off + 12
            val len = n - payloadOff
            // Accepted with the generation of the moment, under the lock FLUSH bumps it in: a FLUSH from here
            // on makes this packet stale.
            val gen = synchronized(this) {
                flushedBefore?.let { from ->
                    val d = (rtp - from).toInt() // signed: RTP time wraps at 2^32
                    if (d < 0) return // sent before the FLUSH, arrived after it
                    // Well past it, the boundary goes, before RTP time can wrap round to look early again.
                    if (d > sdp.sampleRate * FLUSH_GUARD_SECONDS) flushedBefore = null
                }
                if (seen[seq % SEEN] == seq) return // a duplicate (a resend we no longer needed)
                seen[seq % SEEN] = seq
                if (highestSeq >= 0) {
                    val gap = (seq - highestSeq - 1) and 0xFFFF
                    if (gap in 1 until MAX_RESEND) requestResend((highestSeq + 1) and 0xFFFF, gap)
                    if (((seq - highestSeq) and 0xFFFF) < 0x8000) highestSeq = seq
                } else highestSeq = seq
                generation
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
            deliver(rtp, out, gen)
        }

        private fun deliver(rtp: Long, pcm: ShortArray, gen: Int) {
            val at: Long
            synchronized(this) {
                if (!synced || !clock.ready || !started) {
                    // Keep the newest few seconds: the oldest would be late by the time the clock is known.
                    val frames = pcm.size / sdp.channels
                    if (frames > sdp.sampleRate * MAX_PENDING_SECONDS) return
                    while (pendingFrames + frames > sdp.sampleRate * MAX_PENDING_SECONDS) {
                        pendingFrames -= pending.removeFirst().second.size / sdp.channels
                    }
                    pending.addLast(Triple(rtp, pcm, gen))
                    pendingFrames += frames
                    return
                }
                at = presentAt(rtp)
            }
            write(pcm, at, gen)
        }

        /** Writes to the output if this session holds it and no FLUSH came after the audio arrived. */
        private fun write(pcm: ShortArray, at: Long, gen: Int) = synchronized(outputLock) {
            if (outputOwner === this && gen == generation) output.write(pcm, pcm.size / sdp.channels, at)
        }

        /** When the frame at RTP time [rtp] should be heard, on our clock, with the clock offset [offsetNs]. */
        private fun presentAt(rtp: Long, offsetNs: Long = clock.offsetNs): Long {
            val frames = (rtp - syncRtp).toInt() // signed: RTP time wraps at 2^32
            return syncSenderNs + frames * 1_000_000_000L / sdp.sampleRate - offsetNs
        }

        private fun flushPending() {
            val ready: List<Triple<ShortArray, Long, Int>>
            synchronized(this) {
                if (!synced || !clock.ready || !started || pending.isEmpty()) return
                // One offset for the whole drain: the timing thread may move it meanwhile, and times mustn't step back.
                val offset = clock.offsetNs
                ready = pending.map { (rtp, pcm, gen) -> Triple(pcm, presentAt(rtp, offset), gen) }
                pending.clear(); pendingFrames = 0
            }
            for ((pcm, at, gen) in ready) write(pcm, at, gen)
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
                    // Our request time, echoed: only an answer to a request still open counts, once, and we
                    // use the time we kept rather than decode the echo.
                    val t1 = synchronized(sentTimings) { sentTimings.remove(u64(b, 8)) } ?: return
                    clock.add(t1, ClockSync.ntpToNanos(u64(b, 16)), ClockSync.ntpToNanos(u64(b, 24)), now)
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
            val t1 = nowNanos()
            val ntp = ClockSync.nanosToNtp(t1)
            synchronized(sentTimings) {
                sentTimings[ntp] = t1
                if (sentTimings.size > MAX_OPEN_TIMINGS) sentTimings.remove(sentTimings.keys.first())
            }
            putU64(req, 24, ntp)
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
        /** The longest `/pair-setup` body taken: M3, the largest, is about 460 bytes. */
        private const val MAX_PAIRING_BODY = 4096

        private const val SEEN = 1024
        private const val MAX_RESEND = 256
        /** Seconds of audio kept from before the clock is known (or RECORD). */
        private const val MAX_PENDING_SECONDS = 3
        /** Timing requests awaiting an answer: the start burst and a couple of slow ones. */
        private const val MAX_OPEN_TIMINGS = 8
        /** Seconds past a FLUSH's RTP time after which audio from before it can no longer arrive. */
        private const val FLUSH_GUARD_SECONDS = 10

        /**
         * A gain from 0 to 1 for an AirPlay volume: -144 (or anything at -30 and below) is silent, and the
         * range above is linear in dB, as AirPort speakers do it. NaN is silent too.
         */
        public fun gainOf(db: Float): Float = if (db.isNaN() || db <= -30f) 0f else Math.pow(10.0, db.coerceAtMost(0f) / 20.0).toFloat()

        private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
        private fun u32(b: ByteArray, o: Int) = (u16(b, o).toLong() shl 16) or u16(b, o + 2).toLong()
        private fun u64(b: ByteArray, o: Int) = (u32(b, o) shl 32) or u32(b, o + 4)
        private fun putU64(b: ByteArray, o: Int, v: Long) { for (i in 0 until 8) b[o + i] = (v ushr (56 - 8 * i)).toByte() }
    }
}
