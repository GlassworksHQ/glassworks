/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The same view fits the full stage and an older host's card. On a wide panel the video and controls share a row.
 * Otherwise measure the controls first and give the picture what remains above them. Keep both children attached
 * across camera and size changes: even moving the TextureView between parents would lose the decoder's surface.
 */
internal class CallLayout(
    ctx: Context, private val picture: CallPicture?, column: LinearLayout, private val name: TextView,
) : ViewGroup(ctx) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (density * n).toInt()
    private val controls = ScrollView(ctx).apply {
        addView(column, -1, -2)
        isVerticalScrollBarEnabled = false
    }
    private var side = false
    private val gap get() = dp(if (side) 32 else 12)

    init {
        layoutParams = FrameLayout.LayoutParams(-1, -1)
        if (picture != null) addView(picture)
        addView(controls)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val video = picture?.takeIf { it.visibility == VISIBLE }
        side = video != null && w >= dp(720) && w > h
        val width = when {
            side -> minOf(dp(460), (w - gap) / 2)
            video != null -> minOf(dp(480), w)
            else -> minOf(dp(520), w)
        }
        val compact = h < dp(340) || (video != null && !side && h < dp(520))
        val sp = when {
            compact -> 30f
            side -> 42f
            w < dp(480) -> 40f
            else -> 48f
        }
        // Fit the caller without clipping the name or letting an unusually long one crowd out the controls.
        val size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        val natural = name.paint.measureText(name.text, 0, name.length()) / name.textSize
        val fit = if (natural > 0f) minOf(size, maxOf(dp(24).toFloat(), width * 0.96f / natural)) else size
        if (kotlin.math.abs(name.textSize - fit) > 0.5f) name.setTextSize(TypedValue.COMPLEX_UNIT_PX, fit)
        val reserve = if (video != null && !side) minOf(h / 4, dp(96)) + gap else 0
        controls.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), atMost(h - reserve))
        val body = controls.measuredHeight
        val height = when {
            video == null -> body
            side -> {
                // Leave at least 16 dp per side inside the stage's own 16 dp insets.
                video.measure(atMost(minOf(dp(360), w - width - gap - dp(32))), atMost(h))
                maxOf(body, video.measuredHeight)
            }
            else -> {
                video.measure(atMost(minOf(dp(560), w)), atMost(h - body - gap))
                body + gap + video.measuredHeight
            }
        }
        setMeasuredDimension(w, resolveSize(height, heightMeasureSpec))
    }

    private fun atMost(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), MeasureSpec.AT_MOST)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val video = picture?.takeIf { it.visibility == VISIBLE }
        if (side && video != null) {
            val x = (width - video.measuredWidth - gap - controls.measuredWidth) / 2
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            val first = if (rtl) controls else video
            val second = if (rtl) video else controls
            first.place(x, (height - first.measuredHeight) / 2)
            second.place(x + first.measuredWidth + gap, (height - second.measuredHeight) / 2)
        } else {
            video?.place((width - video.measuredWidth) / 2, 0)
            controls.place((width - controls.measuredWidth) / 2, height - controls.measuredHeight)
        }
    }

    private fun View.place(x: Int, y: Int) = layout(x, y, x + measuredWidth, y + measuredHeight)
}
