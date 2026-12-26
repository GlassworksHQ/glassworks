/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/** A layout-card grid's `layout` as its script reads it (`_setGridStyles`, layout-card 2.4.7 src/layouts/grid.ts). */
internal object LayoutGrids {
    val TYPES = setOf("grid-layout", "custom:grid-layout", "grid", "custom:grid")

    /** A layout-card card's `layout || layout_options`. */
    fun layoutOf(raw: JSONObject): JSONObject {
        val layout = raw.opt("layout").takeUnless { it == null || it == JSONObject.NULL || it == false || it == "" || it == 0 }
        return (if (layout == null) raw.optJSONObject("layout_options") else layout as? JSONObject) ?: JSONObject()
    }

    /**
     * [layout] in a window: the first of its `mediaquery` that [matches] gives its `grid…`, `place-items` and
     * `place-content` over the layout's own, and nothing else. [layout] itself when none does.
     */
    fun now(layout: JSONObject, matches: (String) -> Boolean): JSONObject {
        val queries = layout.optJSONObject("mediaquery") ?: return layout
        val over = queries.keys().asSequence().firstOrNull(matches)?.let(queries::optJSONObject) ?: return layout
        return JSONObject(layout.toString()).apply {
            for (k in over.keys()) if (k.startsWith("grid") || k == "place-items" || k == "place-content") put(k, over.get(k))
        }
    }
}

/**
 * Cards that hold others and never read their `theme:`: only the cards that call `applyThemesOnElement` themselves have one
 * (Home Assistant 20260930.5 to 20261125.6). None of these custom cards' scripts does: layout-card 2.4.7, auto-entities 1.16.1,
 * card-mod 4.2.1, stack-in-card 0.2.0, vertical-stack-in-card 1.1.4 and swipe-card 5.0.0.
 */
internal val THEMELESS = setOf(
    "vertical-stack", "horizontal-stack", "grid", "conditional", "entity-filter", "custom:layout-card", "custom:auto-entities", "custom:mod-card",
    "custom:stack-in-card", "custom:vertical-stack-in-card", "custom:swipe-card",
)

/** A layout-card grid whose route its config alone doesn't settle: the view's own for a null [card], else the card inside [around], outermost first. */
internal class LayoutGrid(val card: CardConfig?, val layout: JSONObject, val cards: JSONArray?, val around: List<CardConfig> = emptyList()) {
    val type: String? get() = card?.type
}

/** The grids of [view] that ask for the window (`mediaquery`) or the theme (`var()`, `calc()`). */
internal fun layoutGridsOf(view: ViewConfig): List<LayoutGrid> {
    val grids = ArrayList<LayoutGrid>()
    if (view.layoutCardType == "grid-layout") {
        view.raw.optJSONObject("layout")?.let { grids += LayoutGrid(null, it, view.raw.optJSONArray("cards")) }
    }
    fun walk(card: CardConfig, around: List<CardConfig>) {
        if (card.type == "custom:layout-card" && card.raw.text("layout_type") in LayoutGrids.TYPES) {
            grids += LayoutGrid(card, LayoutGrids.layoutOf(card.raw), card.raw.optJSONArray("cards"), around)
        }
        CardRouter.producedCards(card, perEntity = false).forEach { walk(it.value, around + card) }
    }
    CardRouter.viewRoots(view).forEach { walk(it.card, emptyList()) }
    return grids.filter { it.layout.optJSONObject("mediaquery") != null || it.layout.text("grid-gap")?.contains('(') == true }
}
