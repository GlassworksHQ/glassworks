/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.compat.VitroSupport
import org.json.JSONArray
import org.json.JSONObject

/**
 * A Bubble Card pop-up (3.4.3, `card_type: pop-up`): [card]'s header and look, opened by the address's [hash], over the
 * cards in [content]. Bubble has two formats:
 *
 * - since 3.2.0 the pop-up holds its content in its own `cards`, laid out as a sections grid ([old] false);
 * - before, the pop-up is a card in a stack, and the stack's other cards are its content, one under the other
 *   ([old] true; `isStandalonePopUpConfig`, cards/pop-up/migration.js, and `prepareStructure`, cards/pop-up/create.js).
 */
internal class BubblePopUp(
    val card: CardConfig, val hash: String, val content: List<CardConfig>, val old: Boolean,
    /** Where the host was declared, including a pop-up nested in a stack. */
    val inGridSection: Boolean = false,
    /** The sections grid card whose `--row-size` reaches a pop-up inside its shadow root, or null outside a grid section. */
    val gridRowOwner: CardConfig? = null,
)

internal object BubblePopUps {
    const val TYPE = "custom:bubble-card"

    fun isPopUp(card: CardConfig): Boolean = card.type == TYPE && card.raw.opt("card_type") == "pop-up"

    /** [card], a pop-up in the older format, as a card of the stack that holds its content. */
    private fun isOld(card: CardConfig): Boolean = isPopUp(card) && card.raw.optJSONArray("cards") == null

    /** A stack whose cards belong to an old pop-up in it: Bubble takes all of it off the page while it's closed. */
    fun isOldStack(card: CardConfig): Boolean = card.type in STACKS && card.childCards.any(::isOld)

    /** True for a card that draws nothing in its view: a pop-up, or the stack of an old one. It keeps no slot either. */
    fun drawsNothing(card: CardConfig): Boolean = isPopUp(card) || isOldStack(card)

    /**
     * Bubble's `trigger`: the pop-up opens by itself while its conditions hold, so its card has to run (cards/pop-up/changes.js,
     * `changeTriggered`). Without one, the older `trigger_entity` with its `trigger_state` still does.
     */
    fun opensItself(card: CardConfig): Boolean = (if (isPopUp(card)) listOf(card) else card.childCards.filter(::isOld)).any { c ->
        when (val t = c.raw.opt("trigger")) {
            null, JSONObject.NULL, false, "" -> listOf("trigger_entity", "trigger_state").all { c.raw.text(it) != null }
            is JSONArray -> t.length() > 0
            else -> true
        }
    }

    /** The cards a pop-up holds itself (the format since 3.2.0); none for any other card. */
    fun ownCards(card: CardConfig): List<CardConfig> = if (isPopUp(card)) card.raw.optJSONArray("cards")?.let(::contentOf).orEmpty() else emptyList()

    /** The hashes a link on [view] opens one of its pop-ups with. */
    fun hashes(view: ViewConfig): Set<String> = of(view).keys

    /**
     * Whether a card Vitro draws ([json], its config) has a `#…` link that none of [hashes] answers. A closed pop-up's links
     * count when it opens, and an unknown custom card's are its island's. A bare `#` closes the open pop-up.
     */
    fun hasStrayLink(json: Any?, hashes: Set<String>): Boolean = when (json) {
        is JSONArray -> (0 until json.length()).any { hasStrayLink(json.opt(it), hashes) }
        is JSONObject -> {
            val type = json.opt("type") as? String ?: ""
            val to = json.opt("navigation_path") as? String ?: ""
            when {
                type == TYPE && json.opt("card_type") == "pop-up" -> false
                type in STACKS && json.optJSONArray("cards")?.let { a -> (0 until a.length()).any { isOldJson(a.opt(it)) } } == true -> false
                // button-card's links were never checked against the page's hash listeners, and aren't here.
                type == "custom:button-card" || type.startsWith("custom:") && type !in VitroSupport.HACS_CARD_TYPES -> false
                to.length > 1 && to.startsWith('#') && to !in hashes && json.opt("action").let { it == null || it == "navigate" } -> true
                else -> json.keys().asSequence().any { hasStrayLink(json.opt(it), hashes) }
            }
        }
        else -> false
    }

    private fun isOldJson(v: Any?) = v is JSONObject && v.opt("type") == TYPE && v.opt("card_type") == "pop-up" && v.optJSONArray("cards") == null

    /** Between an old pop-up's cards, CSS px (`--bubble-pop-up-gap`). */
    const val OLD_GAP = 14f

    /**
     * `auto_close` in ms (`cards/pop-up/helpers.js:1544`): positive finite number or numeric string, truncated as JS
     * `setTimeout` does; `0`, `"0"`, `""`, `false`, negative or unreadable values disable it (`0L`).
     */
    fun autoCloseMs(raw: JSONObject): Long {
        val v = raw.opt("auto_close") ?: return 0L
        val n = when (v) {
            is Boolean -> return 0L
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull() ?: return 0L
            else -> return 0L
        }
        if (!n.isFinite() || n <= 0.0) return 0L
        return n.toLong().coerceIn(1L, Int.MAX_VALUE.toLong())
    }

    /** `open_action` / `close_action` (`cards/pop-up/helpers.js:1555, 1761, 2875`), or null when absent or `none`. */
    fun lifecycleAction(raw: JSONObject, key: String): ActionConfig? {
        val obj = raw.actionOf(key) ?: return null
        return ActionConfig.parse(obj, "none").takeIf { it.action.isNotEmpty() && it.action != "none" }
    }

    /**
     * The pop-ups of [view] by hash. Bubble registers each under its `hash` as written and compares it with
     * `location.hash` (`registerPopupContext`, cards/pop-up/helpers.js), so one without a leading `#` never opens. Of two
     * with the same hash the later one wins, as the later card registers last.
     */
    fun of(view: ViewConfig): Map<String, BubblePopUp> = view.popUps

    /** The pop-ups in [card], itself or anywhere among the cards it builds, in the config's order. */
    fun of(card: CardConfig, inGridSection: Boolean = false, gridRowOwner: CardConfig? = if (inGridSection) card else null): List<BubblePopUp> {
        fun made(p: CardConfig, content: List<CardConfig>, old: Boolean): BubblePopUp? =
            (p.raw.opt("hash") as? String)?.takeIf { it.length > 1 && it.startsWith('#') }?.let { BubblePopUp(p, it, content, old, inGridSection, gridRowOwner) }
        return when {
            isPopUp(card) -> listOfNotNull(if (isOld(card)) null else made(card, ownCards(card), old = false))
            isOldStack(card) -> card.childCards.filter(::isOld).mapNotNull { made(it, card.childCards.filterNot(::isPopUp), old = true) }
            else -> CardRouter.producedCards(card, perEntity = false).flatMap { of(it.value, inGridSection, gridRowOwner) }
        }
    }

    private fun contentOf(cards: JSONArray): List<CardConfig> =
        (0 until cards.length()).mapNotNull(cards::optJSONObject).map(LovelaceParser::parseCard)

    /**
     * The cards whose shadow root an old pop-up takes as its shell: HA's stacks, and the custom cards Vitro draws as
     * one. `horizontal-stack` counts too: Bubble looks for the stack's `#root`, whichever way it lays out.
     */
    private val STACKS = setOf("vertical-stack", "horizontal-stack", "grid", "custom:stack-in-card", "custom:vertical-stack-in-card")
}
