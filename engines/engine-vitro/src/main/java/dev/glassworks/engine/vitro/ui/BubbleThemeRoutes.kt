/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.CardInBrowser
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.BubbleStyles
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver

private const val BUBBLE = "custom:bubble-card"

/**
 * The Bubble buttons and separators of a view that Vitro draws by their config (#3545). Their colors come from the theme,
 * which can hold a gradient where Vitro reads a color: such a card is built as a web card (`BubbleCardSpec`). That
 * follows from the theme there is now, so the config's own verdict can't say it, and this counts them as the view opens
 * and as its theme changes: they need Bubble's script, and a page each.
 */
internal class ThemedBubbles private constructor(private val cards: List<Themed>) {
    private class Themed(val card: CardConfig, val theme: String?, val where: String) {
        val styles = BubbleStyles.of(card)
    }

    /** The last answer, and the theme it's for. */
    private var known: Pair<Triple<ThemeCatalog, Boolean, String?>, List<CardInBrowser>>? = null

    /** The ones that are web cards with [user]'s theme of [catalog], in [dark] mode or light. Main thread. */
    fun web(catalog: ThemeCatalog, dark: Boolean, user: String?): List<CardInBrowser> {
        if (cards.isEmpty()) return emptyList()
        val at = Triple(catalog, dark, user)
        known?.let { (asked, answer) -> if (asked == at) return answer }
        return cards.groupBy { it.theme ?: user }.flatMap { (name, named) ->
            val theme = ThemeResolver.resolve(catalog, dark, name)
            // Without styles, only the theme's own Bubble colors count: one answer for all of them.
            val plain = lazy(LazyThreadSafetyMode.NONE) { BubbleLook.of(null, theme).unreadable }
            named.filter { if (it.styles == null) plain.value else BubbleLook.of(it.styles, theme).unreadable }
        }.map { CardInBrowser(it.where, REASON) }.also { known = at to it }
    }

    companion object {
        const val REASON = "a Bubble card takes a color from the theme, which has a gradient or another value there that Vitro doesn't read as a color"

        fun of(view: ViewConfig, scripts: IslandScripts): ThemedBubbles = ThemedBubbles(
            CardRouter.viewRoots(view).flatMap { root -> natives(root.card, view.theme, CompatChecker.position(root), scripts) },
        )

        /** The ones among a pop-up's [cards]. */
        fun of(cards: List<CardConfig>, theme: String?, scripts: IslandScripts): ThemedBubbles =
            ThemedBubbles(cards.flatMap { natives(it, theme, "pop-up", scripts) })

        private fun natives(card: CardConfig, inherited: String?, where: String, scripts: IslandScripts): List<Themed> {
            val theme = card.theme ?: inherited
            return when {
                card.drawsNothing || CardRouter.tier(card, scripts) == CardTier.WEB_ISLAND -> emptyList()
                card.type == BUBBLE -> if (card.raw.text("card_type") == "pop-up") emptyList() else listOf(Themed(card, theme, where))
                else -> CardRouter.producedCards(card, perEntity = false).flatMap { natives(it.value, theme, where, scripts) }
            }
        }
    }
}

/** [view]'s Bubble cards that are web cards in the theme there is now. */
internal fun VitroView.bubbleWebCards(view: ViewConfig, bubbles: ThemedBubbles = islands.scriptVerdict(view, resourcesList).bubbles): List<CardInBrowser> =
    bubbles.web(themeCatalog, darkMode, userThemeName)

/** Why [islands] web cards by config and [themed] more by theme send a view to HA's frontend, or null. */
internal fun VitroView.webCardReason(islands: Int, themed: Int, scripts: IslandScripts): WebFallback.Decision? =
    if (themed > 0 && !scripts.provides(BUBBLE)) {
        WebFallback.Decision("${ThemedBubbles.REASON}, and no Lovelace resource loads Bubble Card's script for an island", BUBBLE)
    } else {
        IslandBudget.reason(islands + themed, islandBudget)?.let { WebFallback.Decision(it) }
    }
