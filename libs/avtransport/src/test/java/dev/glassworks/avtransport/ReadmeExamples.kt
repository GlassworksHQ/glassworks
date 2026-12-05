package dev.glassworks.avtransport

import android.net.wifi.WifiManager
import java.net.InetAddress
import java.net.NetworkInterface

/** The README's examples, compiled. Keep in sync with README.md. */
@Suppress("unused", "UNUSED_VARIABLE")
internal object ReadmeExamples {
    /** Stands in for your player: Media3's ExoPlayer, MediaPlayer, an image view. */
    interface MyPlayer {
        val volume: Int
        val muted: Boolean
        var onStateChanged: (TransportState, Long, Long) -> Unit
        var onEnded: () -> Unit
        fun open(url: String, title: String?)
        fun play()
        fun pause()
        fun stop()
        fun seekTo(positionMs: Long)
        fun setVolume(volume: Int)
        fun setMuted(muted: Boolean)
    }

    fun isOnMyNetwork(url: String): Boolean = true

    fun render(
        player: MyPlayer,
        installId: String,
        wifiManager: WifiManager,
        wifiAddress: InetAddress,
        wifiInterface: NetworkInterface,
    ): AvTransportRenderer {
        lateinit var renderer: AvTransportRenderer
        renderer = AvTransportRenderer(
            name = "Kitchen panel", // what control points show
            uuid = AvTransportRenderer.deviceUuid(installId), // the same on every start
            listener = object : AvTransportRenderer.Listener {
                override fun onSetUri(uri: String, metadata: MediaMetadata?) {
                    if (!isOnMyNetwork(uri)) return renderer.error()
                    player.open(uri, metadata?.title)
                }
                override fun onPlay() = player.play()
                override fun onPause() = player.pause()
                override fun onStop() = player.stop()
                override fun onSeek(positionMs: Long) = player.seekTo(positionMs)
                override fun onVolume(volume: Int) { player.setVolume(volume); renderer.volumeChanged(volume, player.muted) }
                override fun onMute(muted: Boolean) { player.setMuted(muted); renderer.volumeChanged(player.volume, muted) }
            },
        )
        val multicastLock = wifiManager.createMulticastLock("renderer").apply { acquire() }
        renderer.start(wifiAddress, wifiInterface)
        renderer.volumeChanged(player.volume, player.muted)

        player.onStateChanged = { state, positionMs, durationMs -> renderer.transportChanged(state, positionMs, durationMs) }
        player.onEnded = { renderer.mediaEnded() }
        return renderer
    }
}
