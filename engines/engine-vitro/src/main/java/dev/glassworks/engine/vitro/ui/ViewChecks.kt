/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.NewerCards
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.energy.EnergyResources
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.i18n.Catalog
import org.json.JSONObject

private val T = Catalog("vitro")

/**
 * What sends a view to HA's frontend that its config alone doesn't say, but this Home Assistant, theme and screen do: a card
 * newer than Vitro's lists, an icon color, a clock's face, a layout grid, and more entities than Vitro can load. It needs
 * no view, so a view that opens ([fallbackDecision]) and Settings → Labs ([dev.glassworks.engine.vitro.VitroDrawing.planned])
 * ask the same. [themes] isn't safe to share between threads: each asker brings its own. [generated]: Home's, its summary
 * panels' and the Energy panel's views, made for the release and only of cards Vitro draws. When Home Assistant goes back a
 * release, the last one's stay until the new ones are there.
 */
internal class ViewChecks(
    val scripts: IslandScripts,
    private val generated: Boolean,
    private val haConfig: JSONObject?,
    private val energy: EnergyResources?,
    private val widthCss: Float,
    private val heightCss: Float,
    private val entities: (ViewConfig) -> String?,
    val themes: () -> DashboardThemes,
    private val canHover: Boolean = false,
    private val prefersDark: Boolean = false,
) {
    /** Why [view] goes, the first reason in the order it's told, or null. [iconSets]: an icon set's, which only the page knows. */
    fun decision(view: ViewConfig, iconSets: WebFallback.Decision? = null): WebFallback.Decision? =
        (if (generated) null else NewerCards.decision(view, haConfig, energy))
            ?: view.iconColors.fixed.firstNotNullOfOrNull { iconColor(view, it.cards, it.colors) }
            ?: iconSets
            ?: analogFace(view)
            ?: layoutGridDecision(view)
            ?: entities(view)?.let { WebFallback.Decision(it) }

    /** A color of [colors], by name, that the theme and card_mod [around] it make one Vitro can't read. */
    fun iconColor(view: ViewConfig, around: List<CardConfig>, colors: Map<String, String>): WebFallback.Decision? {
        var scope = IconColorScope(themes().view(view))
        for ((index, card) in around.withIndex()) {
            scope = scope.child(card, around.getOrNull(index - 1), themes()::card)
        }
        return scope.decision(colors)
    }

    /**
     * Sends the view to HA's frontend when an analog clock's effective theme or ancestor `custom:mod-card` paints the
     * face with an unsupported background (including `var(--x, url(...))` whose fallback wins on the effective theme).
     */
    private fun analogFace(view: ViewConfig): WebFallback.Decision? {
        for ((override, card, inheritedCss) in WebFallback.analogClockCards(view)) {
            val parent = themes().view(view)
            val theme = override?.let { themes().card(parent, it) } ?: parent
            if (WebFallback.hasUnsupportedAnalogFaceBackground(card, theme.vars, inheritedCss, deferUnresolvedVar = false)) {
                return WebFallback.Decision(T("vitro.fallback.analogFaceBackground"), "clock")
            }
        }
        return null
    }

    fun windowMatches(query: String): Boolean =
        VisibilityCondition.evaluateMediaQuery(query, widthCss, heightCss, canHover, prefersDark) == true
}

/** What Vitro can't read in the energy settings still counts on Home: its energy summary shows them. */
private fun VitroView.hasGeneratedViews(): Boolean = header.isEnergyPanel ||
    session?.energyResources == null && drawnDashboard().let { it == HomeDashboardStrategy.PANEL || it in StrategyPanels.ALL }

/** The [ViewChecks] of this page as it is now. [themes]: the page's own, for its main thread. */
internal fun VitroView.viewChecks(themes: () -> DashboardThemes = ::themes): ViewChecks = ViewChecks(
    IslandScripts.of(resourcesList), hasGeneratedViews(), session?.haConfig?.invoke(), session?.energyResources,
    viewport.widthCss, viewport.heightCss, entityReason, themes, viewport.canHover(), viewport.prefersDark(),
)
