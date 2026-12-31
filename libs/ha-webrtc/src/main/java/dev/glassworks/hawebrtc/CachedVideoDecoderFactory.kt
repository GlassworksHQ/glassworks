package dev.glassworks.hawebrtc

import livekit.org.webrtc.VideoCodecInfo
import livekit.org.webrtc.VideoDecoderFactory

/**
 * libwebrtc asks for the same capabilities several times per offer. Share one successful scan for
 * the lifetime of this factory. Decoder creation still goes straight to the original factory.
 */
internal class CachedVideoDecoderFactory(private val delegate: VideoDecoderFactory) : VideoDecoderFactory by delegate {
    private var cached: Array<VideoCodecInfo>? = null

    override fun getSupportedCodecs(): Array<VideoCodecInfo> = descriptions().copyDescriptions()

    // The first WebRTC worker does the scan inline. Never post to the signaling thread and wait for it:
    // that thread can itself be asking for the list. No player or runtime lock is needed here.
    @Synchronized
    private fun descriptions(): Array<VideoCodecInfo> {
        cached?.let { return it }
        val codecs = delegate.supportedCodecs.copyDescriptions()
        if (codecs.isNotEmpty()) cached = codecs
        return codecs
    }

    // The Java descriptors expose both collections by reference. Keep the snapshot private even
    // from the original factory, and preserve the order of the format parameters.
    @Suppress("DEPRECATION")
    private fun Array<VideoCodecInfo>.copyDescriptions() = Array(size) { i ->
        val codec = this[i]
        val params = codec.params?.let { LinkedHashMap(it) }
        if (codec.payload == 0) {
            // Some platform codecs omit the scalability modes entirely.
            VideoCodecInfo(codec.name, params, codec.scalabilityModes?.let { ArrayList(it) })
        } else {
            VideoCodecInfo(codec.payload, codec.name, params).also { it.scalabilityModes.addAll(codec.scalabilityModes) }
        }
    }
}
