/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.energy.DateRangeSelection
import dev.glassworks.engine.vitro.energy.EnergyCollection
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyPeriod
import dev.glassworks.engine.vitro.energy.EnergyRange
import dev.glassworks.engine.vitro.energy.EnergyRanges
import dev.glassworks.engine.vitro.energy.EnergyZones
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter

/**
 * HA's energy date picker (hui-energy-date-selection-card.ts around hui-energy-period-selector.ts, frontend 20261125.5):
 * the period every energy card with the same collection shows, with the arrows to the ones beside it, Now, a calendar to
 * pick another ([DateRangePicker]) and a menu to compare it. Under 425 px it's smaller and Now moves to the menu, under
 * 275 px the arrows do too. Empty until the collection has its first data, as HA's is.
 */
class EnergyDateSelectionCardView internal constructor(ctx: VitroCardContext, config: CardConfig) : EnergyCardView(ctx, config) {
    private val presets = EnergyChoices(ctx)
    private val key = EnergyFeed.key(ctx, config)
    private val offersCombining = truthy(config.raw.opt("show_combine_sources")) &&
        HaRelease.has(HaChange.ENERGY_PANEL_COMBINE, ctx.haConfig())
    private val canCompare = !truthy(config.raw.opt("disable_compare"))
    private val placement = PickerPlacement(
        above = config.raw.opt("vertical_opening_direction") == "up",
        horizontal = when (config.raw.opt("opening_direction")) {
            "center", "inline" -> PickerPlacement.Horizontal.CENTER
            "left" -> PickerPlacement.Horizontal.END
            else -> PickerPlacement.Horizontal.START
        },
    )
    private val row = Row()
    private val menu = HaDropdownPopup()

    /** The period shown: the collection's, or the one just picked while its data comes. */
    private var period: EnergyRange? = null
    private var comparing = false

    /** Whether the collection's charts combine a type's sources; null where there's nothing to combine, or no menu for it. */
    private var combining: Boolean? = null
    private var picker: DateRangePicker? = null
    private val showSpinner = Runnable { row.spin(true) }

    init {
        addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL).apply { setMargins(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f)) })
        row.visibility = View.GONE
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // `.card-content`'s 16 px over and under the row, which a slot shorter than both cuts, never the row: it stays in
        // the middle of a section's one row, 48 px in 56.
        val pad = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) 0 else ctx.px(16f)
        (row.layoutParams as LayoutParams).apply { topMargin = pad; bottomMargin = pad }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    override fun beforeSubscribe(collection: EnergyCollection) {
        // energy-view-strategy sets this before any card draws. Changing it in show() would publish twice.
        if (offersCombining) collection.setDefaultCombineSources(false)
    }

    override fun show(d: EnergyData) {
        loaded()
        comparing = d.compared != null
        combining = if (offersCombining && d.combinable) d.combineSources == true else null
        val zones = collection?.calendar()?.first ?: return
        period = EnergyRange(d.start, d.end ?: EnergyPeriod.endOfDay(ctx.now(), zones.browser))
        render(zones)
    }

    override fun stop() {
        super.stop()
        loaded()
        menu.dismiss()
        picker?.close()
    }

    private fun loaded() {
        removeCallbacks(showSpinner)
        row.spin(false)
    }

    /** The spinner, once the new period's data has taken 200 ms. */
    private fun loading() {
        removeCallbacks(showSpinner)
        postDelayed(showSpinner, SPINNER_MS)
    }

    private fun render(zones: EnergyZones) {
        val p = period ?: return
        row.visibility = View.VISIBLE
        val kind = EnergyRanges.kind(p, zones)
        fun span(write: (Long) -> String) = write(p.start) + "–" + write(p.end)
        val title = when (kind) {
            EnergyRanges.Kind.DAY -> HaFormat.formatDateWeekdayShortDate(p.start)
            EnergyRanges.Kind.MONTH -> HaFormat.formatDateMonth(p.start)
            EnergyRanges.Kind.YEAR -> HaFormat.formatDateYear(p.start)
            EnergyRanges.Kind.OTHER -> span { HaFormat.formatDateVeryShort(it) }
            else -> span { HaFormat.formatDateMonthShort(it) }
        }
        // The year, unless it's this one or the title already.
        val from = zones.calc.local(p.start).year
        val across = zones.calc.local(p.end).year != from
        val year = when {
            kind == EnergyRanges.Kind.YEAR || !across && zones.calc.local(ctx.now()).year == from -> null
            across -> span { HaFormat.formatDateYear(it) }
            else -> HaFormat.formatDateYear(p.start)
        }
        row.say(title, year)
    }

    /** Hands [next] to every card of the collection. */
    private fun pick(next: (EnergyRange, EnergyZones) -> EnergyRange) {
        val c = collection ?: return
        val zones = c.calendar().first
        val r = next(period ?: return, zones)
        period = r
        render(zones)
        c.setPeriod(r.start, r.end)
        c.refresh()
        loading()
    }

    private fun move(forward: Boolean) = pick { r, zones -> EnergyRanges.shift(r, forward, zones) }

    private fun now() {
        val first = collection?.calendar()?.second ?: return
        pick { r, zones -> EnergyRanges.current(r, ctx.now(), zones, first) }
        // The one preset that never has today in it: remembered, the card would start in the past again.
        if (presets.period(key) == EnergyRanges.Preset.YESTERDAY.key) keep(EnergyRanges.Preset.TODAY)
    }

    private fun keep(preset: EnergyRanges.Preset) {
        presets.setPeriod(key, preset)
        collection?.noteSaved(preset.key)
    }

    private fun compare() {
        val c = collection ?: return
        comparing = !comparing
        c.setCompare(if (comparing) CompareMode.PREVIOUS else CompareMode.NONE)
        c.refresh()
        loading()
    }

    private fun combine(on: Boolean) {
        presets.setCombine(key, on)
        collection?.noteSaved(on)
        collection?.setCombineSources(on)
    }

    private fun openPicker() {
        if (picker != null) return
        val p = period ?: return
        val (zones, first) = collection?.calendar() ?: return
        fun day(ms: Long) = zones.calc.local(ms).toLocalDate()
        val days = DateRangeSelection(day(p.start), day(p.end), first, day(ctx.now()), zones.browser.local(ctx.now()).toLocalDate())
        val all = EnergyRanges.Preset.entries
        picker = DateRangePicker(
            ctx, row.icon, placement, all.map { HaText.ui("ui.components.date-range-picker.ranges." + it.key) }, days,
            onPreset = { i ->
                pick { _, z -> EnergyRanges.wholeDays(EnergyRanges.preset(all[i], ctx.now(), z, first), z) }
                keep(all[i])
            },
            onRange = { from, to -> pick { _, z -> EnergyRanges.of(from, to, z) } },
            onClosed = { picker = null },
        ).takeIf { it.show() }
    }

    /** The picker while it's open (tests). */
    internal val openedPicker: DateRangePicker? get() = picker

    private fun openMenu() {
        fun word(id: String) = HaText.ui(PREFIX + id)
        fun box(on: Boolean) = if (on) "checkbox-outline" else "checkbox-blank-outline"
        val rtl = pageRtl(this)
        menu.actions(row.more, ctx.theme, buildList {
            if (row.collapsed) {
                add(HaDropdownPopup.Action(if (rtl) "chevron-right" else "chevron-left", word("previous")) { move(false) })
                add(HaDropdownPopup.Action(if (rtl) "chevron-left" else "chevron-right", word("next")) { move(true) })
            }
            if (row.narrow) add(HaDropdownPopup.Action("home-clock", word("now")) { now() })
            add(HaDropdownPopup.Action(box(comparing), word("compare"), canCompare) { compare() })
            combining?.let { on -> add(HaDropdownPopup.Action(box(on), word("combine_sources")) { combine(!on) }) }
            // A file the browser saves: Vitro has nowhere to put one, and says so as it does for a camera's snapshot.
            add(HaDropdownPopup.Action("download", word("download_data")) { ctx.showToast(HaToast.unsupported()) })
        })
    }

    /** `.content`: the calendar button, the period and the buttons, as they fit the width. */
    @SuppressLint("ViewConstructor")
    private inner class Row : MirrorLinearLayout(ctx.context) {
        var narrow = false
            private set
        var collapsed = false
            private set
        private val glyph = MdiIconView(ctx.context).apply { setIcon("mdi:calendar", ctx.theme.primaryTextColor) }
        val icon = FrameLayout(ctx.context).apply {
            addView(glyph, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            applyHaRipple(this, 24f * ctx.dp, ctx.theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.components.date-range-picker.select_date_range"))
            setGuardedClickListener { openPicker() }
        }
        private val title = line(ctx.theme.primaryTextColor, Inter.MEDIUM)
        private val years = line(ctx.theme.secondaryTextColor, Inter.REGULAR)
        private val spinner = HaSpinner(ctx, 28f).apply { visibility = View.GONE }
        private val dates = FrameLayout(ctx.context).apply {
            minimumHeight = ctx.px(44f)
            setPadding(0, ctx.px(2f), 0, ctx.px(2f))
            val lines = LinearLayout(ctx.context).apply { orientation = VERTICAL; addView(title); addView(years) }
            addView(lines, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            // On the right in a right-to-left page too (`right: 8px`).
            addView(spinner, FrameLayout.LayoutParams(ctx.px(28f), ctx.px(28f), Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply { rightMargin = ctx.px(8f) })
            applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
            setGuardedClickListener { openPicker() }
        }
        private val now = HaButton(ctx, accent = false, small = true, filled = true).apply {
            setLabel(HaText.ui(PREFIX + "now"))
            setGuardedClickListener { now() }
        }
        private val previous = pickerButton(ctx, chevron(false), HaText.ui(PREFIX + "previous")) { move(false) }
        private val next = pickerButton(ctx, chevron(true), HaText.ui(PREFIX + "next")) { move(true) }
        val more = pickerButton(ctx, "mdi:dots-vertical", HaText.ui("ui.common.overflow_menu")) { openMenu() }

        private fun chevron(forward: Boolean) = if (forward != pageRtl(this)) "mdi:chevron-right" else "mdi:chevron-left"

        private fun line(color: Int, weight: Int): TextView = cssText(ctx, ctx.pageSize(PageSize.XL), color, weight).apply {
            // `text-overflow` is on the box around it: it's cut with no "…".
            (this as? GeckoCutText)?.let { it.clip = true; it.pageParagraph = true }
            maxLines = 1
            gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            // `padding: 2px 8px 2px 0`, on the right on any page: from there a right-to-left text starts 8 px in, and a
            // left-to-right one runs over it before it's cut.
            if (pageRtl(this)) setPadding(0, 0, ctx.px(8f), 0)
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(icon, LayoutParams(ctx.px(48f), ctx.px(48f)))
            addView(dates, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(now, LayoutParams(WRAP_CONTENT, ctx.px(32f)).apply { marginStart = ctx.px(8f) })
            for (v in listOf(previous, next, more)) addView(v, LayoutParams(ctx.px(48f), ctx.px(48f)))
        }

        fun say(text: String, year: String?) {
            title.text = text
            years.text = year.orEmpty()
            years.visibility = if (year == null) View.GONE else View.VISIBLE
            VitroAccess.role(dates, A11yRole.BUTTON, listOfNotNull(text, year).joinToString(" "))
            size()
        }

        /** The text at the width's size: 20 px and 14, or 14 px and 12 when it's narrow. */
        private fun size() {
            fun write(v: TextView, px: Float) {
                v.pageTextSize(ctx, px)
                v.text = v.text.toString()
                lineBox(ctx, v, px, 1.2f, gecko = true)
            }
            write(title, ctx.pageSize(if (narrow) PageSize.M else PageSize.XL))
            write(years, ctx.pageSize(if (narrow) PageSize.S else PageSize.M))
        }

        fun spin(on: Boolean) {
            spinner.visibility = if (on) View.VISIBLE else View.GONE
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec) / ctx.dp
            val small = width < 425f
            val few = width < 275f
            if (small != narrow || few != collapsed) {
                narrow = small
                collapsed = few
                val side = ctx.px(if (small) 24f else 48f)
                icon.layoutParams = (icon.layoutParams as LayoutParams).apply { this.width = side; height = side }
                val picture = ctx.px(if (small) 16f else 24f)
                glyph.layoutParams = (glyph.layoutParams as FrameLayout.LayoutParams).apply { this.width = picture; height = picture }
                now.visibility = if (small) View.GONE else View.VISIBLE
                previous.visibility = if (few) View.GONE else View.VISIBLE
                next.visibility = previous.visibility
                size()
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private companion object {
        const val PREFIX = "ui.panel.lovelace.components.energy_period_selector."
        const val SPINNER_MS = 200L
    }
}

internal object EnergyDateSelectionCardSpec : CardSpec(
    type = "energy-date-selection",
    build = { EnergyDateSelectionCardView(ctx, card) },
    masonry = MasonrySize.Static { 1 },
    gridDefaults = { HaGridSize(12, 1) },
    fullHeight = true,
)
