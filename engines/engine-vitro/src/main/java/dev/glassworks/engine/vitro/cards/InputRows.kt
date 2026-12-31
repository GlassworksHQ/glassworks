/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.runGuarded
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A row's date and time as its fields show them, null for a field the row doesn't have or that's empty. */
internal data class RowDateTime(val date: LocalDate?, val time: String?)

/**
 * The entities rows with a field to type or pick in (frontend 20261125.5): `hui-text-entity-row` and
 * `hui-input-text-entity-row` (an `ha-input` in the name's place), `hui-date-entity-row`, `hui-time-entity-row`,
 * `hui-datetime-entity-row` and `hui-input-datetime-entity-row` ([HaInputField] and [HaTimeField], one or both).
 */
internal object InputRows {
    val TEXT = setOf("text", "input_text")
    val DATES = setOf("date", "time", "datetime", "input_datetime")

    // ---- text, input_text ----

    fun text(ctx: VitroCardContext, row: EntityRowConfig, name: () -> String, rowContentWidth: () -> Int): EntityRowControls.Control {
        lateinit var field: HaInputField
        var reqGen = 0
        var lastValue: String? = null
        var lastDisabled = false
        var hasBound = false
        var detached = false
        field = HaInputField(ctx) { given -> textWidth(rowContentWidth(), given, field.naturalWidth) }
        field.typedName = row.entity
        field.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { detached = false }
            override fun onViewDetachedFromWindow(v: View) {
                detached = true
                reqGen++
            }
        })
        field.onChange = { value ->
            val gen = ++reqGen
            ctx.callServiceThen(
                row.entity.substringBefore('.'),
                "set_value",
                JSONObject().put("entity_id", row.entity).put("value", value),
                null,
            ) { ok ->
                ctx.main.post { if (!detached && gen == reqGen) field.settled(value, ok) }
            }
        }
        return EntityRowControls.Control(field, hideName = true, rowHeightDp = { 64f }, update = { s ->
            val value = s?.state.orEmpty()
            val disabled = s == null || s.state == "unavailable"
            if (hasBound && (value != lastValue || disabled != lastDisabled)) reqGen++
            hasBound = true
            lastValue = value
            lastDisabled = disabled
            fun number(key: String) = (s?.attributes?.get(key) as? Number)?.toInt()
            field.bind(
                value = value,
                label = if (row.nameFor(s) == "") "" else name(),
                name = name(),
                disabled = disabled,
                hint = HaText.ui("ui.card.text.empty_value"),
                rules = HaInputField.Rules(
                    min = number("min") ?: 0, max = number("max")?.takeIf { it > 0 },
                    pattern = s?.attributes?.get("pattern") as? String, password = s?.attributes?.get("mode") == "password",
                ),
            )
        })
    }

    /**
     * The text field's width, px, in a row [row] wide that has [given] left after its icon: `width: 100%` in a flex row,
     * it shrinks to its input's own width ([natural]) at least, as far as that is the row's, and runs on past the row.
     */
    fun textWidth(row: Int, given: Int, natural: Int): Int = max(given, min(natural, row))

    // ---- date, time, datetime, input_datetime ----

    /** Tracks unconfirmed date/time edits on one row so each half stays pending until HA confirms, refuses, or settles it. */
    private class PendingDateTime(private val ctx: VitroCardContext, private val rebind: () -> Unit) {
        var date: LocalDate? = null
        var time: String? = null
        private var initial = false
        private var dateGen = 0
        private var timeGen = 0
        private var dateSettle: Runnable? = null
        private var timeSettle: Runnable? = null
        private var detached = false

        fun attach(view: View) {
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { detached = false }
                override fun onViewDetachedFromWindow(v: View) {
                    detached = true
                    reset()
                }
            })
        }

        fun reset() {
            initial = false
            clearDate()
            clearTime()
        }

        fun onState(s: EntityState?) {
            if (initial && s?.state == "unknown") return
            if (initial || s == null || s.isUnavailable) {
                reset()
                return
            }
            val incoming = read(s, ctx)
            if (date != null && incoming.date == date) clearDate()
            if (time != null && incoming.time == time) clearTime()
        }

        // With no entity value to edit, the two fields make one write. A real state
        // supersedes even an unfinished pair. A newer edit replaces the whole attempt.
        fun editInitial(entityId: String, day: LocalDate? = date, clock: String? = time) {
            reset()
            initial = true
            date = day
            time = clock
            rebind()
            if (day == null || clock == null) return
            val value = ProfileDateTime.iso(day.atTime(LocalTime.parse(clock)))
            sendDate("datetime", entityId, "set_value", dateGen, "datetime" to value)
        }

        fun beginDate(day: LocalDate): Int {
            cancelDateSettle()
            date = day
            return ++dateGen
        }

        fun beginTime(value: String): Int {
            cancelTimeSettle()
            time = value
            return ++timeGen
        }

        fun sendDate(domain: String, entityId: String, service: String, gen: Int, vararg data: Pair<String, String?>) =
            send(domain, entityId, service, data) { ok -> onDateReply(gen, ok) }

        fun sendTime(domain: String, entityId: String, service: String, gen: Int, vararg data: Pair<String, String?>) =
            send(domain, entityId, service, data) { ok -> onTimeReply(gen, ok) }

        private fun send(domain: String, entityId: String, service: String, data: Array<out Pair<String, String?>>, onReply: (Boolean) -> Unit) {
            val json = JSONObject().put("entity_id", entityId)
            for ((key, value) in data) if (value != null) json.put(key, value)
            ctx.callServiceThen(domain, service, json, null) { ok ->
                ctx.main.post { if (!detached) onReply(ok) }
            }
        }

        private fun clearDate() {
            dateGen++
            cancelDateSettle()
            date = null
        }

        private fun clearTime() {
            timeGen++
            cancelTimeSettle()
            time = null
        }

        private fun cancelDateSettle() {
            dateSettle?.let { ctx.main.removeCallbacks(it) }
            dateSettle = null
        }

        private fun cancelTimeSettle() {
            timeSettle?.let { ctx.main.removeCallbacks(it) }
            timeSettle = null
        }

        private fun finishDate() {
            if (initial) reset() else clearDate()
            rebind()
        }

        private fun onDateReply(gen: Int, ok: Boolean) {
            if (gen != dateGen) return
            if (!ok) return finishDate()
            val timer = Runnable { if (!detached && gen == dateGen) finishDate() }
            dateSettle = timer
            ctx.main.postDelayed(timer, VitroCardContext.OPTIMISTIC_SETTLE_MS)
        }

        private fun onTimeReply(gen: Int, ok: Boolean) {
            if (gen != timeGen) return
            cancelTimeSettle()
            if (!ok) {
                time = null
                rebind()
                return
            }
            val timer = Runnable {
                timeSettle = null
                if (!detached && gen == timeGen) {
                    time = null
                    rebind()
                }
            }
            timeSettle = timer
            ctx.main.postDelayed(timer, VitroCardContext.OPTIMISTIC_SETTLE_MS)
        }
    }

    fun dateTime(ctx: VitroCardContext, row: EntityRowConfig, name: () -> String, rowContentWidth: () -> Int): EntityRowControls.Control {
        val domain = row.entity.substringBefore('.')
        val fields = DateTimeFields(ctx, domain, rowContentWidth)
        fields.time.typedName = row.entity
        fun now() = ctx.store[row.entity]
        lateinit var pending: PendingDateTime
        // An unknown datetime needs both fields before it can be sent. Keep a single edit
        // through unrelated state updates, even before there's a service call to confirm.
        val profile = domain == "datetime" && profileZone(ctx)
        fun rebind(s: EntityState?) = fields.bind(s, if (row.nameFor(s) == "") "" else name(), name(), pending.time, if (profile) pending.date else null)
        fun datetime(s: EntityState?, day: LocalDate, time: String): String {
            if (!profile) return instant(day, time)
            val nanos = s?.let { ProfileDateTime.zoned(it.state) }?.nano ?: 0
            return ProfileDateTime.iso(day.atTime(LocalTime.parse(time).withNano(nanos)))
        }
        pending = PendingDateTime(ctx) { rebind(now()) }.also { it.attach(fields) }
        fields.date.onTap = { fields.open(pending.date ?: now()?.let { read(it, ctx).date }) { day ->
            val s = now()
            if (profile && s?.state == "unknown") return@open pending.editInitial(row.entity, day = day)
            val gen = pending.beginDate(day)
            val time = pending.time ?: when (domain) {
                "datetime" -> s?.let { read(it, ctx).time }
                else -> s?.takeIf { has(it, "has_time") }?.state?.substringAfter(' ', "")?.ifEmpty { null }
            }
            when (domain) {
                "date" -> pending.sendDate(domain, row.entity, "set_value", gen, "date" to day.toString())
                "datetime" -> {
                    if (profile) rebind(s)
                    if (!profile || time != null) pending.sendDate(domain, row.entity, "set_value", gen,
                        "datetime" to datetime(s, day, time ?: "00:00:00"))
                }
                else -> pending.sendDate(domain, row.entity, "set_datetime", gen, "time" to time, "date" to day.toString())
            }
        } }
        fields.time.onChange = change@{ time ->
            val s = now()
            if (profile && s?.state == "unknown") return@change pending.editInitial(row.entity, clock = time)
            val gen = pending.beginTime(time)
            when (domain) {
                "time" -> pending.sendTime(domain, row.entity, "set_value", gen, "time" to time)
                "datetime" -> {
                    val day = pending.date ?: s?.let { read(it, ctx).date }
                    if (!profile || day != null) pending.sendTime(domain, row.entity, "set_value", gen,
                        "datetime" to datetime(s, day ?: today(ctx), time))
                }
                else -> pending.sendTime(
                    domain,
                    row.entity,
                    "set_datetime",
                    gen,
                    "time" to time,
                    "date" to (pending.date?.toString() ?: s?.takeIf { has(it, "has_date") && !it.isUnavailable }?.state?.substringBefore(' ')),
                )
            }
        }
        return EntityRowControls.Control(
            fields, rowHeightDp = { fields.heightDp }, hideName = domain == "datetime", hidesName = { domain == "datetime" || (it != null && both(it)) },
            update = { s ->
                pending.onState(s)
                rebind(s)
            },
        )
    }

    private fun has(s: EntityState, key: String) = s.attributes[key] == true

    /** Whether the row has a date and a time, which take the name's place. */
    fun both(s: EntityState): Boolean = s.domain == "datetime" || (s.domain == "input_datetime" && has(s, "has_date") && has(s, "has_time"))

    fun hasDate(s: EntityState): Boolean = s.domain == "date" || s.domain == "datetime" || (s.domain == "input_datetime" && has(s, "has_date"))
    fun hasTime(s: EntityState): Boolean = s.domain == "time" || s.domain == "datetime" || (s.domain == "input_datetime" && has(s, "has_time"))

    private fun profileZone(ctx: VitroCardContext) = HaRelease.has(HaChange.DATETIME_PROFILE_ZONE, ctx.haConfig())

    fun read(s: EntityState, ctx: VitroCardContext): RowDateTime = when (s.domain) {
        "date" -> RowDateTime(if (s.isUnavailable) null else day(s.state), null)
        "time" -> RowDateTime(null, if (s.isUnavailable) null else s.state)
        "datetime" -> {
            val at = if (profileZone(ctx)) ProfileDateTime.zoned(s.state)
                else runCatching { OffsetDateTime.parse(s.state.replace(' ', 'T')).atZoneSameInstant(ZoneId.systemDefault()) }.getOrNull()
            RowDateTime(at?.toLocalDate(), at?.toLocalTime()?.format(CLOCK))
        }
        // `stateToIsoDateString`: the attributes, or the first of 1970 without them (an unknown one's field isn't empty).
        else -> RowDateTime(
            if (!has(s, "has_date")) null else part(s, "year", 1970).let { y -> runCatching { LocalDate.of(y, part(s, "month", 1), part(s, "day", 1)) }.getOrNull() },
            if (!has(s, "has_time") || s.state == "unknown") null else if (has(s, "has_date")) s.state.substringAfter(' ', "").ifEmpty { null } else s.state.takeIf { it != "unavailable" },
        )
    }

    private fun part(s: EntityState, key: String, otherwise: Int): Int = (s.attributes[key] as? Number)?.toInt()?.takeIf { it != 0 } ?: otherwise
    private fun day(text: String): LocalDate? = runCatching { LocalDate.parse(text.substringBefore('T')) }.getOrNull()
    private fun today(ctx: VitroCardContext): LocalDate = java.time.Instant.ofEpochMilli(ctx.now()).atZone(ZoneId.systemDefault()).toLocalDate()

    /** `Date.toISOString()` of [day] at [time] in the panel's time zone. */
    fun instant(day: LocalDate, time: String): String =
        ZonedDateTime.of(day, LocalTime.parse(time), ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC).format(ISO)

    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", java.util.Locale.ROOT)
    private val ISO: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.ROOT)

    /**
     * Where the fields go, px: [width] of the slot the row shares out, and in it each field's left and width. In a row
     * [row] wide, [date] and [time] their own widths (0 for a field it doesn't have), [gap] the 4 px between them.
     */
    class Slots(val width: Int, val dateLeft: Int, val dateWidth: Int, val timeLeft: Int)

    /** How far right of its view each field's text is drawn, a fraction of a px: the date's and the time's ([shifts]). */
    class Shifts(val date: Float, val time: Float)

    /**
     * What whole px leave out of where GeckoView draws the fields' texts. Its row is [spare] px wider than Vitro's [row] (a
     * sections cell's fraction), and a time [timeExact] px wide (306.525 with an "AM") where the view has [time]. The fields
     * are at the row's end, or, one that's wider than what the icon ([badge]) leaves, at its start, like the date and the time
     * together. A time's texts count from its left, a date's from its start: the right on a right-to-left page.
     */
    fun shifts(both: Boolean, rtl: Boolean, row: Int, spare: Float, badge: Int, date: Int, time: Int, timeExact: Float, gap: Int): Shifts {
        val wider = timeExact - time
        if (!both) {
            // A lone date is as wide as its view.
            val dateStart = if (date <= row + spare - badge) spare else 0f
            val timeStart = if (timeExact <= row + spare - badge) spare - wider else 0f
            return if (rtl) Shifts(spare - dateStart, spare - timeStart - wider) else Shifts(dateStart, timeStart)
        }
        val whole = bothSlots(row, badge, date, time, gap)
        val exactRow = row + spare
        val width = max(exactRow - badge, min(date + gap + timeExact, exactRow))
        val dateWidth = min(date.toFloat(), max(0f, width - gap - timeExact))
        val timeStart = width - timeExact - whole.timeLeft
        val dateStart = width - timeExact - gap - dateWidth - whole.dateLeft
        return if (rtl) Shifts(spare - dateStart, spare - timeStart - wider) else Shifts(dateStart, timeStart)
    }

    /** `div.both`: `width: 100%` after the icon ([badge]), its fields at the end, where only the date's gives way, to nothing. */
    fun bothSlots(row: Int, badge: Int, date: Int, time: Int, gap: Int): Slots {
        val width = max(row - badge, min(date + gap + time, row))
        val dateWidth = min(date, max(0, width - gap - time))
        val start = width - time - gap - dateWidth
        return Slots(width, start, dateWidth, start + dateWidth + gap)
    }

    /**
     * A `date` row's field, px: `max-width: 50%` of the row, and it shrinks beside the name (`.info`: `flex: 1 1 30%`
     * and 24 px of padding) by its share of what doesn't fit.
     */
    fun dateWidth(row: Int, badge: Int, date: Int, padding: Int): Int {
        val basis = 0.3f * row
        val over = badge + padding + basis + date - row
        val shrunk = if (over > 0f) date - over * date / (basis + date) else date.toFloat()
        return min(shrunk, row / 2f).roundToInt().coerceAtLeast(0)
    }
}

/** The date field, the time field or both of a row ([InputRows.dateTime]), side by side at the row's end. */
@SuppressLint("ViewConstructor")
internal class DateTimeFields(private val ctx: VitroCardContext, private val domain: String, private val rowContentWidth: () -> Int) : ViewGroup(ctx.context), SnapsInRow {
    private var dateWidth = 0

    /** Only ha-date-input leaves the 8 px under its field. */
    val heightDp: Float get() = HaInputLook.HEIGHT + if (date.visibility == GONE) 0f else 8f

    /** The 40 px badge before the fields, as the row lays it out. */
    private val badgePx = ctx.span(16f, 56f)

    // Its box is never narrower than its sides, 32 px: in a very narrow row they run on under the time.
    val date = HaInputField(ctx, icon = "mdi:calendar", labelOnTop = true) { max(dateWidth, ctx.px(32f)) }
    val time = HaTimeField(ctx)
    private var both = domain == "datetime"
    private var slots: InputRows.Slots? = null

    /** The date dialog while it's open (tests). */
    internal var dialog: DatePickerDialog? = null
        private set

    init {
        clipChildren = false
        addView(date)
        addView(time)
        // `hui-generic-entity-row`'s slot stops clicks: a tap beside a field, on a time's ":", isn't the row's.
        isClickable = true
        VitroAccess.notAControl(this)
    }

    fun open(day: LocalDate?, onPick: (LocalDate) -> Unit) {
        if (dialog != null) return
        dialog = DatePickerDialog(ctx, day, { picked -> runGuarded("change") { onPick(picked) } }) { dialog = null }.takeIf { it.show() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // In a narrow card the fields run out of the row's start, over its icon, as far as the card's edge.
        (parent as? ViewGroup)?.clipChildren = false
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        dialog?.close()
    }

    fun bind(s: EntityState?, label: String, name: String, pendingTime: String? = null, pendingDate: LocalDate? = null) {
        val disabled = s == null || s.state == "unavailable"
        both = if (s == null) domain == "datetime" else InputRows.both(s)
        val shown = s?.let { InputRows.read(it, ctx) } ?: RowDateTime(null, null)
        val hasDate = if (s == null) domain == "date" || domain == "datetime" else InputRows.hasDate(s)
        val hasTime = if (s == null) domain == "time" || domain == "datetime" else InputRows.hasTime(s)
        date.visibility = if (hasDate) VISIBLE else GONE
        time.visibility = if (hasTime) VISIBLE else GONE
        date.bind((pendingDate ?: shown.date)?.let { HaFormat.formatDateNumeric(noon(it)) }.orEmpty(), if (both) label else "", name, disabled)
        time.bind(pendingTime ?: shown.time, name, disabled)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val row = rowContentWidth()
        val badge = badgePx
        val hasDate = date.visibility != GONE
        val own = if (hasDate) date.naturalWidth else 0
        val timeWidth = if (time.visibility != GONE) time.naturalWidth else 0
        val s = when {
            both -> InputRows.bothSlots(row, badge, own, timeWidth, ctx.px(4f))
            // An input_datetime's sits in a plain `div`, which keeps it at its own width.
            hasDate -> (if (domain == "date") InputRows.dateWidth(row, badge, own, ctx.span(56f, 72f) + ctx.span(0f, 8f)) else own).let { InputRows.Slots(it, 0, it, 0) }
            else -> InputRows.Slots(timeWidth, 0, 0, 0)
        }
        slots = s
        dateWidth = s.dateWidth
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        if (hasDate) {
            date.forceLayout()
            date.measure(free, free)
        }
        if (timeWidth > 0) time.measure(free, free)
        setMeasuredDimension(s.width, ctx.px(heightDp))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val s = slots ?: return
        val hasDate = date.visibility != GONE
        val card = generateSequence(parent) { it.parent }.filterIsInstance<CardSurface>().firstOrNull()
        val spare = card?.let { c -> ExactOrigin.exactWidthOf(c)?.let { it - c.width } } ?: 0f
        InputRows.shifts(
            both && hasDate, pageRtl(this), rowContentWidth(), spare, badgePx,
            if (both) date.naturalWidth else s.dateWidth, time.naturalWidth, time.exactWidth, ctx.px(4f),
        ).let { date.textShift = it.date; time.textShift = it.time }
        if (date.visibility != GONE) date.layout(s.dateLeft, 0, s.dateLeft + date.measuredWidth, date.measuredHeight)
        if (time.visibility != GONE) time.layout(s.timeLeft, 0, s.timeLeft + time.measuredWidth, time.measuredHeight)
        // `.both` runs from the right on a right-to-left page: the date, then the time to its left.
        mirrorChildren(this)
    }

    override fun snapIn(row: View, topAu: Int, boxAu: Int) {
        val from = topAu + (boxAu - GeckoSnap.au(heightDp * ctx.dp, ctx.dp)) / 2 - top * GeckoSnap.perPx(ctx.dp)
        date.startAt(from)
        time.startAt(from)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // The date's label has a `z-index: 1`: in a very narrow row it runs on over the time.
        if (date.visibility == VISIBLE) date.drawLabel(canvas)
    }
}
