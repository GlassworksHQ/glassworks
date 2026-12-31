/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergySums
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import kotlin.math.abs
import kotlin.math.max

/**
 * HA's grid balance (hui-energy-grid-balance-card.ts, frontend 20261125.5): what came from the grid less what went back,
 * and a bar of the two from its middle out, the larger one full, with the difference in full color on its side.
 */
class EnergyGridBalanceCardView internal constructor(ctx: VitroCardContext, config: CardConfig) : EnergyCardView(ctx, config), ExactHeight {
    private data class Palette(
        val bought: Int,
        val sold: Int,
        val boughtFill: Int,
        val soldFill: Int,
        val boughtOutline: Int,
        val soldOutline: Int,
        val primary: Int,
        val title: Int,
        val secondary: Int,
        val icon: Int,
    )

    internal var paletteResolves = 0
        private set

    private fun resolvePalette(): Palette {
        paletteResolves++
        val primary = ctx.primaryInk
        val boughtFill = ctx.livePaint("energy-grid-consumption-color")
        val soldFill = ctx.livePaint("energy-grid-return-color")
        fun mixOutline(name: String, fill: Int): Int {
            val local = if (ctx.scope.colors == null) ctx.cardVars[name] else ctx.scope.colors?.get(name)
            return if (local != null && ctx.cssVarColor(name, local) == null) ctx.cardInk else inkOpacity(fill, 0.3f)
        }
        return Palette(
            bought = ctx.liveColor("energy-grid-consumption-color"),
            sold = ctx.liveColor("energy-grid-return-color"),
            boughtFill = boughtFill,
            soldFill = soldFill,
            boughtOutline = mixOutline("energy-grid-consumption-color", boughtFill),
            soldOutline = mixOutline("energy-grid-return-color", soldFill),
            primary = primary,
            title = ctx.componentInk("ha-tile-info-primary-color") ?: primary,
            secondary = ctx.secondaryInk,
            icon = ctx.liveColor("state-inactive-color"),
        )
    }

    private var palette = resolvePalette()
    private var netInto = true

    private val loading: TextView = energyMessage(ctx, HaText.ui("ui.panel.lovelace.cards.energy.loading"))
    private val column = CssColumn(ctx.context)
    private val iconView = MdiIconView(ctx.context)
    private val titleView: TextView
    private val equation = Wrapping()
    private val bar = Bar()

    override var exactHeightPx = Float.NaN
        private set

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        exactHeightPx = Float.NaN
        if (column.visibility != VISIBLE || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return
        exactHeightPx = paddingTop + column.exactHeightPx + equation.remainder + paddingBottom
        setMeasuredDimension(measuredWidth, resolveSize(Math.round(exactHeightPx), heightMeasureSpec))
    }

    init {
        val pad = ctx.px(12f)
        val content = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        content.addView(iconView.apply {
            setIcon("mdi:transmission-tower", palette.icon)
            setPadding(ctx.px(6f), ctx.px(6f), ctx.px(6f), ctx.px(6f))
        }, LinearLayout.LayoutParams(ctx.px(36f), ctx.px(36f)).apply { marginEnd = pad })
        val title = config.raw.truthyText("title") ?: word("title")
        titleView = cssText(ctx, ctx.pageSize(PageSize.M), palette.title, Inter.MEDIUM).apply {
            (this as? GeckoCutText)?.pageParagraph = true
            text = title
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            setCssLetterSpacing(ctx.spacingEm(0.1f, ctx.pageSize(PageSize.M)))
            lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.6f, gecko = true)
        }
        content.addView(LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(equation, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        column.addView(content, ctx.cssRow(MATCH_PARENT, inside = listOf(12f, 12f)).apply { height = 0; weight = 1f })
        // The line in its middle stands out of the bar, over the words and under it.
        column.clipChildren = false
        column.addView(bar, ctx.cssRow(MATCH_PARENT, BAR + 2 * OUT, top = -OUT, bottom = 16f - OUT).apply { leftMargin = pad; rightMargin = pad })
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(loading, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        loading.setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f))
        column.visibility = View.GONE
        ctx.onColors(column) { refreshColors() }
    }

    private fun refreshColors() {
        val next = resolvePalette()
        if (next == palette) return
        palette = next
        iconView.tintColor = next.icon
        titleView.setTextColor(next.title)
        bar.setColors(next.soldFill, next.boughtFill, next.soldOutline, next.boughtOutline, next.primary)
        if (equation.childCount == 5) {
            (equation.getChildAt(0) as TextView).setTextColor(next.bought)
            (equation.getChildAt(1) as TextView).setTextColor(next.secondary)
            (equation.getChildAt(2) as TextView).setTextColor(next.sold)
            (equation.getChildAt(3) as TextView).setTextColor(next.secondary)
            (equation.getChildAt(4) as TextView).setTextColor(if (netInto) next.bought else next.sold)
        }
    }

    private fun word(key: String, value: Double? = null) =
        HaText.ui("ui.panel.lovelace.cards.energy.grid_balance.$key", if (value == null) emptyMap() else mapOf("value" to HaFormat.formatNumber(value, HaLocale.current, options(value))))

    /** Two decimals, or for less than a hundredth two digits: what's left of three decimals. */
    private fun options(v: Double) = HaFormat.NumberOptions(maximumFractionDigits = if (abs(v) < 0.01) 3 else 2)

    override fun stop() {
        super.stop()
        EnergyTip.closeFrom(this)
    }

    override fun show(d: EnergyData) {
        loading.visibility = View.GONE
        column.visibility = View.VISIBLE
        val total = EnergySums.summedData(d.prefs, d.stats, null).first.total
        fun thousandths(key: String) = Math.round((total[key] ?: 0.0) * 1000) / 1000.0
        val imported = thousandths("from_grid")
        val exported = thousandths("to_grid")
        val net = imported - exported
        val into = net >= 0
        netInto = into
        fun written(v: Double) = HaFormat.formatNumberWithUnit(v, "kWh", HaLocale.current, options(v))
        val bought = palette.bought
        val sold = palette.sold
        val quiet = palette.secondary
        val left = word(if (into) "net_import" else "net_export", abs(net))
        val came = word("imported", imported)
        val went = word("exported", exported)
        equation.removeAllViews()
        equation.say(written(imported), bought, came)
        equation.say("-", quiet, null)
        equation.say(written(exported), sold, went)
        equation.say("=", quiet, null)
        equation.say(written(net), if (into) bought else sold, left)
        val most = max(imported, exported)
        fun share(v: Double) = if (most > 0) (v / most).toFloat() else 0f
        bar.show(share(exported), share(imported), share(abs(net)), into, listOf(went, came, left))
    }

    /** `.equation`: its parts one after another, onto another line where they don't fit. */
    private inner class Wrapping : ViewGroup(ctx.context) {
        private val exact = Paint()

        /** How wide [words] are in [t]'s font, unrounded: Android's own measure is in whole px, and five parts add up. */
        private fun wide(t: TextView, words: String): Float {
            exact.set(t.paint)
            exact.textSize = EM
            return exact.measureText(words) * t.textSize / EM
        }

        fun say(words: String, color: Int, tip: String?) = addView(cssText(ctx, ctx.pageSize(PageSize.S), color).apply {
            (this as? GeckoCutText)?.pageParagraph = true
            text = words
            maxLines = 1
            setCssLetterSpacing(ctx.spacingEm(0.4f, ctx.pageSize(PageSize.S)))
            lineBox(ctx, this, ctx.pageSize(PageSize.S), 1.2f, gecko = true)
            if (tip != null) {
                VitroAccess.role(this, A11yRole.BUTTON, tip)
                setGuardedClickListener { EnergyTip.toggle(ctx, this, tip, above = true) }
            }
        })

        /** ha-tile-info's exact lines, px: the title's 22.4 CSS px over these, 14.4 each. */
        private val above = 1.6f * ctx.pageSize(PageSize.M) * ctx.dp * ctx.theme.fontScale
        private val line = 1.2f * ctx.pageSize(PageSize.S) * ctx.dp * ctx.theme.fontScale

        /** The top of line [n], px down from here: snapped from the title's exact bottom, not lines of whole px (21.6 at 1.5x). */
        private fun lineTop(n: Int): Int = Math.round(above + n * line) - Math.round(above)

        /** Which line each part goes on, lines [width] wide, and where on it; how many lines there are. */
        private fun place(width: Int, at: (TextView, Int, Int) -> Unit): Int {
            var x = 0f
            var n = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i) as TextView
                // An operator has a space on each side (`white-space: pre`).
                val space = if (i % 2 == 1) wide(c, " ") else 0f
                val w = wide(c, c.text.toString()) + 2 * space
                if (x > 0 && x + w > width) { x = 0f; n++ }
                at(c, Math.round(x + space), n)
                x += w
            }
            return if (childCount == 0) 0 else n + 1
        }

        /** The fraction lost when the title and the equation are measured as whole lines. */
        var remainder = 0f
            private set

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val lines = place(w) { _, _, _ -> }
            val height = above + lines * line
            remainder = if (height > ctx.px(36f)) height - Math.round(height) else 0f
            setMeasuredDimension(w, lineTop(lines))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            place(w) { c, x, n ->
                val left = if (pageRtl(this)) w - x - c.measuredWidth else x
                val lineAu = GeckoSnap.au(line, ctx.dp)
                val baseline = GeckoSnap.snap(GeckoSnap.au(above + n * line, ctx.dp) + GeckoSnap.baselineInLine(c.paint, lineAu, ctx.dp), ctx.dp) - Math.round(above)
                c.layout(left, baseline - c.baseline, left + c.measuredWidth, baseline - c.baseline + c.measuredHeight)
            }
        }
    }

    /**
     * `.bar`: what went back in its left half and what came in its right one, each from the middle out at 30 %, and the
     * difference over the larger. On a right-to-left page the halves change places and nothing else does, as HA's do.
     */
    @SuppressLint("ViewConstructor")
    private inner class Bar : ViewGroup(ctx.context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shares = FloatArray(3)
        private val outlines = Array(2) { Path() }
        private val fills = Array(3) { Path() }
        private val parts = Array(3) { RectF() }
        private var rtl = false
        private var into = true
        private var soldFill = palette.soldFill
        private var boughtFill = palette.boughtFill
        private var soldOutline = palette.soldOutline
        private var boughtOutline = palette.boughtOutline
        private var centerLine = palette.primary

        init { setWillNotDraw(false) }

        fun setColors(soldFill: Int, boughtFill: Int, soldOutline: Int, boughtOutline: Int, centerLine: Int) {
            if (this.soldFill == soldFill && this.boughtFill == boughtFill && this.soldOutline == soldOutline &&
                this.boughtOutline == boughtOutline && this.centerLine == centerLine
            ) return
            this.soldFill = soldFill
            this.boughtFill = boughtFill
            this.soldOutline = soldOutline
            this.boughtOutline = boughtOutline
            this.centerLine = centerLine
            invalidate()
        }

        /** The shares of the half [exported] and [imported] take, and [net] on the side it's on; what a tap on each says. */
        fun show(exported: Float, imported: Float, net: Float, into: Boolean, said: List<String>) {
            if (shares[0] != exported || shares[1] != imported || shares[2] != net || this.into != into) {
                shares[0] = exported
                shares[1] = imported
                shares[2] = net
                this.into = into
                if (width > 0) prepare()
            }
            removeAllViews()
            // Nothing to see of their own: where a tap says what the bar under it is.
            for (words in said) addView(View(ctx.context).apply {
                VitroAccess.role(this, A11yRole.BUTTON, words)
                setGuardedClickListener { EnergyTip.toggle(ctx, this, words, above = true) }
            })
            requestLayout()
            invalidate()
        }

        private val line = borderPx(1f, ctx.dp).toFloat()
        private val top = ctx.px(OUT).toFloat()
        // Its halves' borders go round the 42 px, past the bar's end.
        private val high = ctx.px(BAR) + 2 * line

        /** The left (0) or right (1) half, by what it's of. */
        private fun half(k: Int): RectF {
            val onLeft = (k == 0) != pageRtl(this)
            return if (onLeft) RectF(0f, top, width / 2f, top + high) else RectF(width / 2f, top, width.toFloat(), top + high)
        }

        /** Inside its half's border, from the side it starts on. */
        private fun part(k: Int, share: Float): RectF {
            val h = half(k)
            val inner = if (k == 0) RectF(h.left + line, h.top + line, h.right, h.bottom - line) else RectF(h.left, h.top + line, h.right - line, h.bottom - line)
            val w = inner.width() * share
            return if (k == 0) RectF(inner.right - w, inner.top, inner.right, inner.bottom) else RectF(inner.left, inner.top, inner.left + w, inner.bottom)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = prepare()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            if (rtl != pageRtl(this)) prepare()
            if (childCount == 3) parts.forEachIndexed { i, p -> getChildAt(i).layout(Math.round(p.left), Math.round(p.top), Math.round(p.right), Math.round(p.bottom)) }
        }

        /** [k]'s half within [inset] of its edge, with its outer corners round: the left ones or the right. */
        private fun shape(k: Int, inset: Float): Path {
            val h = half(k)
            val r = max(0f, 12f * ctx.dp - inset)
            val box = if (k == 0) RectF(h.left + inset, h.top + inset, h.right, h.bottom - inset) else RectF(h.left, h.top + inset, h.right - inset, h.bottom - inset)
            val corners = if (k == 0) floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) else floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
            return Path().apply { addRoundRect(box, corners, Path.Direction.CW) }
        }

        /** The paths and their tap targets change together, only for new values, bounds or direction. */
        private fun prepare() {
            rtl = pageRtl(this)
            for (k in 0..1) {
                val clip = shape(k, line)
                outlines[k].op(shape(k, 0f), clip, Path.Op.DIFFERENCE)
                fun fill(index: Int) {
                    parts[index].set(part(k, shares[index]))
                    val path = fills[index]
                    path.rewind()
                    path.addRect(parts[index], Path.Direction.CW)
                    path.op(clip, Path.Op.INTERSECT)
                }
                fill(k)
                if (k == (if (into) 1 else 0)) fill(2)
            }
        }

        override fun onDraw(canvas: Canvas) {
            for (k in 0..1) {
                paint.color = if (k == 0) soldOutline else boughtOutline
                canvas.drawPath(outlines[k], paint)
                val fill = if (k == 0) soldFill else boughtFill
                paint.color = inkOpacity(fill, 0.3f)
                canvas.drawPath(fills[k], paint)
                if (k == (if (into) 1 else 0)) {
                    paint.color = fill
                    canvas.drawPath(fills[2], paint)
                }
            }
            val w = 2f * ctx.dp
            paint.color = centerLine
            // On whole px, half a one to the right, as GeckoView snaps its box.
            val left = ExactOrigin.roundHalfUp((width - w) / 2.0).toFloat()
            canvas.drawRect(left, 0f, left + Math.round(w), height.toFloat(), paint)
        }
    }

    private companion object {
        /** The bar's height, and how far the line in its middle goes past it, CSS px. */
        const val BAR = 42f
        const val OUT = 6f

        /** Roboto's em, where its advances are whole numbers. */
        const val EM = 2048f
    }
}

internal object EnergyGridBalanceCardSpec : CardSpec(
    type = "energy-grid-balance",
    build = { EnergyGridBalanceCardView(ctx, card) },
    masonry = MasonrySize.Static { 1 },
    fullHeight = true,
)
