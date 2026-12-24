/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.CardInBrowser
import dev.glassworks.engine.vitro.cards.BubbleFrame
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.bubbleType
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.i18n.Catalog

private val T = Catalog("vitro")

private const val BUBBLE = "custom:bubble-card"

/**
 * The Bubble cards of a view that Vitro draws by their config. Their `styles` can name a variable (#3545), where the theme
 * or a card around them can put a gradient, and the theme can give them a border or a shadow Vitro doesn't draw
 * ([BubbleFrame]): such a card is built as a web card (`BubbleCardSpec`). That follows from the theme there is now, so the config's own verdict can't say it, and this counts
 * them as the view opens and as its theme changes: they need Bubble's script, and a page each.
 */
internal class ThemedBubbles private constructor(private val cards: List<Themed>) {
    /** [around]: the cards it's in, outermost first, and itself last. */
    private class Themed(val around: List<CardConfig>, val theme: String?, val where: String)

    /** A [card] that is a web card now, and [where] it is. */
    class Web(val card: CardConfig, private val where: String) {
        val inBrowser: CardInBrowser get() = CardInBrowser(where, T("vitro.styles.theme"))
    }

    /** The last answer, and the theme it's for. */
    private var known: Pair<Triple<ThemeCatalog, Boolean, String?>, List<Web>>? = null

    /** The ones that are web cards with [user]'s theme of [catalog], in [dark] mode or light. Main thread. */
    fun web(catalog: ThemeCatalog, dark: Boolean, user: String?): List<Web> {
        if (cards.isEmpty()) return emptyList()
        val at = Triple(catalog, dark, user)
        known?.let { (asked, answer) -> if (asked == at) return answer }
        val themes = HashMap<String?, ResolvedTheme>()
        return cards.filter { c -> unreadable(c, user) { name -> themes.getOrPut(name) { ThemeResolver.resolve(catalog, dark, name) } } }
            .map { Web(it.around.last(), it.where) }.also { known = at to it }
    }

    /** As the card finds it when it's built: under its own theme, else the view's, else [user]'s, with what the cards around it set by card-mod ([makeCard]). */
    private fun unreadable(c: Themed, user: String?, resolve: (String?) -> ResolvedTheme): Boolean {
        var theme = resolve(c.theme ?: user)
        var outer = emptyMap<String, String>()
        var parent: CardConfig? = null
        for (card in c.around) {
            if (card.theme != null && card.theme != theme.name) theme = resolve(card.theme)
            val mod = cardModAround(card, theme, if (outer.isEmpty()) theme.vars else theme.vars + outer, inModCard = parent?.type == "custom:mod-card")
            if (mod.customProperties.isNotEmpty()) outer = outer + mod.customProperties
            parent = card
        }
        // One auto-entities makes gets an entity when it's built; which one makes no difference here ([BubbleLook]).
        val card = c.around.last()
        val made = c.around.getOrNull(c.around.size - 3)?.let(CardRouter::generatesCards) == true
        return BubbleFrame.of(bubbleType(card), theme, outer).unreadable ||
            BubbleLook.of(card, theme, outer, card.entity ?: if (made) "auto.entities" else null).unreadable
    }

    companion object {
        fun of(view: ViewConfig, scripts: IslandScripts): ThemedBubbles = ThemedBubbles(
            CardRouter.viewRoots(view).flatMap { root -> natives(listOf(root.card), view.theme, CompatChecker.position(root), scripts) },
        )

        /** The ones among a pop-up's [cards]. */
        fun of(cards: List<CardConfig>, theme: String?, scripts: IslandScripts): ThemedBubbles =
            ThemedBubbles(cards.flatMap { natives(listOf(it), theme, "pop-up", scripts) })

        private fun natives(around: List<CardConfig>, theme: String?, where: String, scripts: IslandScripts): List<Themed> {
            val card = around.last()
            return when {
                card.drawsNothing || CardRouter.tier(card, scripts) == CardTier.WEB_ISLAND -> emptyList()
                card.type == BUBBLE -> listOf(Themed(around, theme, where))
                else -> CardRouter.producedCards(card, perEntity = false).flatMap { natives(around + it.value, theme, where, scripts) }
            }
        }
    }
}

/** [view]'s Bubble cards that are web cards in the theme there is now. */
internal fun VitroView.bubbleWebCards(view: ViewConfig, bubbles: ThemedBubbles = islands.scriptVerdict(view, resourcesList).bubbles): List<ThemedBubbles.Web> =
    bubbles.web(themeCatalog, darkMode, userThemeName)

/** A pop-up's close button has `background: var(--a, var(--b, …))`: what the theme has there is a gradient or an image, which CSS draws. */
private fun paintsPopUpButton(theme: ResolvedTheme): Boolean =
    listOf("bubble-pop-up-main-background-color", "bubble-secondary-background-color", "background-color", "secondary-background-color")
        .firstNotNullOfOrNull { n -> theme.vars[n]?.trim()?.takeIf { it.isNotEmpty() } }
        ?.let { "gradient(" in it || it.startsWith("url(") } == true

/** Why a pop-up opens in Home Assistant's frontend with [theme]: a border of its own, or a background or border of its parts, that Vitro doesn't draw. */
internal fun bubblePopUpReason(theme: ResolvedTheme): String? =
    if (BubbleFrame.of("pop-up", theme).unreadable || BubbleFrame.of("button", theme).unreadable || BubbleFrame.ofCloseButton(theme, emptyMap()).unreadable || paintsPopUpButton(theme)) T("vitro.styles.theme") else null

/** Why [islands] web cards by config and [themed] more by theme send a view to HA's frontend, or null. */
internal fun VitroView.webCardReason(islands: Int, themed: Int, scripts: IslandScripts): WebFallback.Decision? =
    if (themed > 0 && !scripts.provides(BUBBLE)) {
        WebFallback.Decision(T("vitro.styles.theme_no_script"), BUBBLE)
    } else {
        IslandBudget.reason(islands + themed, islandBudget)?.let { WebFallback.Decision(it) }
    }
