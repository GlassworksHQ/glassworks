/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.cards.gapText
import dev.glassworks.engine.vitro.cards.readsGap
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.model.LayoutGrids
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ThemeResolver

/**
 * Why a grid of [view] goes to HA's frontend in this window and theme: the `mediaquery` that matches leaves a card in a
 * column as wide as a card Vitro doesn't measure, or the gap is a theme's value Vitro can't read. Null: Vitro draws them.
 */
internal fun VitroView.layoutGridDecision(view: ViewConfig): WebFallback.Decision? {
    if (view.layoutGrids.isEmpty()) return null
    val scripts = IslandScripts.of(resourcesList)
    val vars by lazy { ThemeResolver.resolve(themeCatalog, darkMode, view.theme ?: userThemeName).vars }
    for (grid in view.layoutGrids) {
        // The real card draws itself.
        if (grid.card?.inIsland(scripts) == true) continue
        val now = LayoutGrids.now(grid.layout, ::windowMatches)
        NativeOptions.gridReason(grid.type, now, grid.cards)?.let { return WebFallback.Decision(it, grid.type) }
        if (now.text("grid-gap")?.contains('(') == true && gapText(now, vars)?.let(::readsGap) == false) {
            return WebFallback.Decision(NativeOptions.optionReason(grid.type, "layout.grid-gap", "layoutCardGapValue"), grid.type)
        }
    }
    return null
}

private fun VitroView.windowMatches(query: String): Boolean =
    VisibilityCondition.evaluateMediaQuery(query, viewport.widthDp, viewport.heightDp) == true

/**
 * The window has another size: a view whose grid Vitro doesn't draw at it goes to HA's frontend. The soft keyboard and bars
 * shown for a moment don't change the window's size ([HostViewport.resized]), so nobody loses the page while typing.
 * Posted: the page is being measured.
 */
internal fun VitroView.layoutGridsResized() {
    if (dashboard?.views?.any { it.layoutGrids.isNotEmpty() } != true) return
    mainHandler.post {
        // Only a grid's own reason: any other waits for the next opening, as before.
        if (webViewIndex == null && dashboard?.views?.any { layoutGridDecision(it) != null } == true) leaveForFrontend()
    }
}
