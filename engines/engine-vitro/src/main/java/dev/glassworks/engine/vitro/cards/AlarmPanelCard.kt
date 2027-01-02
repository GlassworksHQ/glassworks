/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.followPageParagraph
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.Typed
import dev.glassworks.engine.vitro.ui.TypedField
import dev.glassworks.engine.vitro.ui.whileShown

/**
 * Native HA `alarm-panel` card (`hui-alarm-panel-card`), at HA's measured sizes: a 24 px title with the state chip
 * (32 px, the state's color, its shield icon), the arm or disarm buttons centered under it (32 px tonal pills), and
 * when the panel takes a code, a 150 x 56 code field over a keypad of 56 px round keys 16 px apart.
 */
class AlarmPanelCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight, TypedField {
    // A plain text node in HA's flex header: it wraps between words, on the header's 1.2 line height ([AlarmHeader]).
    // The h1 is slotted into ha-card, whose `::slotted(.card-header)` sets `letter-spacing: -0.012em` (ha-card.ts). The
    // chip's label sits in a `<button>`, which resets it. Without it "House" measured 2.4 device px wider than in
    // GeckoView, and the chip beside it sat that much further along (w150/m-alarm-panel-alarm-control-panel-unavailable).
    private val titleView = extLabel(ctx.headerText(), ctx.titleSize(), ctx.titleColor(), Inter.REGULAR).apply {
        followPageParagraph()
        tag = CARD_TITLE
        setCssLetterSpacing(-0.012f)
    }
    private val chipIcon = MdiIconView(ctx.context)
    // ha-assist-chip's `.label`: `overflow: hidden; text-overflow: ellipsis; white-space: nowrap` (ha-chip-base.ts:403-407).
    private val chipText get() = ctx.liveColor("text-primary-color")
    private val chipLabel = extLabel(ctx, ctx.scaledSp(ctx.fixedTextSize(12.25f)), chipText, Inter.REGULAR, cut = true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    // The chip's icon and label, and the code field's label, start on the right in a right-to-left page (#3104).
    private val chip = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(8f), 0, ctx.px(16f), 0)
        // [AlarmHeader] may draw the chip a px narrower than its label's whole px ask for, as GeckoView rounds its edges:
        // the label then runs that px into the end padding, which mustn't cut it.
        clipToPadding = false
        addView(chipIcon, LinearLayout.LayoutParams(ctx.px(18f), ctx.px(18f)).apply { marginEnd = ctx.px(8f) })
        addView(chipLabel)
    }
    private val actionsRow = CenteredWrapRow(ctx.context, this)
    private val codeField = AlarmCodeField(ctx)
    private val textCode = codeField.input
    private val keypad = CssColumn(ctx.context).apply { cssPadding(ctx, ctx.px(12f), 12f, ctx.px(12f), 12f) }

    private val code get() = textCode.editableText
    private var format: String? = null
    private var disarming = false
    private var socket: Any? = null
    private var epoch = 0L

    /** Whether HA has a code of its own for this alarm, which hides the field and the keypad (#3662). */
    private val defaultCode: AlarmDefaultCode? = config.entity?.let { eid ->
        AlarmDefaultCode(ctx, eid) { ctx.store[eid]?.let(::render) }
    }

    private fun keyShape() = GradientDrawable().apply { cornerRadius = 28f * ctx.dp }

    /** The clear key ([renderClearKey]): its icon, its disabled and `.clear` fills, and the key once built. */
    private val clearIcon = MdiIconView(ctx.context)
    private val clearFill = keyShape()
    private val clearRed get() = ctx.liveColor("red-color")
    private val clearRedPaint get() = ctx.livePaint("red-color")
    private val clearRedFill = keyShape()
    private var clearKey: KeyFrame? = null
    private val armStates: List<String> = readStates(config.raw.optJSONArray("states"))

    /**
     * The arm buttons: the card's `states` as written, or, without them, HA's defaults (arm home, arm away) that the
     * alarm supports (`supported_features`), as hui-alarm-panel-card filters them.
     */
    private fun shownArmStates(s: EntityState?): List<String> =
        if (config.raw.optJSONArray("states") != null) armStates else DEFAULT_STATES.filter { supports(s, it) }

    private val col = object : CssColumn(ctx.context) {
        /** The chip decides how high the header is, unless the name wraps: 32 CSS px of it. */
        override fun exactOf(c: View): Double =
            super.exactOf(c) + if (c === header && chip.visibility != GONE && c.measuredHeight == c.paddingTop + c.paddingBottom + ctx.px(32f)) 32.0 * ctx.dp - ctx.px(32f) else 0.0
    }.apply {
        gravity = Gravity.CENTER_HORIZONTAL
        cssPadding(ctx, 0, 0f, 0, 16f)
    }

    private lateinit var header: AlarmHeader

    /** The name's lines are 28.8 CSS px each (#3469); the chip beside it and everything under it are whole px at 1.5x. */
    override val exactHeightPx: Float
        get() {
            val content = paddingTop + paddingBottom + col.exactHeightPx
            if (titleView.visibility == GONE) return content
            val name = titleView.exactTextPx(1.2f * titleView.textSize)
            val within = header.measuredHeight - header.paddingTop - header.paddingBottom
            // The chip's own height is in the column's already.
            return if (chip.visibility != GONE && within == ctx.px(32f)) content else content - within + maxOf(name, if (chip.visibility == GONE) 0f else chip.measuredHeight.toFloat())
        }

    init {
        // HA's ha-card has no `overflow: hidden`, nor does this card add one: in a narrow column the chip and the keypad
        // show past the card's edges ([CardSurface.contentSpills]), and over the gap and the next column, as GeckoView
        // draws them. Nor at a padding: the card's (its border's inset), the column's or the header's. With
        // `clipToPadding` left on, a 150 px panel's chip stopped at the header's 16 px padding and its keypad a px inside
        // the card's edge, and the card beside it lacked the chip GeckoView paints over it (device parity run,
        // w150/s-conditional-base next to w150/s-alarm-panel-name-reading-lamp, 2026-12-02).
        contentSpills = true
        clipToPadding = false
        col.clipChildren = false
        col.clipToPadding = false
        // h1.card-header: 20 / 16 / 24 px around the title and the chip.
        header = AlarmHeader(titleView, chip, chipIcon, chipLabel, this).apply {
            setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(24f))
            clipChildren = false
            // The chip runs past the header's 16 px of padding (`h1.card-header` has no overflow): drawn up to the card's
            // edge and beyond, over the neighbouring card's margin, not cut at the padding's edge.
            clipToPadding = false
        }
        chip.layoutParams = MarginLayoutParams(WRAP_CONTENT, ctx.px(32f))
        col.addView(header, ctx.cssRow(MATCH_PARENT, inside = listOf(20f, 24f)))
        col.addView(actionsRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(codeField, ctx.cssRow(ctx.px(AlarmCodeField.WIDTH), HaInputLook.HEIGHT, top = 8f, bottom = 8f))
        buildKeypad()
        // `.keypad`: a grid of three 56 px columns 16 px apart in 12 px of padding, as wide as that whatever the card's
        // width, centered by the card's `align-items: center`: in a 150 px card it runs past both edges.
        val keypadWidth = 3 * ctx.px(56f) + 2 * ctx.px(16f) + 2 * ctx.px(12f)
        col.addView(keypad, ctx.cssRow(keypadWidth))
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val eid = config.entity
        ctx.onColors(chip) {
            chipLabel.setTextColor(chipText)
            chipIcon.tintColor = chipText
            chip.background = pillBackground(chipColor(ctx, eid?.let { ctx.store[it] }), 16f * ctx.dp)
        }
        ctx.onColors(clearIcon) { renderClearKey() }
        chip.isClickable = true
        chip.setGuardedClickListener { eid?.let(ctx.openMoreInfo) }
        renewing { ctx.whileShown.hold { followConnection() } }
        defaultCode?.let { d -> renewing { ctx.whileShown.hold { d.follow() } } }
        // hui-alarm-panel-card: hui-warning instead of the card while the alarm doesn't exist.
        if (eid != null) observe(eid) { s ->
            if (showEntityNotFound(eid, s)) interruptEntry() else render(s)
        } else render(null)
    }

    private fun buildKeypad() {
        // HA's keypad: 1-9, then clear and 0; the last cell stays empty.
        val keys = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf(KEY_CLEAR, "0", ""))
        keys.forEachIndexed { rIdx, row ->
            val r = LinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEachIndexed { cIdx, key ->
                val b: View = when (key) {
                    "" -> View(ctx.context)
                    KEY_CLEAR -> KeyFrame(ctx.context, clearFill).apply {
                        clearKey = this
                        // `.button ::slotted(*) { opacity: 0.95 }`: the icon is a slotted element (a digit is a text node).
                        addView(clearIcon.apply { alpha = 0.95f }, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                    }
                    else -> KeyFrame(ctx.context, keyShape()).apply {
                        fun paintKey() {
                            fill.setColor(inkOpacity(ctx.featureDisabled, 0.2f))
                            invalidate()
                        }
                        paintKey()
                        ctx.onColors(this) { paintKey() }
                        addView(extLabel(ctx, ctx.pageCssPx(PageSize.XXL), ctx.primaryInk, Inter.MEDIUM).apply {
                            ctx.onColors(this) { setTextColor(ctx.primaryInk) }
                            text = key
                            gravity = Gravity.CENTER
                        }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    }
                }
                if (key.isNotEmpty()) {
                    b.isClickable = true
                    b.contentDescription = if (key == KEY_CLEAR) HaText.ui("ui.card.alarm_control_panel.clear_code") else key
                    b.setGuardedClickListener { onKey(key) }
                    applyHaRipple(b, 28f * ctx.dp, ctx.theme.dark)
                }
                r.addView(b, LinearLayout.LayoutParams(ctx.px(56f), LinearLayout.LayoutParams.MATCH_PARENT).apply { if (cIdx > 0) marginStart = ctx.px(16f) })
            }
            keypad.addView(r, ctx.cssRow(WRAP_CONTENT, 56f, top = if (rIdx > 0) 16f else 0f))
        }
    }

    /**
     * HA's `h1.card-header`: `display: flex; justify-content: space-between; align-items: center`, holding the name (a
     * text node) and the state chip. With room, the name sits at the start and the chip at the end. Without it, the name
     * shrinks to its longest word and wraps (a flex item's min-content), and the chip, which doesn't wrap, keeps its
     * width right after it and runs past the card's end: "Reading / Lamp" and a cut-off "Disarmed" chip in a 150 px
     * card. Both are centered on the header's line. Mirrored in a right-to-left layout.
     *
     * The chip's edges are where GeckoView draws them (#3042). It lays the chip out in app units, from the header's
     * exact width (a 3-column section's card is 497.8 CSS px) and the label's run as it measures text, and rounds each
     * edge where it falls on the page ([ExactOrigin]). Laid out from its label's whole px, the chip came out a px
     * wider than HA's in some cards, and at 150 px it ran a px further past the card's end, into the next section.
     */
    private class AlarmHeader(
        private val title: TextView,
        private val chip: View,
        private val icon: View,
        private val label: TextView,
        private val card: View,
    ) : android.view.ViewGroup(title.context) {
        init {
            addView(title)
            addView(chip)
        }

        /** The chip's width and its label's, as they measure with no limit (px): the rest is its padding and icon. */
        private var chipNatural = 0
        private var labelNatural = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val avail = (width - paddingLeft - paddingRight).coerceAtLeast(0)
            val chipH = chip.layoutParams?.height?.takeIf { it > 0 }
            val chipHeightSpec =
                if (chipH != null) MeasureSpec.makeMeasureSpec(chipH, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            chip.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), chipHeightSpec)
            chipNatural = chip.measuredWidth
            labelNatural = label.measuredWidth
            // ha-chip-base's `:host { display: inline-flex; max-width: 100% }`: never wider than the header's content box,
            // its label cut with an ellipsis (`.label { min-width: 0; text-overflow: ellipsis }`). It still doesn't
            // shrink below that for the name (a flex item's min-content, clamped by its max-width), so in a 150 px card
            // "Armed away" reads "Armed aw…" in a chip as wide as the header that runs past the card's end.
            if (chip.visibility != GONE && chip.measuredWidth > avail) {
                chip.measure(MeasureSpec.makeMeasureSpec(avail, MeasureSpec.EXACTLY), chipHeightSpec)
            }
            var contentH = if (chip.visibility != GONE) chip.measuredHeight else 0
            if (title.visibility != GONE) {
                val text = title.text
                val paint = title.paint
                val maxContent = kotlin.math.ceil(android.text.Layout.getDesiredWidth(text, paint)).toInt()
                val minContent = text.toString().split(WHITESPACE).filter { it.isNotEmpty() }
                    .maxOfOrNull { kotlin.math.ceil(paint.measureText(it)).toInt() } ?: 0
                val room = avail - (if (chip.visibility != GONE) chip.measuredWidth else 0)
                val titleWidth = if (maxContent <= room) maxContent else maxOf(minContent, room)
                title.measure(MeasureSpec.makeMeasureSpec(titleWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                contentH = maxOf(contentH, title.measuredHeight)
            }
            setMeasuredDimension(width, paddingTop + contentH + paddingBottom)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val inner = b - t - paddingTop - paddingBottom
            val rtl = pageRtl(this)
            fun top(v: View) = paddingTop + (inner - v.measuredHeight) / 2
            if (title.visibility != GONE) {
                val left = if (rtl) w - paddingLeft - title.measuredWidth else paddingLeft
                // One line: its baseline where GeckoView puts it in the header's line (#3075).
                val titleTop = if (title.lineCount <= 1) paddingTop + geckoBaselineIn(title, inner) - title.baseline else top(title)
                title.layout(left, titleTop, left + title.measuredWidth, titleTop + title.measuredHeight)
            }
            if (chip.visibility == GONE) return
            // The chip as GeckoView lays it out, px from the header's left, unrounded: its padding and icon, and its
            // label's run, at most the header's content box. space-between puts it at the end while the name has room,
            // else right after the name's longest word.
            val exactW = exactWidth(w)
            val avail = exactW - paddingLeft - paddingRight
            val per = GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density)
            val run = GeckoTextCut.cachedAdvances(label.text, label.paint, per).sum().toDouble() / per
            val chipW = minOf(chipNatural - labelNatural + run, avail)
            val start = paddingLeft + if (title.visibility != GONE) maxOf(avail - chipW, longestWord(per)) else 0.0
            val from = if (rtl) exactW - start - chipW else start
            // Each edge where GeckoView draws it: rounded where it falls on the page, from the card's own fraction.
            val origin = ExactOrigin.of(this)
            val left = ExactOrigin.snap(origin, from)
            val chipTop = top(chip)
            chip.layout(left, chipTop, ExactOrigin.snap(origin, from + chipW), chipTop + chip.measuredHeight)
            placeIcon(chipTop)
            // The label's baseline where GeckoView puts it in the chip (#3075).
            if (label.visibility != GONE && label.lineCount <= 1) {
                label.offsetTopAndBottom(geckoBaselineIn(label, chip.height) - label.baseline - label.top)
            }
            // GeckoView draws the label's glyphs from the chip's exact left, not from the px it rounds the chip's box to.
            (label as? GeckoCutText)?.textOriginPx = if (rtl) 0f else (origin + from - left).toFloat()
        }

        /**
         * The icon isn't in the chip's middle: its box is (ha-chip-base's `::slotted([slot])`, [CHIP_ICON] px and as large a
         * font), and in it the svg sits on the middle of a text line, where the strut puts it. The button's `line-height`
         * is 1 (ha-button.ts). GeckoView draws an svg from a whole px (#4514).
         */
        private fun placeIcon(chipTop: Int) {
            if (icon.visibility == GONE) return
            val dp = resources.displayMetrics.density
            strut.set(label.paint)
            strut.textSize = CHIP_ICON * dp
            val inBox = SpecialRows.iconOverflowAu(strut, dp, GeckoSnap.au(CHIP_ICON * dp, dp), CHIP_ICON).toDouble() / GeckoSnap.perPx(dp)
            val top = ExactOrigin.snap(ExactOrigin.ofY(this), chipTop + (chip.height - CHIP_ICON * dp) / 2.0 + inBox)
            icon.offsetTopAndBottom(top - chipTop - icon.top)
        }

        private val strut = android.text.TextPaint()

        private fun exactWidth(w: Int): Double = exactChildWidth(card, w)

        /** The name's longest word as GeckoView measures it ([GeckoTextCut.advances]), px: the name's min-content. */
        private fun longestWord(per: Int): Double {
            val text = title.text
            val advances = GeckoTextCut.cachedAdvances(text, title.paint, per)
            var longest = 0
            var word = 0
            for (i in text.indices) {
                word = if (Character.isWhitespace(text[i])) 0 else word + advances[i]
                longest = maxOf(longest, word)
            }
            return longest.toDouble() / per
        }

        private companion object {
            val WHITESPACE = Regex("\\s+")

            /** `--ha-chip-icon-size`, CSS px. */
            const val CHIP_ICON = 18f
        }
    }

    /**
     * `.actions`: `display: flex; flex-wrap: wrap; justify-content: center; align-items: center`, each button with a
     * 4 px margin. Buttons that don't fit on a line go to the next, each line centered: "Arm home" over "Arm away" in a
     * 150 px card, where a row would squeeze them.
     */
    private class CenteredWrapRow(
        context: android.content.Context,
        private val card: View,
    ) : android.view.ViewGroup(context), ExactHeight {
        private val lineOf = ArrayList<Int>()
        private val lineWidths = ArrayList<Double>()
        private val lineHeights = ArrayList<Double>()
        private var exactWidths = DoubleArray(0)

        override fun generateDefaultLayoutParams() = MarginLayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        override fun checkLayoutParams(p: android.view.ViewGroup.LayoutParams?) = p is MarginLayoutParams
        override fun generateLayoutParams(p: android.view.ViewGroup.LayoutParams?) = MarginLayoutParams(p)

        /** Gecko-exact width of a pill (`12 CSS px` padding + floored `1 CSS px` border per side) or other child. */
        private fun exactChildPillWidth(c: View, per: Int, density: Float): Double =
            if (c is TextView) {
                val side = 720.0 / per + CardSurface.borderPx(1f, density)
                side + GeckoTextCut.cachedAdvances(c.text, c.paint, per).sum().toDouble() / per + side
            } else {
                c.measuredWidth.toDouble()
            }

        /** Gecko-exact `4 CSS px` margin per side on a pill, else its integer layout margin. */
        private fun exactSideMargin(c: View, lpMargin: Int, per: Int): Double =
            if (c is TextView) 240.0 / per else lpMargin.toDouble()

        private val dp = resources.displayMetrics.density.toDouble()

        /** A pill with its margins: 32 CSS px between two of 4. */
        private fun exactHeight(c: View, lp: MarginLayoutParams): Double =
            if (c is TextView) 40 * dp else (c.measuredHeight + lp.topMargin + lp.bottomMargin).toDouble()

        override var exactHeightPx = Float.NaN
            private set

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val bounded = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED
            val density = resources.displayMetrics.density
            val per = GeckoTextCut.appUnitsPerDevPx(density)
            val avail = if (bounded) exactChildWidth(card, width) - paddingLeft - paddingRight else Double.POSITIVE_INFINITY
            lineOf.clear(); lineWidths.clear(); lineHeights.clear()
            if (exactWidths.size != childCount) exactWidths = DoubleArray(childCount)
            var lineW = 0.0
            var lineH = 0.0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == GONE) { lineOf += -1; exactWidths[i] = 0.0; continue }
                val lp = c.layoutParams as MarginLayoutParams
                c.measure(
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                    if (lp.height >= 0) MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                )
                val cw = exactChildPillWidth(c, per, density)
                exactWidths[i] = cw
                val outerW = cw + exactSideMargin(c, lp.leftMargin, per) + exactSideMargin(c, lp.rightMargin, per)
                val ch = exactHeight(c, lp)
                if (lineW > 0.0 && lineW + outerW > avail) {
                    lineWidths += lineW; lineHeights += lineH
                    lineW = 0.0; lineH = 0.0
                }
                lineOf += lineWidths.size
                lineW += outerW
                lineH = maxOf(lineH, ch)
            }
            if (lineW > 0.0) { lineWidths += lineW; lineHeights += lineH }
            val contentW = kotlin.math.ceil(lineWidths.maxOrNull() ?: 0.0).toInt() + paddingLeft + paddingRight
            val w = when (MeasureSpec.getMode(widthMeasureSpec)) {
                MeasureSpec.EXACTLY -> width
                MeasureSpec.AT_MOST -> minOf(width, contentW)
                else -> contentW
            }
            exactHeightPx = (paddingTop + lineHeights.sum() + paddingBottom).toFloat()
            setMeasuredDimension(w, ExactOrigin.roundHalfUp(exactHeightPx.toDouble()))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val exactW = exactChildWidth(card, w)
            val inner = exactW - paddingLeft - paddingRight
            val rtl = pageRtl(this)
            val per = GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density)
            val origin = ExactOrigin.of(this)
            var line = -1
            var x = 0.0
            var y = paddingTop.toDouble()
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val at = lineOf.getOrElse(i) { -1 }
                if (c.visibility == GONE || at < 0) continue
                if (at != line) {
                    if (line >= 0) y += lineHeights[line]
                    line = at
                    x = paddingLeft + (inner - lineWidths[at]) / 2.0
                }
                val lp = c.layoutParams as MarginLayoutParams
                val margin = if (c is TextView) 4 * dp else lp.topMargin.toDouble()
                val top = y + (lineHeights[at] - exactHeight(c, lp)) / 2 + margin
                val cw = exactWidths[i]
                val startM = exactSideMargin(c, lp.leftMargin, per)
                val endM = exactSideMargin(c, lp.rightMargin, per)
                val start = x + startM
                val from = if (rtl) exactW - start - cw else start
                val left = ExactOrigin.snap(origin, from)
                val upper = ExactOrigin.roundHalfUp(top)
                val lower = ExactOrigin.roundHalfUp(top + exactHeight(c, lp) - 2 * margin)
                if (lower - upper != c.measuredHeight)
                    c.measure(MeasureSpec.makeMeasureSpec(c.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(lower - upper, MeasureSpec.EXACTLY))
                c.layout(left, upper, ExactOrigin.snap(origin, from + cw), lower)
                (c as? GeckoCutText)?.textOriginPx = if (rtl) 0f else (origin + from - left).toFloat()
                x += cw + startM + endM
            }
        }
    }

    /**
     * An `ha-control-button`: its fill is `.button::before`, `position: absolute` with no z-index, so HA paints it over the
     * button's own content, the digit or the icon (ha-control-button.ts, its styles): a digit in `--primary-text-color`
     * reads 194, not 225, under the dark theme's 20% `--disabled-color` (as [HaSelectMenuBox]'s fill does). The ripple,
     * the foreground, still draws over both.
     */
    private class KeyFrame(context: android.content.Context, var fill: GradientDrawable) : FrameLayout(context) {
        /** A digit's baseline where GeckoView puts it in its 56 px button (#3075). */
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            val digit = getChildAt(0) as? TextView ?: return
            digit.offsetTopAndBottom(geckoBaselineIn(digit, height) - digit.baseline - digit.top)
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            fill.setBounds(0, 0, width, height)
            fill.draw(canvas)
        }
    }

    /**
     * HA's clear key: `disabled` while no code is entered (`--disabled-text-color` on the 20% `--disabled-color`), else
     * `.clear`'s `--red-color` for its icon and its 20% fill.
     */
    private fun renderClearKey() {
        val enabled = code.isNotEmpty()
        clearIcon.setIcon("mdi:close", if (enabled) clearRed else ctx.featureDisabledText)
        if (enabled) clearRedFill.setColor(inkOpacity(clearRedPaint, 0.2f)) else clearFill.setColor(inkOpacity(ctx.featureDisabled, 0.2f))
        val key = clearKey ?: return
        key.fill = if (enabled) clearRedFill else clearFill
        key.isEnabled = enabled
        key.invalidate()
    }

    private fun followConnection(): () -> Unit {
        var active = true
        fun refresh() {
            socket = ctx.connection()
            epoch = ctx.haConnectionEpoch()
            textCode.isEnabled = ctx.haConnected() && panel() != null
            clearCode()
        }
        val stop = ctx.watchConnection { ctx.main.post { if (active) refresh() } }
        refresh()
        return { active = false; stop() }
    }

    private fun codeFormat(s: EntityState?) = (s?.attributes?.get("code_format") as? String)?.takeIf { it.isNotEmpty() }

    // The reader can change connections or deliver a new format before the UI gets its callback.
    private fun sameConnection() = ctx.haConnected() && epoch == ctx.haConnectionEpoch() && socket == ctx.connection()

    private fun panel() = config.entity?.let { ctx.store[it] }?.takeIf { AlarmModes.available(it) && format == codeFormat(it) }

    private fun current() = sameConnection() && panel() != null

    private fun onKey(key: String) {
        if (!current()) return clearCode()
        when (key) {
            KEY_CLEAR -> return clearCode()
            KEY_BACK -> if (code.isNotEmpty()) code.delete(code.length - 1, code.length)
            else -> code.append(key)
        }
        renderCode()
    }

    private fun renderCode() {
        renderClearKey()
        codeField.showDigits()
    }

    // hui-alarm-panel-card shows arm buttons only while disarmed. Disarm stays valid through an entry delay.
    private fun buttons(s: EntityState?) = if (s == null || s.state == "disarmed") shownArmStates(s) else listOf("disarm")

    private fun render(s: EntityState?) {
        // HA's hui-alarm-panel-card: formatEntityName, the device and entity names when no `name` is set.
        val title = (config.name(s) ?: s?.displayName ?: "Alarm").orNoLine()
        if (titleView.text.toString() != title) {
            titleView.text = title
            if (title.isNotEmpty()) lineBox(ctx, titleView, ctx.titleSize(), 1.2f, gecko = true)
        }
        // `.card-header { display: flex; justify-content: space-between }`: an empty name leaves no text in the header,
        // so the state chip is its only item and sits at its start ([AlarmHeader]).
        val named = title.isNotEmpty()
        if ((titleView.visibility == VISIBLE) != named) titleView.visibility = if (named) VISIBLE else GONE
        val state = s?.state ?: "unknown"
        chipLabel.text = s?.let { HaDisplay.stateLabel(it) }?.takeIf { it != state } ?: stateLabel(state)
        chipIcon.setIcon(s?.let { MdiIcons.resolveIconName(null, it) } ?: stateIcon(state), chipLabel.currentTextColor)
        chip.background = pillBackground(chipColor(ctx, s), 16f * ctx.dp)
        val codeFormat = codeFormat(s)
        // hui-alarm-panel-card hides both inputs for an empty format or a stored default. On a shared
        // panel an unfinished entry must also expire when HA changes which input it expects.
        val needsCode = codeFormat != null && defaultCode?.stored != true
        val wasDisarming = disarming
        if (!AlarmModes.available(s)) interruptEntry()
        disarming = state != "disarmed"
        // Unknown still offers Disarm, but reports no change of mode that could retire an entry.
        val changedAction = state != "unknown" && wasDisarming != disarming
        if (!needsCode || codeFormat != format || changedAction) clearCode()
        textCode.isEnabled = ctx.haConnected() && AlarmModes.available(s)
        format = codeFormat
        val textFormat = codeFormat == "text"
        keypad.visibility = if (needsCode && !textFormat) VISIBLE else GONE
        codeField.visibility = if (needsCode) VISIBLE else GONE
        textCode.visibility = if (needsCode && textFormat) VISIBLE else GONE
        renderCode()

        actionsRow.removeAllViews()
        buttons(s).forEach { action ->
            // ha-button `appearance="filled" size="s"`: a 32 px pill, 14 px / 500, 12 px padding, `variant="brand"`, or
            // `"danger"` for disarm (hui-alarm-panel-card.ts, `#armActions`).
            val danger = action == "disarm"
            val variant = if (danger) "danger" else "primary"
            val b = extLabel(ctx, ctx.pageCssPx(PageSize.M), buttonColor(ctx, variant, on = true), ctx.pageWeight(PageWeight.MEDIUM), cut = true).apply {
                text = actionLabel(action)
                gravity = Gravity.CENTER
                // ha-button `size="s"`: 12 px in inside Web Awesome's transparent 1 px border (CardSurface.borderPx),
                // matching SpecialRows.buttonRow and EntityRowControls.plainButton.
                val pad = ctx.px(12f) + CardSurface.borderPx(1f, ctx.dp)
                setPadding(pad, 0, pad, 0)
                // A pill rounded a px narrower than its label's whole px must not clip it.
                clipToPadding = false
                background = pillBackground(buttonColor(ctx, variant, on = false))
                ctx.onColors(this) {
                    setTextColor(buttonColor(ctx, variant, on = true))
                    background = pillBackground(buttonColor(ctx, variant, on = false))
                }
                setGuardedClickListener { run(action) }
                // After the listener, which makes the view clickable again: an unavailable alarm takes no action.
                isClickable = AlarmModes.available(s)
                isEnabled = isClickable
            }
            actionsRow.addView(b, MarginLayoutParams(WRAP_CONTENT, ctx.px(32f)).apply {
                setMargins(ctx.px(4f), ctx.px(4f), ctx.px(4f), ctx.px(4f))
            })
        }
    }

    private fun interruptEntry() {
        if (code.isNotEmpty()) AlarmModes.interrupted(ctx, if (disarming) "alarm_disarm" else null)
        clearCode()
    }

    /** Forgets a code that wasn't submitted: on a shared panel the next person must not find it entered. */
    private fun clearCode() {
        // Even an empty field can undo the deletion of the last code. Replace its editable to forget that history.
        textCode.setText("")
        renderCode()
    }

    // A same-turn theme rebuild can hand an entry only to the same format and connection.
    override val typedName get() = "$format:$epoch"

    override fun typed(): Typed? = if (codeField.visibility == VISIBLE && current()) {
        Typed.of(listOf(textCode), unsent = code.isNotEmpty(), secret = true)
    } else null

    override fun putBack(typed: Typed) {
        if (codeField.visibility != VISIBLE || !current()) return
        typed.putIn(listOf(textCode)) { v, text -> v.setText(text) }
        renderCode()
    }

    // Called for this card and for any ancestor (a cached view hidden behind another): API 23 has no aggregate.
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) clearCode()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) clearCode()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        clearCode()
    }

    private fun run(action: String) {
        val eid = config.entity ?: return
        if (!isAttachedToWindow || !isShown) return clearCode()
        val expected = socket
        if (expected == null || !sameConnection()) {
            clearCode()
            return AlarmModes.interrupted(ctx, serviceFor(action), offline = true)
        }
        val desired = if (action == "disarm") "disarmed" else action.replaceFirst("arm_", "armed_")
        val data = JSONObject().put("entity_id", eid)
        if (code.isNotEmpty()) data.put("code", code.toString())
        clearCode()
        AlarmModes.send(ctx, eid, desired, data, expected, offered = { state ->
            action in buttons(state) && format == codeFormat(state)
        })
    }

    companion object {
        /**
         * A child's width as GeckoView lays it out, px: the card's exact width ([ExactOrigin.exactWidthOf]: a sections
         * cell's, a horizontal stack's share) less what the card and this child's parents take round it, which are
         * whole px. Else as laid out.
         */
        private fun exactChildWidth(card: View, w: Int): Double {
            val cardExact = ExactOrigin.exactWidthOf(card) ?: return w.toDouble()
            // On the first measure (or during a resize) card.width is 0 or stale; card padding holds the exact border inset.
            val inset = card.paddingLeft + card.paddingRight
            return (cardExact - inset).toDouble()
        }

        private const val KEY_CLEAR = "Clear"
        private const val KEY_BACK = "⌫"

        /** HA's default `states` for the alarm panel card. */
        val DEFAULT_STATES = listOf("arm_home", "arm_away")

        /**
         * A filled `ha-button`'s colors (ha-button.ts, `:host([appearance~="filled"]) .button`): the label in
         * `--wa-color-on-normal`, `--ha-color-on-<variant>-normal`, on `--wa-color-fill-normal`,
         * `--ha-color-fill-<variant>-normal-resting` ([on] false), as color/wa.globals.ts maps the brand and danger
         * variants. From the theme, else HA's defaults
         * (semantic.globals.ts): primary 40 on primary 90 light, primary 60 on primary 10 dark; red likewise.
         */
        fun buttonColor(ctx: VitroCardContext, variant: String, on: Boolean): Int {
            val key = if (on) "ha-color-on-$variant-normal" else "ha-color-fill-$variant-normal-resting"
            ctx.componentInk(key)?.let { return it }
            val dark = ctx.theme.dark
            return when (variant) {
                "danger" -> if (on) (if (dark) 0xFFF3676C else 0xFFB30532) else (if (dark) 0xFF3E0913 else 0xFFFFDEDC)
                else -> if (on) (if (dark) 0xFF37C8FD else 0xFF009AC7) else (if (dark) 0xFF002E3E else 0xFFDFF3FC)
            }.toInt()
        }

        /** The card's `states`, as HA uses them: an empty list shows no arm buttons; no `states`, HA's defaults. */
        fun readStates(arr: JSONArray?): List<String> {
            if (arr == null) return DEFAULT_STATES
            return (0 until arr.length()).mapNotNull { if (arr.isNull(it)) null else arr.optString(it, "").ifEmpty { null } }
        }

        /** HA's AlarmControlPanelEntityFeature bit for each arm action. */
        private val ARM_FEATURE = mapOf("arm_home" to 1, "arm_away" to 2, "arm_night" to 4, "arm_custom_bypass" to 16, "arm_vacation" to 32)

        /** Whether [s] supports [action] (HA's `supportsFeature`); an entity without `supported_features` supports none. */
        fun supports(s: EntityState?, action: String): Boolean {
            val bits = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: return false
            val bit = ARM_FEATURE[action] ?: return true
            return bits and bit != 0
        }

        /** `arm_home` → `alarm_arm_home`, `disarm` → `alarm_disarm`. */
        fun serviceFor(action: String): String = "alarm_$action"

        /** HA's button label: `ui.card.alarm_control_panel.<action>`. */
        fun actionLabel(action: String): String = when (action) {
            "disarm" -> HaText.ui("ui.card.alarm_control_panel.disarm")
            "arm_home" -> HaText.ui("ui.card.alarm_control_panel.arm_home")
            "arm_away" -> HaText.ui("ui.card.alarm_control_panel.arm_away")
            "arm_night" -> HaText.ui("ui.card.alarm_control_panel.arm_night")
            "arm_vacation" -> HaText.ui("ui.card.alarm_control_panel.arm_vacation")
            "arm_custom_bypass" -> HaText.ui("ui.card.alarm_control_panel.arm_custom_bypass")
            else -> action.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
        }

        fun stateLabel(state: String): String = when (state) {
            "disarmed" -> "Disarmed"
            "armed_home" -> "Armed home"
            "armed_away" -> "Armed away"
            "armed_night" -> "Armed night"
            "armed_vacation" -> "Armed vacation"
            "armed_custom_bypass" -> "Armed custom"
            "pending" -> "Pending"
            "arming" -> "Arming"
            "disarming" -> "Disarming"
            "triggered" -> "Triggered"
            else -> state.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
        }

        /**
         * The state chip's fill, `--alarm-state-color`: `stateColorCss(stateObj)` ([HaStateColor.of]: the theme's or
         * HA's `--state-alarm_control_panel-<state>-color`, `--state-unavailable-color` while unavailable, which HA
         * declares as `--disabled-text-color`), else the card's own `--state-inactive-color` (parity case
         * m-alarm-panel-alarm-control-panel-unavailable, #1016).
         */
        fun chipColor(ctx: VitroCardContext, s: EntityState?): Int =
            s?.let { HaStateColor.of(ctx, it) } ?: HaStateColor.property(ctx, "state-inactive-color") ?: ctx.theme.stateInactiveColor

        /** HA's alarm_control_panel state icon, from HA's icon table ([MdiIcons.resolveIconName]). */
        fun stateIcon(state: String): String =
            MdiIcons.resolveIconName(null, EntityState("alarm_control_panel.", state, emptyMap()))
    }
}

// ---------------------------------------------------------------------------------------------
// todo-list
// ---------------------------------------------------------------------------------------------

internal object AlarmPanelCardSpec : CardSpec(
    type = "alarm-panel",
    build = { AlarmPanelCardView(ctx, card) },
    // hui-alarm-panel-card's getCardSize (l. 177–191): 10 before its first update, and settled 4, or 10 for a
    // code typed on its number pad (`code_format: number`). One that never updates (inside a container that
    // isn't on the page, or hidden itself) stays at 10.
    masonry = MasonrySize.Live { if (innerStateless) 10.0 else if (state(card)?.attributes?.get("code_format") == "number") 10.0 else 4.0 },
    fullHeight = true,
    configError = { inDomain("alarm_control_panel", message = "Invalid configuration") },
)

/**
 * Where GeckoView puts the baseline of a one-line [tv] centered in a box [box] px tall, px from the box's top (#3075):
 * the font's content area (its ascent and descent rounded out to whole px, [CssLineBoxSpan.geckoAscentDescent])
 * centered, and the baseline on the nearest px, a half px down. Android floors the half px and takes the ascent a px
 * short, so the alarm panel's 24 px title drew 2 px higher than HA's, and its chip label and digits a px higher.
 * A line box round the text centers the same way, so this holds for the title's 1.2 line too. Layout only.
 */
private fun geckoBaselineIn(tv: TextView, box: Int): Int {
    val fm = tv.paint.fontMetrics
    val (a, d) = CssLineBoxSpan.geckoAscentDescent(-fm.ascent, fm.descent, tv.textSize)
    return kotlin.math.floor((box - a - d) / 2f + a + 0.5f).toInt()
}
