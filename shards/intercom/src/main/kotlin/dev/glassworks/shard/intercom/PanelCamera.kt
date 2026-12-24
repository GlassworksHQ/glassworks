/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import dev.glassworks.shard.CameraAnalyzer
import dev.glassworks.shard.CameraFrame
import dev.glassworks.shard.ShardCamera
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Encodes one call's pictures ([AvcEncoder]), or a fake in tests. */
internal interface PictureEncoder {
    fun encode(picture: CameraPicture, ptsUs: Long)
    fun close()
}

/**
 * [CallCamera] over the panel's shared camera ([ShardCamera]). It's taken when a call's video goes out and let go as
 * soon as it doesn't, so the panel's own indicator shows exactly while the other side can see the room.
 *
 * Taking it can wait ten seconds for a slow camera, on a thread of its own. Frames are turned upright, encoded by
 * Android ([encoder]) and sent from the encoder's thread. [preview] gets a small copy for the call's card.
 */
internal class PanelCamera(
    private val camera: ShardCamera,
    private val wanted: () -> Boolean,
    private val preview: (SelfView) -> Unit,
    private val log: (String) -> Unit,
    private val encoder: (SendSize, (Picture) -> Boolean, () -> Unit) -> PictureEncoder =
        { size, send, failed -> AvcEncoder(size, send, failed, log) },
) : CallCamera {
    private val opening = Executors.newSingleThreadExecutor { r -> Thread(r, "intercom-camera") }
    private var run: Run? = null

    override val ready: Boolean get() = wanted() && camera.isAvailable

    override fun start(maxPixels: Int, send: (Picture) -> Boolean, lost: () -> Unit) {
        stop()
        val r = Run(maxPixels, send, lost)
        run = r
        r.opening = opening.submit { open(r) }
    }

    @Suppress("TooGenericExceptionCaught") // opening it at the call's rate throws whatever the camera does
    private fun open(r: Run) {
        if (r.over) return
        if (!camera.take()) return r.logLost("the camera didn't open")
        try {
            // stop() may have come while the camera was opening.
            if (!r.over) camera.analyze(FPS, r)
        } catch (e: Exception) {
            r.logLost("the camera didn't start: ${e.javaClass.simpleName}")
        }
        if (r.over) camera.release()
    }

    override fun stop() {
        val r = run ?: return
        run = null
        r.end()
        r.opening?.cancel(true)
        camera.release()
        // Core waits for a frame still being worked on, but not for long. The encoder closes after it either way.
        r.close()
    }

    /** The shard stops: nothing opens the camera again. */
    fun shutdown() {
        stop()
        opening.shutdownNow()
    }

    private inner class Run(val maxPixels: Int, val send: (Picture) -> Boolean, val lost: () -> Unit) : CameraAnalyzer {
        @Volatile var over = false
            private set
        @Volatile var opening: Future<*>? = null
        private val picture = CameraPicture()
        private var size: SendSize? = null
        private var degrees = -1
        private var encoding: PictureEncoder? = null
        private var frames = 0

        fun end() { over = true }

        /** Ends this call's video, once, and says [why] in the log. */
        fun logLost(why: String) {
            if (over) return
            over = true
            log("camera off: $why")
            lost()
        }

        // Whatever a device's codec throws ends this call's video, not the shard: Core stops a shard whose analyzer throws.
        @Suppress("TooGenericExceptionCaught")
        override fun analyze(frame: CameraFrame) {
            if (over) return
            try {
                picture.copy(frame)
                val now = SendSize.of(picture.width, picture.height, picture.degrees, maxPixels)
                    ?: return logLost("no size fits ${picture.width}x${picture.height}")
                synchronized(this) {
                    if (over) return
                    // The panel was turned, or the camera changed its size.
                    if (now != size || picture.degrees != degrees) {
                        encoding?.close()
                        encoding = null
                    }
                    size = now
                    degrees = picture.degrees
                    val e = encoding ?: encoder(now, { p -> !over && send(p) }, { logLost("the encoder stopped") }).also { encoding = it }
                    // In here: close() must not free the codec's memory while a picture is written into it.
                    e.encode(picture, frame.timestampNanos / 1000)
                }
                if (frames++ % PREVIEW_EVERY == 0 && !over) preview(picture.selfView(PREVIEW_SIDE))
            } catch (e: Exception) {
                logLost("${e.javaClass.simpleName}: ${e.message}")
            }
        }

        fun close() = synchronized(this) {
            encoding?.close()
            encoding = null
        }
    }

    companion object {
        /** The most the panel's camera gives a shard. */
        const val FPS = 15f
        private const val PREVIEW_EVERY = 2
        private const val PREVIEW_SIDE = 320
    }
}
