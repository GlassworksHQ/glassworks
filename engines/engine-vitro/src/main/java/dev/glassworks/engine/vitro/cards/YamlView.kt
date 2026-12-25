/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.ui.setGuardedClickListener

/**
 * `ha-yaml-editor` as one that only reads has it: the lines' numbers, the text beside them, which moves sideways where it's
 * wider than the page, and in the bar over them its button to copy it all ([onCopy]). Left to right in every language.
 */
@SuppressLint("ViewConstructor")
internal class YamlView(override val ctx: VitroCardContext, onCopy: () -> Unit) : LinearLayout(ctx.context), GroupedRows, Grows {
    private val theme = ctx.theme
    private val numbers = FractionalColumn(ctx.context)
    private val lines = FractionalColumn(ctx.context)
    private val digits = mono("9", theme.secondaryTextColor).paint.measureText("9")
    private var pieces: List<YamlLines.Piece> = emptyList()
    override val end get() = this
    override val more: Boolean get() = lines.childCount < pieces.size

    init {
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
        addView(LinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            addView(FrameLayout(ctx.context).apply {
                setBackgroundColor(gutter)
                numbers.setPadding(ctx.px(5f), ctx.px(16f), ctx.px(3f), 0)
                // Between the numbers and the line at their right: where Home Assistant's editor folds, and 1 px.
                addView(numbers, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = ctx.px(FOLD + 2f) })
                addView(View(ctx.context).apply { setBackgroundColor(edge) }, FrameLayout.LayoutParams(line, MATCH_PARENT, Gravity.RIGHT))
            }, LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            addView(LinearLayout(ctx.context).apply {
                orientation = VERTICAL
                addView(View(ctx.context).apply { setBackgroundColor(edge) }, LayoutParams(MATCH_PARENT, line))
                addView(HorizontalScrollView(ctx.context).apply {
                    isHorizontalScrollBarEnabled = false
                    isFillViewport = true
                    lines.setPadding(ctx.px(6f), ctx.px(16f), ctx.px(2f), ctx.px(16f))
                    addView(lines, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LayoutParams(0, WRAP_CONTENT, 1f))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** A color the theme gives the editor alone (codemirror.ts, `haTheme`). */
    private fun own(name: String): Int? = theme.vars[name]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, theme.vars, 0)) }

    /** The same text again leaves what's there; a new one keeps as many pieces as were shown. */
    fun set(new: List<YamlLines.Piece>) {
        if (new == pieces) return
        val shown = lines.childCount.coerceIn(1, new.size)
        val same = minOf(pieces.zip(new).takeWhile { (a, b) -> a == b }.size, shown)
        pieces = new
        for (column in listOf(numbers, lines)) if (column.childCount > same) column.removeViews(same, column.childCount - same)
        val last = new.lastOrNull { p -> p.numbers.any { it != '\n' } }?.numbers?.trimEnd('\n')?.substringAfterLast('\n').orEmpty()
        numbers.minimumWidth = maxOf(ctx.px(20f), kotlin.math.ceil(digits * maxOf(last.length, 2)).toInt() + ctx.px(8f))
        while (lines.childCount < shown) grow()
    }

    override fun grow() {
        val p = pieces.getOrNull(lines.childCount) ?: return
        numbers.line(SIZE, mono(p.numbers, theme.secondaryTextColor).apply { gravity = Gravity.RIGHT; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }, tall = TALL)
        lines.line(SIZE, mono(p.text, theme.primaryTextColor), tall = TALL)
    }

    private fun mono(words: CharSequence, color: Int): TextView = cssText(ctx, SIZE, color).apply {
        cssTypeface = Typeface.MONOSPACE
        textDirection = TEXT_DIRECTION_LTR
        gravity = Gravity.LEFT
        setHorizontallyScrolling(true)
        text = words
        lineBox(ctx, this, SIZE, TALL, gecko = true)
    }

    private companion object {
        const val SIZE = 14f
        const val TALL = 1.4f

        /** `.cm-foldGutter`, whose marks aren't here (docs/vitro-differences.md). */
        const val FOLD = 10.4f
    }
}
