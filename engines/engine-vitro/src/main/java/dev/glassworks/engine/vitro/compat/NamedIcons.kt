/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.model.BubblePopUp
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.i18n.Catalog
import org.json.JSONArray
import org.json.JSONObject

/**
 * The icons of other sets than MDI that a view's native cards name in their own config (#3350): `icon: phu:ard`. A template's
 * or an entity's icon isn't one, nor is one of a card in an island, whose page draws it by itself, or in a closed pop-up.
 */
internal object NamedIcons {
    private val T = Catalog("vitro")
    /** Never one of MDI's prefixes, so trimmed and in lower case such a name is its key (`MdiIcons.keyOf`). */
    private val NAME = Regex("""^\s*(?!(?:mdi|hass|hassio|hademo):)[a-z][a-z0-9_-]*:[a-z0-9_-]+\s*$""", RegexOption.IGNORE_CASE)

    /** What a row's or a feature's action sends to Home Assistant. */
    private val SENT = setOf("data", "service_data")

    /** What the checkers say about a native card with such an icon: they can't know what the panel finds. The site's and the audit script's say the same. */
    val NOTE: String get() = T("vitro.note.namedIcon")

    /** Those of [card] itself. */
    fun own(card: CardConfig): Set<String> = LinkedHashSet<String>().also { collect(card.raw, it) }

    /** Those of [view]'s native cards and badges as it opens, with [scripts] deciding which cards are in an island. */
    fun of(view: ViewConfig, scripts: IslandScripts): Set<String> = LinkedHashSet<String>().also { names ->
        // A panel view draws none, nor does a layout of layout-card's.
        if (view.type != "panel" && view.layoutCardType == null) view.badges.forEach { names += own(it) }
        of(CardRouter.viewRoots(view).map { it.card }, scripts, names)
    }

    /** Those of [popUp] and what's in it, once it's open. */
    fun of(popUp: BubblePopUp, scripts: IslandScripts): Set<String> = LinkedHashSet<String>().also { names ->
        names += own(popUp.card)
        of(popUp.content, scripts, names)
    }

    private fun of(cards: List<CardConfig>, scripts: IslandScripts, names: MutableSet<String>) {
        for (card in cards) {
            // Closed, a pop-up draws nothing: what's in it is looked at as it opens.
            if (card.drawsNothing || card.inIsland(scripts)) continue
            names += own(card)
            of(CardRouter.producedCards(card, perEntity = false).map { it.value }, scripts, names)
        }
    }

    /** The `icon` keys of a card's own config: a card it holds is walked by itself, and what an action sends isn't shown. */
    private fun collect(o: JSONObject, into: MutableSet<String>) {
        for (key in o.keys()) if (key !in SENT && !key.endsWith("_action")) when (val value = o.opt(key)) {
            is String -> if ((key == "icon" || key.endsWith("_icon")) && NAME.matches(value)) into += value.trim().lowercase()
            is JSONObject -> if (key != "card") collect(value, into)
            is JSONArray -> if (key != "cards") for (i in 0 until value.length()) value.optJSONObject(i)?.let { collect(it, into) }
        }
    }
}
