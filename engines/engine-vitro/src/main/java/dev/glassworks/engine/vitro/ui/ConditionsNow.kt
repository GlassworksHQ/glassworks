/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.VisibilityCondition

/** HA's screen query follows the window, even when the card occupies just one narrow column. */
internal fun VitroCardContext.windowWidthDp(): Int = with(context.resources) {
    configuration.screenWidthDp.takeIf { it > 0 } ?: (displayMetrics.widthPixels / displayMetrics.density).toInt()
}

/** The whole window's height, as the page of a full-screen kiosk has it. */
private fun VitroCardContext.windowHeightDp(): Int = context.resources.displayMetrics.let { (it.heightPixels / it.density).toInt() }

/** Whether every one of [conds] holds now: for the store's states, the time, the window's size and the signed-in user. */
internal fun VitroCardContext.holds(conds: List<VisibilityCondition>, by: VisibilityCondition.By = VisibilityCondition.By.CORE): Boolean {
    if (conds.isEmpty()) return true
    return VisibilityCondition.allHold(
        conds, now(), store::get, windowWidthDp(), windowHeightDp(), haUser().optString("id", "").ifEmpty { null }, scope.viewColumns, by,
        anErrorHides = !HaRelease.has(HaChange.CONDITION_ERROR_SIBLINGS, haConfig()),
        aStrayHides = !HaRelease.has(HaChange.CONDITION_LIST_LEFTOVERS, haConfig()),
    )
}
