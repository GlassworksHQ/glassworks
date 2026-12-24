/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.data.EntityState

/**
 * A date helper's icon by what it has (`state_icon.ts`): a clock without a date, a calendar without a time. Without an entity, or
 * for one made up to ask for the domain's icon (the logbook's causes, the History panel's filter), it's the domain's own.
 */
internal fun inputDatetimeIcon(entity: EntityState?): String {
    val has = entity?.attributes.orEmpty()
    return when {
        has.isEmpty() -> "mdi:calendar-clock"
        has["has_date"] != true -> "mdi:clock"
        has["has_time"] != true -> "mdi:calendar"
        else -> "mdi:calendar-clock"
    }
}
