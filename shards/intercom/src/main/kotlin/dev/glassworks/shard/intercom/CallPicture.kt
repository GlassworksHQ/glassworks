/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.shard.ShardTheme

/**
 * A call's pictures: the other side's ([stream]), with this panel's own camera small in its corner, or whichever of the
 * two there is. TextureView stays inside the card's clipping and z-order, including when a timer covers the call.
 */
internal class CallPicture(ctx: Context, theme: ShardTheme, private val stream: CallVideo?) :
    FrameLayout(ctx), TextureView.SurfaceTextureListener {
    private var surface: Surface? = null
    private val own = ImageView(ctx).apply {
        visibility = GONE
        scaleType = ImageView.ScaleType.FIT_XY
        background = GradientDrawable().apply {
            setColor(theme.surface)
            cornerRadius = theme.cornerRadiusPx / 4
        }
        clipToOutline = true
    }
    private var ownPixels: Bitmap? = null
    private var sourceWidth = 16
    private var sourceHeight = 9
    private var displayed = false

    init {
        background = GradientDrawable().apply {
            setColor(theme.surface)
            cornerRadius = theme.cornerRadiusPx / 2
        }
        clipToOutline = true
        if (stream != null) addView(TextureView(ctx).apply { surfaceTextureListener = this@CallPicture }, -1, -1)
        addView(own, LayoutParams(-1, -1, Gravity.BOTTOM or Gravity.END))
        show()
    }

    /** This panel's own camera, or null once it's off. */
    fun self(view: SelfView?) {
        if (view == null) {
            if (own.visibility == GONE) return
            own.visibility = GONE
            own.setImageDrawable(null)
            ownPixels = null
            show()
            return
        }
        val same = ownPixels?.takeIf { it.width == view.width && it.height == view.height }
        val pixels = same ?: Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { ownPixels = it }
        pixels.setPixels(view.argb, 0, view.width, 0, 0, view.width, view.height)
        if (same != null && own.visibility == VISIBLE) return own.invalidate()
        own.setImageBitmap(pixels)
        own.visibility = VISIBLE
        show()
        requestLayout()
    }

    /** Nothing to see takes no room. */
    private fun show() {
        visibility = if (stream != null || own.visibility == VISIBLE) VISIBLE else GONE
    }

    /** Reserve a widescreen area until the decoder reads the station's first SPS. */
    fun sourceSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        sourceWidth = width
        sourceHeight = height
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mine = ownPixels
        val (width, height) = fitVideo(
            if (stream == null && mine != null) mine.width else sourceWidth,
            if (stream == null && mine != null) mine.height else sourceHeight,
            MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec),
        )
        if (stream != null && mine != null) {
            // A corner of the other side's picture: enough to see whether you're in it.
            val (w, h) = fitVideo(mine.width, mine.height, width * OWN_SHARE / 100, height * OWN_SHARE / 100)
            val gap = height * OWN_GAP / 100
            // Changed in place: setting them here would ask for another layout, and that one for the next.
            val at = own.layoutParams as LayoutParams
            at.width = w
            at.height = h
            if (layoutDirection == LAYOUT_DIRECTION_RTL) at.setMargins(gap, 0, 0, gap) else at.setMargins(0, 0, gap, gap)
        }
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        displayed = false
        surface = Surface(texture).also { stream?.attach(it) }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        surface?.let {
            stream?.detach(it)
            it.release()
        }
        surface = null
        return true
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        // Negotiating H.264 and even starting the decoder don't tell us whether a picture reached the screen.
        if (displayed || surface == null) return
        displayed = true
        Log.i("Glassworks.Intercom", "First video frame displayed")
    }

    private companion object {
        /** Of the other side's picture, in hundredths. */
        const val OWN_SHARE = 30
        const val OWN_GAP = 4
    }
}

/** Fit between the title and controls without cropping or stretching the caller. */
internal fun fitVideo(width: Int, height: Int, availableWidth: Int, availableHeight: Int): Pair<Int, Int> {
    val h = minOf(availableHeight.toLong(), availableWidth.toLong() * height / width)
    return (h * width / height).toInt() to h.toInt()
}
