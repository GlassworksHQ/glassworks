/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.guestwifi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.shard.ShardTheme

/** The code beside the network's name, or above it on a panel too narrow for both. */
internal class WifiCard(
    context: Context, theme: ShardTheme, modules: List<BooleanArray>, network: String, hint: String, password: String?,
) : LinearLayout(context) {
    private val dp = resources.displayMetrics.density
    private val gap = (16 * dp).toInt()
    private var arranged = -1
    private val code = CodeView(context, modules).apply { contentDescription = "$hint: $network" }
    private val text = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(theme.title(context, network))
        if (password != null) addView(theme.body(context, password).apply { setTextColor(theme.textPrimary); letterSpacing = 0.04f }, below(6))
        addView(theme.body(context, hint), below(10))
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        addView(code)
        addView(text)
    }

    private fun below(gap: Int) = LayoutParams(-2, -2).apply { topMargin = (gap * dp).toInt() }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val tall = resources.displayMetrics.heightPixels
        val room = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) tall else MeasureSpec.getSize(heightSpec)
        val wide = w >= 320 * dp
        val side = if (wide) {
            // A phone reads it from arm's length at this size.
            minOf((152 * dp).toInt(), room).coerceAtLeast((SMALLEST * dp).toInt())
        } else {
            // What the words leave, so a small square panel shows them too, and never too small to scan.
            text.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            minOf(w, (152 * dp).toInt(), room - text.measuredHeight - gap).coerceAtLeast((SMALLEST * dp).toInt())
        }
        arrange(wide, side)
        super.onMeasure(widthSpec, heightSpec)
    }

    /** Only what's different: new layout parameters ask for another layout. */
    private fun arrange(wide: Boolean, side: Int) {
        if (side == arranged && (orientation == HORIZONTAL) == wide) return
        arranged = side
        orientation = if (wide) HORIZONTAL else VERTICAL
        code.layoutParams = LayoutParams(side, side).apply { if (!wide) gravity = Gravity.CENTER_HORIZONTAL }
        text.layoutParams = (if (wide) LayoutParams(0, -2, 1f) else LayoutParams(-1, -2)).apply { if (wide) marginStart = gap else topMargin = gap }
    }

    private companion object { const val SMALLEST = 96 }

    /** Dark on white whatever the panel's colors, because that's what cameras read, with the quiet edge the code needs. */
    private class CodeView(context: Context, private val modules: List<BooleanArray>) : View(context) {
        private val paint = Paint()

        override fun onDraw(canvas: Canvas) {
            val radius = 14 * resources.displayMetrics.density
            paint.color = WHITE
            paint.isAntiAlias = true
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
            // Whole pixels for each module: a blurred edge is what makes a camera hunt.
            val module = minOf(width, height) / (modules.size + 2 * QUIET)
            val start = (minOf(width, height) - module * modules.size) / 2
            paint.color = BLACK
            paint.isAntiAlias = false
            modules.forEachIndexed { y, row ->
                row.forEachIndexed { x, dark ->
                    if (dark) canvas.drawRect((start + x * module).toFloat(), (start + y * module).toFloat(), (start + (x + 1) * module).toFloat(), (start + (y + 1) * module).toFloat(), paint)
                }
            }
        }

        private companion object {
            const val QUIET = 4
            const val WHITE = 0xffffffff.toInt()
            const val BLACK = 0xff000000.toInt()
        }
    }
}
