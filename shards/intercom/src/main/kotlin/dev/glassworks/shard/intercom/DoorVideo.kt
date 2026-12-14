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

    init {
        background = GradientDrawable().apply {
            setColor(theme.surface)
            cornerRadius = theme.cornerRadiusPx / 2
        }
        clipToOutline = true
        addView(TextureView(ctx).apply { surfaceTextureListener = this@DoorVideo }, -1, -1)
    }

    /** At most the card's width, or a smaller centred 16:9 picture if the controls need the space. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = minOf(width * 9 / 16, MeasureSpec.getSize(heightMeasureSpec))
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(minOf(width, height * 16 / 9), MeasureSpec.EXACTLY),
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
