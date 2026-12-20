/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.TextView
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.ShardTheme

/**
 * A [ShardTheme] for tests: the panel's dark palette with system fonts. The panel supplies its real theme; this one only
 * has to make views a test can measure and read.
 *
 * @param context Measures dimensions in its display's density.
 */
public class FakeShardTheme(private val context: Context) : ShardTheme {
    /** The system's regular typeface. */
    override val regular: Typeface get() = Typeface.DEFAULT

    /** The system's medium typeface. */
    override val medium: Typeface get() = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    /** The system's bold typeface. */
    override val bold: Typeface get() = Typeface.DEFAULT_BOLD

    /** Near white. */
    override val textPrimary: Int = 0xfff4f4f5.toInt()

    /** Grey. */
    override val textSecondary: Int = 0xffa1a1aa.toInt()

    /** Near black. */
    override val surface: Int = 0xff0a0b0f.toInt()

    /** Sky blue. */
    override val accent: Int = 0xff38bdf8.toInt()

    /** Green. */
    override val positive: Int = 0xff34d399.toInt()

    /** Rose. */
    override val negative: Int = 0xfffb7185.toInt()

    /** 24 dp. */
    override val cornerRadiusPx: Float get() = 24f * context.resources.displayMetrics.density

    /** A single-line [button]'s measured height. */
    override val buttonHeightPx: Int
        get() = button(context, "", ButtonKind.PRIMARY).apply { measure(0, 0) }.measuredHeight

    /** A title. */
    override fun title(context: Context, text: String): TextView = label(context, text, 26f, textPrimary)

    /** Body text. */
    override fun body(context: Context, text: String): TextView = label(context, text, 19f, textSecondary)

    /** A pill-shaped button of [kind]. */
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
            setPadding((26 * dp).toInt(), (15 * dp).toInt(), (26 * dp).toInt(), (15 * dp).toInt())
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
