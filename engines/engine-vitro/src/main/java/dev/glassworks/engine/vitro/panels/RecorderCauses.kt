/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.HaStringCompare
import java.util.Locale

/** ha-filter-logbook-causes: linked people by display name, then LOGBOOK_CAUSE_GROUPS in HA order. */
internal class RecorderCauses(states: Collection<EntityState>, locale: Locale) : RecorderOptions {
    private val pictures = mutableMapOf<String, String>()
    private val entries = buildList<RecorderOption> {
        for (person in states) {
            if (person.domain != "person") continue
            val user = (person.attributes["user_id"] as? String)?.takeIf { it.isNotEmpty() } ?: continue
            val key = "user/$user"
            val parts = HaDisplay.nameParts(person.entityId, person.friendlyName)
            val name = listOfNotNull(parts.parentDevice, parts.device, parts.entity).joinToString(" ")
            add(RecorderOption(key, name.ifEmpty { person.friendlyName }))
            person.entityPicture?.let { pictures[key] = it }
        }
        sortWith(compareBy(HaStringCompare(locale)) { it.label })
        add(RecorderOption("automation", HaText.ui("ui.components.logbook.cause_filter.automation")))
        add(RecorderOption("script", HaText.ui("ui.components.logbook.cause_filter.script")))
        add(RecorderOption("integration", HaText.ui("ui.components.logbook.cause_filter.integration")))
        add(RecorderOption("other", HaText.ui("ui.components.logbook.cause_filter.other")))
    }

    fun picture(key: String) = pictures[key]
    override fun rows(search: String, expanded: Set<String>) = entries
}
