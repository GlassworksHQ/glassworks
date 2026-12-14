/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.TextView

/**
 * Test hosts have no Core resources. Use the dark panel palette with system fonts, and defer Android
 * access so even a plain JVM fake can read the colours without supplying an Android context.
 */
internal class TestHostTheme(private val host: ShardContext) : ShardTheme {
    override val regular: Typeface get() = Typeface.DEFAULT
    override val medium: Typeface get() = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    override val bold: Typeface get() = Typeface.DEFAULT_BOLD
    override val textPrimary = 0xfff4f4f5.toInt()
    override val textSecondary = 0xffa1a1aa.toInt()
    override val surface = 0xff0a0b0f.toInt()
    override val accent = 0xff38bdf8.toInt()
    override val positive = 0xff34d399.toInt()
    override val negative = 0xfffb7185.toInt()
    override val cornerRadiusPx get() = 24f * host.appContext.resources.displayMetrics.density
    override val buttonHeightPx get() = button(host.appContext, "", ButtonKind.PRIMARY).apply { measure(0, 0) }.measuredHeight

    override fun title(context: Context, text: String) = label(context, text, 26f, textPrimary)
    override fun body(context: Context, text: String) = label(context, text, 19f, textSecondary)

    override fun button(context: Context, text: String, kind: ButtonKind): TextView {
        val fill = when (kind) {
            ButtonKind.PRIMARY -> textPrimary
            ButtonKind.POSITIVE -> positive
            ButtonKind.NEGATIVE -> negative
            ButtonKind.QUIET -> 0x14ffffff
        }
        return label(context, text, 16f, if (kind == ButtonKind.QUIET) textPrimary else surface).apply {
            typeface = medium
            gravity = Gravity.CENTER
            val dp = resources.displayMetrics.density
            val xPad = (26 * dp).toInt()
            val yPad = (15 * dp).toInt()
            setPadding(xPad, yPad, xPad, yPad)
            background = GradientDrawable().apply { cornerRadius = 999f; setColor(fill) }
            isClickable = true
            isFocusable = true
        }
    }

    private fun label(context: Context, value: String, sp: Float, color: Int) = TextView(context).apply {
        text = value
        textSize = sp
        typeface = regular
        includeFontPadding = false
        setTextColor(color)
    }
}
