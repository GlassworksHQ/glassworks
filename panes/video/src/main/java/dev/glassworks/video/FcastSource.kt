/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import dev.glassworks.urlcast.Playback
import dev.glassworks.urlcast.PlaybackState
import dev.glassworks.urlcast.PlayRequest
import dev.glassworks.urlcast.Sender
import dev.glassworks.urlcast.UrlcastReceiver
import java.net.InetAddress

/**
 * The video pane's FCast receiver (libs/urlcast): phones and computers running Grayjay or FCast's sender apps find the
 * panel over mDNS (`_fcast._tcp`) and cast a link to it, which plays in the pane's player ([VideoCast]) with the FCast
 * chip. The sender's pause, seek, speed, volume and stop drive it while its item plays, and every connected sender
 * hears how playback goes ([VideoSession]).
 *
 * Its own switch turns it on (maintainer, 2026-12-05: opt in): while it's on, anyone on the network can cast any link,
 * as with every FCast receiver before the protocol's version 4. Pictures aren't shown yet: a sender that casts one hears
 * why. [start] and [stop] come from the pane's thread.
 *
 * @param context for the mDNS announcement; [announce] false leaves it out (tests).
 * @param cast the running player, or null while the pane is stopping.
 */
class FcastSource(
    private val context: Context,
    private val name: () -> String,
    private val appVersion: String,
    private val cast: () -> VideoCast?,
    private val onChanged: () -> Unit,
    private val announce: Boolean = true,
    private val port: Int = UrlcastReceiver.PORT,
    private val bind: InetAddress? = null,
) {
    /**
     * What the settings page shows. [announced]: false when mDNS refused the announcement, so senders don't list the
     * panel. [port] is where it listens. [senders] how many are connected. [problem]: why it couldn't start.
     */
    data class Status(
        val running: Boolean,
        val port: Int = 0,
        val announced: Boolean = true,
        val senders: Int = 0,
        val problem: String? = null,
        val failedPort: Int? = null,
    ) {
        val displayProblem: String? get() = failedPort?.let { videoText("video.port", "port" to it) } ?: problem
    }

    @Volatile var status = Status(false); private set

    private val lock = Any()
    private var run: Run? = null

    private inner class Run {
        lateinit var receiver: UrlcastReceiver
        @Volatile var registration: NsdManager.RegistrationListener? = null
        /** Guarded by lock: the session of the FCast item that plays now, or null. */
        var current: Session? = null
    }

    val started: Boolean get() = synchronized(lock) { run != null }

    /** The port it listens on while it runs: for tests that pass port 0. */
    val boundPort: Int get() = status.port

    fun start() {
        val r = synchronized(lock) {
            if (run != null) return
            Run().also { run = it }
        }
        val receiver = UrlcastReceiver(name(), listener(r), appName = "Glassworks", appVersion = appVersion)
        r.receiver = receiver
        val bound = try {
            receiver.start(port, bind)
        } catch (e: Exception) { // IOException (the port is taken), or a SecurityException without the network permission
            Log.w(TAG, "FCast: the receiver didn't start", e)
            receiver.stop()
            synchronized(lock) { if (run === r) { run = null; status = Status(false, problem = "couldn't open port $port", failedPort = port) } }
            onChanged()
            return
        }
        if (!update(r) { Status(true, port = bound) }) return receiver.stop()
        if (announce) {
            r.registration = try {
                register(r, bound)
            } catch (e: RuntimeException) {
                Log.w(TAG, "FCast: no mDNS announcement", e)
                update(r) { it.copy(announced = false) }
                null
            }
        }
        Log.i(TAG, "FCast ready on port $bound")
        onChanged()
    }

    /** Stops the receiver and its announcement. What a sender cast stops too: nobody could control it any more. */
    fun stop() {
        val (r, playing) = synchronized(lock) {
            val r = run ?: return
            run = null
            status = Status(false)
            r to r.current.also { r.current = null }
        }
        r.registration?.let { reg -> runCatching { nsd()?.unregisterService(reg) } }
        r.receiver.stop()
        playing?.let { s -> cast()?.stop(s) }
        onChanged()
    }

    /** Changes [status] if [r] is still the current run, and says whether it was. */
    private inline fun update(r: Run, change: (Status) -> Status): Boolean = synchronized(lock) {
        if (run !== r) return false
        status = change(status)
        true
    }

    /** One item a sender cast. The controller tells it how playback goes, on the main thread. */
    private inner class Session(private val r: Run, val request: PlayRequest) : VideoSession {
        private var volume = Float.NaN
        private var phase: Phase? = null

        private fun live() = synchronized(lock) { r.current === this }

        override fun onState(state: VideoState, positionMs: Long) {
            if (!live()) return
            if (state.phase == Phase.ERROR && phase != Phase.ERROR) r.receiver.playbackError(state.error ?: "It stopped with an error.")
            phase = state.phase
            r.receiver.playbackChanged(playback(state, positionMs))
            if (state.volume != volume) {
                volume = state.volume
                r.receiver.volumeChanged(volume.toDouble())
            }
        }

        override fun onClosed() {
            // Another FCast item that replaced this one is current already: senders heard about it, so say nothing.
            synchronized(lock) {
                if (r.current !== this) return
                r.current = null
            }
            r.receiver.playbackChanged(Playback.IDLE)
            r.receiver.nowPlaying(null)
        }
    }

    private fun listener(r: Run) = object : UrlcastReceiver.Listener {
        override fun onPlay(request: PlayRequest) {
            val item = try {
                item(request)
            } catch (e: IllegalArgumentException) {
                return refuse(r, e.message ?: "The panel can't play that.")
            }
            val s = Session(r, request)
            val player = synchronized(lock) {
                if (run !== r) return
                cast()?.also { r.current = s }
            } ?: return refuse(r, VideoPane.OFF)
            player.play(item, s, volume = request.volume?.toFloat() ?: 1f, speed = request.speed?.toFloat() ?: 1f)
        }

        override fun onPause() { own(r) { c, s -> c.pause(s) } }
        override fun onResume() { own(r) { c, s -> c.resume(s) } }
        override fun onStop() { own(r) { c, s -> c.stop(s) } }
        override fun onSeek(seconds: Double) { own(r) { c, s -> c.seekTo(s, (seconds * 1000).toLong()) } }
        override fun onSetSpeed(speed: Double) { own(r) { c, s -> c.setSpeed(s, speed.toFloat()) } }

        override fun onSetVolume(volume: Double) {
            // Nothing of FCast's plays: the volume stays where it is, and the sender hears so.
            if (!own(r) { c, s -> c.setVolume(s, volume.toFloat()) }) r.receiver.volumeChanged(1.0)
        }

        override fun onSendersChanged(senders: List<Sender>) {
            if (update(r) { it.copy(senders = senders.size) }) onChanged()
        }
    }

    /** Runs [block] for the FCast item that plays, and says whether there was one. */
    private inline fun own(r: Run, block: (VideoCast, VideoSession) -> Unit): Boolean {
        val (c, s) = synchronized(lock) { if (run !== r) return false; cast() to r.current }
        if (c == null || s == null) return false
        block(c, s)
        return true
    }

    /** The sender hears why it won't play; what plays carries on, and senders hear what that is again. */
    private fun refuse(r: Run, message: String) {
        Log.i(TAG, "FCast: refused a cast: $message")
        r.receiver.playbackError(message)
        // The receiver already told senders the refused item plays: put back what does.
        r.receiver.nowPlaying(synchronized(lock) { r.current?.request })
    }

    private fun nsd(): NsdManager? = context.getSystemService(Context.NSD_SERVICE) as? NsdManager

    private fun register(r: Run, port: Int): NsdManager.RegistrationListener? {
        val manager = nsd() ?: run {
            Log.w(TAG, "FCast: this device has no mDNS, so it is only reached by address")
            update(r) { it.copy(announced = false) }
            return null
        }
        val info = NsdServiceInfo().apply {
            serviceName = name()
            serviceType = UrlcastReceiver.SERVICE_TYPE
            this.port = port
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) { Log.i(TAG, "FCast announced over mDNS") }
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {
                Log.w(TAG, "FCast: mDNS announcement failed ($code)")
                if (update(r) { it.copy(announced = false) }) onChanged()
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        return listener
    }

    companion object {
        const val TAG = "Glassworks.FCast"

        const val NO_PICTURES = "This panel doesn't show pictures yet."
        const val NO_PLAYLISTS = "This panel doesn't play playlists yet. Cast one item at a time."
        const val NEEDS_LINK = "This panel plays a link to a video, audio file or HLS stream, not a manifest sent along."

        /** What a sender asked to play, as the player's item; throws [IllegalArgumentException] with why it can't. */
        fun item(request: PlayRequest): VideoItem {
            val container = request.container.substringBefore(';').trim().lowercase()
            if (container.startsWith("image/")) throw IllegalArgumentException(NO_PICTURES)
            if (container == "application/json") throw IllegalArgumentException(NO_PLAYLISTS)
            val url = request.url ?: throw IllegalArgumentException(NEEDS_LINK)
            // Any link on any host plays (maintainer, 2026-12-05); only http and https, never a file on the panel.
            val target = VideoRequest.resolve(url, null, "The link")
            val start = request.time?.takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() } ?: 0L
            val artwork = request.metadata?.thumbnailUrl?.let { runCatching { VideoRequest.resolve(it, null, "artwork") }.getOrNull() }
            return VideoItem(
                url = target,
                title = request.metadata?.title?.trim().orEmpty(),
                artwork = artwork,
                startMs = start,
                source = VideoSource.FCAST,
                headers = request.headers.filterKeys { it.isNotBlank() && !it.equals("host", ignoreCase = true) },
                mimeType = container.ifEmpty { null },
            )
        }

        /** The player's state as FCast reports it. Loading counts as playing: it plays as soon as it can. */
        fun playback(state: VideoState, positionMs: Long): Playback = Playback(
            state = when (state.phase) {
                Phase.LOADING, Phase.PLAYING -> PlaybackState.PLAYING
                Phase.PAUSED -> PlaybackState.PAUSED
                Phase.IDLE, Phase.ERROR -> PlaybackState.IDLE
            },
            time = if (state.phase.shown) positionMs.coerceAtLeast(0) / 1000.0 else 0.0,
            duration = if (state.durationMs > 0) state.durationMs / 1000.0 else 0.0,
            speed = state.speed.toDouble(),
        )
    }
}
