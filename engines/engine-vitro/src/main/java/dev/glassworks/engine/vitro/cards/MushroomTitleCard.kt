/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.engine.vitro.ui.nextChevron
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import java.util.Locale
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface

/**
 * `custom:mushroom-title-card`, as Mushroom 5 draws it: no card surface, `--title-padding` (24 12 8) around a 24 px /
 * 400 title on a 32 px line (-0.288 px letter spacing) and a 16 px / 400 subtitle in the secondary color on a 24 px
 * line, 8 px apart (`--title-spacing`). Each can come from the theme's `--mush-title-*` / `--mush-subtitle-*`
 * variables; `alignment` aligns the text; a tap action puts a chevron after its line. Both lines may be templates,
 * and wrap (`white-space: pre-wrap`); a word wider than the card runs past its edge ([WholeWordText]).
 */
class MushroomTitleCardView(private val ctx: VitroCardContext, private val config: CardConfig) : LinearLayout(ctx.context) {
    private val spacing: Int
    private val alignment = config.raw.optString("alignment", "")
    private val unsubs = ArrayList<() -> Unit>()
    private val binders = ArrayList<() -> (() -> Unit)>()

    init {
        // Bound from the build: a view dropped without ever being attached (never detached) ends them then.
        endOnDrop {
            unsubs.forEach { runCatching { it() } }
            unsubs.clear()
        }
        orientation = VERTICAL
        val vars = ctx.theme.vars
        fun dp(name: String, default: Float) =
            vars[name]?.let { dev.glassworks.engine.vitro.theme.ThemeResolver.parseDimensionDp(it, -1f) }?.takeIf { it >= 0f } ?: default
        val pad = paddingDp(vars["mush-title-padding"], dev.glassworks.engine.vitro.theme.CssLength.HA_ROOT_FONT_PX * ctx.theme.fontScale)
            ?: floatArrayOf(24f, 12f, 8f, 12f)
        setPadding(ctx.px(pad[3]), ctx.px(pad[0]), ctx.px(pad[1]), ctx.px(pad[2]))
        spacing = ctx.px(dp("mush-title-spacing", 8f))
        val byHand = rtlByHand(this)
        val gravityX = when (alignment) {
            "center" -> Gravity.CENTER_HORIZONTAL
            "end" -> if (byHand) Gravity.LEFT else Gravity.END
            else -> if (byHand) Gravity.RIGHT else Gravity.START
        }
        val title = config.raw.truthyText("title").orEmpty()
        val subtitle = config.raw.truthyText("subtitle").orEmpty()
        val lines = listOf(
            Line(title, "title_tap_action", dp("mush-title-font-size", 24f), weightOf(vars["mush-title-font-weight"]),
                dp("mush-title-line-height", 32f), colorOf(vars["mush-title-color"]) ?: ctx.theme.primaryTextColor,
                dp("mush-title-letter-spacing", -0.288f, allowNegative = true)),
            Line(subtitle, "subtitle_tap_action", dp("mush-subtitle-font-size", 16f), weightOf(vars["mush-subtitle-font-weight"]),
                dp("mush-subtitle-line-height", 24f), colorOf(vars["mush-subtitle-color"]) ?: ctx.theme.secondaryTextColor,
                dp("mush-subtitle-letter-spacing", 0f, allowNegative = true)),
        ).filter { it.text.isNotEmpty() }
        for (line in lines) addView(lineView(line, gravityX), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Mushroom inserts spacing only between rendered lines. Either template can change independently.
        if (childCount == 2) {
            val first = getChildAt(0)
            val both = first.visibility == VISIBLE && getChildAt(1).visibility == VISIBLE
            (first.layoutParams as LayoutParams).bottomMargin = if (both) spacing else 0
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun dp(name: String, default: Float, allowNegative: Boolean): Float =
        ctx.theme.vars[name]?.let { dev.glassworks.engine.vitro.theme.ThemeResolver.parseDimensionDp(it, Float.NaN) }
            ?.takeIf { !it.isNaN() && (allowNegative || it >= 0f) } ?: default

    private class Line(val text: String, val actionKey: String, val sizeDp: Float, val weight: Int, val lineDp: Float, val color: Int, val letterDp: Float)

    private fun lineView(line: Line, gravityX: Int): View {
        val tv = WholeWordText(ctx.context).apply {
            val scaled = ctx.scaledSp(line.sizeDp)
            textSize = scaled
            cssTypeface = VitroFonts.typeface(ctx.context, line.weight, scaled)
            includeFontPadding = false
            setTextColor(line.color)
            gravity = gravityX
            // The arrow after the text is on its left where the page reads right to left, whatever the text's letters.
            transformationMethod = PageParagraph
            // `.align-justify`: every line but the last. Before Android 8 it stays at the start.
            if (alignment == "justify" && Platform.hasTextJustification) Api26.justify(this)
            setCssLetterSpacing(if (line.sizeDp > 0f) line.letterDp / line.sizeDp else 0f)
        }
        val action = config.raw.optJSONObject(line.actionKey)?.let { ActionConfig.parse(it) }
        val actionable = action != null && action.action != "none"
        fun show(value: String) {
            if (value.isEmpty()) {
                tv.visibility = GONE
                tv.showText("")
                return
            }
            tv.visibility = VISIBLE
            // CSS line boxes: each line `line-height` tall, the leading split above and below the glyphs.
            val fm = tv.paint.fontMetrics
            val lh = line.lineDp * ctx.dp
            val half = (lh - (fm.descent - fm.ascent)) / 2f
            val strut = CssLineBoxSpan.Run(0, 0, -fm.ascent + half, fm.descent + half)
            val text = android.text.SpannableStringBuilder(value)
            if (actionable) {
                // Mushroom's chevron (`ha-icon`, the font's size, 4 px after the text).
                text.append(" ")
                val icon = android.graphics.drawable.BitmapDrawable(resources, chevron(line))
                icon.setBounds(0, 0, ctx.px(line.sizeDp), ctx.px(line.sizeDp))
                val at = text.length
                text.append(" ")
                text.setSpan(android.text.style.ImageSpan(icon, android.text.style.DynamicDrawableSpan.ALIGN_BOTTOM), at, at + 1, 0)
            }
            text.setSpan(CssLineBoxSpan(emptyList(), strut), 0, text.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            tv.showText(text)
        }
        if (isTemplate(line.text)) {
            show("")
            bind { ctx.subscribeMushroomField(line.text, config.raw, ::show) }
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
        val px = ctx.px(line.sizeDp).coerceAtLeast(1)
        val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
        val v = MdiIconView(ctx.context).apply { setIcon(nextChevron(this@MushroomTitleCardView), line.color) }
        v.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY))
        v.layout(0, 0, px, px)
        v.draw(android.graphics.Canvas(bmp))
        return bmp
    }

    private fun bind(binder: () -> (() -> Unit)) {
        binders += binder
        unsubs += binder()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (unsubs.isEmpty()) binders.forEach { unsubs += it() }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        unsubs.forEach { runCatching { it() } }
        unsubs.clear()
    }

    private fun weightOf(raw: String?): Int = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        null, "", "normal" -> Inter.REGULAR
        "bold" -> 700
        else -> raw.trim().toIntOrNull()?.coerceIn(100, 900) ?: Inter.REGULAR
    }

    private fun colorOf(raw: String?): Int? =
        raw?.takeIf { it.isNotBlank() }?.let { dev.glassworks.engine.vitro.theme.ThemeResolver.parseColor(it) }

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
