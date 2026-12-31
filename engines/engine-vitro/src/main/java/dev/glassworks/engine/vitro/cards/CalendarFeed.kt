/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.subscriptionDisconnected
import dev.glassworks.engine.vitro.model.CoreRules
import dev.glassworks.engine.vitro.model.HaStringCompare
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.i18n.Catalog
import java.util.TimeZone
import org.json.JSONObject

private val T = Catalog("vitro")

/** One calendar event: times in epoch ms, an all-day event from its first day's local midnight. */
data class CalendarEvent(
    val summary: String,
    val startMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val calendarId: String,
    /** The calendar says it may not take place (`status: tentative`): HA draws it striped ([TentativeEvent]). */
    val tentative: Boolean = false,
    val location: String? = null,
    val description: String? = null,
    /** How it repeats (an iCalendar RRULE), for its details. */
    val rrule: String? = null,
) {
    /**
     * What's shown for [summary]. An event without one has a word for it, as in Home Assistant 2027.1
     * (event-title.ts). Its order is still the empty title's ([inHaOrder]).
     */
    val title: String get() = summary.ifBlank { T("vitro.calendar.untitled") }
}

/**
 * HA's event order (`defaultEventOrder`, "start,-duration,allDay,title"): start, longer first, a timed one before an
 * all-day one (FullCalendar compares `allDay` as 0 and 1), then the title as [titles] has it, the language's rules. Times
 * are the calendar's, so an all-day event is 24 hours on the day the clocks change too.
 */
internal fun List<CalendarEvent>.inHaOrder(tz: TimeZone = HaLocale.timeZone(), titles: Comparator<String> = HaStringCompare(numeric = false)): List<CalendarEvent> {
    fun wall(ms: Long) = ms + tz.getOffset(ms)
    return sortedWith(
        compareBy<CalendarEvent> { wall(it.startMs) }.thenByDescending { wall(it.endMs) - wall(it.startMs) }.thenBy { it.allDay }.thenBy(titles) { it.summary },
    )
}

/**
 * The calendar card's events, as HA's `CalendarEventsController` keeps them (src/data/calendar-events-controller.ts): a
 * `calendar/event/subscribe` per calendar over the shown range, each calendar's events replaced by its next answer, and
 * the calendars whose answer was null or refused ([failed]). A refused one is asked for again every [RETRY_MS]: Home
 * Assistant refuses a calendar it hasn't loaded yet, and says nothing when it has. The card shows its events once every
 * calendar has answered ([loaded]); until then HA shows a spinner. [calendars] is the card's list as written, a calendar
 * named twice twice. [changed] runs on the main thread after each answer.
 */
internal class CalendarFeed(
    private val ctx: VitroCardContext, private val calendars: List<String>,
    private val panel: CalendarPanelOptions? = null, private val changed: () -> Unit,
) {
    private val ids = calendars.distinct()
    private val events = HashMap<String, List<CalendarEvent>>()
    private val answered = HashSet<String>()
    private val refused = HashSet<String>()

    /** Each calendar's own color from its entity settings, as last heard: kept while they're asked for again. */
    private var colors: Map<String, String> = emptyMap()

    /** Whether Home Assistant has answered for the colors at all, if only to say no. */
    private var colorsAnswered = false

    /** The newest request for colors: only its answer counts. */
    private var colorRequest = 0
    private var range: Pair<Long, Long>? = null

    /** What it follows now: each calendar's events by its id, the entity registry and the connection. */
    private val handles = HashMap<String, () -> Unit>()
    private val streams = HashMap<String, Any>()

    /** Counts what this follows: an answer or a retry from before the last [stop] lands on nothing. */
    private var generation = 0

    /** The retries posted, to take back at [stop]. */
    private val retries = HashSet<Runnable>()

    /** Whether every calendar has answered for the range, and their colors are known or refused. */
    val loaded: Boolean get() = ids.isEmpty() || colorsAnswered && ids.all { it in answered || panel?.excluded?.contains(it) == true }

    /** Whether a calendar's last answer had no events to give. */
    val failed: Boolean get() = refused.isNotEmpty()

    /** A calendar hasn't answered for these days yet, so a card shows none of them. The Calendar page shows what it has. */
    val waiting: Boolean get() = panel == null && !loaded

    /** The events to draw: none while the card is [waiting]. */
    fun shown(): List<CalendarEvent> = if (waiting) emptyList() else all()

    fun all(): List<CalendarEvent> = ids.flatMap { events[it].orEmpty() }

    fun errorNames(): String = if (panel == null) "" else refused.joinToString(", ", prefix = " ") { panel.name(it) }

    /**
     * Follows the events from [start] to [end] (epoch ms). Another range starts over, as HA's does; the same one asked
     * for again (the card is back on screen) keeps what it has until the new answers. The colors are asked for each time:
     * one may have changed while nothing was followed.
     */
    fun follow(start: Long, end: Long) {
        stop()
        val gen = generation
        if (range != start to end) {
            range = start to end
            events.clear()
            answered.clear()
            refused.clear()
        }
        if (ids.isEmpty()) return
        handles["colors"] = if (panel != null) followRegistry(gen) else {
            ctx.session.entityRegistryEntries.calendarColors.watch(ids, { entries ->
                if (gen == generation) setColors(entries.mapNotNull { (id, color) -> color?.let { id to it } }.toMap())
            }) { followRegistry(gen) }
        }
        for (id in ids) if (panel == null || id !in panel.excluded) followEvents(gen, id, start, end)
    }

    fun stop() {
        generation++
        streams.clear()
        handles.values.forEach { runCatching { it() } }
        handles.clear()
        retries.forEach(ctx.main::removeCallbacks)
        retries.clear()
    }

    /** A change to one checkbox leaves the other streams and the palette alone. */
    fun select(id: String, selected: Boolean) {
        val dates = range ?: return
        if (selected) {
            if (id !in streams) followEvents(generation, id, dates.first, dates.second)
        } else {
            streams.remove(id)
            handles.remove(id)?.invoke()
            events.remove(id)
            refused.remove(id)
            answered.remove(id)
            changed()
        }
    }

    private fun followEvents(gen: Int, id: String, start: Long, end: Long) {
        val stream = Any()
        streams[id] = stream
        fun answer(update: List<CalendarEvent>?) {
            // Refused again: what it draws is the same.
            if (update == null && id in refused) return
            answered += id
            if (update == null) refused += id else refused -= id
            events[id] = update.orEmpty()
            changed()
        }
        val msg = JSONObject().put("type", "calendar/event/subscribe").put("entity_id", id)
            .put("start", LogbookCardView.isoMillis(start)).put("end", LogbookCardView.isoMillis(end))
        handles[id] = ctx.subscribeWs(msg, { ev ->
            val update = ev.optJSONArray("events")?.let { CalendarCardView.parseEvents(it, id) }
            ctx.main.post { if (streams[id] === stream) answer(update) }
        }, { error ->
            ctx.main.post {
                if (streams[id] !== stream) return@post
                // A dropped transport says nothing about this calendar. Its subscription returns on reconnect.
                if (panel != null && subscriptionDisconnected(error)) return@post
                answer(null)
                // The refused subscription has ended for good: a new one, later.
                if (panel == null) retry(gen) { followEvents(gen, id, start, end) }
            }
        })
    }

    private fun followRegistry(gen: Int): () -> Unit {
        askColors(gen)
        val msg = JSONObject().put("type", "subscribe_events").put("event_type", "entity_registry_updated")
        val registry = ctx.subscribeWs(msg, { ev ->
            val id = (ev.optJSONObject("data") ?: ev).opt("entity_id")
            if (id in ids) ctx.main.post { if (gen == generation) askColors(gen) }
        }, { _ -> })
        // The subscription comes back by itself after a reconnect, but not what happened in between.
        val connection = ctx.watchConnection { up -> if (up) ctx.main.post { if (gen == generation) askColors(gen) } }
        return {
            registry()
            connection()
        }
    }

    /** Reads `options.calendar.color` of each calendar's registry entry; a request that fails is made again later. */
    private fun askColors(gen: Int) {
        val request = ++colorRequest
        // Core refuses the whole list for one id that isn't valid. HA's card keeps the other calendars' colors (#5497).
        val valid = ids.filter(CoreRules::isCoreEntityId)
        if (valid.isEmpty()) {
            colorsAnswered = true
            return
        }
        val msg = JSONObject().put("type", "config/entity_registry/get_entries").put("entity_ids", org.json.JSONArray(valid))
        ctx.callWs(msg) { ok, result, _ ->
            ctx.main.post {
                if (gen != generation || request != colorRequest) return@post
                val entries = (result as? JSONObject).takeIf { ok }
                if (entries == null && panel == null) retry(gen) { if (request == colorRequest) askColors(gen) }
                setColors(if (entries == null) colors else ids.mapNotNull { id ->
                    (entries.optJSONObject(id)?.optJSONObject("options")?.optJSONObject("calendar")?.opt("color") as? String)?.let { id to it }
                }.toMap())
            }
        }
    }

    private fun setColors(next: Map<String, String>) {
        if (colorsAnswered && colors == next) return
        colors = next
        colorsAnswered = true
        changed()
    }

    /** Runs [again] in [RETRY_MS] unless [stop] comes first. */
    private fun retry(gen: Int, again: () -> Unit) {
        val run = object : Runnable {
            override fun run() {
                retries -= this
                if (gen == generation) again()
            }
        }
        retries += run
        ctx.main.postDelayed(run, RETRY_MS)
    }

    /**
     * `getCalendarColors`: the calendar's own color when it's one (a theme color's name, a hex or a CSS color), else the
     * color of its place in the card's list, the last one of a calendar named twice: `--color-N`, never a theme's
     * `--graph-color-N` (#4259).
     */
    fun colorOf(id: String): Int = colors[id]?.let(::parse) ?: HaGraphColors.plain(ctx, calendars.lastIndexOf(id).coerceAtLeast(0))

    private fun parse(color: String): Int? = HaStateColor.cssColor(ctx, color)

    private companion object {
        /** How long after a refusal it asks again, as the to-do list card does. */
        const val RETRY_MS = 30_000L
    }
}
