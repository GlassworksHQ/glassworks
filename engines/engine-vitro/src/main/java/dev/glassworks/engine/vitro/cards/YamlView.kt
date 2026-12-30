/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import kotlin.math.ceil

/**
 * `ha-yaml-editor` as one that only reads has it: the lines' numbers, the text beside them, which moves sideways where it's
 * wider than the page, and in the bar over them its button to copy it all ([onCopy]). Left to right in every language. Only what's
 * near the screen is there ([show], [PieceColumn]).
 */
@SuppressLint("ViewConstructor")
internal class YamlView(override val ctx: VitroCardContext, onCopy: () -> Unit) : LinearLayout(ctx.context), GroupedRows {
    private val theme = ctx.theme
    private var pieces: List<YamlLines.Piece> = emptyList()
    private val rowPx = SIZE * TALL * ctx.dp * theme.fontScale
    internal val numbers = PieceColumn(ctx.context, rowPx) { i ->
        mono(pieces[i].numbers, theme.secondaryTextColor).apply { gravity = Gravity.RIGHT; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    }
    internal val lines = PieceColumn(ctx.context, rowPx) { i -> mono(pieces[i].text, theme.primaryTextColor) }
    private val digit: Float

    /** `.cm-foldGutter`, whose marks aren't here (docs/vitro-differences.md): as wide as one, in the font that has it, and 1 px each side. */
    private val fold: Float

    init {
        // Unrounded, as GeckoView has them: Paint.measureText rounds up to a whole px.
        val paint = mono("9", theme.secondaryTextColor).paint
        digit = Layout.getDesiredWidth("9", paint)
        fold = Layout.getDesiredWidth("\u203a", paint) + 2f * ctx.dp
        orientation = VERTICAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        val corner = 4f * ctx.dp
        val top = floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f)
        background = GradientDrawable().apply { cornerRadii = top; setColor(own("code-editor-background-color") ?: theme.plainCardColor) }
        val gutter = own("code-editor-gutter-color") ?: theme.secondaryBackgroundColor
        addView(FrameLayout(ctx.context).apply {
            background = GradientDrawable().apply { cornerRadii = top; setColor(gutter) }
            addView(FrameLayout(ctx.context).apply {
                val icon = MdiIconView(ctx.context).apply {
                    setIcon("mdi:content-copy", theme.secondaryTextColor)
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(icon, FrameLayout.LayoutParams(ctx.px(18f), ctx.px(18f), Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply { rightMargin = ctx.px(7f) })
                applyHaRipple(this, 4f * ctx.dp, theme.dark)
                VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.components.yaml-editor.copy_to_clipboard"))
                setGuardedClickListener { onCopy() }
            }, FrameLayout.LayoutParams(ctx.px(48f), MATCH_PARENT, Gravity.RIGHT))
        }, LayoutParams(MATCH_PARENT, ctx.px(28f)))
        val edge = theme.secondaryTextColor
        numbers.setBackgroundColor(gutter)
        addView(LinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            addView(numbers, LayoutParams(0, MATCH_PARENT))
            addView(View(ctx.context).apply { setBackgroundColor(edge) }, LayoutParams(line, MATCH_PARENT))
            addView(LinearLayout(ctx.context).apply {
                orientation = VERTICAL
                addView(View(ctx.context).apply { setBackgroundColor(edge) }, LayoutParams(MATCH_PARENT, line))
                addView(HorizontalScrollView(ctx.context).apply {
                    isHorizontalScrollBarEnabled = false
                    isFillViewport = true
                    addView(lines, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LayoutParams(0, WRAP_CONTENT, 1f))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        lines.before = 6f * ctx.dp
        lines.after = 2f * ctx.dp
        for (column in listOf(numbers, lines)) { column.over = 16f * ctx.dp; column.under = 16f * ctx.dp }
    }

    /** A color the theme gives the editor alone (codemirror.ts, `haTheme`). */
    private fun own(name: String): Int? = theme.vars[name]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, theme.vars, 0)) }

    /** The same text again leaves what's there, and of a new one the pieces that are the same. */
    fun set(new: List<YamlLines.Piece>) {
        if (new == pieces) return
        val same = pieces.zip(new).takeWhile { (a, b) -> a == b }.size
        pieces = new
        val rows = new.map { it.rows }
        // `.cm-lineNumbers`: 5 px, the longest number, 3 px, at least 20 px in all; then where Home Assistant's editor folds, 1 px, and the edge.
        val number = digit * new.maxOf { it.widestNumber }
        val column = maxOf(20f * ctx.dp, 8f * ctx.dp + number)
        numbers.before = column - 3f * ctx.dp - ceil(number)
        numbers.set(rows, ceil(number).toInt(), same) { false }
        val gutter = Math.round(column + fold + ctx.dp + line) - line
        if (numbers.layoutParams.width != gutter) numbers.layoutParams = numbers.layoutParams.apply { width = gutter }
        lines.set(rows, ceil(digit * new.maxOf { it.widest }).toInt(), same) { !new[it].plain }
    }

    /** What's near the screen, from [from] to [to] in its own px. */
    fun show(from: Int, to: Int) {
        val bar = ctx.px(28f)
        numbers.show(from - bar, to - bar)
        lines.show(from - bar - line, to - bar - line)
    }

    private fun mono(words: CharSequence, color: Int): TextView = cssText(ctx, SIZE, color, view = PieceText(ctx.context)).apply {
        cssTypeface = Typeface.MONOSPACE
        textDirection = TEXT_DIRECTION_LTR
        gravity = Gravity.LEFT
        setHorizontallyScrolling(true)
        text = words
        lineBox(ctx, this, SIZE, TALL, gecko = true)
    }

    private class PieceText(context: Context) : GeckoCutText(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            measured += lineCount
        }
    }

    companion object {
        private const val SIZE = 14f
        private const val TALL = 1.4f

        /** Tests: how many lines were laid out, each time they were. */
        internal var measured = 0
    }
}
