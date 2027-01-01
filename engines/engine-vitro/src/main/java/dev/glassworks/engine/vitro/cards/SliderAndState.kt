/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Rect
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.LeadingMarginSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GeckoWrap
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.directionMark
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.rtlByHand
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The slider and the state (`.flex`: `flex-grow: 2`) after the name (`.info`: `flex: 1 1 30%`, 16 + 8 px padding),
 * laid out as a browser lays out that flex row: the slider's basis is its 100 px `min-width` plus its 8 px margins, the
 * state's its width (at least 45 px), and the space left over goes one third to the name and two thirds here. The slider
 * takes what the state leaves, up to 200 px, at the end.
 *
 * Since 20261230.1 the slider takes only the space left by the state (`flex: 1`). Even on older releases
 * Vitro keeps a state whole where both fit (#3768). The state is hidden at 300 px or narrower.
 */
@SuppressLint("ViewConstructor")
internal class SliderAndState(
    private val ctx: VitroCardContext,
    private val slider: HaRowSlider,
    private val rowContentWidth: () -> Int,
    private val stateCardFlex: (() -> Float)? = null,
    private val flexibleSlider: Boolean = false,
) : ViewGroup(ctx.context) {
    private val state = StateBox(ctx)

    /** The state's box, CSS px: less than its text when it shrank. */
    private var stateBox = 0f

    init {
        clipChildren = false
        addView(slider.also { if (stateCardFlex != null) SliderAccess.lockSheet(it) })
        addView(state)
    }

    /** [text] after the slider, which its owner binds. */
    fun show(text: CharSequence) {
        state.show(text)
        requestLayout()
    }

    private fun widthCss(): Float = rowContentWidth() / ctx.dp

    private fun stateShown(): Boolean = widthCss().roundToInt() > 300

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        state.measure(unspecified, unspecified)
        val w = widthCss()
        val text = state.naturalPx / ctx.dp
        val wide = if (stateShown()) max(45f, text) else 0f
        val basis = 100f + 16f + wide
        val info = 0.3f * w + 24f
        val free = w - 40f - info - basis
        // The state card's `.flex` takes what `state-info` leaves; the slider's 100 px minimum still holds.
        val flexW = stateCardFlex?.invoke()?.coerceAtLeast(basis) ?: if (free > 0f) basis + free * 2f / 3f else if (wide <= 45f) basis
            else shrunkFlex(basis, free, 0.3f * w)
        val stateW = when {
            stateCardFlex != null || wide <= 45f || free >= 0f -> wide
            flexibleSlider -> min(wide, flexW - 116f)
            else -> shrunkState(flexW, wide)
        }
        stateBox = stateW
        // The box ends where the row does, which is where the card cuts it.
        if (stateW > 0f) state.measure(MeasureSpec.makeMeasureSpec((stateW * ctx.dp).roundToInt(), MeasureSpec.EXACTLY), unspecified)
        slider.measure(
            MeasureSpec.makeMeasureSpec(sliderWidthPx(flexW, stateW), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(ctx.px(32f), MeasureSpec.EXACTLY),
        )
        setMeasuredDimension((flexW * ctx.dp).roundToInt(), max(ctx.px(32f), state.measuredHeight))
    }

    /**
     * `.flex` in a row that's [free] px too narrow for it at [basis]: it and the name's [info] px each give by their width,
     * and it no more than leaves the slider its 100 px and the state its longest word (or 45 px).
     */
    private fun shrunkFlex(basis: Float, free: Float, info: Float): Float =
        max(116f + max(45f, state.longestWordPx(flexibleSlider) / ctx.dp), basis + free * basis / (basis + info))

    /** What a state [wide] px wide gets of [flexW]: the slider asks for all of it, so they shrink together, it to 100 to 200 px. */
    private fun shrunkState(flexW: Float, wide: Float): Float =
        max(45f, flexW - 16f - (flexW * (flexW - 16f) / (flexW + wide)).coerceIn(100f, 200f))

    /** The slider view: the track (flex width less the state and the margins, at most 200 px) and 8 px each side for the thumb. */
    private fun sliderWidthPx(flexW: Float, stateW: Float): Int {
        // The state card's slider has no side margins: its track takes the `.flex` up to the state.
        val margins = if (stateCardFlex != null) 0f else 16f
        return ((min(200f, max(0f, flexW - margins - stateW)) + 16f) * ctx.dp).roundToInt()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val shown = stateShown()
        state.visibility = if (shown) View.VISIBLE else View.GONE
        val stateW = if (shown) (stateBox * ctx.dp).roundToInt() else 0
        if (shown) {
            val top = (h - state.measuredHeight) / 2
            state.layout(w - stateW, top, w, top + state.measuredHeight)
        }
        val sw = slider.measuredWidth
        val sTop = (h - slider.measuredHeight) / 2
        // The view reaches 8 px past the track for the thumb; in the state card the track ends at the state.
        val shift = if (stateCardFlex != null) ctx.px(8f) else 0
        slider.layout(w - stateW - sw + shift, sTop, w - stateW + shift, sTop + slider.measuredHeight)
        // `.flex` runs from the right in a right-to-left page: the state on the left, the slider to its right.
        mirrorChildren(this)
    }
}

/**
 * `.state`: `min-width: 45px; text-align: end` with ordinary wrapping, on 22.4 px lines. A line that fits stands at the
 * box's end; a word wider than the box starts at its start and is cut at its end, which is the row's.
 */
@SuppressLint("ViewConstructor")
private class StateBox(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    // The left of the box in a right-to-left page ([pageRtl]), which Android's END doesn't know.
    private val end = if (rtlByHand(this)) Gravity.LEFT else Gravity.END
    private val start = if (rtlByHand(this)) Gravity.RIGHT else Gravity.START
    private val line = EntityRowControls.text(ctx, ctx.pageSize(PageSize.M), ctx.cardInk).apply {
        ctx.onColors(this) { setTextColor(ctx.cardInk) }
        gravity = end
        // `.state` takes the page's paragraph: "C° 21.5" in a right-to-left page.
        if (this is GeckoCutText) pageParagraph = true else transformationMethod = PageParagraph
    }
    private var whole: CharSequence = ""
    private var wrapped = false

    /** Its width on one line, px. */
    var naturalPx = 0
        private set

    init { addView(line) }

    fun show(text: CharSequence) {
        whole = text
        unwrap()
    }

    private fun unwrap() {
        if (wrapped || line.text != whole) line.text = whole
        wrapped = false
        line.maxLines = 1
        line.gravity = end
        line.contentDescription = null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        unwrap()
        line.measure(free, free)
        naturalPx = line.measuredWidth
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) return setMeasuredDimension(naturalPx, line.measuredHeight)
        val box = MeasureSpec.getSize(widthMeasureSpec)
        val lines = if (naturalPx > box) wrap(box) else 1
        if (!wrapped) line.measure(MeasureSpec.makeMeasureSpec(maxOf(box, naturalPx), MeasureSpec.EXACTLY), free)
        val height = if (lines > 1) (lines * lineHeightPx()).roundToInt() else line.measuredHeight
        setMeasuredDimension(box, height)
    }

    /** The widest part of the text no line may end in, px: its min-content width. */
    fun longestWordPx(keepWhole: Boolean): Float {
        val au = GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density)
        val text = GeckoWrap.collapse(whole, preLine = false)
        val breaks = GeckoWrap.lineBreaks(text)
        // With no break the minimum and preferred widths are the same. Measuring one
        // with fractional advances and the other with TextView can clip the last pixel.
        if (keepWhole && breaks.none { it in 1 until text.length }) return naturalPx.toFloat()
        val adv = GeckoTextCut.advances(text, line.paint, au)
        var from = 0
        var widest = 0L
        for (to in breaks) {
            val end = text.substring(0, to).trimEnd(' ').length
            widest = max(widest, (from until end).sumOf { adv[it].toLong() })
            from = to
        }
        return widest / au.toFloat()
    }

    private fun lineHeightPx() = 1.6f * ctx.pageCssPx(PageSize.M) * ctx.dp

    /** Lays the text out on the lines GeckoView breaks it into in [box] px, and says how many. */
    private fun wrap(box: Int): Int {
        val paint = line.paint
        val density = resources.displayMetrics.density
        val au = GeckoTextCut.appUnitsPerDevPx(density)
        val text = GeckoWrap.collapse(whole, preLine = false)
        val adv = GeckoTextCut.advances(text, paint, au)
        val lines = breakLines(text, adv, GeckoTextCut.toAppUnits(box.toFloat(), au))
        if (lines.size < 2) return 1
        val built = SpannableStringBuilder()
        var widest = box
        for ((i, l) in lines.withIndex()) {
            if (i > 0) built.append('\n')
            val from = built.length
            // Each line is a paragraph to Android, and in CSS all of them have the page's direction.
            directionMark(this, pageRtl(this), text, l.first, l.second)?.let { built.append(it) }
            built.append(text, l.first, l.second)
            val width = ceil(Layout.getDesiredWidth(built, from, built.length, paint)).toInt()
            widest = maxOf(widest, width + 1)
            // `text-align: end` for one that fits: from the start, by the room it leaves. The next line is no part of it.
            if (width < box) built.setSpan(LeadingMarginSpan.Standard(box - width), from, built.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        wrapped = true
        line.maxLines = lines.size
        line.gravity = start
        line.text = built
        line.contentDescription = whole
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        line.setLineSpacing(0f, 1f)
        line.measure(MeasureSpec.makeMeasureSpec(widest, MeasureSpec.EXACTLY), free)
        // Android's own lines are shorter than 22.4 px; the box centers them, so the first and the last have half of what's over.
        line.setLineSpacing(lineHeightPx() - line.measuredHeight.toFloat() / lines.size, 1f)
        line.measure(MeasureSpec.makeMeasureSpec(widest, MeasureSpec.EXACTLY), free)
        return lines.size
    }

    /**
     * The lines of [text] in [box] app units, broken where Unicode lets a line end: at a space, after a slash or a hyphen
     * before a letter ("m³/" / "h"), and between the characters of a Chinese, Japanese or Korean word.
     */
    private fun breakLines(text: String, adv: IntArray, box: Long): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var from = 0
        var last = 0
        fun width(to: Int) = (from until text.substring(0, to).trimEnd(' ').length).sumOf { adv[it].toLong() }
        for (at in GeckoWrap.lineBreaks(text)) {
            if (last > from && width(at) > box) { out += from to last; from = last }
            last = at
        }
        out += from to text.length
        return out.map { (a, b) -> a to text.substring(0, b).trimEnd(' ').length.coerceAtLeast(a) }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val x = if (pageRtl(this)) r - l - line.measuredWidth else 0
        val y = (b - t - line.measuredHeight) / 2
        line.layout(x, y, x + line.measuredWidth, y + line.measuredHeight)
        // Only at its end, where the row ends: above, below and at its start a letter may reach out.
        clipBounds = when {
            line.measuredWidth <= width -> null
            pageRtl(this) -> Rect(0, -height, width + line.measuredWidth, 2 * height)
            else -> Rect(-line.measuredWidth, -height, width, 2 * height)
        }
    }
}
