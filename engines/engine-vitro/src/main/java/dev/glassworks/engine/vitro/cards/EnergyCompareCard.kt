/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyPeriod
import dev.glassworks.engine.vitro.energy.EnergyRange
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoUnderlineSpan
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HidesItself
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.SafeAreaHost
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter

/**
 * HA's energy compare card (hui-energy-compare-card.ts, frontend 20261125.5): what the energy cards' period is compared
 * with, on an `ha-alert` with no card around it, with a link to the other comparison and a button that ends it. Without a
 * comparison the card isn't there at all, and follows its collection all the same to come back with one. (HA's page keeps an
 * empty row for it in a section until any state changes, when `hui-card` first looks at whether its card hides.)
 */
class EnergyCompareCardView internal constructor(ctx: VitroCardContext, config: CardConfig) : EnergyCardView(ctx, config), HidesItself {
    private val words = Words()
    private val alert: LinearLayout
    private var stopWaiting: (() -> Unit)? = null

    /** Whether the wrapper occupies a slot, including the initial empty cell in a section. */
    override var wantsToShow = false
        private set
    override var onWantsToShow: ((snap: Boolean) -> Unit)? = null

    init {
        dropSurface()
        val info = ctx.theme.color("info-color")
        // `ha-alert` without a title is left to right on any page.
        alert = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f))
            // `.issue-type::after`: the tint is over the text and the icon.
            foreground = GradientDrawable().apply { cornerRadius = 4f * ctx.dp; setColor(withAlpha(info, 0.12f)) }
            addView(MdiIconView(ctx.context).apply { setIcon("mdi:information-outline", info) }, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)))
            addView(words, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = ctx.px(8f); rightMargin = ctx.px(8f) })
            addView(FrameLayout(ctx.context).apply {
                addView(MdiIconView(ctx.context).apply { setIcon("mdi:close", ctx.theme.primaryTextColor) }, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                applyHaRipple(this, 18f * ctx.dp, ctx.theme.dark)
                VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.common.dismiss_alert"))
                setGuardedClickListener { compare(CompareMode.NONE) }
            }, LinearLayout.LayoutParams(ctx.px(36f), ctx.px(36f)))
        }
        addView(alert, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        visibility = View.GONE
    }

    /**
     * In a grid section the alert starts hidden but hui-card's wrapper is still present. Its empty auto row
     * keeps the grid gap until hui-card gets a new hass or the comparison changes visibility. A visibility
     * condition on the wrapper still applies. Only listen for the first change.
     */
    internal fun keepInitialGridCell() {
        alert.visibility = View.GONE
        visibility = View.VISIBLE
        wantsToShow = true
        stopWaiting = ctx.store.subscribeAny {
            ctx.main.post { if (stopWaiting != null) appear(false) }
        }
        track { endWait() }
    }

    private fun endWait() {
        stopWaiting?.invoke()
        stopWaiting = null
    }

    /**
     * `connectedWhileHidden`: it follows its collection while its view is shown, also when it's what hides the section
     * it's in (a section of only this card without a comparison). Outside a dashboard's view, by what holds it.
     */
    override fun inView(): Boolean {
        val around = generateSequence(parent as? View) { it.parent as? View }
        return (around.firstOrNull { it.parent is SafeAreaHost } ?: parent as? View)?.isShown == true
    }

    override fun show(d: EnergyData) {
        val other = d.compared
        if (other == null) {
            if (stopWaiting == null) appear(false)
            return
        }
        appear(true)
        val zones = collection?.calendar()?.first ?: return
        // `differenceInDays` of the compared period, which says how both are written.
        val days = EnergyPeriod.differenceInDays(other.end, other.start, zones.local)
        fun dates(r: EnergyRange) = HaFormat.formatDate(r.start) + if (days > 0) " - " + HaFormat.formatDate(r.end) else ""
        val next = if (d.compareMode == CompareMode.PREVIOUS) CompareMode.YOY else CompareMode.PREVIOUS
        words.say(
            dates(EnergyRange(d.start, d.end ?: EnergyPeriod.endOfDay(ctx.now(), zones.browser))), dates(other),
            "(" + HaText.ui(PREFIX + if (next == CompareMode.YOY) "compare_previous_year" else "compare_previous_period") + ")",
        ) { compare(next) }
    }

    override fun onCardFailed() {
        super.onCardFailed()
        appear(true)
    }

    private fun appear(shown: Boolean) {
        endWait()
        if (shown) alert.visibility = View.VISIBLE
        if (wantsToShow == shown) return
        wantsToShow = shown
        onWantsToShow?.let { return it(true) }
        visibility = if (shown) View.VISIBLE else View.GONE
        // `card-visibility-changed`: a section of only this card comes and goes with it.
        generateSequence(parent) { it.parent }.filterIsInstance<HaGridLayout>().firstOrNull()?.childVisibilityChanged(snap = true)
    }

    private fun compare(mode: CompareMode) {
        val c = collection ?: return
        c.setCompare(mode)
        c.refresh()
    }

    /** `energy_compare.info` with its dates bold and its link, a button that moves to the next line before it wraps. */
    @SuppressLint("ViewConstructor")
    private inner class Words : GeckoUnderlineText(ctx.context) {
        private val bold = VitroFonts.typeface(ctx.context, Inter.BOLD, 14f)
        private var template = ""
        private var parts = emptyList<Pair<String, String>>()
        private var link = ""
        private var tapped: () -> Unit = {}
        private var laidFor = -1

        init {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f * ctx.theme.fontScale)
            setTextColor(ctx.theme.primaryTextColor)
            cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, 14f)
            includeFontPadding = false
            highlightColor = 0
            movementMethod = LinkMovementMethod.getInstance()
            cssWrap()
            gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
        }

        fun say(period: String, other: String, link: String, tapped: () -> Unit) {
            template = HaText.ui(PREFIX + "info", "start" to START, "end" to END)
            parts = listOf(START to period, END to other)
            this.link = link
            this.tapped = tapped
            laidFor = -1
            contentDescription = template.replace(START, period).replace(END, "$other $link")
            // Without its width it can't break its lines yet; the text says there's one to measure.
            text = contentDescription
            requestLayout()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            if (width != laidFor && link.isNotEmpty()) {
                laidFor = width
                text = compose(width)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        private fun compose(width: Int): CharSequence {
            // The alert's text reads left to right on a right-to-left page too, against its right side.
            val out = SpannableStringBuilder(if (pageRtl(this)) LRM + template else template)
            for ((mark, dates) in parts) {
                val at = out.indexOf(mark)
                if (at < 0) continue
                out.replace(at, at + mark.length, dates)
                out.setSpan(MdTypefaceSpan(bold), at, at + dates.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (mark != END) continue
                val fits = paint.measureText(link) <= width
                val from = at + dates.length + 1
                out.insert(from - 1, if (fits) " " + link.replace(' ', NBSP) else "\n$link")
                val to = from + link.length
                out.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) { guarded("compare") { tapped() } }
                    override fun updateDrawState(ds: TextPaint) = Unit
                }, from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(GeckoUnderlineSpan(ctx.theme.primaryTextColor), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            // `line-height: normal`.
            val fm = paint.fontMetrics
            val (line, above) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, textSize)
            out.setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, line - above)), 0, out.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            return out
        }
    }

    private companion object {
        const val PREFIX = "ui.panel.lovelace.cards.energy.energy_compare."
        const val NBSP = '\u00A0'
        const val LRM = "\u200E"

        /** Stand in for the dates while the words are looked up: private-use characters no translation has. */
        const val START = "\uE000"
        const val END = "\uE001"
    }
}

internal object EnergyCompareCardSpec : CardSpec(
    type = "energy-compare",
    build = { EnergyCompareCardView(ctx, card) },
    masonry = MasonrySize.Static { 1 },
)
