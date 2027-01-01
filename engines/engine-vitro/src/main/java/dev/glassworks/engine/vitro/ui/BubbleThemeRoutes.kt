/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.CardInBrowser
import dev.glassworks.engine.vitro.cards.BubbleFrame
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.BubbleStyles
import dev.glassworks.engine.vitro.cards.BubbleUses
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.model.BubblePopUp
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.i18n.Catalog

private val T = Catalog("vitro")

private const val BUBBLE = "custom:bubble-card"

/**
 * The Bubble cards of a view that Vitro draws by their config. Their `styles` can name a variable (#3545), where the theme
 * or a card around them can put a gradient, and the theme can give them a border or a shadow Vitro doesn't draw
 * ([BubbleFrame]): such a card is built as a web card (`BubbleCardSpec`). That follows from the theme there is now, so the config's own verdict can't say it, and this counts
 * them as the view opens and as its theme changes: they need Bubble's script, and a page each.
 */
internal class ThemedBubbles private constructor(private val cards: List<Themed>, private val popUp: CardConfig? = null) {
    /** [around]: the cards it's in, outermost first, and itself last. */
    private class Themed(val around: List<CardConfig>, val where: String)

    /** A [card] that is a web card now, [where] it is, and the view's own card [root] it's in: a card auto-entities makes is another object each time. */
    class Web(val card: CardConfig, val root: CardConfig, private val where: String) {
        val inBrowser: CardInBrowser get() = CardInBrowser(where, T("vitro.styles.theme"))
    }

    /** The last answer, and the theme it's for. */
    private var known: Pair<Any, List<Web>>? = null

    fun web(themes: DashboardThemes, view: ViewConfig): List<Web> {
        if (cards.isEmpty()) return emptyList()
        known?.let { (asked, answer) -> if (asked === themes.identity) return answer }
        val theme = themes.view(view)
        val initial = popUp?.let { BubbleLook.of(it, theme).popUpContentVars(it, themes.profile, theme) }.orEmpty()
        return cards.filter { unreadable(it, themes, theme, initial) }
            .map { Web(it.around.last(), it.around.first(), it.where) }.also { known = themes.identity to it }
    }

    private fun unreadable(c: Themed, themes: DashboardThemes, viewTheme: ResolvedTheme, initial: Map<String, String>): Boolean {
        var theme = viewTheme
        var outer = initial
        var parent: CardConfig? = null
        for (card in c.around) {
            if (card.theme != null) {
                val next = themes.card(theme, card.theme, outer)
                if (next !== theme) outer = outer - next.localRules.keys
                theme = next
            }
            val mod = cardModAround(card, theme, theme.styleVars(outer), inModCard = parent?.type == "custom:mod-card")
            if (mod.declarations.isNotEmpty()) outer = outer + mod.declarations
            parent = card
        }
        // One auto-entities makes gets an entity when it's built; which one makes no difference here ([BubbleLook]).
        val card = c.around.last()
        val made = c.around.getOrNull(c.around.size - 3)?.let(CardRouter::generatesCards) == true
        return BubbleFrame.of(card, theme, outer).unreadable ||
            BubbleLook.of(card, theme, outer, card.entity ?: if (made) "auto.entities" else null).unreadable
    }

    companion object {
        fun of(view: ViewConfig, scripts: IslandScripts): ThemedBubbles = ThemedBubbles(
            CardRouter.viewRoots(view).flatMap { root -> natives(listOf(root.card), CompatChecker.position(root), scripts) },
        )

        /** The ones among [popUp]'s cards, evaluated under the pop-up's own inherited CSS variables. */
        fun of(popUp: BubblePopUp, scripts: IslandScripts): ThemedBubbles =
            ThemedBubbles(popUp.content.flatMap { natives(listOf(it), "pop-up", scripts) }, popUp.card)

        /** The ones among a pop-up's [cards]. */
        fun of(cards: List<CardConfig>, scripts: IslandScripts): ThemedBubbles =
            ThemedBubbles(cards.flatMap { natives(listOf(it), "pop-up", scripts) })

        private fun natives(around: List<CardConfig>, where: String, scripts: IslandScripts): List<Themed> {
            val card = around.last()
            return when {
                card.drawsNothing || CardRouter.tier(card, scripts) == CardTier.WEB_ISLAND -> emptyList()
                card.type == BUBBLE -> listOf(Themed(around, where))
                else -> CardRouter.producedCards(card, perEntity = false).flatMap { natives(around + it.value, where, scripts) }
            }
        }
    }
}

/** [view]'s Bubble cards that are web cards in the theme there is now. */
internal fun VitroView.bubbleWebCards(view: ViewConfig, bubbles: ThemedBubbles = islands.scriptVerdict(view, resourcesList).bubbles): List<ThemedBubbles.Web> =
    bubbles.web(themes(), view)

/** Both visible controls use CSS background, which can paint a gradient or an image. */
private fun paintsPopUpButton(theme: ResolvedTheme, look: BubbleLook?, popUp: BubblePopUp?): Boolean {
    if (popUp != null) {
        val uses = BubbleUses(popUp.card.raw, popUp.card.entity)
        val header = uses.hasHeader && look?.background(BubbleStyles.BUTTON_CONTAINERS) == null
        val close = uses.has(BubbleStyles.CLOSE_BUTTON) && look?.background(BubbleStyles.CLOSE_BUTTON) == null
        if (!header && !close) return false
    }
    return listOf("bubble-pop-up-main-background-color", "bubble-secondary-background-color", "background-color", "secondary-background-color")
        .firstNotNullOfOrNull { n -> (look?.vars?.get(n) ?: theme.vars[n])?.trim()?.takeIf { it.isNotEmpty() } }
        ?.let { it.contains("gradient(", ignoreCase = true) || it.startsWith("url(", ignoreCase = true) } == true
}

/** Why a pop-up opens in Home Assistant's frontend with [theme]: a border of its own, a style variable Vitro doesn't read, or a background or border of its parts that Vitro doesn't draw. */
internal fun bubblePopUpReason(theme: ResolvedTheme, popUp: BubblePopUp? = null): String? {
    val look = popUp?.let { BubbleLook.of(it.card, theme) }
    if (look?.unreadable == true) return T("vitro.styles.theme")
    return if (BubbleFrame.of("pop-up", theme).unreadable || BubbleFrame.of("button", theme).unreadable || BubbleFrame.ofCloseButton(theme, emptyMap()).unreadable || paintsPopUpButton(theme, look, popUp)) T("vitro.styles.theme") else null
}

/** Why [islands] web cards by config, [themed] more Bubble cards by theme, and [extraIslands] other dynamic islands send a view to HA's frontend, or null. */
internal fun VitroView.webCardReason(islands: Int, themed: Int, scripts: IslandScripts, extraIslands: Int = 0): WebFallback.Decision? =
    if (themed > 0 && !scripts.provides(BUBBLE)) {
        WebFallback.Decision(T("vitro.styles.theme_no_script"), BUBBLE)
    } else {
        IslandBudget.reason(islands + themed + extraIslands, islandBudget)?.let { WebFallback.Decision(it) }
    }
