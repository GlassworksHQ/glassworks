/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

/**
 * When a vacuum's clean-areas view has loaded for a case's `moreInfoCleanAreas` picks (area ids): every picked area's
 * card is shown, returned in pick order to be tapped, or, for a case that picks none, any card or the view's empty
 * state ("No areas mapped", an administrator's vacuum with nothing mapped, #2908), as HA's probe takes `.area-card` or
 * `.empty` as loaded (capture.mjs `openVacuumCleanAreas`). Null while it hasn't.
 */
object CleanAreasReady {
    fun <C> cards(picks: List<String>, shown: List<C>, nameOf: (C) -> CharSequence?, areaName: (String) -> String?, emptyShown: Boolean): List<C>? {
        if (picks.isEmpty() && emptyShown) return emptyList()
        if (shown.isEmpty()) return null
        val found = picks.map { area -> shown.firstOrNull { nameOf(it)?.toString() == areaName(area) } }
        return if (found.all { it != null }) found.filterNotNull() else null
    }
}
