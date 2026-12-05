/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ResolvedTheme

/**
 * The view build a card was made in: what the session's per-view hooks ([VitroSession.watchAllEntities],
 * [VitroSession.needsFrontend], [VitroSession.islandCardSize], [VitroSession.islandFailed]) need to tell that view from
 * the one on screen now. Fixed for the build: a later build of the same view gets a new tag.
 */
data class ViewBuildTag(
    /** The dashboard's resources (its custom cards' scripts and stylesheets) when the view was built. */
    val resources: List<LovelaceResource>,
    /** The index of the view being built; -1 when unknown (outside the engine). */
    val viewIndex: Int = -1,
    /** The engine's walk generation when the view was built: a later walk of `hass.states` starts a new one. */
    val walkGen: Int = 0,
    /** The Home Assistant the view's islands are of ([VitroView.serverGeneration]): a late size from another is dropped. */
    val serverGen: Int = 0,
)

/**
 * Where in the dashboard a card is being built: the Android [context] its views are made on (a [VitroFontContext]
 * under a card that sets its own `font-family`), the [theme] in force, the view build ([build]), and what the
 * enclosing cards hand down ([cardVars], [cardLayout], [viewType]). Everything else a card reaches is the page's
 * ([VitroSession]).
 *
 * [cardVars], [cardLayout] and [viewType] are set in place around each card's construction (the view build saves
 * and restores them), so they stay `var`s; [forChild] is the copy that will take their place.
 */
data class CardScope(
    val context: Context,
    val theme: ResolvedTheme,
    val build: ViewBuildTag,
    /**
     * CSS custom properties in force for the card being built: the ones its enclosing cards and its own `card_mod`
     * set on `ha-card` (names without `--`). The view sets them around each card's construction, so a card reads
     * them in its constructor, the way a browser inherits them through the card's shadow roots.
     */
    var cardVars: Map<String, String> = emptyMap(),
    /**
     * HA's `layout` property on the card being built (hui-card's): `"grid"` for a card placed straight in a sections
     * view's grid section, null anywhere else (inside a stack, a grid card, masonry). Set around each card's
     * construction like [cardVars]; Mushroom 5 sizes its vertical info differently in a grid.
     */
    var cardLayout: String? = null,
    /**
     * The type of the view being built (`masonry`, `sections`, `panel`, `sidebar`, a layout-card view's `custom:` type),
     * null outside a view (More Info, tests). Set once per view build; Bubble Card picks its layout from it.
     */
    var viewType: String? = null,
) {
    /** The screen's density, read once for [context] (a font copy reads its own). */
    val dp: Float = context.resources.displayMetrics.density

    /** This scope for a card that sets its own `font-family`: its views are built on a [VitroFontContext]. */
    fun withFontFamily(fontFamily: String): CardScope = copy(context = VitroFontContext(context, fontFamily))

    /** This scope under a card's own [theme] (its `theme:`). */
    fun withTheme(theme: ResolvedTheme): CardScope = copy(theme = theme)

    /** This scope for a card inside this one: the custom properties in force for it ([vars]) and its [layout]. */
    fun forChild(vars: Map<String, String>, layout: String?): CardScope = copy(cardVars = vars, cardLayout = layout)
}
