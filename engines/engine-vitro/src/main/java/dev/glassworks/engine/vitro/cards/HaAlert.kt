/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.ui.Inter
import kotlin.math.ceil

/**
 * `ha-alert` (error by default): 8 px around, its type's color at 12 % over it (4 px corners), the type's 24 px icon in
 * that color, and its 14 px text 8 px from the icon on GeckoView's normal lines, broken inside a word too wide for one.
 */
internal class HaAlert(private val ctx: VitroCardContext, type: String = "error") : MirrorLinearLayout(ctx.context) {
    // `ha-alert`'s icon and tint for its type: info, warning, error (and success).
    private val error = when (type) {
        "info" -> ctx.theme.color("info-color")
        "warning" -> ctx.theme.color("warning-color")
        "success" -> ctx.theme.color("success-color")
        else -> ctx.theme.color("error-color")
    }
    private val icon = when (type) {
        "info" -> "mdi:information-outline"
        "warning" -> "mdi:alert-outline"
        "success" -> "mdi:checkbox-marked-circle-outline"
        else -> "mdi:alert-circle-outline"
    }
    // `.main-content`'s 14 px text, wrapped where GeckoView breaks it ([GeckoWrapText]): at a narrow card the alert's
    // lines break as HA's do ("Unable to load" / "history:"), where Android's StaticLayout breaks a line earlier.
    private val text = GeckoWrapText(ctx.context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f * ctx.theme.fontScale)
        setTextColor(ctx.theme.primaryTextColor)
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, 14f)
        includeFontPadding = false
        // `.main-content { overflow-wrap: anywhere; word-break: break-word }`: a word wider than the line (a URL, a
        // path, an error code at a narrow card) breaks inside, never cut with an "…".
        breakWord = true
    }

    private var bodyView: TextView = text

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f))
        // `.issue-type::after`: the 12 % tint is a positioned layer, painted over the alert's text and icon, not under
        // them (what overlaps the alert, a narrow card's value, is tinted with it too).
        foreground = GradientDrawable().apply {
            cornerRadius = 4f * ctx.dp
            setColor(CardSurface.withAlpha(error, 0.12f))
        }
        // `this@HaAlert`: inside `apply`, `icon` is MdiIconView's own (its "home" default), not the alert's type icon.
        addView(MdiIconView(ctx.context).apply { setIcon(this@HaAlert.icon, error) }, LayoutParams(ctx.px(24f), ctx.px(24f)))
        addView(text, LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = ctx.px(8f)
            marginEnd = ctx.px(8f)
        })
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // In HA's ha-alert, `.main-content` sits inside `.content { display: flex }` with `min-width: auto`
        // (its min-content width: the widest single character under `overflow-wrap: anywhere`), so on a very
        // narrow card it refuses to shrink below its widest glyph and eats into its end margin instead.
        if (bodyView.parent === this && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val lp = bodyView.layoutParams as LayoutParams
            val endDefault = ctx.px(8f)
            val avail = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - ctx.px(24f) - lp.marginStart - endDefault
            val needed = if (avail > 0 && avail < ctx.px(24f)) ceil(maxGlyphAdvancePx()).toInt() else 0
            val end = if (needed > avail) (endDefault - (needed - avail)).coerceAtLeast(0) else endDefault
            if (lp.marginEnd != end) {
                lp.marginEnd = end
                lp.resolveLayoutDirection(layoutDirection)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun maxGlyphAdvancePx(): Float {
        val s = (bodyView as? GeckoWrapText)?.wholeText ?: bodyView.text ?: return 0f
        if (s.isEmpty()) return 0f
        val p = bodyView.paint
        var best = 0f
        var i = 0
        while (i < s.length) {
            val next = Character.offsetByCodePoints(s, i, 1)
            val ch = s[i]
            if (ch != '\n' && ch != ' ' && ch != '\t' && ch != '\uFEFF') {
                val w = p.measureText(s, i, next)
                if (w > best) best = w
            }
            i = next
        }
        return best
    }

    fun bind(message: String) {
        // `.main-content { line-height: normal }`: each line as tall as GeckoView lays Roboto's normal line out
        // ([CssLineBoxSpan.normalLine], about 1.33 em), not Android's own spacing.
        val fm = text.paint.fontMetrics
        val (line, above) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, text.textSize)
        text.text = SpannableString(message).apply {
            setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, line - above)), 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
        contentDescription = message
    }

    /**
     * Styled inline Markdown body inside a to-do description (`12 px`, `--secondary-text-color`, normal line height).
     * Uses a plain `TextView` with simple greedy wrapping instead of [GeckoWrapText] so sub-range spans (bold,
     * strikethrough, clickable links, inline code, task checkboxes) and explicit line breaks survive layout.
     */
    fun bindDescription(body: CharSequence, sizeCss: Float, color: Int, scale: Float) {
        val styled = TextView(ctx.context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeCss * scale)
            setTextColor(color)
            cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, sizeCss)
            includeFontPadding = false
            breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
            hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        }
        val at = indexOfChild(bodyView)
        removeView(bodyView)
        addView(styled, at, LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = ctx.px(8f)
            marginEnd = ctx.px(8f)
        })
        bodyView = styled
        val fm = styled.paint.fontMetrics
        val (line, above) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, styled.textSize)
        val sb = SpannableStringBuilder(body)
        sb.setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, line - above)), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        styled.text = sb
        val spans = (body as? Spanned)?.getSpans(0, body.length, MdLinkSpan::class.java)
        if (!spans.isNullOrEmpty()) styled.setOnTouchListener(MdLinkSpan.Touch())
        val desc = MdCheckboxSpan.describe(body) ?: body.toString()
        styled.contentDescription = desc
        contentDescription = desc
    }

    /** The alert's slot as Markdown (`<ha-markdown>` inside the alert), in place of its plain text. */
    fun bindMarkdown(markdown: String, renderer: MarkdownRenderer) {
        val body = LinearLayout(ctx.context).apply { orientation = VERTICAL }
        val at = indexOfChild(text)
        removeView(text)
        addView(body, at, LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = ctx.px(8f)
            marginEnd = ctx.px(8f)
        })
        val root = renderer.defaultRootStyle().apply {
            lineHeight = -1f
            lineHeightFactor = -1f
        }
        renderer.render(markdown, body, root, MdSheet.EMPTY, breaks = false)
        contentDescription = markdown
    }
}
