/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Process
import android.util.Log
import dev.glassworks.raop.DacpRemote
import dev.glassworks.raop.RaopReceiver
import dev.glassworks.syncedaudio.AudioSink
import dev.glassworks.syncedaudio.AudioTrackSink
import dev.glassworks.syncedaudio.PcmChunk
import dev.glassworks.syncedaudio.PcmFormat
import dev.glassworks.syncedaudio.PlaybackScheduler
import dev.glassworks.syncedaudio.StreamClock
import java.net.BindException

/**
 * The music pane's AirPlay 1 speaker: the receiver (libs/raop), played through synced-audio on an
 * `AudioTrack` and announced over mDNS (`_raop._tcp`). [start] and [stop] come from the pane's thread;
 * the volume and claims from any thread.
 *
 * Each run has its own sink, scheduler and audio thread, as Sendspin's runs do: an audio thread
 * still stuck in a write after [stop] can only reach its own output. Every change to [status] checks
 * its run is the current one under [lock], so a stopped run can't change it.
 */
class AirPlaySpeaker(
    private val context: Context,
    private val name: () -> String,
    private val hardwareId: () -> ByteArray,
    /** [playing] may have changed: the pane works out again which source has the speaker. */
    private val onPlaying: () -> Unit,
    private val onChanged: () -> Unit,
    /** The cover or the position changed ([Status.cover], [Status.progress]): only the Now playing card shows them. */
    private val onNowPlaying: () -> Unit = {},
    private val newSink: () -> AudioSink = { AudioTrackSink() },
    private val announce: Boolean = true,
    private val clock: () -> Long = System::nanoTime,
    /** Finds the sender's remote control: over mDNS in the app ([AirPlayRemote.mdns]). */
    findRemote: (DacpRemote) -> AirPlayRemote.Found? = AirPlayRemote.mdns(context),
) {
    /** The sender's remote control, once found: the halo's Play/Pause and skip buttons go through it. */
    private val remote = AirPlayRemote(findRemote, onChanged = { onNowPlaying() })

    /** The sender's remote control is found and answers: it can be paused and skipped from the panel ([send]). */
    val controllable: Boolean get() = remote.ready

    /**
     * Asks the sender to carry out [command] (DACP), on the remote's own queue: returns at once, false when it can't be
     * controlled now. A sender that doesn't take it turns [controllable] false until the next sender.
     */
    fun send(command: DacpRemote.Command): Boolean = remote.send(command)

    /**
     * What the settings page, Home Assistant and the Now playing card show. [paused]: a sender is connected but sends no
     * audio. [announced]: false when mDNS refused the announcement, so senders can't find the panel. [problem]: why it
     * stopped by itself. [cover] and [progress]: the track's image and position, as the sender last sent them.
     */
    data class Status(
        val running: Boolean,
        val sender: String? = null,
        val track: RaopReceiver.Metadata? = null,
        val paused: Boolean = false,
        val announced: Boolean = true,
        val problem: String? = null,
        val cover: Cover.Image? = null,
        val progress: Progress? = null,
        val failure: Failure? = null,
    ) {
        val displayProblem: String? get() = failure?.text?.invoke() ?: problem
    }

    enum class Failure(val english: String, val text: () -> String) {
        PORT("couldn't open a network port", { musicText("sendspin.port") }),
        OUTPUT("the audio output failed", { musicText("sendspin.output") }),
    }

    /** Where the track was ([positionMs]) at [atNanos] (the speaker's clock), and how long it is. */
    data class Progress(val positionMs: Long, val durationMs: Long, val atNanos: Long, val paused: Boolean = false) {
        /** The position at [nanos]: it moves only while not [paused]. */
        fun positionAt(nanos: Long): Long {
            val p = if (paused) positionMs else positionMs + (nanos - atNanos) / 1_000_000
            return if (durationMs > 0) p.coerceIn(0, durationMs) else p.coerceAtLeast(0)
        }

        /** The sender paused at [nanos]: the position stands there. */
        fun pausedAt(nanos: Long) = if (paused) this else Progress(positionAt(nanos), durationMs, nanos, paused = true)

        /** The audio came back at [nanos]: the position moves on from where it stood, not counting the pause. */
        fun resumedAt(nanos: Long) = if (paused) Progress(positionMs, durationMs, nanos) else this
    }

    @Volatile var status = Status(false); private set

    /** A sender is playing, not paused: Sendspin goes quiet unless it started later. */
    val playing: Boolean get() = status.let { it.sender != null && !it.paused }

    private val lock = Any()
    private var run: Run? = null
    /** Counts the covers senders sent, so the card tells each image from the last, across sessions too. */
    private val covers = java.util.concurrent.atomic.AtomicInteger()
    // Guarded by lock: the gain's parts, applied to the current run's sink.
    private var senderGain = 1f
    private var outputGain = 1f
    private var ducked = false

    private inner class Run {
        val sink = newSink()
        val scheduler = PlaybackScheduler(sink, { StreamClock.LOCAL }) // the receiver times each packet on nanoTime
        @Volatile var running = true
        @Volatile var rate = 44_100
        @Volatile var lastWrite = 0L
        @Volatile var receiver: RaopReceiver? = null
        @Volatile var registration: NsdManager.RegistrationListener? = null
        val audioThread = Thread({ audioLoop(this) }, "airplay-audio").apply { isDaemon = true }
    }

    val started: Boolean get() = synchronized(lock) { run != null }

    fun start() {
        val r = synchronized(lock) {
            if (run != null) return
            senderGain = 1f
            Run().also { run = it; applyGain(it) }
        }
        remote.open(r) // before anything of the run can name a remote or fail
        r.audioThread.start()
        val receiver = RaopReceiver(name(), hardwareId(), output(r), listener(r))
        val port = try {
            try {
                receiver.start(PORT)
            } catch (_: BindException) {
                receiver.start(0) // 5000 is taken: any port works, mDNS says which
            }
        } catch (e: Exception) { // IOException, or a SecurityException without the network permission
            Log.w(TAG, "AirPlay: the receiver didn't start", e)
            receiver.stop()
            fail(r, Failure.PORT)
            return
        }
        r.receiver = receiver
        // A sender may already be connected; a failed run's problem goes. Not the current run: the audio thread failed.
        if (!update(r) { if (it.running) it else Status(true) }) return receiver.stop()
        // Without mDNS, senders can't find it, but one that knows the address still can play.
        if (announce) {
            r.registration = try {
                register(r, receiver, port)
            } catch (e: RuntimeException) {
                Log.w(TAG, "AirPlay: no mDNS announcement", e)
                update(r) { it.copy(announced = false) }
                null
            }
            if (!r.running) r.registration?.let { reg -> runCatching { nsd()?.unregisterService(reg) } }
        }
        Log.i(TAG, "AirPlay ready on port $port as ${receiver.serviceName.substringAfter('@')}")
        onChanged()
    }

    fun stop() {
        val r = synchronized(lock) { run?.also { run = null; status = Status(false) } } ?: return
        remote.close(r)
        release(r)
        onPlaying()
        onChanged()
    }

    /** Voice, an announcement or another source holds the speaker: AirPlay goes quiet and keeps its timing. */
    fun setDucked(ducked: Boolean) = synchronized(lock) { this.ducked = ducked; run?.let { applyGain(it) } }

    /** The panel's master volume, on a device whose own volume is fixed. */
    fun setOutputGain(gain: Float) = synchronized(lock) { outputGain = gain.coerceIn(0f, 1f); run?.let { applyGain(it) } }

    private fun applyGain(r: Run) = r.sink.setGain(if (ducked) 0f else senderGain * outputGain)

    /** Changes [status] if [r] is still the current run, and says whether it was. */
    private inline fun update(r: Run, change: (Status) -> Status): Boolean = synchronized(lock) {
        if (run !== r) return false
        status = change(status)
        true
    }

    /** [r] stopped by itself: it goes, and the status says why until the switch or the pane starts it again. */
    private fun fail(r: Run, failure: Failure) {
        if (synchronized(lock) { if (run !== r) false else { run = null; status = Status(false, problem = failure.english, failure = failure); true } }) {
            remote.close(r)
            release(r)
            onPlaying()
            onChanged()
        }
    }

    private fun release(r: Run) {
        r.running = false
        r.registration?.let { reg -> runCatching { nsd()?.unregisterService(reg) } }
        r.receiver?.stop()
        r.scheduler.end()
        if (Thread.currentThread() !== r.audioThread) {
            try { r.audioThread.join(1_000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
    }

    private fun output(r: Run) = object : RaopReceiver.Output {
        override fun start(sampleRate: Int, channels: Int) {
            r.rate = sampleRate
            r.scheduler.start(PcmFormat(sampleRate, channels))
        }
        override fun write(pcm: ShortArray, frames: Int, presentAtNanos: Long) {
            r.lastWrite = clock()
            if (status.paused && update(r) { it.copy(paused = false, progress = it.progress?.resumedAt(r.lastWrite)) }) changed(playing = true)
            r.scheduler.push(PcmChunk(presentAtNanos / 1000, pcm, frames, r.rate, pcm.size / frames))
        }
        override fun flush() = r.scheduler.clear()
        override fun stop() = r.scheduler.end()
    }

    private fun changed(playing: Boolean) {
        if (playing) Log.i(TAG, "AirPlay: playing") else Log.i(TAG, "AirPlay: paused or stopped")
        onPlaying()
        onChanged()
    }

    private fun listener(r: Run) = object : RaopReceiver.Listener {
        override fun onSessionStarted(sender: String) {
            r.lastWrite = clock()
            if (update(r) { Status(true, sender, announced = it.announced) }) changed(playing = true)
        }

        override fun onSessionEnded() {
            // The next sender starts at full volume until it says otherwise, not at this one's.
            synchronized(lock) {
                if (run !== r) return
                senderGain = 1f
                applyGain(r)
                status = Status(true, announced = status.announced)
            }
            remote.use(r, null)
            changed(playing = false)
        }

        // Only while r runs: stop() closes it in the remote, so a late callback can't bring a stopped sender's back.
        override fun onRemote(remote: DacpRemote) = this@AirPlaySpeaker.remote.use(r, remote)

        override fun onVolume(db: Float) = synchronized(lock) {
            if (run !== r) return@synchronized
            senderGain = RaopReceiver.gainOf(db)
            applyGain(r)
        }

        override fun onMetadata(metadata: RaopReceiver.Metadata) {
            if (update(r) { it.copy(track = metadata) }) { onChanged(); onNowPlaying() }
        }

        override fun onArtwork(image: ByteArray?, mimeType: String?) {
            val cover = image?.let { Cover.Image(covers.incrementAndGet(), it) }
            if (update(r) { it.copy(cover = cover) }) onNowPlaying()
        }

        override fun onProgress(positionMs: Long, durationMs: Long) {
            if (update(r) { it.copy(progress = Progress(positionMs, durationMs, clock(), paused = it.paused)) }) onNowPlaying()
        }
    }

    /**
     * Plays [r]'s audio until it stops. A sender that pauses sends no audio, and AirPlay 1 has no message for it: after
     * [PAUSED_AFTER_NANOS] without any, the status says paused and Sendspin may play again.
     */
    private fun audioLoop(r: Run) {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) } catch (_: RuntimeException) {} // not in JVM tests
        val owns = { r.running }
        try {
            while (owns()) {
                if (!r.scheduler.step(owns)) r.scheduler.awaitWork(200)
                val s = status
                if (s.sender != null && !s.paused && clock() - r.lastWrite > PAUSED_AFTER_NANOS &&
                    // The position stands where the last audio arrived, not where the pause was noticed.
                    update(r) { if (it.sender != null) it.copy(paused = true, progress = it.progress?.pausedAt(r.lastWrite)) else it }
                ) changed(playing = false)
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            if (r.running) {
                Log.w(TAG, "AirPlay audio thread failed", t)
                fail(r, Failure.OUTPUT)
            }
        } finally {
            r.sink.close()
        }
    }

    private fun nsd(): NsdManager? = context.getSystemService(Context.NSD_SERVICE) as? NsdManager

    private fun register(r: Run, receiver: RaopReceiver, port: Int): NsdManager.RegistrationListener? {
        val manager = nsd() ?: run {
            Log.w(TAG, "AirPlay: this device has no mDNS, so it is only reached by address")
            update(r) { it.copy(announced = false) }
            return null
        }
        val info = NsdServiceInfo().apply {
            serviceName = receiver.serviceName
            serviceType = "_raop._tcp"
            this.port = port
            receiver.txtRecord.forEach { (k, v) -> setAttribute(k, v) }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) { Log.i(TAG, "AirPlay announced over mDNS") }
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {
                Log.w(TAG, "AirPlay: mDNS announcement failed ($code)")
                if (update(r) { it.copy(announced = false) }) onChanged()
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        return listener
    }

    companion object {
        const val TAG = "Glassworks.AirPlay"
        /** AirPlay 1's usual RTSP port. */
        const val PORT = 5000

        /** How long a sender sends no audio before it counts as paused. Audio arrives about 2 s ahead, so this is past it. */
        const val PAUSED_AFTER_NANOS = 3_000_000_000L

        /** The status in one line of at most 255 characters (Home Assistant's limit), for its sensor and the settings page. */
        fun statusText(s: Status): String = when {
            !s.running -> s.problem?.let { "Stopped: $it" } ?: "Off"
            s.sender == null -> if (s.announced) "Ready" else "Ready, but not announced: it's missing from the AirPlay menu"
            else -> (if (s.paused) "Paused" else "Playing") +
                (s.track?.let { t -> listOfNotNull(t.artist, t.title).joinToString(" – ").takeIf { it.isNotEmpty() }?.let { ": $it" } } ?: "")
        }.take(255)

        /**
         * A new hardware id for AirPlay: 6 random bytes, locally administered and unicast like a made-up MAC,
         * so it's never the device's real one. Kept in the pane's settings so senders know the panel again.
         */
        fun newHardwareId(random: java.util.Random = java.security.SecureRandom()): ByteArray =
            ByteArray(6).also { random.nextBytes(it); it[0] = ((it[0].toInt() and 0xFC) or 0x02).toByte() }
    }
}
