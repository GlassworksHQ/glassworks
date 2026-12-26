/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.cards.gapText
import dev.glassworks.engine.vitro.cards.readsGap
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.model.LayoutGrid
import dev.glassworks.engine.vitro.model.LayoutGrids
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver

/**
 * Why a grid of [view] goes to HA's frontend in this window and theme: the `mediaquery` that matches leaves a card in a
 * column as wide as a card Vitro doesn't measure, or the gap is a variable's value Vitro can't read. Null: Vitro draws them.
 */
internal fun VitroView.layoutGridDecision(view: ViewConfig): WebFallback.Decision? {
    if (view.layoutGrids.isEmpty()) return null
    val scripts = IslandScripts.of(resourcesList)
    val theme by lazy { ThemeResolver.resolve(themeCatalog, darkMode, view.theme ?: userThemeName) }
    for (grid in view.layoutGrids) {
        // The real card draws itself.
        if (grid.card?.inIsland(scripts) == true) continue
        val now = LayoutGrids.now(grid.layout, ::windowMatches)
        NativeOptions.gridReason(grid.type, now, grid.cards)?.let { return WebFallback.Decision(it, grid.type) }
        val gap = now.text("grid-gap")?.takeIf { '(' in it } ?: continue
        val vars = varsAt(grid, theme, gap)
        if (vars == null || gapText(now, vars)?.let(::readsGap) == false) {
            return WebFallback.Decision(NativeOptions.optionReason(grid.type, "layout.grid-gap", "layoutCardGapValue"), grid.type)
        }
    }
    return null
}

/**
 * The variables in force at [grid] for its [gap], handed down from the view's [theme] as [makeCard] does as it draws: no card
 * that holds others has a theme of its own. Null: a
 * card_mod on the way gives one the gap uses by a template, whose answer Home Assistant has yet to send.
 */
private fun VitroView.varsAt(grid: LayoutGrid, theme: ResolvedTheme, gap: String): Map<String, String>? {
    var handed = emptyMap<String, String>()
    val sheets = ArrayList<String>()
    var inModCard = false
    for (card in grid.around + listOfNotNull(grid.card)) {
        val vars = theme.vars + handed
        if (cardModReaches(card, inModCard)) ThemeResolver.cardStyle(card.raw, vars)?.let(sheets::add)
        handed = handed + cardModAround(card, theme, vars, inModCard).customProperties
        inModCard = card.type == "custom:mod-card"
    }
    return if (templated(gap, sheets)) null else theme.vars + handed
}

private val VAR_NAME = Regex("""var\(\s*--([\w-]+)""")

/** A variable whose name a template writes: `--{{ 'my-gap' }}: 2vw`. */
private val TEMPLATED_NAME = Regex("""--[\w-]*\{\{[^{}]*\}\}[\w-]*\s*:""")

/** Whether a template in one of [sheets] (outermost first) may set a variable of [gap], or one such a variable is made of. */
private fun templated(gap: String, sheets: List<String>): Boolean {
    val names = VAR_NAME.findAll(gap).mapTo(HashSet()) { it.groupValues[1] }
    return names.isNotEmpty() && sheets.asReversed().any { css ->
        val sets = names.any { Regex("--${Regex.escape(it)}(?![\\w-])").containsMatchIn(css) }
        if (sets) VAR_NAME.findAll(css).mapTo(names) { it.groupValues[1] }
        sets && ("{{" in css || "{%" in css) || TEMPLATED_NAME.containsMatchIn(css)
    }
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
