/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/** An instant within [day] in the zone the formatters write in. */
internal fun noon(day: LocalDate): Long = day.atTime(12, 0).atZone(ZoneId.of(HaLocale.timeZone().id)).toInstant().toEpochMilli()

/** The weeks a calendar shows [month] in, whole ones from [firstWeekday] on, with the days of the months beside it. */
internal fun monthWeeks(month: YearMonth, firstWeekday: DayOfWeek): List<List<LocalDate>> {
    val start = month.atDay(1).with(TemporalAdjusters.previousOrSame(firstWeekday))
    return generateSequence(start) { it.plusWeeks(1) }.takeWhile { !it.isAfter(month.atEndOfMonth()) }.map { w -> List(7) { w.plusDays(it.toLong()) } }.toList()
}

/** `ha-icon-button` as the pickers' headers have it: [icon] in the middle of a round button, named [label]. */
internal fun pickerButton(ctx: VitroCardContext, icon: String, label: String, onClick: () -> Unit): FrameLayout = FrameLayout(ctx.context).apply {
    addView(MdiIconView(ctx.context).apply { setIcon(icon, ctx.theme.primaryTextColor) }, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
    applyHaRipple(this, 24f * ctx.dp, ctx.theme.dark)
    VitroAccess.role(this, A11yRole.BUTTON, label)
    setGuardedClickListener { onClick() }
}

/**
 * cally's `calendar-month` as HA's date pickers style it (`date-picker/styles.ts`): the weekdays' letters over up to six
 * weeks, 40 px by 42 px a day.
 */
@SuppressLint("ViewConstructor")
internal class MonthGrid(private val ctx: VitroCardContext, private val onTap: (LocalDate) -> Unit) : ViewGroup(ctx.context) {
    private val theme = ctx.theme
    private val letters = List(7) {
        cssText(ctx, ctx.pageSize(PageSize.M), theme.color("disabled-text-color"), Inter.BOLD).apply {
            (this as? GeckoCutText)?.pageParagraph = true
            maxLines = 1
            gravity = Gravity.CENTER
        }
    }
    private val cells = List(42) { cssText(ctx, ctx.pageSize(PageSize.M), theme.primaryTextColor).apply { gravity = Gravity.CENTER; maxLines = 1 } }

    init {
        letters.forEach { VitroAccess.notAControl(it); addView(it) }
        cells.forEach { addView(it) }
    }

    /**
     * Shows [month]'s [weeks] ([monthWeeks]) with [today] marked and the days from [first] to [last], when there are any,
     * chosen. The days of the months beside it are left out, or faded with [beside].
     */
    fun show(month: YearMonth, weeks: List<List<LocalDate>>, today: LocalDate, first: LocalDate?, last: LocalDate? = first, beside: Boolean = false) {
        val zone = HaLocale.timeZone()
        val narrow = HaIntl.of(HaLocale.current.language).dateFormat("weekdayNarrow")
        weeks[0].forEachIndexed { i, d -> letters[i].text = narrow?.format(noon(d), zone) ?: HaFormat.formatDateWeekdayShort(noon(d)).take(1) }
        val all = weeks.flatten()
        val rtl = pageRtl(this)
        cells.forEachIndexed { i, cell ->
            val inside = all.getOrNull(i)?.let { YearMonth.from(it) == month } == true
            val day = all.getOrNull(i)?.takeIf { inside || beside }
            cell.visibility = if (day == null) INVISIBLE else VISIBLE
            if (day == null) return@forEachIndexed
            val picked = first != null && last != null && !day.isBefore(first) && !day.isAfter(last)
            cell.alpha = if (inside) 1f else 0.5f
            cell.background = if (picked) bar(starts = day == first, ends = day == last, rtl) else null
            bind(cell, day, today = day == today, picked, checked = inside && picked)
        }
    }

    private fun bind(cell: TextView, day: LocalDate, today: Boolean, picked: Boolean, checked: Boolean) {
        cell.text = day.dayOfMonth.toString()
        cell.setTextColor(if (picked) theme.color("text-primary-color") else if (today) theme.primaryColor else theme.primaryTextColor)
        applyHaRipple(cell, 20f * ctx.dp, theme.dark)
        VitroAccess.role(cell, A11yRole.TOGGLE_BUTTON, HaFormat.formatDateWeekdayDay(noon(day)), checked = { checked })
        cell.setGuardedClickListener { onTap(day) }
    }

    /** The chosen days are one bar, round where it [starts] and [ends]: a day alone is a circle. */
    private fun bar(starts: Boolean, ends: Boolean, rtl: Boolean) = GradientDrawable().apply {
        val round = 20f * ctx.dp
        val left = if (if (rtl) ends else starts) round else 0f
        val right = if (if (rtl) starts else ends) round else 0f
        cornerRadii = floatArrayOf(left, left, right, right, right, right, left, left)
        setColor(theme.primaryColor)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = pageRtl(this)
        fun put(v: View, column: Int, top: Float, height: Float) {
            val at = if (rtl) 6 - column else column
            val x = (at * 40f * ctx.dp).roundToInt()
            val y = (top * ctx.dp).roundToInt()
            val w = ((at + 1) * 40f * ctx.dp).roundToInt() - x
            val h = ((top + height) * ctx.dp).roundToInt() - y
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            v.layout(x, y, x + w, y + h)
        }
        letters.forEachIndexed { i, v -> put(v, i, 0f, 31.5f) }
        cells.forEachIndexed { i, v -> put(v, i % 7, 32.5f + i / 7 * 42f, 40f) }
    }

    /** The cells that show a day, in order, and a day's by its number (tests). */
    internal val shown: List<TextView> get() = cells.filter { it.visibility == VISIBLE }
    internal fun cell(day: Int): TextView = shown[day - 1]
}
