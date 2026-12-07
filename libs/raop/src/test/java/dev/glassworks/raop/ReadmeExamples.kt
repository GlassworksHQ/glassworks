package dev.glassworks.raop

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.glassworks.syncedaudio.AudioSink
import dev.glassworks.syncedaudio.AudioTrackSink
import dev.glassworks.syncedaudio.PcmChunk
import dev.glassworks.syncedaudio.PcmFormat
import dev.glassworks.syncedaudio.PlaybackScheduler
import dev.glassworks.syncedaudio.StreamClock
import java.net.InetAddress
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** The README's examples, compiled. Keep in sync with README.md. */
@Suppress("unused", "UNUSED_VARIABLE")
internal object ReadmeExamples {
    fun receive(myStableRandomId: ByteArray, showNowPlaying: (String?, String?) -> Unit): Triple<RaopReceiver, Int, AtomicBoolean> {
        val playing = AtomicBoolean(true) // the audio thread runs until stop() clears it
        val sink = AudioTrackSink()
        val scheduler = PlaybackScheduler(sink, { StreamClock.LOCAL }) // presentAtNanos is on this device's clock
        var rate = 44_100
        val receiver = RaopReceiver(
            name = "Kitchen panel",          // what the AirPlay menu shows
            hardwareId = myStableRandomId,   // 6 bytes, the same on every start; not the real MAC
            output = object : RaopReceiver.Output {
                override fun start(sampleRate: Int, channels: Int) { rate = sampleRate; scheduler.start(PcmFormat(sampleRate, channels)) }
                override fun write(pcm: ShortArray, frames: Int, presentAtNanos: Long) {
                    scheduler.push(PcmChunk(presentAtNanos / 1000, pcm, frames, rate, pcm.size / frames))
                }
                override fun flush() = scheduler.clear()
                override fun stop() = scheduler.end()
            },
            listener = object : RaopReceiver.Listener {
                override fun onVolume(db: Float) = sink.setGain(RaopReceiver.gainOf(db))
                override fun onMetadata(metadata: RaopReceiver.Metadata) { showNowPlaying(metadata.title, metadata.artist) }
            },
        )
        thread(name = "audio", isDaemon = true) {
            try {
                while (playing.get()) if (!scheduler.step()) scheduler.awaitWork(200)
            } finally {
                scheduler.end()
                sink.close() // the audio thread owns the output: it releases the AudioTrack when it stops
            }
        }
        val port = receiver.start(5000)
        return Triple(receiver, port, playing)
    }

    fun announce(receiver: RaopReceiver, port: Int, nsdManager: NsdManager, registrationListener: NsdManager.RegistrationListener) {
        val info = NsdServiceInfo().apply {
            serviceName = receiver.serviceName   // "021122334455@Kitchen panel"
            serviceType = "_raop._tcp"
            this.port = port
            receiver.txtRecord.forEach { (k, v) -> setAttribute(k, v) }
        }
        nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener)
    }

    fun stop(receiver: RaopReceiver, playing: AtomicBoolean, nsdManager: NsdManager, registrationListener: NsdManager.RegistrationListener) {
        nsdManager.unregisterService(registrationListener) // the same listener it was registered with
        receiver.stop()                                    // closes its sockets and ends the sender's session
        playing.set(false)                                 // the audio thread leaves its loop and closes the sink
    }

    fun remote(findDacp: (String) -> Pair<Int, InetAddress?>?, executor: Executor) = object : RaopReceiver.Listener {
        override fun onRemote(remote: DacpRemote) {
            // Browse DacpRemote.SERVICE_TYPE for remote.serviceName (NsdManager on Android), then resolve it.
            val (port, host) = findDacp(remote.serviceName) ?: return // no announcement: the sender can't be controlled
            if (!remote.isSender(host)) return // another host announces the sender's name: not the sender's port
            executor.execute { remote.send(DacpRemote.Command.NEXT, port) } // GET /ctrl-int/1/nextitem, Active-Remote: …
        }
    }
}
