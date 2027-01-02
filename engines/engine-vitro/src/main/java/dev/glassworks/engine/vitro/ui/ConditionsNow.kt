/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.VisibilityCondition

/** HA's screen query follows the window, even when the card occupies just one narrow column. */
internal fun VitroCardContext.windowWidthDp(): Int = viewport.widthDp

internal fun VitroCardContext.januaryConditions(): Boolean = HaRelease.has(HaChange.CONDITION_NONE_AND_BLANKS, haConfig())

/** Whether every one of [conds] holds now: for the store's states, the time, the window's size and the signed-in user. */
internal fun VitroCardContext.holds(conds: List<VisibilityCondition>, by: VisibilityCondition.By = VisibilityCondition.By.CORE): Boolean {
    if (conds.isEmpty()) return true
    return VisibilityCondition.allHold(
        conds, now(), store::get, viewport.widthCss, viewport.heightCss, haUser().optString("id", "").ifEmpty { null }, scope.viewColumns, by,
        january = januaryConditions(),
        anErrorHides = !HaRelease.has(HaChange.CONDITION_ERROR_SIBLINGS, haConfig()),
        aStrayHides = !HaRelease.has(HaChange.CONDITION_LIST_LEFTOVERS, haConfig()),
        canHover = viewport.canHover(),
        prefersDark = viewport.prefersDark(),
    )
}
