/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import java.net.URI

internal fun calendarRoute(url: String): Boolean = runCatching {
    val uri = URI(url)
    uri.rawPath in listOf("/calendar", "/calendar/") && uri.rawFragment == null && uri.rawQuery == null
}.getOrDefault(false)

internal fun VitroView.showCalendarPanel(url: String, frontend: (String) -> Unit): Boolean {
    if (!calendarRoute(url) || HaText.ui("ui.components.calendar.my_calendars").isEmpty()) return false
    val ctx = cardContext(headerTheme(), viewIndex = -1) ?: return false
    mountPanel(CalendarPanelView(ctx, frontend))
    return true
}

internal fun calendarExclusions(raw: String?): MutableSet<String> {
    val result = linkedSetOf<String>()
    val array = raw?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return result
    for (i in 0 until array.length()) {
        val id = array.opt(i) as? String ?: continue
        if (id.startsWith("calendar.") && HaDashboardClient.isValidEntityId(id)) result += id
    }
    return result
}

internal data class CalendarChoice(val id: String, val name: String, val icon: String, val create: Boolean) {
    fun sameCalendar(other: CalendarChoice) = id == other.id && name == other.name && create == other.create
}

/** A scoped dashboard has only part of hass.states. Keep just the calendar IDs from HA's reply. */
internal fun calendarStateIds(states: JSONArray): Set<String> = buildSet {
    for (i in 0 until states.length()) {
        val id = states.optJSONObject(i)?.opt("entity_id") as? String ?: continue
        if (id.startsWith("calendar.") && HaDashboardClient.isValidEntityId(id)) add(id)
    }
}

/** data/calendar.ts getCalendars assigns color indices in entity ID order, before the user's exclusions. */
internal fun VitroCardContext.calendarChoices(gone: Map<String, EntityState> = emptyMap()): List<CalendarChoice> {
    val formatted = HaRelease.has(HaChange.DEFAULT_NAME_FROM_REGISTRY, haConfig())
    // [gone]: calendars Home Assistant no longer has, which an earlier dashboard left in the store.
    return store.orderedIds().asSequence().filter { it.startsWith("calendar.") && HaDisplay.registry[it]?.hidden != true }
        .sorted().mapNotNull { store[it] }.filter { it !== gone[it.entityId] }.filter { it.state != "unavailable" }
        .map {
            val features = (it.attributes["supported_features"] as? Number)?.toInt() ?: 0
            CalendarChoice(it.entityId, if (formatted) it.displayName else it.friendlyName, MdiIcons.resolveIconName(null, it), features and 1 != 0)
        }.toList()
}
