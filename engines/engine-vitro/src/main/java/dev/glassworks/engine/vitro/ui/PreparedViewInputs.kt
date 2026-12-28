/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ViewConfig

// Keep the first pass small. A whole list, nested builder or pinned group can run without yielding.
private val simpleCards = setOf(
    "tile", "button", "heading", "entity", "entities", "markdown", "sensor", "clock", "glance",
    "custom:mini-media-player", "custom:mushroom-light-card", "custom:mushroom-fan-card", "custom:mushroom-cover-card",
)

internal fun VitroView.canPrepare(view: ViewConfig): Boolean {
    if (view.type != "masonry" && view.type != "sections") return false
    if (view.layoutCardType != null || view.strategy || view.sidebar != null) return false
    if (view.sections.any { it.strategy || it.visibility.isNotEmpty() }) return false
    val context by lazy { cardContext(resolveViewTheme(view), view.index, view.type) }
    fun simple(card: CardConfig): Boolean {
        if (card.type !in simpleCards || card.childCards.isNotEmpty() || BuildScheduler.isHeavyCard(card)) return false
        if (card.type == "glance" && (card.raw.optJSONArray("entities")?.length() ?: 0) > 10) return false
        if (cardModStyles(card) && layoutStyle(card, context ?: return false).positionFixed) return false
        return true
    }
    return view.badges.all(::simple) && CardRouter.viewRoots(view).all { simple(it.card) }
}

/** Controls are chosen when a card is built. Rebuild on first open if that choice could have changed. */
internal class PreparedViewInputs(val admin: Boolean) {
    private val controls = HashMap<String, Pair<Any?, Any?>?>()
    private var changed = false

    // Read each control at its own build step. Two cards for the same entity can land in different frames.
    fun record(card: CardConfig, store: EntityStore) {
        val id = card.entity ?: return
        if (!id.startsWith("cover.") && !id.startsWith("fan.") && !id.startsWith("light.")) return
        val now = capabilities(store, id)
        if (id in controls && controls[id] != now) changed = true
        controls[id] = now
    }

    fun matches(store: EntityStore, isAdmin: Boolean): Boolean =
        !changed && admin == isAdmin && controls.all { (id, before) -> before == capabilities(store, id) }

    private fun capabilities(store: EntityStore, id: String): Pair<Any?, Any?>? {
        val state = store[id] ?: return null
        return state.attributes["supported_features"] to state.attributes["supported_color_modes"]
    }
}

internal fun VitroView.isAdminForBuild(): Boolean = session?.haUser?.invoke()?.optBoolean("is_admin") == true
