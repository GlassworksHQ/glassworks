/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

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
)

/**
 * The calendar card's events, as HA's `CalendarEventsController` keeps them (src/data/calendar-events-controller.ts): a
 * `calendar/event/subscribe` per calendar over the shown range, each calendar's events replaced by its next answer, and
 * the calendars whose answer was null or refused ([failed]). The card shows its events once every calendar has answered
 * ([loaded]); until then HA shows a spinner. [calendars] is the card's list as written, a calendar named twice twice.
 * [changed] runs on the main thread after each answer.
 */
internal class CalendarFeed(private val ctx: VitroCardContext, private val calendars: List<String>, private val changed: () -> Unit) {
    private val ids = calendars.distinct()
    private val events = HashMap<String, List<CalendarEvent>>()
    private val answered = HashSet<String>()
    private val refused = HashSet<String>()

    /** Each calendar's own color from its entity settings; null until Home Assistant has said. */
    private var colors: Map<String, String>? = null
    private var range: Pair<Long, Long>? = null
    private val handles = ArrayList<() -> Unit>()
    private var generation = 0

    /** Whether every calendar has answered for the range, and their colors are known. */
    val loaded: Boolean get() = ids.isEmpty() || colors != null && answered.containsAll(ids)

    /** Whether a calendar's last answer had no events to give. */
    val failed: Boolean get() = refused.isNotEmpty()

    fun all(): List<CalendarEvent> = ids.flatMap { events[it].orEmpty() }

    /**
     * Follows the events from [start] to [end] (epoch ms). Another range starts over, as HA's does; the same one asked
     * for again (the card is back on screen) keeps what it has until the new answers.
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
        askColors(gen)
        if (ids.isNotEmpty()) {
            val changes = JSONObject().put("type", "subscribe_events").put("event_type", "entity_registry_updated")
            handles += ctx.subscribeWs(changes, { ev ->
                val id = (ev.optJSONObject("data") ?: ev).opt("entity_id")
                if (id in ids) ctx.main.post { if (gen == generation) askColors(gen, again = true) }
            }, { _ -> })
        }
        for (id in ids) {
            val msg = JSONObject().put("type", "calendar/event/subscribe").put("entity_id", id)
                .put("start", LogbookCardView.isoMillis(start)).put("end", LogbookCardView.isoMillis(end))
            fun answer(update: List<CalendarEvent>?) = ctx.main.post {
                if (gen != generation) return@post
                answered += id
                if (update == null) refused += id else refused -= id
                events[id] = update.orEmpty()
                changed()
            }
            handles += ctx.subscribeWs(msg, { ev -> answer(ev.optJSONArray("events")?.let { CalendarCardView.parseEvents(it, id) }) }, { _ -> answer(null) })
        }
    }

    fun stop() {
        generation++
        handles.forEach { runCatching { it() } }
        handles.clear()
    }

    /** `options.calendar.color` of each calendar's registry entry, read once and again when one of them changes. */
    private fun askColors(gen: Int, again: Boolean = false) {
        if (ids.isEmpty() || colors != null && !again) return
        val msg = JSONObject().put("type", "config/entity_registry/get_entries").put("entity_ids", org.json.JSONArray(ids))
        ctx.callWs(msg) { ok, result, _ ->
            ctx.main.post {
                if (gen != generation) return@post
                val entries = (result as? JSONObject).takeIf { ok }
                colors = ids.mapNotNull { id ->
                    (entries?.optJSONObject(id)?.optJSONObject("options")?.optJSONObject("calendar")?.opt("color") as? String)?.let { id to it }
                }.toMap()
                changed()
            }
        }
    }

    /**
     * `getCalendarColors`: the calendar's own color when it's one (a theme color's name, a hex or a CSS color), else the
     * graph color of its place in the card's list, the last one of a calendar named twice.
     */
    fun color(id: String): Int = colors?.get(id)?.let(::parse) ?: HaGraphColors.byIndex(ctx.theme, calendars.lastIndexOf(id).coerceAtLeast(0))

    private fun parse(color: String): Int? = ThemeResolver.parseColor(ctx.theme.vars["$color-color"]) ?: MushroomColors.parse(color, ctx.theme)
}
