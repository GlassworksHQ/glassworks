/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import dev.glassworks.shard.ShardTheme

/** TextureView stays inside the card's clipping and z-order, including when a timer covers the call. */
internal class DoorVideo(ctx: Context, theme: ShardTheme, private val stream: CallVideo) :
    FrameLayout(ctx), TextureView.SurfaceTextureListener {
    private var surface: Surface? = null
    private var sourceWidth = 16
    private var sourceHeight = 9

    init {
        background = GradientDrawable().apply {
            setColor(theme.surface)
            cornerRadius = theme.cornerRadiusPx / 2
        }
        clipToOutline = true
        addView(TextureView(ctx).apply { surfaceTextureListener = this@DoorVideo }, -1, -1)
    }

    /** Reserve a widescreen area until the decoder reads the station's first SPS. */
    fun sourceSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        sourceWidth = width
        sourceHeight = height
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val (width, height) = fitVideo(
            sourceWidth, sourceHeight, MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec),
        )
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture).also(stream::attach)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        surface?.let {
            stream.detach(it)
            it.release()
        }
        surface = null
        return true
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
}

/** Fit between the title and controls without cropping or stretching the caller. */
internal fun fitVideo(width: Int, height: Int, availableWidth: Int, availableHeight: Int): Pair<Int, Int> {
    val h = minOf(availableHeight.toLong(), availableWidth.toLong() * height / width)
    return (h * width / height).toInt() to h.toInt()
}
