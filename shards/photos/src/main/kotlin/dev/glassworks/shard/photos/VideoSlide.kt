/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView

/**
 * One video of the slideshow, without sound, filling the screen as a photo does. Until its first frame it draws nothing,
 * so the still under it stays in sight. It says [done] once: true when it played to its end or for [MAX_MS], false when
 * the panel can't play it (then the still is the slide). It keeps its last frame until [release], and whoever added it
 * takes it off the screen: it may be asked to let go while Android goes through the screen's views. Main thread.
 */
@SuppressLint("ViewConstructor")
internal class VideoSlide(
    context: Context,
    private val bytes: VideoBytes,
    private val player: MediaPlayer,
    private val done: (played: Boolean) -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private val main = Handler(Looper.getMainLooper())
    private var texture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var finished = false
    private var released = false
    private var showing = false
    private var frames = 0

    init {
        isOpaque = false
        surfaceTextureListener = this
        // A server that stalls must not hold up the slideshow.
        main.postDelayed({ finish(false) }, START_MS)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (released || surface != null) return
        this.texture = texture
        surface = Surface(texture)
        player.setOnErrorListener { _, _, _ -> finish(false); true }
        player.setOnCompletionListener { finish(showing || frames > 0) }
        player.setOnPreparedListener { if (!released && !finished) play() }
        runCatching {
            player.setDataSource(bytes)
            player.setSurface(surface)
            player.setVolume(0f, 0f)
            player.prepareAsync()
        }.onFailure { main.post { finish(false) } } // Android is drawing here: no view may leave now.
    }

    private fun play() {
        val pixels = player.videoWidth.toLong() * player.videoHeight
        // Nothing to see, or a 4K original Immich has no smaller copy of: more than a panel's decoder should be given.
        if (pixels <= 0 || pixels > MAX_PIXELS) return finish(false)
        fit()
        runCatching { player.start() }.onFailure { finish(false) }
    }

    /** Fills the screen and crops what's over, as photos do. A TextureView stretches its video to its own size. */
    private fun fit() {
        if (released || width <= 0 || height <= 0) return
        val video = player.videoWidth.toFloat() to player.videoHeight.toFloat()
        if (video.first <= 0 || video.second <= 0) return
        val scale = maxOf(width / video.first, height / video.second)
        setTransform(Matrix().apply {
            setScale(video.first * scale / width, video.second * scale / height, width / 2f, height / 2f)
        })
    }

    /** The first frame is on the screen: from here it has [MAX_MS]. */
    private fun shown() {
        if (showing || finished || released) return
        showing = true
        isOpaque = true
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ finish(true) }, MAX_MS)
        main.postDelayed({ if (frames < MIN_FRAMES) finish(false) }, CHECK_MS)
    }

    private fun finish(played: Boolean) {
        if (finished || released) return
        finished = true
        main.removeCallbacksAndMessages(null)
        if (played) runCatching { if (player.isPlaying) player.pause() }
        done(played)
    }

    /** Lets go of the decoder and the download, on a thread of its own: both may wait for a read that's running. */
    fun release() {
        main.removeCallbacksAndMessages(null)
        if (released) return
        released = true
        val (oldSurface, oldTexture) = surface to texture
        bytes.cancel()
        Thread({
            // The download first: the player waits for its read, which this ends.
            runCatching { bytes.close() }
            runCatching { player.release() }
            runCatching { oldSurface?.release() }
            runCatching { oldTexture?.release() }
        }, "photos-video").start()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = fit()

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        // Android is drawing here, so what follows from the first frame waits its turn.
        if (++frames == 1) main.post(::shown)
    }

    /**
     * False: the player may still be drawing on it, so [release] lets go of it after the player. When it's not the
     * screensaver that's closing, the slideshow goes on with the next picture.
     */
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (this.texture == null) return true
        val next = !released && !finished
        release()
        if (next) {
            finished = true
            main.post { done(true) }
        }
        return false
    }

    companion object {
        /** The longest a video plays. */
        const val MAX_MS = 30_000L

        /** The longest wait for its first frame. */
        const val START_MS = 15_000L

        /** 1920×1080, and a little over for a coded size of 1088 lines. */
        const val MAX_PIXELS = 1920L * 1088

        /** Fewer frames than this in the first [CHECK_MS] isn't a video anyone wants to watch. */
        const val MIN_FRAMES = 32
        const val CHECK_MS = 4_000L
    }
}
