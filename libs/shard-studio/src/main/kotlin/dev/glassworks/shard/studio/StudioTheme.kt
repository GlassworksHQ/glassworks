/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.ShardTheme
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.roundToInt

/** The panel's look (Core's `PanelShardTheme` and `Glass`): its colours, its sizes and Inter, its typeface. */
internal class StudioTheme(private val panel: Context) : ShardTheme {
    override val regular get() = inter(400, BODY)
    override val medium get() = inter(500, BUTTON)
    override val bold get() = inter(700, TITLE)
    override val textPrimary = TEXT
    override val textSecondary = MUTED
    override val surface = GROUND
    override val accent = 0xff38bdf8.toInt()
    override val positive = 0xff34d399.toInt()
    override val negative = 0xfffb7185.toInt()
    override val cornerRadiusPx get() = CARD_RADIUS * dp(panel)
    override val buttonHeightPx get() = button(panel, "", ButtonKind.PRIMARY).apply { measure(0, 0) }.measuredHeight

    override fun title(context: Context, text: String) = label(context, text, TITLE, TEXT, 300).apply { letterSpacing = -0.02f; setTag(ROLE, Style(this, TITLE)) }
    override fun body(context: Context, text: String) = label(context, text, BODY, MUTED, 400).apply { setTag(ROLE, Style(this, BODY)) }

    override fun button(context: Context, text: String, kind: ButtonKind): TextView {
        val fill = when (kind) {
            ButtonKind.PRIMARY -> TEXT
            ButtonKind.POSITIVE -> positive
            ButtonKind.NEGATIVE -> negative
            ButtonKind.QUIET -> RAISED
        }
        val quiet = kind == ButtonKind.QUIET
        return label(context, text, BUTTON, if (quiet) TEXT else GROUND, 500).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor(fill)
                if (quiet) setStroke(dp(context).roundToInt().coerceAtLeast(1), EDGE)
            }
            val x = (26 * dp(context)).toInt()
            val y = (15 * dp(context)).toInt()
            setPadding(x, y, x, y)
            isClickable = true
            isFocusable = true
            setTag(ROLE, Style(this, BUTTON))
        }
    }

    private class Style(view: TextView, val role: Float) {
        val size = view.textSize
        val face = view.typeface
        val spacing = view.letterSpacing
        val height = view.minimumHeight
        val padding = Rect(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
    }

    /** Only resize text made by the theme, and only in the preview card. */
    fun onCard(view: View) {
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) onCard(view.getChildAt(i))
            return
        }
        if (view !is TextView) return
        val original = view.getTag(ROLE) as? Style ?: return
        val sp = if (original.role == TITLE) 18f else 14f
        if (view.textSize == original.size) view.textSize = sp
        if (view.typeface === original.face) {
            view.typeface = inter(when (original.role) { TITLE -> 600; BUTTON -> 500; else -> 400 }, sp)
        }
        if (original.role == TITLE && view.letterSpacing == original.spacing) view.letterSpacing = -0.016f
        if (original.role == BUTTON) {
            if (view.minimumHeight == original.height) view.minimumHeight = (44 * dp(view.context)).toInt()
            val p = original.padding
            if (p.left == view.paddingLeft && p.top == view.paddingTop && p.right == view.paddingRight && p.bottom == view.paddingBottom) {
                val x = (14 * dp(view.context)).toInt()
                val y = (10 * dp(view.context)).toInt()
                view.setPadding(x, y, x, y)
            }
        }
    }

    fun heading(context: Context, text: String) = label(context, text, 14f, MUTED, 500)

    fun cross(context: Context) = label(context, "×", 22f, MUTED, 300).apply {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        minimumWidth = (44 * dp(context)).toInt()
        minimumHeight = minimumWidth
        contentDescription = "Close"
    }

    private fun label(context: Context, value: String, sp: Float, color: Int, weight: Int) = TextView(context).apply {
        text = value
        textSize = sp
        typeface = inter(weight, sp)
        includeFontPadding = false
        setTextColor(color)
    }

    companion object {
        private const val ROLE = 0x7f_ff_00_02
        const val CARD_RADIUS = 24f
        const val GROUND = 0xff0a0b0f.toInt()
        const val EDGE = 0x1affffff
        private const val TEXT = 0xfff4f4f5.toInt()
        private const val MUTED = 0xffa1a1aa.toInt()
        private const val RAISED = 0x14ffffff
        private const val TITLE = 26f
        private const val BODY = 19f
        private const val BUTTON = 16f

        fun dp(context: Context) = context.resources.displayMetrics.density

        private val faces = HashMap<String, Typeface>()
        private val file: ByteBuffer by lazy {
            val bytes = checkNotNull(StudioTheme::class.java.getResourceAsStream("/dev/glassworks/shard/studio/inter.ttf")) { "Studio was built without Inter" }
                .use { it.readBytes() }
            ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { flip() }
        }

        /** Inter at [weight], its optical size following [sp] as the panel's does. */
        private fun inter(weight: Int, sp: Float): Typeface {
            val axes = String.format(Locale.ROOT, "'wght' %d, 'opsz' %d", weight, sp.roundToInt().coerceIn(14, 32))
            return faces.getOrPut(axes) {
                val font = Font.Builder(file).setWeight(weight).setFontVariationSettings(axes).build()
                Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).setSystemFallback("sans-serif")
                    .setStyle(FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT)).build()
            }
        }

        /** The brand's ground, and what stands for the dashboard on it. */
        fun card(radius: Float, dp: Float, fill: Int = Color.TRANSPARENT) = GradientDrawable().apply {
            cornerRadius = radius * dp
            setColor(fill)
            setStroke(dp.roundToInt().coerceAtLeast(1), EDGE)
        }
    }
}
