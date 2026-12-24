/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

/**
 * What a call's video is now, as both sides agreed it: "<flags> <pixels>" from the bridge (`intercom_media` in
 * video.c), or nothing on a call with sound only.
 */
data class Media(
    /** The other side's picture comes in. */
    val receiving: Boolean = false,
    /** This panel's camera may go out now. */
    val sending: Boolean = false,
    /** The other side would take this panel's camera. */
    val canSend: Boolean = false,
    /** The largest picture it takes, in pixels. */
    val maxPixels: Int = 0,
) {
    companion object {
        val NONE = Media()

        fun parse(text: String?): Media {
            val (flags, pixels) = text.orEmpty().split(' ').takeIf { it.size == 2 } ?: return NONE
            return Media('r' in flags, 's' in flags, 'c' in flags, pixels.toIntOrNull() ?: 0)
        }
    }
}

/** One H.264 picture from the camera: the first [size] bytes of [data], Annex B, a [key]frame with its parameter sets. */
class Picture(val data: ByteArray, val size: Int, val key: Boolean, val ptsUs: Long)

/** What this panel sends, small and mirrored, for its own card: [argb], row by row. */
class SelfView(val width: Int, val height: Int, val argb: IntArray)

/** The camera button on a call's card: whether the camera is [on]. A call with nothing to offer has no button. */
data class CameraButton(val on: Boolean)

/** The panel's camera during a call ([PanelCamera]), or a fake in tests. Called on the calls' thread. */
interface CallCamera {
    /** Whether the owner turned it on for calls and it can be used now. */
    val ready: Boolean

    /**
     * Pictures to [send] until [stop], none larger than [maxPixels]. [send] says whether the next one should be a
     * keyframe. [lost]: it couldn't open, or it stopped by itself (another app, the privacy switch). Both are called
     * from the camera's own threads.
     */
    fun start(maxPixels: Int, send: (Picture) -> Boolean, lost: () -> Unit)

    /** Lets the camera go. No picture is sent after this returns. */
    fun stop()

    /** A panel with no camera, or whose owner left it off for calls. */
    object None : CallCamera {
        override val ready = false
        override fun start(maxPixels: Int, send: (Picture) -> Boolean, lost: () -> Unit) = lost()
        override fun stop() {}
    }
}
