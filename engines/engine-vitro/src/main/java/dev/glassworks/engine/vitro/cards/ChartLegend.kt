/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssNoOptionalLigatures
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.A11yRole
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * One legend entry: its color, name and (history graph) current value, and whether a tap on its name opens it, or the
 * [entity] it's one series of (a climate has several).
 */
class LegendItem(val id: String, val name: String, val color: Int, val value: String?, val opens: Boolean = true, val entity: String = id)

/** `ha-chart-base`'s `_hiddenDatasets`: which of a chart's legend entries are hidden. A chart that gets new data keeps them. */
internal class HiddenSeries {
    var ids: Set<String> = emptySet()
        private set

    /** `_handleDatasetToggle`; [solo] `_soloLegend`: hides every other of [all], or shows them all again if they are already. */
    fun toggle(id: String, solo: Boolean, all: List<LegendItem>) {
        val others = all.map { it.id }.filter { it != id }
        ids = when {
            !solo -> if (id in ids) ids - id else ids + id
            id !in ids && others.all { it in ids } -> emptySet()
            else -> others.toSet()
        }
    }
}

/**
 * `ha-chart-base`'s HTML legend: centered rows (8 px apart) of 24 px items, each a check-circle in the series color
 * (18 px), the name (12 px) and its value in the secondary color; 12 px above it. On a touch screen
 * ([VitroCardContext.touch], HA's `@media (pointer: coarse)`) the entries are 40 px high with no row gap and their
 * toggle gets 11 px before it, so a finger can hit it; the chip keeps its 24 px. Collapsed, it shows only the
 * entries that fit in two rows (three in a list under 450 px) and a "More (N)" chip after them
 * (`LegendFitController`); the chip expands it to every
 * entry and a "Less" chip. [expanded] starts from the card's `expand_legend`. Expanding or collapsing only lays the
 * legend out again: the chart keeps its paths, unless a fixed slot gives it a new height.
 */
class ChartLegendView(private val ctx: VitroCardContext) : ViewGroup(ctx.context), LaysOutFromOriginY {
    private val gap = 8f * ctx.dp
    private val touch = ctx.touch

    /** `row-gap`: none on a touch screen, else the 8 px gap. */
    private val rowGap = if (touch) 0f else gap
    var onLabel: ((String) -> Unit)? = null

    /**
     * How far the legend's exact top is from where the view is, device px, read as it lays out: a chart above it is
     * 348.35 px tall, say. Its rows, their check icons and the chip snap from there (#3508).
     */
    var origin: () -> Float = { 0f }

    /**
     * Shows or hides an entry's series: a tap on its toggle, or on a name that opens nothing. `solo`: a long press, which
     * hides every other one. Null for a chart whose series always show. Set before [setItems], as [hidden] is.
     */
    var onToggle: ((id: String, solo: Boolean) -> Unit)? = null

    /** The entries whose series are hidden: an empty circle and a paler name. */
    var hidden: Set<String> = emptySet()

    /** Whether every entry shows (`expandLegend`). */
    var expanded: Boolean = false
        set(v) { if (field != v) { field = v; updateChip(); requestLayout() } }

    /** Whether the legend keeps its 12 px top padding with no entries (HA's legend element with an empty list). */
    var padWhenEmpty: Boolean = false
        set(v) { if (field != v) { field = v; requestLayout() } }

    /**
     * 2027.1's legend beside a chart of bars (`.axis-legend`), left of it in every language: a row an entry, together as high as
     * the bars' grid, which starts [Beside.top] under the legend's top and ends [Beside.bottom] over its end (CSS px). As wide
     * as its widest entry, 200 px or two fifths of the chart's room at most, and with no chip.
     */
    internal class Beside(val top: Float, val bottom: Float)
    internal var beside: Beside? = null
        set(v) { field = v; requestLayout() }

    /** The chart's height before it's cut to whole px, which its bars are placed by. */
    internal var besidePx = 0f

    private fun rowHeight(b: Beside): Float = (besidePx - (b.top + b.bottom) * ctx.dp) / max(1, entries.size)

    /** The legend's exact height in device px after its last measure ([dev.glassworks.engine.vitro.ui.ExactHeight]). */
    internal var exactHeightPx: Float = 0f
        private set

    private fun measureBeside(b: Beside, room: Int, height: Int) {
        val cap = min(200f * ctx.dp, room * 0.4f)
        val row = MeasureSpec.makeMeasureSpec(max(0f, rowHeight(b)).toInt(), MeasureSpec.EXACTLY)
        var widest = 0f
        for ((sh, li) in shrinks.zip(entries)) {
            val most = floor(max(0f, cap - sh.around)).toInt()
            if (sh.label.maxWidth != most) sh.label.maxWidth = most
            widest = max(widest, min(cap, sh.around + CssFlex.width(sh.label)))
            li.measure(MeasureSpec.makeMeasureSpec(ceil(cap).toInt(), MeasureSpec.AT_MOST), row)
        }
        fit = entries.size
        exactHeightPx = height.toFloat()
        setMeasuredDimension(Math.round(widest), height)
    }

    private fun layOutBeside(b: Beside, width: Int) {
        val rowH = rowHeight(b)
        val rtl = dev.glassworks.engine.vitro.ui.pageRtl(this)
        entries.forEachIndexed { i, c ->
            // In the middle of its row: its own height is cut to whole px.
            val exact = origin() + b.top * ctx.dp + i * rowH + (rowH - c.measuredHeight) / 2f
            val top = ExactOrigin.roundHalfUp(exact.toDouble())
            val x = if (rtl) width - exactWidth(c) else 0f
            c.layout(Math.round(x), top, Math.round(x) + c.measuredWidth, top + c.measuredHeight)
            centerIn(c as ViewGroup, exact, top)
            placeTexts(c, x)
        }
    }

    /** Called when the chip expands or collapses the legend, for a card that keeps the state across redraws. */
    var onExpandedChange: ((Boolean) -> Unit)? = null

    private val entries = ArrayList<View>()

    /**
     * Each entry's name, the width its `li` max-width leaves it (unbounded with one entry) and the room its toggle,
     * sides and value take, all px: an entry also shrinks to the row (`li { overflow: hidden }` lets a flex item go
     * under its content), and only its name gives way, since the value doesn't shrink (`flex-shrink: 0`). The room is
     * kept fractional, as the browser's flex layout has it, and floored once: rounding each part on its own (the value
     * up to its whole pixels) took up to a pixel from the name, and cut "Livin…" to "Livi…" where GeckoView kept it.
     */
    private class Shrink(val label: TextView, val value: TextView?) {
        var max = Float.MAX_VALUE
        var around = 0f
    }
    private val shrinks = ArrayList<Shrink>()

    /** The entries that fit in two rows with the chip after them, as the last measure found. */
    private var fit = 0

    // ha-assist-chip's `.label`: `overflow: hidden; text-overflow: ellipsis; white-space: nowrap` (ha-chip-base.ts:403-407).
    private val chipLabel = cssText(ctx, ctx.fixedTextSize(CHIP_TEXT), ctx.primaryInk, 500).apply {
        // The page's paragraph in a right-to-left language, as HA's chip label takes it (#3027).
        (this as? dev.glassworks.engine.vitro.ui.GeckoCutText)?.pageParagraph = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        ownFontLineHeight() // `line-height: 1.25rem`
    }
    private val chipIcon = MdiIconView(ctx.context)

    /**
     * The `legend-more` item: an `li` (24 px high, 2 px sides) holding HA's filled assist chip: 8 px, the label in
     * 12.25 px medium, 4 px, an 18 px chevron, 8 px, on the primary text color at 15 % (a pill).
     */
    private val chip: View = android.widget.FrameLayout(ctx.context).apply {
        setPadding(ctx.px(2f), 0, ctx.px(2f), 0)
        // A flex row: its chevron on the left in a right-to-left page (#3027).
        val pill = dev.glassworks.engine.vitro.ui.MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Math.round(8f * ctx.dp), 0, Math.round(8f * ctx.dp), 0)
            // The default comes from --rgb-primary-text-color at the root, before a card sets its text.
            fun fill() = ctx.componentInk("ha-assist-chip-filled-container-color")
                ?: CardSurface.withAlpha(ctx.theme.primaryTextColor, 0.15f)
            val pillFill = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 12f * ctx.dp
                setColor(fill())
            }
            background = pillFill
            ctx.onColors(this) {
                chipLabel.setTextColor(ctx.primaryInk)
                chipIcon.tintColor = ctx.primaryInk
                pillFill.setColor(fill())
            }
            isClickable = true
            setGuardedClickListener {
                expanded = !expanded
                onExpandedChange?.invoke(expanded)
            }
        }
        pill.addView(chipLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        pill.addView(chipIcon, LinearLayout.LayoutParams(Math.round(18f * ctx.dp), Math.round(18f * ctx.dp)).apply { marginStart = Math.round(4f * ctx.dp) })
        addView(pill, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /**
     * An entry's `li`. HA's toggle is a button as high as the row, up to the name, and the name one as high as its letters,
     * 2 mm on an S1: a finger just above or below it, or on the value, means the name too, not the toggle ([pastToggle]).
     */
    private class Entry(ctx: VitroCardContext) : dev.glassworks.engine.vitro.ui.MirrorLinearLayout(ctx.context) {
        private var downX = Float.NaN

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // CSS `overflow: hidden` clips at the padding box, not the content box (keeps "1," at 1x w150, #4908).
            clipToPadding = false
        }

        override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
            val action = e.actionMasked
            if (action == android.view.MotionEvent.ACTION_DOWN) downX = e.x
            // A click is posted as the finger goes: it still knows where that was, and whatever comes later doesn't.
            return super.dispatchTouchEvent(e).also { if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) post { downX = Float.NaN } }
        }

        /** Whether the click now came from a finger past the toggle; TalkBack's and a key's have none. */
        fun pastToggle(): Boolean {
            val x = downX
            val icon = getChildAt(0)
            val name = getChildAt(1)
            return if (name.left >= icon.right) x >= name.left else x <= name.right
        }
    }

    /** The items drawn now ([setItems]). */
    private var items: List<LegendItem> = emptyList()

    /** Whether the legend draws [other] already: the same series, names, colors and values, in order. */
    fun shows(other: List<LegendItem>): Boolean = items.size == other.size && items.indices.all { i ->
        val a = items[i]
        val b = other[i]
        a.id == b.id && a.name == b.name && a.color == b.color && a.value == b.value
    }

    private var drawnHidden: Set<String> = emptySet()

    /** What TalkBack reads of an entry that hides its series: its name and value. */
    private fun said(it: LegendItem) = listOfNotNull(it.name, it.value?.ifEmpty { null }).joinToString(", ")

    /**
     * Shows [items] by changing only their values, where they're the entries drawn now: a sensor's report builds no
     * views. False when it takes [setItems].
     */
    fun update(items: List<LegendItem>): Boolean {
        val same = hidden == drawnHidden && this.items.size == items.size && items.indices.all { i ->
            val a = this.items[i]
            val b = items[i]
            a.id == b.id && a.name == b.name && a.color == b.color && a.opens == b.opens && a.value.isNullOrEmpty() == b.value.isNullOrEmpty()
        }
        if (!same) return false
        val before = this.items
        this.items = items
        for ((i, it) in items.withIndex()) if (before[i].value != it.value) {
            shrinks[i].value?.text = it.value
            room(shrinks[i], it)
            if (onToggle != null) entries[i].contentDescription = said(it)
        }
        return true
    }

    /**
     * `li { max-width }` (300 px with a value, else 220, with more than one entry) holds the whole entry: its 2 px
     * sides, the 18 px toggle and 4 px (on touch, no sides and an 11 + 18 + 4 px toggle), and the value
     * (`flex-shrink: 0`), so the name shrinks to what they leave.
     */
    private fun room(sh: Shrink, item: LegendItem) {
        val multiple = items.size > 1
        val valueText = sh.value?.let { v -> v.paint.measureText(v.text.toString()) } ?: 0f
        val valuePx = if (sh.value != null) 4f * ctx.dp + valueText else 0f
        val aroundCss = if (touch) 33f else 26f
        sh.around = aroundCss * ctx.dp + valuePx
        sh.max = if (multiple) max(0f, ((if (item.value != null) 300f else 220f) - aroundCss) * ctx.dp - valuePx) else Float.MAX_VALUE
        sh.label.maxWidth = if (multiple) floor(sh.max).toInt() else Int.MAX_VALUE
        // Its own whole pixels, whatever the name left: a value measured a pixel short would wrap onto a line the
        // legend doesn't show.
        sh.value?.layoutParams = LinearLayout.LayoutParams(ceil(valueText.toDouble()).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = Math.round(4f * ctx.dp) }
    }

    /** The entry TalkBack or a key is on, or its name ([name]). */
    private class Focused(val id: String, val name: Boolean, val spoken: Boolean)

    private fun focused(): Focused? {
        for ((i, li) in entries.withIndex()) for (part in listOf(li, shrinks[i].label)) {
            if (part.isAccessibilityFocused || part.isFocused) return Focused(items[i].id, part !== li, part.isAccessibilityFocused)
        }
        return null
    }

    /** `_restoreLegendFocus`: the entries are new and may have moved, and the focus stays on the same series. */
    private fun restore(was: Focused) {
        val i = items.indexOfFirst { it.id == was.id }
        val li = entries.getOrNull(i) ?: return
        val part = shrinks[i].label.takeIf { was.name && it.isClickable } ?: li
        // Once it's laid out: TalkBack asks where it is.
        part.post {
            if (li !in entries) return@post
            if (was.spoken) part.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) else part.requestFocus()
        }
    }

    fun setItems(items: List<LegendItem>) {
        val was = focused()
        this.items = items
        drawnHidden = hidden
        removeAllViews()
        entries.clear()
        shrinks.clear()
        for (it in items) {
            // `li` is a flex row: its toggle on the right of the name in a right-to-left page (#3027).
            val li = Entry(ctx).apply {
                // Touch: `li { padding: 0 }` and the toggle's own 11 px before the icon.
                if (!touch) setPadding(ctx.px(2f), 0, ctx.px(2f), 0)
            }
            val off = it.id in hidden
            val opens = it.opens && onLabel != null
            onToggle?.let { toggle ->
                li.setGuardedClickListener { _ -> if (li.pastToggle() && opens) onLabel?.invoke(it.entity) else toggle(it.id, false) }
                li.setOnLongClickListener { _ -> toggle(it.id, true); true }
                VitroAccess.role(li, A11yRole.TOGGLE_BUTTON, said(it), checked = { !off })
            }
            val marker = MdiIconView(ctx.context).apply {
                if (off) setIcon("mdi:circle-outline", ctx.secondaryInk) else setIcon("mdi:check-circle", it.color)
            }
            li.addView(marker,
                LinearLayout.LayoutParams(Math.round(18f * ctx.dp), Math.round(18f * ctx.dp)).apply {
                    if (touch) marginStart = Math.round(11f * ctx.dp)
                    marginEnd = Math.round(4f * ctx.dp)
                })
            val label = cssText(ctx, ctx.pageSize(PageSize.S), if (off) ctx.secondaryInk else ctx.primaryInk).apply {
                (this as? dev.glassworks.engine.vitro.ui.GeckoCutText)?.pageParagraph = true
                cssNoOptionalLigatures()
                text = it.name
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                val toggle = onToggle
                if (toggle == null || opens) {
                    isClickable = true
                    setGuardedClickListener { _ -> onLabel?.invoke(it.entity) }
                    if (toggle != null) setOnLongClickListener { _ -> toggle(it.id, true); true }
                }
            }
            lineBox(ctx, label, ctx.pageSize(PageSize.S), 1.2f)
            val value = it.value?.takeIf { v -> v.isNotEmpty() }?.let { v ->
                cssText(ctx, ctx.pageSize(PageSize.S), ctx.secondaryInk).apply {
                    (this as? dev.glassworks.engine.vitro.ui.GeckoCutText)?.pageParagraph = true
                    text = v
                    maxLines = 1
                }
            }
            li.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (value != null) li.addView(value)
            ctx.onColors(li) {
                if (off) marker.tintColor = ctx.secondaryInk
                label.setTextColor(if (off) ctx.secondaryInk else ctx.primaryInk)
                value?.setTextColor(ctx.secondaryInk)
            }
            shrinks += Shrink(label, value).also { sh -> room(sh, it) }
            entries += li
            addView(li)
        }
        if (items.isNotEmpty()) addView(chip)
        fit = items.size
        updateChip()
        requestLayout()
        was?.let(::restore)
    }

    /** The chip's label (`expand_legend` / `collapse_legend`, in the user's language, #3027) for the state and [fit]. */
    private fun chipText(fitNow: Int): String =
        if (expanded) dev.glassworks.engine.vitro.data.HaText.ui("ui.components.history_charts.collapse_legend")
        else "${dev.glassworks.engine.vitro.data.HaText.ui("ui.components.history_charts.expand_legend")} (${entries.size - fitNow})"

    private fun updateChip() {
        val text = chipText(fit)
        if (chipLabel.text.toString() != text) chipLabel.text = text
        chipIcon.setIcon(if (expanded) "mdi:chevron-up" else "mdi:chevron-down", ctx.primaryInk)
    }

    /**
     * The chip's width with [text] as its label: 2 + 8 + label + 4 + 18 + 8 + 2 px, each part rounded as the chip's
     * views round it (the label to its TextView's whole pixels), so the width the fit counts on is the width the
     * chip measures and a chip the fit puts in row two stays there.
     */
    internal fun chipWidth(text: String): Float {
        val label = ceil(chipLabel.paint.measureText(text).toDouble()).toInt() + chipLabel.paddingLeft + chipLabel.paddingRight
        return (2 * ctx.px(2f) + 2 * Math.round(8f * ctx.dp) + label + Math.round(4f * ctx.dp) + Math.round(18f * ctx.dp)).toFloat()
    }

    private val itemH get() = Math.round(24f * ctx.dp)

    /** An entry's height: 24 px, or 40 on a touch screen (`li:has(.legend-toggle)`). */
    private val entryH get() = Math.round((if (touch) 40f else 24f) * ctx.dp)

    /** The views in the flow: collapsed, the entries that fit and the chip; expanded, all of them and the chip. */
    private fun shown(): List<View> {
        if (entries.isEmpty()) return emptyList()
        val visible = if (expanded) entries else entries.subList(0, fit)
        return if (fit < entries.size) visible + chip else visible
    }

    private fun rows(width: Int): List<List<View>> {
        val rows = ArrayList<MutableList<View>>()
        var used = 0f
        for (c in shown()) {
            val w = c.measuredWidth
            if (rows.isEmpty() || used + gap + w > width) {
                rows += mutableListOf(c)
                used = w.toFloat()
            } else {
                rows.last() += c
                used += gap + w
            }
        }
        return rows
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        beside?.let { return measureBeside(it, w, MeasureSpec.getSize(heightMeasureSpec)) }
        val itemSpec = MeasureSpec.makeMeasureSpec(itemH, MeasureSpec.EXACTLY)
        val entrySpec = MeasureSpec.makeMeasureSpec(entryH, MeasureSpec.EXACTLY)
        for (sh in shrinks) {
            val cap = floor(max(0f, min(sh.max, w - sh.around))).toInt()
            if (sh.label.maxWidth != cap) sh.label.maxWidth = cap
        }
        for (e in entries) e.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), entrySpec)
        if (entries.isNotEmpty()) {
            // LegendFitController: the chip's width depends on how many entries it hides, which depends on its width;
            // the frontend settles that over its resize observer, here in a few rounds.
            val widths = FloatArray(entries.size) { entries[it].measuredWidth.toFloat() }
            var f = entries.size
            // Three rows in a list under 450 px (a phone's or a narrow card's), else two.
            val maxRows = if (w / ctx.dp < NARROW_WIDTH) NARROW_MAX_ROWS else MAX_ROWS
            repeat(4) {
                val next = fitInRows(widths, chipWidth(chipText(f)), w.toFloat(), gap, maxRows)
                if (next == f) return@repeat
                f = next
            }
            fit = f
            updateChip()
            chip.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), itemSpec)
        }
        val rowList = rows(w)
        // Each row is as high as its tallest item (`align-items: center`): a row of only the chip is 24 px.
        val exactNatural = if (rowList.isEmpty()) (if (padWhenEmpty) 12f * ctx.dp else 0f)
            else 12f * ctx.dp + rowList.sumOf { r -> (if (touch && r.any { it !== chip }) 40.0 else 24.0) * ctx.dp }.toFloat() + (rowList.size - 1) * rowGap
        exactHeightPx = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec).toFloat() else exactNatural
        // A fixed slot caps the legend (`max-height: 60%`): the rows past it are cut off, as HA's scroll out of view.
        setMeasuredDimension(w, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else ExactOrigin.roundHalfUp(exactNatural.toDouble()))
    }

    /** How far the finger that's down is moved, so the space between two entries is half the one's and half the other's. */
    private var toEntry = 0f

    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            toEntry = 0f
            for (c in entries) if (c.visibility == VISIBLE && e.y >= c.top && e.y < c.bottom) {
                if (e.x >= c.right && e.x < c.right + gap / 2) toEntry = c.right - 0.5f - e.x
                if (e.x < c.left && e.x >= c.left - gap / 2) toEntry = c.left + 0.5f - e.x
            }
        }
        val by = toEntry
        e.offsetLocation(by, 0f)
        return super.dispatchTouchEvent(e).also { e.offsetLocation(-by, 0f) }
    }

    override fun layOutFromOriginY() = onLayout(false, left, top, right, bottom)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val shown = shown().toSet()
        // Entries past the fit stay children (they're measured for it), out of the flow and hidden, as HA's
        // `li.overflow` (`position: absolute; visibility: hidden`).
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c in shown) {
                if (c.visibility != VISIBLE) c.visibility = VISIBLE
            } else {
                if (c.visibility != INVISIBLE) c.visibility = INVISIBLE
                c.layout(0, 0, 0, 0)
            }
        }
        beside?.let { return layOutBeside(it, r - l) }
        var y = 12.0 * ctx.dp
        val w = r - l
        // The `ul` wraps from the inline start: from the right in a right-to-left page (#3027). The rows are placed by hand,
        // which Android's own direction doesn't flip, so a page laid out right to left by Android reads so too (#3222 review).
        val rtl = dev.glassworks.engine.vitro.ui.pageRtl(this)
        val from = origin().toDouble()
        for (row in rows(w)) {
            val total = row.sumOf { exactWidth(it).toDouble() }.toFloat() + gap * (row.size - 1)
            val rowH = (if (touch && row.any { it !== chip }) 40.0 else 24.0) * ctx.dp
            var x = (w - total) / 2f
            for (c in if (rtl) row.asReversed() else row) {
                val exact = from + y + (rowH - c.measuredHeight) / 2.0
                val top = ExactOrigin.roundHalfUp(exact)
                c.layout(Math.round(x), top, Math.round(x) + c.measuredWidth, top + c.measuredHeight)
                centerIn(c as ViewGroup, exact.toFloat(), top)
                placeTexts(c, x)
                x += exactWidth(c) + gap
            }
            y += rowH + rowGap
        }
    }

    /** A text's own width, unless it's cut: its view is that rounded up to whole px. */
    private fun textWidth(v: View): Float = if (v is TextView) min(CssFlex.width(v), v.measuredWidth.toFloat()) else v.measuredWidth.toFloat()

    /**
     * What an [entry] takes in its row, px: the browser adds up its sides, its toggle and its name's and its value's own widths
     * uncut. With each rounded, the entries after it stood a px further on, and a centered row started too far out or in (#4767).
     */
    private fun exactWidth(entry: View): Float {
        if (entry !is Entry) return entry.measuredWidth.toFloat()
        var px = (if (touch) 33f else 26f) * ctx.dp
        for (i in 1 until entry.childCount) px += textWidth(entry.getChildAt(i)) + if (i > 1) 4f * ctx.dp else 0f
        return px
    }

    /** The toggle and the texts of an [entry] where their own widths put them, in an entry that starts at [x]. */
    private fun placeTexts(entry: ViewGroup, x: Float) {
        if (entry !is Entry) return
        val rtl = dev.glassworks.engine.vitro.ui.pageRtl(this)
        // From the entry's start: its side (2 px, or the toggle's own 11 on touch), the 18 px toggle, the name and the value, 4 px apart.
        var at = (if (touch) 11f else 2f) * ctx.dp
        val whole = exactWidth(entry)
        for (i in 0 until entry.childCount) {
            val v = entry.getChildAt(i)
            val w = if (v is TextView) textWidth(v) else 18f * ctx.dp
            val left = x + if (rtl) whole - at - w else at
            // A text hugs the start of its view, which is up to a px wider: the right in a right-to-left page.
            if (v is TextView) v.translationX = left - (entry.left + v.left) - if (rtl) v.measuredWidth - w else 0f
            else v.offsetLeftAndRight(Math.round(left) - entry.left - v.left)
            at += w + 4f * ctx.dp
        }
    }

    /**
     * The icons and the chip's label in [item], centered in it from its [exact] top, not the [top] it's laid out at: a
     * 27 px icon is 4.5 px down a 36 px row, where a view's gravity drops the half.
     */
    private fun centerIn(item: ViewGroup, exact: Float, top: Int) {
        for (i in 0 until item.childCount) {
            val v = item.getChildAt(i)
            if (v is ViewGroup) {
                centerIn(v, exact, top)
            } else if (v is MdiIconView || v === chipLabel) {
                v.offsetTopAndBottom(ExactOrigin.roundHalfUp((exact + (item.height - v.height) / 2f).toDouble()) - top - v.top)
            }
        }
    }

    companion object {
        /** `MAX_ROWS` of `legend-fit-controller.ts`. */
        const val MAX_ROWS = 2

        /** `NARROW_MAX_ROWS`: the rows a list narrower than [NARROW_WIDTH] (CSS px) fits. */
        const val NARROW_MAX_ROWS = 3
        const val NARROW_WIDTH = 450f

        /** The chip label's size: HA's small button text. */
        const val CHIP_TEXT = 12.25f

        /**
         * `fitInRows`: how many items of [widths] fit in [maxRows] wrapping rows of [rowWidth], [gap] apart, leaving
         * room for the "more" item ([moreWidth]) after them when not all of them fit.
         */
        fun fitInRows(widths: FloatArray, moreWidth: Float, rowWidth: Float, gap: Float, maxRows: Int): Int {
            fun fits(end: Float, width: Float) = end == 0f || end + gap + width <= rowWidth
            var rows = 1
            var end = 0f
            var fit = 0
            for ((index, width) in widths.withIndex()) {
                if (rows < maxRows || fits(end, moreWidth)) fit = index
                if (fits(end, width)) {
                    end += (if (end == 0f) 0f else gap) + width
                } else {
                    rows++
                    end = width
                }
                if (rows > maxRows) return fit
            }
            return widths.size
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Chart scenes: the line chart, the timeline and the statistics chart
// ---------------------------------------------------------------------------------------------
