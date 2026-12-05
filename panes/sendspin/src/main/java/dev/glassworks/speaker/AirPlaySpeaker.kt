package dev.glassworks.speaker

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Process
import android.util.Log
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
 * still stuck in a write after [stop] can only reach its own output.
 */
class AirPlaySpeaker(
    private val context: Context,
    private val name: () -> String,
    private val hardwareId: () -> ByteArray,
    /** A sender started (true) or stopped (false) playing: the pane quiets Sendspin meanwhile. */
    private val onPlaying: (Boolean) -> Unit,
    private val onChanged: () -> Unit,
    private val newSink: () -> AudioSink = { AudioTrackSink() },
    private val announce: Boolean = true,
) {
    /** What the settings page and Home Assistant show. */
    data class Status(val running: Boolean, val sender: String? = null, val track: RaopReceiver.Metadata? = null)

    @Volatile var status = Status(false); private set

    private val lock = Any()
    private var run: Run? = null
    // Guarded by lock: the gain's parts, applied to the current run's sink.
    private var senderGain = 1f
    private var outputGain = 1f
    private var ducked = false

    private inner class Run {
        val sink = newSink()
        val scheduler = PlaybackScheduler(sink, { StreamClock.LOCAL }) // the receiver times each packet on nanoTime
        @Volatile var running = true
        @Volatile var rate = 44_100
        var receiver: RaopReceiver? = null
        var registration: NsdManager.RegistrationListener? = null
        val audioThread = Thread({ audioLoop(this) }, "airplay-audio").apply { isDaemon = true }
    }

    val started: Boolean get() = synchronized(lock) { run != null }

    fun start() {
        val r = synchronized(lock) {
            if (run != null) return
            Run().also { run = it; applyGain(it) }
        }
        r.audioThread.start()
        val receiver = RaopReceiver(name(), hardwareId(), output(r), listener(r))
        val port = try {
            receiver.start(PORT)
        } catch (_: BindException) {
            receiver.start(0) // 5000 is taken: any port works, mDNS says which
        }
        r.receiver = receiver
        // Without mDNS, senders can't find it, but one that knows the address still can play.
        if (announce) r.registration = try { register(receiver, port) } catch (e: RuntimeException) { Log.w(TAG, "AirPlay: no mDNS announcement", e); null }
        status = Status(true)
        Log.i(TAG, "AirPlay ready on port $port as ${receiver.serviceName.substringAfter('@')}")
        onChanged()
    }

    fun stop() {
        val r = synchronized(lock) { run.also { run = null } } ?: return
        r.running = false
        r.registration?.let { reg -> runCatching { nsd().unregisterService(reg) } }
        r.receiver?.stop()
        r.scheduler.end()
        try { r.audioThread.join(1_000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        val wasPlaying = status.sender != null
        status = Status(false)
        if (wasPlaying) onPlaying(false)
        onChanged()
    }

    /** Voice, an announcement or another source holds the speaker: AirPlay goes quiet and keeps its timing. */
    fun setDucked(ducked: Boolean) = synchronized(lock) { this.ducked = ducked; run?.let { applyGain(it) } }

    /** The panel's master volume, on a device whose own volume is fixed. */
    fun setOutputGain(gain: Float) = synchronized(lock) { outputGain = gain.coerceIn(0f, 1f); run?.let { applyGain(it) } }

    private fun applyGain(r: Run) = r.sink.setGain(if (ducked) 0f else senderGain * outputGain)

    private fun output(r: Run) = object : RaopReceiver.Output {
        override fun start(sampleRate: Int, channels: Int) {
            r.rate = sampleRate
            r.scheduler.start(PcmFormat(sampleRate, channels))
        }
        override fun write(pcm: ShortArray, frames: Int, presentAtNanos: Long) {
            r.scheduler.push(PcmChunk(presentAtNanos / 1000, pcm, frames, r.rate, pcm.size / frames))
        }
        override fun flush() = r.scheduler.clear()
        override fun stop() = r.scheduler.end()
    }

    private fun listener(r: Run) = object : RaopReceiver.Listener {
        fun current() = synchronized(lock) { run === r }

        override fun onSessionStarted(sender: String) {
            if (!current()) return
            status = Status(true, sender)
            Log.i(TAG, "AirPlay: playing from a sender")
            onPlaying(true)
            onChanged()
        }

        override fun onSessionEnded() {
            if (!current()) return
            status = Status(true)
            Log.i(TAG, "AirPlay: the sender stopped")
            onPlaying(false)
            onChanged()
        }

        override fun onVolume(db: Float) = synchronized(lock) {
            senderGain = RaopReceiver.gainOf(db)
            if (run === r) applyGain(r)
        }

        override fun onMetadata(metadata: RaopReceiver.Metadata) {
            if (!current()) return
            status = status.copy(track = metadata)
            onChanged()
        }
    }

    private fun audioLoop(r: Run) {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) } catch (_: RuntimeException) {} // not in JVM tests
        val owns = { r.running }
        try {
            while (owns()) if (!r.scheduler.step(owns)) r.scheduler.awaitWork(200)
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            Log.w(TAG, "AirPlay audio thread failed", t)
        } finally {
            r.sink.close()
        }
    }

    private fun nsd() = context.getSystemService(Context.NSD_SERVICE) as NsdManager

    private fun register(receiver: RaopReceiver, port: Int): NsdManager.RegistrationListener {
        val info = NsdServiceInfo().apply {
            serviceName = receiver.serviceName
            serviceType = "_raop._tcp"
            this.port = port
            receiver.txtRecord.forEach { (k, v) -> setAttribute(k, v) }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) { Log.i(TAG, "AirPlay announced over mDNS") }
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { Log.w(TAG, "AirPlay: mDNS announcement failed ($code)") }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        nsd().registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        return listener
    }

    companion object {
        const val TAG = "Glassworks.AirPlay"
        /** AirPlay 1's usual RTSP port. */
        const val PORT = 5000

        /** The status in one line, for Home Assistant's sensor and the settings page. */
        fun statusText(s: Status): String = when {
            !s.running -> "Off"
            s.sender == null -> "Ready"
            else -> "Playing" + (s.track?.let { t -> listOfNotNull(t.artist, t.title).joinToString(" – ").takeIf { it.isNotEmpty() }?.let { ": $it" } } ?: "")
        }

        /**
         * A new hardware id for AirPlay: 6 random bytes, locally administered and unicast like a made-up MAC,
         * so it's never the device's real one. Kept in the pane's settings so senders know the panel again.
         */
        fun newHardwareId(random: java.util.Random = java.security.SecureRandom()): ByteArray =
            ByteArray(6).also { random.nextBytes(it); it[0] = ((it[0].toInt() and 0xFC) or 0x02).toByte() }
    }
}
