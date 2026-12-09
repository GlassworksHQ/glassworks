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
    val resources: List<LovelaceResource> = emptyList(),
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
 * The view build never changes a scope: each card gets its own copy ([forChild], [withTheme], [withFontFamily]), which
 * the card keeps for as long as it lives. [cardVars], [cardLayout] and [viewType] stay `var`s only for tests that set
 * them on a context they built.
 */
data class CardScope(
    val context: Context,
    val theme: ResolvedTheme,
    val build: ViewBuildTag,
    /**
     * CSS custom properties in force for the card being built: the ones its enclosing cards and its own `card_mod`
     * set on `ha-card` (names without `--`), the way a browser inherits them through the card's shadow roots.
     */
    var cardVars: Map<String, String> = emptyMap(),
    /**
     * HA's `layout` property on the card being built (hui-card's): `"grid"` for a card placed straight in a sections
     * view's grid section, null anywhere else (inside a stack, a grid card, masonry). Mushroom 5 sizes its vertical
     * info differently in a grid.
     */
    var cardLayout: String? = null,
    /**
     * The type of the view being built (`masonry`, `sections`, `panel`, `sidebar`, a layout-card view's `custom:` type),
     * null outside a view (More Info, tests). Bubble Card picks its layout from it.
     */
    var viewType: String? = null,
    /**
     * The sections view's column count (`hui-sections-view.ts` `_maxColumns`: as many as fit, at most `max_columns`),
     * which HA gives its cards and sections for `view_columns` conditions, live as the window changes; null outside a
     * sections view. One holder for the view's build, shared by every copy of this scope.
     */
    var viewColumnsLive: LiveViewColumns? = null,
) {
    /** The view's column count now ([viewColumnsLive]), null outside a sections view. */
    val viewColumns: Int? get() = viewColumnsLive?.count
    /** The screen's density, read once for [context] (a font copy reads its own). */
    val dp: Float = context.resources.displayMetrics.density

    /**
     * This scope for a card that sets its own `font-family`: its views are built on a [VitroFontContext]. The same scope
     * when the nearest [VitroFontContext] around it (a card's, or the view root's theme font) has that very font
     * already, so nested wrappers of one font share one. The global [VitroFonts.family] is never compared: a font set
     * on a wrapper stays put when the page's changes.
     */
    fun withFontFamily(fontFamily: String): CardScope =
        if (cardFontFamily() == fontFamily) this else copy(context = VitroFontContext(context, fontFamily))

    /** The `font-family` of the nearest [VitroFontContext] in [context] (a card's or the view root's), or null. */
    private fun cardFontFamily(): String? {
        var c: Context? = context
        while (c is android.content.ContextWrapper) {
            if (c is VitroFontContext) return c.fontFamily
            c = c.baseContext
        }
        return null
    }

    /** This scope under a card's own [theme] (its `theme:`). */
    fun withTheme(theme: ResolvedTheme): CardScope = copy(theme = theme)

    /** This scope for a card inside this one: the custom properties in force for it ([vars]) and its [layout]. */
    fun forChild(vars: Map<String, String>, layout: String?): CardScope = copy(cardVars = vars, cardLayout = layout)
}

/**
 * A sections view's column count as it follows the window (HA's `_maxColumns`, recomputed as the view's width changes:
 * a rotation, a split screen): the `view_columns` conditions of its cards and sections listen to it ([listen]) and
 * re-check when it changes ([update]), with no card built again (#1646).
 */
class LiveViewColumns(count: Int?) {
    @Volatile
    var count: Int? = count
        private set
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** The count at the view's new width: its listeners hear it only when it changed. */
    fun update(n: Int?) {
        if (n == count) return
        count = n
        listeners.forEach { it() }
    }

    /** Calls [onChange] on each change of the count, until the returned handle ends it. */
    fun listen(onChange: () -> Unit): () -> Unit {
        listeners += onChange
        return { listeners -= onChange }
    }
}
