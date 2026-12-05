package dev.glassworks.urlcast

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo

/** The README's examples, compiled. Keep in sync with README.md. */
@Suppress("unused", "UNUSED_VARIABLE")
internal object ReadmeExamples {
    /** Stands in for your player: Media3's ExoPlayer, MediaPlayer, an image view. */
    interface MyPlayer {
        fun open(url: String, headers: Map<String, String>, startAt: Double)
        fun pause()
        fun play()
        fun seekTo(seconds: Double)
        fun setVolume(volume: Double)
        fun setSpeed(speed: Double)
        fun close()
    }

    fun isOnMyNetwork(url: String): Boolean = true

    fun receive(player: MyPlayer, nsdManager: NsdManager, registrationListener: NsdManager.RegistrationListener): UrlcastReceiver {
        lateinit var receiver: UrlcastReceiver
        receiver = UrlcastReceiver(
            name = "Kitchen panel", // what senders show
            listener = object : UrlcastReceiver.Listener {
                override fun onPlay(request: PlayRequest) {
                    val url = request.url ?: return // a manifest in request.content, or a playlist, works too
                    if (!isOnMyNetwork(url)) return receiver.playbackError("This panel only plays from your network")
                    player.open(url, request.headers, request.time ?: 0.0)
                    receiver.playbackChanged(Playback(PlaybackState.PLAYING, time = request.time ?: 0.0))
                }
                override fun onPause() = player.pause()
                override fun onResume() = player.play()
                override fun onSeek(seconds: Double) = player.seekTo(seconds)
                override fun onSetVolume(volume: Double) { player.setVolume(volume); receiver.volumeChanged(volume) }
                override fun onSetSpeed(speed: Double) = player.setSpeed(speed)
                override fun onStop() { player.close(); receiver.playbackChanged(Playback.IDLE) }
            },
        )
        val port = receiver.start() // 46899, the port senders expect

        val info = NsdServiceInfo().apply {
            serviceName = "Kitchen panel"
            serviceType = UrlcastReceiver.SERVICE_TYPE // "_fcast._tcp"
            this.port = port
        }
        nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        return receiver
    }
}
