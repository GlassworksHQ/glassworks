/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.TextView
import dev.glassworks.engine.vitro.compat.MushroomTitleCss
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.FollowsViewport
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.styleVars
import dev.glassworks.engine.vitro.ui.viewport
import java.util.Locale
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.engine.vitro.ui.nextChevron
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface

/**
 * `custom:mushroom-title-card`, as Mushroom 5 draws it: no card surface, `--title-padding` (24 12 8) around a 24 px /
 * 400 title on a 32 px line (-0.288 px letter spacing) and a 16 px / 400 subtitle in the secondary color on a 24 px
 * line, 8 px apart (`--title-spacing`). Each can come from the theme's `--mush-title-*` / `--mush-subtitle-*`
 * variables, and from a `card_mod` ([MushroomTitleStyle]); `alignment` aligns the
 * text; a tap action puts a chevron after its line. Both lines may be templates, and wrap (`white-space: pre-wrap`); a word
 * wider than the card runs past its edge ([WholeWordText]).
 */
internal class MushroomTitleCardView(private val ctx: VitroCardContext, private val config: CardConfig) : CssColumn(ctx.context), FollowsViewport {
    private val basePad: FloatArray
    private val spacingCss: Float
    private val alignment = config.raw.optString("alignment", "")

    /** A template this card follows: one of a line's texts, or its card_mod sheet. */
    private class Bound(val line: Boolean, val start: () -> (() -> Unit)) {
        var stop: (() -> Unit)? = null
    }
    private val bounds = ArrayList<Bound>()
    private val restyle = ArrayList<(MushroomTitleStyle) -> Unit>()
    private var live = true

    /** The card_mod sheet the lines were built with, whether it sets a non-auto height, and each line's template text. */
    private var shownCss: String? = null
    private var explicitCardHeight = false
    private var askPage = false
    private var shownViewport: Pair<Float, Float>? = null
    private val texts = HashMap<String, String>()

    /** A line of text, exact, device px ([MushroomTitleStyle.linePx]), as the last [lineView] showed it. */
    private val linePx = HashMap<View, Float>()

    /** True while an applied card_mod length depends on the viewport (`vw`/`vh`, #4199; tests). */
    internal val followsPageSize: Boolean get() = askPage

    init {
        // Bound from the build: a view dropped without ever being attached (never detached) ends them then.
        endOnDrop(::endAll)
        clipChildren = false
        clipToPadding = false
        val vars = ctx.theme.vars
        basePad = paddingDp(vars["mush-title-padding"], dev.glassworks.engine.vitro.theme.CssLength.HA_ROOT_FONT_PX * ctx.theme.fontScale)
            ?: floatArrayOf(24f, 12f, 8f, 12f)
        spacingCss = dp("mush-title-spacing", 8f)
        val css = ThemeResolver.cardModStyleString(config.raw.optJSONObject("card_mod"))
        if (css != null && ("{{" in css || "{%" in css)) {
            showLines(null)
            bind(line = false) { ctx.subscribeCardModTemplate(css, config.source) { if (live && it != shownCss.orEmpty()) showLines(it) } }
        } else showLines(css)
    }

    /** The lines and the padding, with the card_mod sheet [css]; again for each new answer of a templated one. */
    private fun showLines(css: String?) {
        if (css == null && ctx.scope.ownColors) ctx.scope.colors?.claimSubscription()
        shownCss = css
        shownViewport = ctx.viewport.widthCss to ctx.viewport.heightCss
        explicitCardHeight = !css.isNullOrBlank() && ThemeResolver.parseCardMod(css, ctx.styleVars(), ctx.theme)
            .fixedHeight?.trim()?.lowercase(Locale.ROOT)?.let { it != "auto" } == true
        bounds.filter { it.line }.forEach { end(it); bounds -= it }
        restyle.clear()
        removeAllViews()
        linePx.clear()
        val style = MushroomTitleStyle(ctx, css)
        val vars = ctx.theme.vars
        applyPadding(style)
        val byHand = rtlByHand(this)
        val gravityX = when (alignment) {
            "center" -> Gravity.CENTER_HORIZONTAL
            "end" -> if (byHand) Gravity.LEFT else Gravity.END
            else -> if (byHand) Gravity.RIGHT else Gravity.START
        }
        val title = config.raw.truthyText("title").orEmpty()
        val subtitle = config.raw.truthyText("subtitle").orEmpty()
        val lines = buildList {
            if (title.isNotEmpty()) add(line(style, MushroomTitleCss.Part.TITLE, title, "title_tap_action", TitleText(dp("mush-title-font-size", 24f), weightOf(vars["mush-title-font-weight"]),
                dp("mush-title-line-height", 32f), colorOf(vars["mush-title-color"]) ?: ctx.theme.primaryTextColor,
                dp("mush-title-letter-spacing", -0.288f, allowNegative = true))))
            if (subtitle.isNotEmpty()) add(line(style, MushroomTitleCss.Part.SUBTITLE, subtitle, "subtitle_tap_action", TitleText(dp("mush-subtitle-font-size", 16f), weightOf(vars["mush-subtitle-font-weight"]),
                dp("mush-subtitle-line-height", 24f), colorOf(vars["mush-subtitle-color"]) ?: ctx.theme.secondaryTextColor,
                dp("mush-subtitle-letter-spacing", 0f, allowNegative = true))))
        }
        for (line in lines) addView(lineView(line, gravityX), ctx.cssRow(MATCH_PARENT))
        askPage = style.askPage
    }

    private fun applyPadding(style: MushroomTitleStyle) {
        val inner = style.padding(basePad)
        cssPadding(ctx, ctx.px(inner[3]), inner[0], ctx.px(inner[1]), inner[2])
    }

    override fun viewportChanged() {
        if (!askPage) return
        val size = ctx.viewport.widthCss to ctx.viewport.heightCss
        if (shownViewport == size) return
        shownViewport = size
        val style = MushroomTitleStyle(ctx, shownCss)
        applyPadding(style)
        restyle.forEach { it(style) }
        askPage = style.askPage
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Mushroom inserts spacing only between rendered lines. Either template can change independently.
        if (childCount == 2) {
            val first = getChildAt(0)
            val both = first.visibility == VISIBLE && getChildAt(1).visibility == VISIBLE
            (first.layoutParams as RowParams).apply {
                bottomMargin = if (both) ctx.px(spacingCss) else 0
                lostBelowPx = if (both) spacingCss * ctx.dp - bottomMargin else 0f
            }
        }
        // Mushroom 5.3.0 `utils/card-styles.ts`: `ha-card { height: auto }` outside `:host([layout="grid"])`,
        // unless `card_mod` sets an explicit non-`auto` height (#4234).
        val heightSpec = if (ctx.cardLayout == "grid" || explicitCardHeight) heightMeasureSpec else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        super.onMeasure(widthMeasureSpec, heightSpec)
    }

    /** Each of its wrapped lines at the `line-height`, where the view's own box rounds every one up. */
    override fun exactOf(c: View): Double =
        linePx[c]?.let { it.toDouble() * (c as TextView).lineCount.coerceAtLeast(1) } ?: super.exactOf(c)

    private fun dp(name: String, default: Float, allowNegative: Boolean): Float =
        ctx.theme.vars[name]?.let { ThemeResolver.parseDimensionDp(it, Float.NaN) }
            ?.takeIf { !it.isNaN() && (allowNegative || it >= 0f) } ?: default

    private fun dp(name: String, default: Float): Float =
        ctx.theme.vars[name]?.let { ThemeResolver.parseDimensionDp(it, -1f) }?.takeIf { it >= 0f } ?: default

    private fun line(style: MushroomTitleStyle, part: MushroomTitleCss.Part, text: String, actionKey: String, own: TitleText) =
        Line(part, text, actionKey, own, style.text(part, own))

    /** [own.size]: the arrow keeps Mushroom's size, whatever card_mod's `font-size` (`--mdc-icon-size: var(--title-font-size)`). */
    private class Line(val part: MushroomTitleCss.Part, val text: String, val actionKey: String, val own: TitleText, var look: TitleText)

    private fun lineView(line: Line, gravityX: Int): View {
        val tv = WholeWordText(ctx.context).apply {
            includeFontPadding = false
            gravity = gravityX
            // The arrow after the text is on its left where the page reads right to left, whatever the text's letters.
            transformationMethod = PageParagraph
            // `.align-justify`: every line but the last. Before Android 8 it stays at the start.
            if (alignment == "justify" && Platform.hasTextJustification) Api26.justify(this)
        }
        val action = config.raw.optJSONObject(line.actionKey)?.let { ActionConfig.parse(it) }
        val actionable = action != null && action.action != "none"
        var currentText = ""
        fun applyLook() {
            val scaled = ctx.scaledSp(line.look.size)
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, scaled)
            tv.cssTypeface = VitroFonts.typeface(ctx.context, line.look.weight, scaled, fontFamily = line.look.family)
            tv.setTextColor(line.look.color)
            tv.setCssLetterSpacing(if (line.look.size > 0f) line.look.letter / line.look.size else 0f)
        }
        fun show(value: String) {
            currentText = value
            if (value.isEmpty()) {
                tv.visibility = GONE
                tv.showText("")
                return
            }
            tv.visibility = VISIBLE
            // CSS line boxes: each line `line-height` tall, the leading split above and below the glyphs.
            val fm = tv.paint.fontMetrics
            val lh = MushroomTitleStyle.linePx(line.look, ctx.dp, -fm.ascent, fm.descent, tv.textSize, tv.typeface)
            val half = (lh - (fm.descent - fm.ascent)) / 2f
            tv.tightLines = half < 0f
            // The arrow, as high as the font's size and on the middle of the letters, leaves the line its height until that's under 1.16 of it.
            if (!actionable || lh >= 1.16f * line.own.size * ctx.dp) linePx[tv] = lh else linePx -= tv
            val strut = CssLineBoxSpan.Run(0, 0, -fm.ascent + half, fm.descent + half)
            val text = android.text.SpannableStringBuilder(value)
            if (actionable) {
                // Mushroom's chevron (`ha-icon`, the font's size, 4 px after the text).
                text.append(" ")
                val icon = android.graphics.drawable.BitmapDrawable(resources, chevron(line))
                icon.setBounds(0, 0, ctx.px(line.own.size), ctx.px(line.own.size))
                val at = text.length
                text.append(" ")
                text.setSpan(android.text.style.ImageSpan(icon, android.text.style.DynamicDrawableSpan.ALIGN_BOTTOM), at, at + 1, 0)
            }
            text.setSpan(CssLineBoxSpan(emptyList(), strut), 0, text.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            tv.showText(text)
        }
        applyLook()
        restyle += { style ->
            line.look = style.text(line.part, line.own)
            applyLook()
            show(currentText)
        }
        if (isTemplate(line.text)) {
            show(texts[line.actionKey].orEmpty())
            bind(line = true) {
                ctx.subscribeMushroomField(line.text, config.raw) {
                    texts[line.actionKey] = it
                    show(it)
                }
            }
        } else {
            show(line.text)
        }
        if (actionable) {
            tv.isClickable = true
            tv.setGuardedClickListener { ctx.performAction(action!!, null) }
        }
        return tv
    }

    private fun chevron(line: Line): android.graphics.Bitmap {
        val px = ctx.px(line.own.size).coerceAtLeast(1)
        val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
        val v = MdiIconView(ctx.context).apply { setIcon(nextChevron(this@MushroomTitleCardView), line.look.color) }
        v.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY))
        v.layout(0, 0, px, px)
        v.draw(android.graphics.Canvas(bmp))
        return bmp
    }

    private fun bind(line: Boolean, start: () -> (() -> Unit)) {
        bounds += Bound(line, start).also { it.stop = start() }
    }

    private fun end(b: Bound) {
        runCatching { b.stop?.invoke() }
        b.stop = null
    }

    private fun endAll() {
        live = false
        bounds.forEach(::end)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        live = true
        // A copy: a sheet that answers while it starts ends the lines' templates and binds new ones.
        for (b in bounds.toList()) if (b.stop == null && b in bounds) b.stop = b.start()
        viewportChanged()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        endAll()
    }

    private fun weightOf(raw: String?): Int = raw?.let(MushroomTitleStyle::weight) ?: Inter.REGULAR

    private fun colorOf(raw: String?): Int? =
        raw?.takeIf { it.isNotBlank() }?.let { ThemeResolver.parseColor(it) }

    private object Api26 {
        @android.annotation.TargetApi(26)
        fun justify(view: TextView) { view.justificationMode = android.text.Layout.JUSTIFICATION_MODE_INTER_WORD }
    }

    companion object {
        /** A CSS padding shorthand in CSS px, as (top, right, bottom, left), or null when Vitro can't read it all. */
        internal fun paddingDp(raw: String?, emFontDp: Float = dev.glassworks.engine.vitro.theme.CssLength.HA_ROOT_FONT_PX): FloatArray? =
            dev.glassworks.engine.vitro.theme.CssLength.parseBox(raw, allowNegative = false, allowPercent = false)
                ?.toDp(emFontDp = emFontDp)
    }
}

internal object MushroomTitleCardSpec : CardSpec(
    type = "custom:mushroom-title-card",
    build = { MushroomTitleCardView(ctx, card) },
)
