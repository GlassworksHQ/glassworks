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
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import kotlin.math.ceil

/**
 * `ha-alert` (error by default): 8 px around, its type's color at 12 % over it (4 px corners), the type's 24 px icon in
 * that color, and its 14 px text 8 px from the icon on GeckoView's normal lines, broken inside a word too wide for one.
 */
internal class HaAlert(private val ctx: VitroCardContext, private val type: String = "error", weight: Int = Inter.REGULAR) : MirrorLinearLayout(ctx.context) {
    // `ha-alert`'s icon (`color:`) and tint (`::after { background-color: }`) for its type: info, warning, error, success.
    private val severityColor get() = when (type) {
        "info" -> ctx.liveColor("info-color")
        "warning" -> ctx.liveColor("warning-color")
        "success" -> ctx.liveColor("success-color")
        "error" -> ctx.liveColor("error-color")
        else -> 0
    }
    private val severityFill get() = when (type) {
        "info" -> ctx.livePaint("info-color")
        "warning" -> ctx.livePaint("warning-color")
        "success" -> ctx.livePaint("success-color")
        "error" -> ctx.livePaint("error-color")
        else -> 0
    }
    private val icon = when (type) {
        "info" -> "mdi:information-outline"
        "warning" -> "mdi:alert-outline"
        "success" -> "mdi:checkbox-marked-circle-outline"
        "error" -> "mdi:alert-circle-outline"
        else -> null
    }
    /** The page's text size, `--ha-font-size-m`. */
    private val words = ctx.pageSize(PageSize.M)

    // `.main-content`'s 14 px text, wrapped where GeckoView breaks it ([GeckoWrapText]): at a narrow card the alert's
    // lines break as HA's do ("Unable to load" / "history:"), where Android's StaticLayout breaks a line earlier.
    private val text = GeckoWrapText(ctx.context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, words * ctx.theme.fontScale)
        setTextColor(ctx.cardInk)
        pageFont(ctx, weight)
        includeFontPadding = false
        // `.main-content { overflow-wrap: anywhere; word-break: break-word }`: a word wider than the line (a URL, a
        // path, an error code at a narrow card) breaks inside, never cut with an "…".
        breakWord = true
    }

    private var bodyView: TextView = text

    private val sign = MdiIconView(ctx.context).apply {
        val path = this@HaAlert.icon
        if (path != null) setIcon(path, severityColor) else visibility = INVISIBLE
    }

    private var forceLtr = false
    override val mirrors: Boolean get() = !forceLtr && super.mirrors

    /**
     * For a notice Home Assistant doesn't have, in a place that may be lower than its words: there they have the whole
     * width, without the icon, and are as much smaller as they need to be, 10 px at the least.
     */
    var fits = false

    /** The size the words have now, CSS px, and the place it was found for. */
    private var size = words
    private var fittedFor: Pair<Int, Int>? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val place = widthMeasureSpec to heightMeasureSpec
        if (fits && place != fittedFor && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            fittedFor = place
            for (css in floatArrayOf(words, words * 12f / 14f, words * 10f / 14f)) {
                resize(css)
                lay(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                if (measuredHeight <= MeasureSpec.getSize(heightMeasureSpec)) break
            }
        }
        lay(widthMeasureSpec, heightMeasureSpec)
    }

    private fun resize(css: Float) {
        if (css == size) return
        size = css
        val whole = css == words
        sign.visibility = if (whole) VISIBLE else GONE
        val over = ctx.px(if (whole) 8f else 2f)
        setPadding(ctx.px(8f), over, ctx.px(8f), over)
        (text.layoutParams as LayoutParams).apply {
            marginStart = if (whole) ctx.px(8f) else 0
            marginEnd = marginStart
            resolveLayoutDirection(this@HaAlert.layoutDirection)
        }
        text.pageTextSize(ctx, css)
        write(contentDescription.toString())
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f))
        // `.issue-type::after`: the 12 % tint is a positioned layer, painted over the alert's text and icon, not under
        // them (what overlaps the alert, a narrow card's value, is tinted with it too).
        if (icon != null) foreground = GradientDrawable().apply {
            cornerRadius = 4f * ctx.dp
            setColor(inkOpacity(severityFill, 0.12f))
        }
        ctx.onColors(this) {
            text.setTextColor(ctx.cardInk)
            if (bodyView !== text) bodyView.setTextColor(ctx.secondaryInk)
            if (icon != null) {
                sign.tintColor = severityColor
                (foreground as? GradientDrawable)?.setColor(inkOpacity(severityFill, 0.12f))
            }
        }
        // `this@HaAlert`: inside `apply`, `icon` is MdiIconView's own (its "home" default), not the alert's type icon.
        addView(sign, LayoutParams(ctx.px(24f), ctx.px(24f)))
        addView(text, LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = ctx.px(8f)
            marginEnd = ctx.px(8f)
        })
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun lay(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // In HA's ha-alert, `.main-content` sits inside `.content { display: flex }` with `min-width: auto`
        // (its min-content width: the widest single character under `overflow-wrap: anywhere`), so on a very
        // narrow card it refuses to shrink below its widest glyph and eats into its end margin instead.
        if (bodyView.parent === this && sign.visibility == VISIBLE && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val lp = bodyView.layoutParams as LayoutParams
            val endDefault = ctx.px(8f)
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val avail = width - paddingLeft - paddingRight - ctx.px(24f) - lp.marginStart - endDefault
            val needed = if (avail > 0 && avail < ctx.px(24f)) ceil(maxGlyphAdvancePx()).toInt() else 0
            val end = if (needed > avail) (endDefault - (needed - avail)).coerceAtLeast(0) else endDefault
            // In a description, break at the CSS minimum before rounding the icon, two paddings and two
            // margins separately. At 213 dpi the five integer widths leave almost four extra pixels.
            val room = width - (24f + 4 * 8f) * ctx.dp
            (bodyView as? TodoText)?.wrap = if (needed > 0 && room < needed) TodoText.Wrap.ALERT_MINIMUM else TodoText.Wrap.ALERT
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

    /** The color of a message that has one of its own (an `.error` inside the alert). */
    fun setInk(color: Int) = text.setTextColor(color)

    fun bind(message: String) {
        fittedFor = null
        if (pageRtl(this)) {
            // .ltr moves the icon, but --float-start still comes from the page. Before 2027.1
            // the empty title alone decided. Re-evaluate both sides when this view is reused.
            forceLtr = !HaRelease.has(HaChange.ALERT_MESSAGE_DIRECTION, ctx.haConfig()) ||
                !MarkdownAlerts.messageRtl(message)
            layoutDirection = if (forceLtr) LAYOUT_DIRECTION_LTR else LAYOUT_DIRECTION_INHERIT
            text.alignLtrRight = forceLtr
            text.pageParagraph = !forceLtr
            text.gravity = Gravity.RIGHT
            (text.layoutParams as LayoutParams).apply {
                width = if (forceLtr) WRAP_CONTENT else 0
                weight = if (forceLtr) 0f else 1f
            }
        }
        write(message)
        contentDescription = message
    }

    internal fun refreshLines() {
        fittedFor = null
        if (text.parent != null) write(text.wholeText.toString())
    }

    private fun write(message: String) {
        // `.main-content { line-height: normal }`: each line as tall as GeckoView lays Roboto's normal line out
        // ([CssLineBoxSpan.normalLine], about 1.33 em), not Android's own spacing.
        val fm = text.paint.fontMetrics
        val (line, above) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, text.textSize)
        text.text = SpannableString(message).apply {
            setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, line - above)), 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
    }

    /**
     * Styled inline Markdown body inside a to-do description (`12 px`, `--secondary-text-color`, normal line height).
     * Uses [TodoText] instead of [GeckoWrapText] so sub-range spans (bold,
     * strikethrough, clickable links, inline code, task checkboxes) and explicit line breaks survive layout.
     */
    fun bindDescription(body: CharSequence, sizeCss: Float, color: Int, scale: Float, rendererForRow: () -> MarkdownRenderer) {
        val styled = TodoText(ctx.context).apply {
            wrap = TodoText.Wrap.ALERT
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeCss * scale)
            setTextColor(color)
            pageFont(ctx, Inter.REGULAR)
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
        if (!styled.bindTodoImages(ctx, body, line, above, rendererForRow)) {
            val sb = SpannableStringBuilder(body)
            sb.setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, line - above)), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            styled.text = sb
        }
        val spans = (body as? Spanned)?.getSpans(0, body.length, MdLinkSpan::class.java)
        if (!spans.isNullOrEmpty()) styled.setOnTouchListener(MdLinkSpan.Touch())
        val desc = styled.contentDescription ?: MdCheckboxSpan.describe(body) ?: body.toString()
        styled.contentDescription = desc
        contentDescription = desc
    }

    /** A slotted body keeps its own text views and links. Only an untitled alert centers the icon. */
    fun bindSlot(body: LinearLayout, titled: Boolean, ltr: Boolean) {
        forceLtr = ltr
        if (ltr) layoutDirection = LAYOUT_DIRECTION_LTR
        if (titled) (sign.layoutParams as LayoutParams).gravity = Gravity.TOP
        removeView(text)
        // On an RTL page a Latin (or absent) title puts the icon on the left, but --float-start is still
        // right. Flex sizes the text column to its widest line, so short text stays beside the icon.
        val shrink = ltr && pageRtl(this)
        addView(body, LayoutParams(if (shrink) WRAP_CONTENT else 0, WRAP_CONTENT, if (shrink) 0f else 1f).apply {
            marginStart = ctx.px(8f)
            marginEnd = ctx.px(8f)
        })
    }

    /** The alert's slot as Markdown (`<ha-markdown>` inside the alert), in place of its plain text. */
    fun bindMarkdown(markdown: String, renderer: MarkdownRenderer) {
        val body = LinearLayout(ctx.context).apply { orientation = VERTICAL }
        // Release notes set ha-markdown.content. Its shadow text is absent from the alert slot's
        // node.textContent, so even January sees a neutral slot. Markdown has its own direction.
        bindSlot(body, titled = false, ltr = true)
        val root = renderer.defaultRootStyle().apply {
            lineHeight = -1f
            lineHeightFactor = -1f
        }
        renderer.render(markdown, body, root, MdSheet.EMPTY, breaks = false)
        contentDescription = markdown
    }
}
