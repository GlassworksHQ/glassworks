/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.Layout
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.jsDateMs
import dev.glassworks.engine.vitro.model.HaStringCompare
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GeckoWrap
import dev.glassworks.engine.vitro.ui.HaCheckbox
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import java.util.Calendar
import java.util.Locale
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import kotlin.math.ceil
import kotlin.math.roundToInt

/** One item of a `todo.*` list, as `todo/item/subscribe` sends it. */
/** [pending]: added here and not yet listed by Home Assistant (its [uid] is made up; a real one can look alike). */
/** [noStatus]: its `status` is null, neither done nor to do. */
/** [uid] is empty when the list gave none: Home Assistant would look the item up by name, so it takes no change. */
/** [due]: a date (`2026-11-26`) or a date and time; [description] and [completedTime] as HA keeps them. */
data class TodoItem(
    val uid: String,
    val summary: String,
    val completed: Boolean,
    val pending: Boolean = false,
    val due: String? = null,
    val description: String? = null,
    val completedTime: String? = null,
    val noStatus: Boolean = false,
) {
    /** `needs_action`. */
    val active: Boolean get() = !completed && !noStatus

    /** Whether a change can name this very item: two can be called "Milk". */
    val named: Boolean get() = uid.isNotEmpty() && !pending
}

/**
 * HA's `_getDueDate` (`hui-todo-list-card.ts:713-719`): a date-only string is due at the end of that day in the device
 * time zone (`endOfDay(new Date("${due}T00:00:00"))`); a date-time string at that instant. Null when absent or invalid.
 */
internal fun todoDueMs(raw: String?): Long? {
    if (raw == null) return null
    val tz = HaLocale.deviceTimeZone()
    return if ('T' !in raw) {
        val parts = raw.split('-').mapNotNull { it.toIntOrNull() }
        if (parts.size < 3) return null
        java.util.GregorianCalendar(tz).apply {
            clear()
            set(parts[0], parts[1] - 1, parts[2], 23, 59, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis
    } else {
        jsDateMs(raw)
    }
}

/** Whether [item] is due on a date, and that date is today. */
internal fun todoDueToday(item: TodoItem, now: Long): Boolean {
    val dueMs = todoDueMs(item.due) ?: return false
    return 'T' !in item.due.orEmpty() && java.util.GregorianCalendar(HaLocale.deviceTimeZone()).run {
        timeInMillis = now
        val d = get(Calendar.YEAR) * 400 + get(Calendar.DAY_OF_YEAR)
        timeInMillis = dueMs
        d == get(Calendar.YEAR) * 400 + get(Calendar.DAY_OF_YEAR)
    }
}

/**
 * HA's due line: "Today" for a date due today, else the relative time ("In 2 days", "Last week"), and whether
 * it's past. A date is due at the end of its day; a date and time at that instant.
 */
internal fun todoDueText(item: TodoItem, now: Long): Pair<String, Boolean>? {
    val dueMs = todoDueMs(item.due) ?: return null
    val tz = HaLocale.deviceTimeZone()
    val label = if (todoDueToday(item, now)) HaText.ui("ui.panel.lovelace.cards.todo-list.today")
    else HaFormat.capitalize(HaFormat.relativeTime(dueMs, now, zone = tz))
    return label to (dueMs < now)
}

/**
 * HA's `_sortItems` (`hui-todo-list-card.ts:228-256`):
 * - `alpha_asc` / `alpha_desc`: `caseInsensitiveStringCompare` in `hass.locale.language` (accent-sensitive, numeric).
 * - `duedate_asc` / `duedate_desc`: `_getDueDate(item) ?? Infinity`, so undated items sort last in `duedate_asc` and
 *   first in `duedate_desc`, preserving original order on ties.
 *   Note on equal due timestamps: HA compares two freshly constructed `Date` instances with `===` (`s === o ? 0 : s < o ? -order : order`),
 *   which is never true for two `Date` objects, yielding `+order` for every equal pair (an inconsistent comparator under
 *   ECMA-262 23.1.3.30 whose tie order is engine-defined: V8 TimSort reverses same-day ties in `duedate_desc` while
 *   SpiderMonkey/Gecko MergeSort reverses them in `duedate_asc`). Vitro intentionally compares timestamps (`aDue == bDue -> 0`)
 *   so same-day ties keep stable server order deterministically across host and panel.
 * - `none`: server order unchanged.
 */
internal fun sortTodoItems(items: List<TodoItem>, sortMode: String): List<TodoItem> {
    if (items.size < 2) return items
    return when (sortMode) {
        "alpha_asc", "alpha_desc" -> {
            val order = if (sortMode == "alpha_asc") 1 else -1
            val cmp = HaStringCompare(Locale.forLanguageTag(HaLocale.current.language), caseInsensitive = true)
            items.sortedWith { a, b -> order * cmp.compare(a.summary, b.summary) }
        }
        "duedate_asc", "duedate_desc" -> {
            val order = if (sortMode == "duedate_asc") 1 else -1
            items.map { it to (todoDueMs(it.due) ?: Long.MAX_VALUE) }
                .sortedWith { (_, aDue), (_, bDue) ->
                    when {
                        aDue == bDue -> 0
                        aDue < bDue -> -order
                        else -> order
                    }
                }
                .map { it.first }
        }
        else -> items
    }
}

internal const val TODO_LIST_TOP = 8f

/**
 * Before 2026.12 the list is Material's `mwc-list`, whose `letter-spacing: 0.009375em` of its own 14 px every text in it
 * inherits: the rows', the headers' and the empty list's, 0.13 px at any [size].
 */
internal fun TextView.todoSpacing(modern: Boolean, size: Float) { if (!modern) setCssLetterSpacing(0.009375f * 14f / size) }

/** HA's empty paragraph sets the origin of the completed rows below it. */
internal fun TextView.emptyTodoMessage(ctx: VitroCardContext, modern: Boolean): TextView = apply {
    text = HaText.ui("ui.panel.lovelace.cards.todo-list.no_unchecked_items")
    if (modern) {
        // HA's p.empty has a 1em margin above and below, and 16px 32px padding.
        val bodySize = ctx.pageSize(PageSize.M)
        val inset = 16f + ctx.pageCssPx(PageSize.M)
        val topAfterListPadding = inset - TODO_LIST_TOP
        setPadding(ctx.px(32f), ctx.px(topAfterListPadding), ctx.px(32f), ctx.px(inset))
        cssWrap()
        lineBox(ctx, this, bodySize, 1.6f, cumulative = true, gecko = true)
    } else {
        // The same box, on Material's 21 px lines. Its places are the page's own (GeckoView, frontend 20261028.8): the text's
        // line 38 px down the card, which has 16 px of padding, and the next header 31 px under the last line.
        todoSpacing(modern, 14f)
        setPadding(ctx.px(32f), ctx.px(22f), ctx.px(32f), ctx.px(31f))
        cssWrap()
        lineBox(ctx, this, 14f / ctx.theme.fontScale, 1.5f, cumulative = true, gecko = true) // on 14 px text, as all of the older list
    }
}

/**
 * Both the section title and the item contents are centered before GeckoView snaps to pixels. The row is a flex row:
 * the checkbox on the right in a right-to-left page ([MirrorLinearLayout], #3104).
 */
internal open class TodoRow(context: Context) : MirrorLinearLayout(context) {
    private var center = Float.NaN
    protected val middle: Float get() = if (center.isNaN()) height / 2f else center

    /** Keep the fraction lost when snapList rounded this row's top. */
    fun snap(top: Float, heightPx: Float) {
        val next = top - top.roundToInt() + heightPx / 2
        if (next == center) return
        center = next
        onCenterChanged()
        requestLayout()
    }

    // A new line count needs a fresh span even if the menu keeps the row the same height.
    protected fun invalidateSnap() { center = Float.NaN }

    protected open fun onCenterChanged() {}

    /** The height of one of [text]'s lines, px: HA's 1.6. */
    protected open fun linePx(text: TextView): Float = text.textSize * 1.6f

    // The span is relative to the rounded top of the text block, not its first baseline.
    protected fun snapLines(text: TextView, top: Float) {
        if (text.lineCount <= 1) return
        val split = above(text)
        val run = CssLineBoxSpan.Run(0, 0, split, linePx(text) - split)
        val first = top - top.roundToInt() + split
        val span = CssLineBoxSpan(emptyList(), run, cumulative = true, baselineAbove = first)
        fun put(s: Spannable) {
            s.getSpans(0, s.length, CssLineBoxSpan::class.java).forEach(s::removeSpan)
            s.setSpan(span, 0, s.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
        if (text is TodoText) text.restyle(::put) else text.text = SpannableString(text.text).also(::put)
    }

    protected fun above(text: TextView): Float {
        val fm = text.paint.fontMetrics
        return CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, text.textSize, linePx(text))
    }
}

internal class TodoHeaderRow(context: Context) : TodoRow(context) {
    private val title get() = getChildAt(0) as TextView
    var lines = 1
        private set
    private val blockTop get() = middle - lines * title.textSize * 1.6f / 2

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // A weighted LinearLayout child can shrink past its longest word. HA's h2 is a flex item:
        // let it push the menu into the end padding before breaking a word, but keep breaks between words.
        if (title.lineCount <= 1) return
        val minimum = PlantReadingsRow.minContent(title).toInt()
        if (minimum > title.measuredWidth) {
            title.measure(MeasureSpec.makeMeasureSpec(minimum, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        }
    }

    fun updateLines(): Boolean {
        val count = title.lineCount.coerceAtLeast(1)
        if (count == lines) return false
        lines = count
        invalidateSnap()
        return true
    }

    override fun onCenterChanged() = snapLines(title, blockTop)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val baseline = blockTop + above(title)
        title.offsetTopAndBottom(baseline.roundToInt() - title.top - title.baseline)
    }
}

/**
 * An item's row. [oldLinePx]: before 2026.12 (`ha-check-list-item`), whose texts are all on mwc's 21 px lines, in px. Its
 * rows keep their own strike and box, and aren't mirrored.
 */
internal class TodoItemRow(context: Context, completed: Boolean, private val oldLinePx: Float? = null) : TodoRow(context) {
    override val mirrors: Boolean get() = oldLinePx == null && super.mirrors

    override fun linePx(text: TextView): Float = oldLinePx ?: super.linePx(text)

    lateinit var summary: TextView
    var description: TodoDescription? = null
    var due: TextView? = null
    var clock: View? = null
    private val bounds = Rect()
    private val strike = if (completed && oldLinePx == null) Paint() else null

    private fun blockHeight(v: View): Float = if (v is TextView && !v.hasInlineImages) v.lineCount * linePx(v) else MdStack.exactOf(v).toFloat()

    // At 1.5x a 33.6 px summary and a 28.8 px due line may round in opposite directions
    // within the same 122.4 px row. Keep the column's exact top until placing each baseline.
    private inline fun lines(visit: (View, Float) -> Unit) {
        val dp = resources.displayMetrics.density
        val column = ArrayList<Pair<View, Float>>(3)
        column += summary to 0f
        val d = description
        d?.visible?.forEach { column += d.views[it] to d.gapCss(it) * dp }
        val under = (d?.bottomCss ?: 0f) * dp
        due?.let { column += it to under }
        var total = if (due == null) under else 0f
        for ((view, gap) in column) total += gap + blockHeight(view)
        var y = middle - total / 2
        for ((view, gap) in column) {
            y += gap
            val top = y
            y += blockHeight(view)
            visit(view, top)
        }
    }

    override fun onCenterChanged() {
        // wrapRows has just measured the breaks. Give the second measure the fractional
        // first baseline too, so e.g. 640.65 + 28.8 snaps to 669, not 641 + 29.
        if (summary.lineCount == 0) return
        lines { view, top -> if (view is TextView && !view.hasInlineImages) snapLines(view, top) }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        (getChildAt(0) as? HaCheckbox)?.let { box ->
            val top = middle - box.height / 2f
            box.offsetTopAndBottom(top.roundToInt() - box.top)
            box.topRemainder = top - box.top
        }
        lines { view, lineTop ->
            if (view is TextView && !view.hasInlineImages) {
                // Restore Gecko's app-unit precision before snapping. After several fractional rows,
                // a half pixel can land just below the tie in Float (834.5 at M20 and 1.5x).
                val baseline = lineTop + above(view)
                val dp = resources.displayMetrics.density
                val snapped = if (oldLinePx == null) GeckoSnap.snap(GeckoSnap.au(baseline, dp), dp) else baseline.roundToInt()
                place(view, snapped - view.baseline)
                // Flex centers the clock on the entire time block, including any wrapped lines.
                if (view === due) clock?.let {
                    val timeHeight = view.lineCount * linePx(view)
                    place(it, (lineTop + (timeHeight - it.height) / 2f).roundToInt())
                }
            } else {
                place(view, lineTop.roundToInt())
            }
        }
    }

    private fun place(view: View, y: Int) {
        bounds.setEmpty()
        offsetDescendantRectToMyCoords(view, bounds)
        view.offsetTopAndBottom(y - bounds.top)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val ink = strike ?: return
        val layout = summary.layout ?: return
        // Gecko's SnapLineToPixels keeps the center of the strike when rounding its thickness.
        // Roboto's OS/2 table gives a thickness of 102 and an offset of 512 in a 2048-unit em.
        val dp = resources.displayMetrics.density
        val em = summary.textSize / dp * 60f / GeckoSnap.perPx(dp)
        val raw = em * (102f / 2048f)
        val thickness = raw.roundToInt().coerceAtLeast(1)
        val rise = (em / 4f + (thickness - raw) / 2f).roundToInt()
        ink.color = summary.currentTextColor
        summary.getDrawingRect(bounds)
        offsetDescendantRectToMyCoords(summary, bounds)
        canvas.save()
        canvas.clipRect(bounds)
        // Where the summary draws its layout: less its scroll, which a right-to-left line cut at its box has (#3104).
        canvas.translate((bounds.left - summary.scrollX).toFloat(), (bounds.top + summary.baseline - layout.getLineBaseline(0) - rise).toFloat())
        for (line in 0 until layout.lineCount) {
            val y = layout.getLineBaseline(line).toFloat()
            canvas.drawRect(layout.getLineLeft(line), y, layout.getLineRight(line), y + thickness, ink)
        }
        canvas.restore()
    }
}

/**
 * A todo item's `.due` line: a flex row centered on its items, a clock of [iconPx] (4 px of margin after it) and the
 * time. Both shrink (`flex-shrink: 1`, each by its share of its width) when they don't fit the column, the clock
 * down to nothing and the time down to its longest word, so a clock in a narrow card is smaller and its time
 * gets the room (HA's "10 hours ago" keeps "10 hours" on a line in a 61 px column; a fixed 14 px clock wraps it).
 * [nowrap]: the time's text doesn't wrap (before 2026.12), so its least width is its whole width.
 *
 * Gecko shares the line out in app units and breaks the time at its share, so nothing here is a whole px before the views are:
 * [exactWidth] is the column's width as GeckoView has it, where the card knows it (#4293).
 */
internal class DueRow(context: Context, private val iconPx: Int, private val gapPx: Int, private val nowrap: Boolean = false) :
    ViewGroup(context) {
    private var iconW = iconPx
    var exactWidth: Float? = null
        set(v) { if (field != v) { field = v; forceLayout() } }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val dp = resources.displayMetrics.density
        val icon = getChildAt(0)
        val time = getChildAt(1) as TextView
        val au = GeckoTextCut.appUnitsPerDevPx(dp)
        val text = time.text.toString()
        val adv = GeckoTextCut.advances(text, time.paint, au)
        val all = adv.sumOf { it.toLong() }.toFloat() / au
        val basis = floatArrayOf(ICON * dp, all)
        val min = floatArrayOf(0f, if (nowrap) all else widestWord(text, adv).toFloat() / au)
        val widths = PlantReadingsRow.flexShrink(basis, min, (exactWidth ?: width.toFloat()) - GAP * dp)
        iconW = if (widths[0] == basis[0]) iconPx else Math.round(widths[0])
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        icon.measure(MeasureSpec.makeMeasureSpec(iconW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(iconPx, MeasureSpec.EXACTLY))
        (time as? TodoText)?.exactBox = widths[1]
        // One line has room for it as Android adds its letters up too, a hair wider at times.
        val room = if (widths[1] < all) widths[1] else maxOf(all, Layout.getDesiredWidth(time.text, time.paint))
        time.measure(MeasureSpec.makeMeasureSpec(ceil(room).toInt(), MeasureSpec.EXACTLY), unspecified)
        // A line of its own height (2026.12: wrap content); before 2026.12 the column gives each line 21 px (#2936).
        setMeasuredDimension(width, resolveSize(maxOf(iconPx, time.measuredHeight), heightMeasureSpec))
    }

    /** The widest part of [text] a line can't end in, app units: every other part ends a line at its width. */
    private fun widestWord(text: String, adv: IntArray): Long =
        GeckoWrap.breakAnywhereAllowed(text, adv, 0).maxOfOrNull { l -> (l.start until l.end).sumOf { adv[it].toLong() } } ?: 0L

    private companion object {
        /** The clock and the margin after it, CSS px. */
        const val ICON = 14f
        const val GAP = 4f
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val h = b - t
        val icon = getChildAt(0)
        val time = getChildAt(1)
        val iconTop = (h - icon.measuredHeight) / 2
        val timeTop = (h - time.measuredHeight) / 2
        // Right to left the flex row runs from the end: the clock at the right edge, the time to its left (#2936).
        if (pageRtl(this)) {
            val w = r - l
            icon.layout(w - icon.measuredWidth, iconTop, w, iconTop + icon.measuredHeight)
            val timeRight = w - icon.measuredWidth - gapPx
            time.layout(timeRight - time.measuredWidth, timeTop, timeRight, timeTop + time.measuredHeight)
            return
        }
        icon.layout(0, iconTop, icon.measuredWidth, iconTop + icon.measuredHeight)
        val timeLeft = icon.measuredWidth + gapPx
        time.layout(timeLeft, timeTop, timeLeft + time.measuredWidth, timeTop + time.measuredHeight)
    }
}
