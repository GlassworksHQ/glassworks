/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.camera

import android.content.Context
import android.graphics.Rect
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VideoRedraw
import dev.glassworks.platform.Platform

/**
 * Holds one stream's view and fits it in its own bounds as CSS `object-fit` fits HA's `<video>` or `<img>`:
 * `contain` (letterboxed, the video's default), `cover` (cropped) or `fill` (stretched, the image's default). Until
 * the picture's size is known ([setVideoSize]) the view fills the frame. The frame clips what `cover` puts outside.
 *
 * Its player draws into a TextureView, so the video fades, clips and filters with its card as HA's `<video>` does.
 */
class CameraFitFrame(context: Context, fit: String) : ViewGroup(context) {
    var fit: String = fit
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
            coverMayHaveChanged()
        }

    private var videoW = 0
    private var videoH = 0

    /**
     * The picture fills the whole frame, no letterbox: `cover`, `fill`, a video whose shape is the frame's (within
     * [SNAP_PX]), or one whose size isn't known yet (it fills the frame then). False before the frame has a size.
     * What's behind the frame (the card's still) shows only where this is false.
     */
    val coversFrame: Boolean
        get() {
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return false
            // `cover` makes the picture larger than the frame on one axis (the frame clips it): that fills it too.
            val (cw, ch) = fitted(w, h)
            return cw >= w && ch >= h
        }

    /** Called when [coversFrame] changes: a new video size, fit or frame size. Main thread. */
    var onCoverChanged: (() -> Unit)? = null

    private var coveredLast = false

    private fun coverMayHaveChanged() {
        val now = coversFrame
        if (now == coveredLast) return
        coveredLast = now
        onCoverChanged?.invoke()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        coverMayHaveChanged()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        LayerPool.liftLayersAbove(this)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isShown) LayerPool.liftLayersAbove(this)
    }

    init {
        clipChildren = true
    }

    fun setVideoSize(width: Int, height: Int) {
        if (width == videoW && height == videoH) return
        videoW = width
        videoH = height
        requestLayout()
        coverMayHaveChanged()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val (cw, ch) = fitted(w, h)
        for (i in 0 until childCount) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY))
        }
    }

    /**
     * Android 6 and 7: its child changed, and when that's a video's TextureView (a new frame), the card guards above
     * hear it as one ([VideoRedraw]) and don't record themselves again for it. Android 8 and later tell them which
     * view changed instead.
     */
    @Deprecated("ViewGroup's, deprecated in API 26, where onDescendantInvalidated takes over")
    override fun invalidateChildInParent(location: IntArray, dirty: Rect): ViewParent? {
        if (!Platform.hasDescendantInvalidated && childCount == 1 && getChildAt(0) is TextureView) VideoRedraw.from(this)
        @Suppress("DEPRECATION")
        return super.invalidateChildInParent(location, dirty)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        for (i in 0 until childCount) {
            val c: View = getChildAt(i)
            val left = (w - c.measuredWidth) / 2
            val top = (h - c.measuredHeight) / 2
            c.layout(left, top, left + c.measuredWidth, top + c.measuredHeight)
        }
    }

    /**
     * The child's size in a [w] × [h] frame. An axis that comes out within [SNAP_PX] of the frame takes the frame's
     * size: a card sized to the video's shape rounds its height to whole pixels, so `contain` would leave a gap of a
     * pixel or so, all of it on the right or bottom edge (the child is centred with integer offsets) where the card's
     * background shows as a dark line. The browser lays HA's `<video>` out in fractions of a pixel and shows no gap;
     * the stretch this costs is under 0.2% of a 720p picture.
     */
    internal fun fitted(w: Int, h: Int): Pair<Int, Int> {
        if (videoW <= 0 || videoH <= 0 || w <= 0 || h <= 0 || fit == FILL) return w to h
        val scaleW = w.toFloat() / videoW
        val scaleH = h.toFloat() / videoH
        val scale = if (fit == COVER) maxOf(scaleW, scaleH) else minOf(scaleW, scaleH)
        val cw = Math.round(videoW * scale).coerceAtLeast(1)
        val ch = Math.round(videoH * scale).coerceAtLeast(1)
        return (if (Math.abs(cw - w) <= SNAP_PX) w else cw) to (if (Math.abs(ch - h) <= SNAP_PX) h else ch)
    }

    companion object {
        const val CONTAIN = "contain"
        const val COVER = "cover"
        const val FILL = "fill"

        /** How close, in pixels, a fitted axis may come to the frame before it takes the frame's size ([fitted]). */
        internal const val SNAP_PX = 2

        /** A card's `fit_mode` (`cover`, `contain`, `fill`), else what CSS gives a [kind]'s element by default. */
        fun fitFor(fitMode: String?, kind: CameraStreamKind): String = when (fitMode) {
            CONTAIN, COVER, FILL -> fitMode
            else -> if (kind == CameraStreamKind.MJPEG) FILL else CONTAIN
        }
    }
}

/** One player in a live feed, and what its frame currently shows. */
internal class CameraSlot(val stream: CameraStream, val frame: CameraFitFrame, val passive: Boolean = false) {
    var hasFrame = false

    /**
     * A picture of this run is on screen now: drawn since the player started or resumed, and since the card came
     * back on screen. Until it is, the still shows under it and the player is asked for every frame
     * ([CameraStream.Listener.wantsFrames], read on its threads).
     */
    @Volatile
    var drawing = false

    /** The picture's size the card last took, 0 × 0 before. */
    var width = 0
    var height = 0

    /** When the player started ([android.os.SystemClock.elapsedRealtime]), or -1 before [CameraStream.start]. */
    var startedAt = -1L

    /** When the player's view got its surface ([android.os.SystemClock.elapsedRealtime]), or -1 while it has none. */
    var surfaceAt = -1L

    /** Records start or resume time and initial surface readiness for slow-start timing. */
    fun markStarted(ready: Boolean, now: Long) {
        startedAt = now
        surfaceAt = if (ready) now else -1L
    }

    /** Syncs [frame] (and optional [onVideoSize]) with the stream's current video dimensions. */
    fun syncSize(force: Boolean, onVideoSize: ((Int, Int) -> Unit)?) {
        val sized = stream as? CameraStreamVideoSize ?: return
        val w = sized.videoWidth
        val h = sized.videoHeight
        if (w <= 0 || h <= 0 || (!force && w == width && h == height)) return
        width = w
        height = h
        frame.setVideoSize(w, h)
        if (frame.alpha > 0f) onVideoSize?.invoke(w, h)
    }

    /** Whether this slot currently covers the card's still behind it. */
    val coversStill: Boolean get() = drawing && hasFrame && frame.alpha > 0f && frame.coversFrame
}
