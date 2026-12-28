/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.CardInBrowser
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.NamedIcons
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.icons.IconSets
import dev.glassworks.engine.vitro.model.BubblePopUp
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.ownIconColors
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.i18n.Catalog

private val T = Catalog("vitro")

/** A custom card routed to a web island because its icon set cannot be read natively (#4356). */
internal class IconWebCard(val card: CardConfig, private val where: String, val set: String) {
    val inBrowser: CardInBrowser get() = CardInBrowser(where, T("vitro.fallback.iconSet", "set" to set))
}

/** Result of checking unreadable icon sets on a view or pop-up: either a whole-view fallback or per-card web islands. */
internal class IconSetRoute(val fallback: WebFallback.Decision?, val islands: List<IconWebCard>)

/**
 * Whether [card] can be drawn in a web island when its icon set is unreadable: it must be a custom card that holds no
 * built-in HA cards ([CardCompat.staysNative] is false) and every HACS card script it needs must be in [scripts].
 */
internal fun canIslandForIconSet(card: CardConfig, scripts: IslandScripts): Boolean {
    if (CardCompat.staysNative(card)) return false
    return scripts.provides(card.type) &&
        card.compat.innerTypes.none { it in VitroSupport.HACS_CARD_TYPES && !scripts.provides(it) }
}

private val noIconRoute = IconSetRoute(null, emptyList())

internal fun List<IconWebCard>.sameCards(other: List<IconWebCard>): Boolean =
    this === other || size == other.size && indices.all { this[it].card === other[it].card }

private fun iconSetCardsRoute(
    roots: List<Pair<CardConfig, String>>,
    scripts: IslandScripts,
    urls: List<String>,
): IconSetRoute {
    val islands = ArrayList<IconWebCard>()
    fun firstUnread(card: CardConfig): String? {
        if (card.drawsNothing || card.inIsland(scripts)) return null
        val own = NamedIcons.own(card)
        if (own.isNotEmpty()) IconSets.unread(own, urls)?.let { return it }
        for (child in CardRouter.producedCards(card, perEntity = false)) {
            firstUnread(child.value)?.let { return it }
        }
        return null
    }
    fun walk(card: CardConfig, where: String): WebFallback.Decision? {
        if (card.drawsNothing || card.inIsland(scripts)) return null
        val own = NamedIcons.own(card)
        val set = if (own.isEmpty()) null else IconSets.unread(own, urls)
        if (set != null) {
            if (canIslandForIconSet(card, scripts)) {
                islands += IconWebCard(card, where, set)
                return null
            }
            return WebFallback.Decision(T("vitro.fallback.iconSet", "set" to set), card.type, where)
        }
        if (card.type == WebFallback.AUTO_ENTITIES || card.type == "entity-filter") {
            val innerSet = CardRouter.producedCards(card, perEntity = false).firstNotNullOfOrNull { firstUnread(it.value) }
            if (innerSet != null) {
                if (canIslandForIconSet(card, scripts)) {
                    islands += IconWebCard(card, where, innerSet)
                    return null
                }
                return WebFallback.Decision(T("vitro.fallback.iconSet", "set" to innerSet), card.type, where)
            }
            return null
        }
        for (child in CardRouter.builtChildren(card)) {
            walk(child.value, where)?.let { return it }
        }
        return null
    }
    for ((card, where) in roots) {
        walk(card, where)?.let { return IconSetRoute(it, emptyList()) }
    }
    return IconSetRoute(null, islands)
}

/** Routes unreadable icon sets on [view]: custom cards with their script become islands, built-in cards/badges fall back. */
internal fun VitroView.iconSetRoute(view: ViewConfig, scripts: IslandScripts): IconSetRoute {
    val names = view.namedIcons(scripts)
    if (names.isEmpty()) return noIconRoute
    val urls = resourcesList.map { it.url }
    if (IconSets.unread(names, urls) == null) return noIconRoute
    viewCache.onIconWalk?.invoke()
    if (view.type != "panel" && view.layoutCardType == null) {
        for (badge in view.badges) {
            val own = NamedIcons.own(badge)
            if (own.isNotEmpty()) {
                IconSets.unread(own, urls)?.let {
                    return IconSetRoute(WebFallback.Decision(T("vitro.fallback.iconSet", "set" to it)), emptyList())
                }
            }
        }
    }
    return iconSetCardsRoute(CardRouter.viewRoots(view).map { it.card to CompatChecker.position(it) }, scripts, urls)
}

/** Routes unreadable icon sets on [popUp]: the pop-up header itself falls back; custom content cards with scripts become islands. */
internal fun VitroView.iconSetPopUpRoute(popUp: BubblePopUp, scripts: IslandScripts): IconSetRoute {
    val names = NamedIcons.of(popUp, scripts)
    if (names.isEmpty()) return noIconRoute
    val urls = resourcesList.map { it.url }
    if (IconSets.unread(names, urls) == null) return noIconRoute
    viewCache.onIconWalk?.invoke()
    val headerIcons = NamedIcons.own(popUp.card)
    if (headerIcons.isNotEmpty()) {
        IconSets.unread(headerIcons, urls)?.let {
            return IconSetRoute(WebFallback.Decision(T("vitro.fallback.iconSet", "set" to it), popUp.card.type), emptyList())
        }
    }
    return iconSetCardsRoute(popUp.content.map { it to "pop-up" }, scripts, urls)
}

/** The same inherited theme and card-mod cascade on opening and on later auto-entities matches. */
internal class IconColorScope(private val theme: ResolvedTheme, private val vars: Map<String, String> = emptyMap()) {
    fun child(
        card: CardConfig,
        parent: CardConfig?,
        resolve: ((ResolvedTheme, String, Map<String, String>) -> ResolvedTheme)?,
    ): IconColorScope {
        val next = card.theme?.let { resolve?.invoke(theme, it, vars) } ?: theme
        var outer = if (next !== theme && vars.isNotEmpty()) vars - next.localRules.keys else vars
        val built = card.asRefused() ?: card
        if (cardModReaches(built, parent?.type == "custom:mod-card")) {
            val style = ThemeResolver.cardModStyleString(built.raw.optJSONObject("card_mod"))
            val mod = ThemeResolver.cardStyleForLayout(built.raw, next.styleVars(outer), next, style?.takeUnless { "{{" in it || "{%" in it })
            if (mod != null && mod.declarations.isNotEmpty()) outer = outer + mod.declarations
        }
        return if (theme === next && outer === vars) this else IconColorScope(next, outer)
    }

    fun decision(colors: Map<String, String>): WebFallback.Decision? {
        if (theme.themeDeclared.isEmpty() && vars.isEmpty()) return null
        return colors.entries.firstOrNull {
            HaStateColor.badgeThemeName(it.key) != null && HaStateColor.badgeColor(theme, it.key, vars) == null
        }?.let { WebFallback.Decision(T("vitro.fallback.iconColor"), it.value) }
    }
}

/**
 * Checks whether [inner] (an `auto-entities` generated inner card) matches a badge icon color whose effective value is
 * unsupported in [ctx]'s theme/card_mod scope (#4876), so the open view re-evaluates fallback via `matchedNeedFrontend`.
 */
internal fun matchedIconColorReason(inner: CardConfig, ctx: VitroCardContext): String? {
    fun hasColors(card: CardConfig): Boolean =
        card.ownIconColors().isNotEmpty() || CardRouter.producedCards(card, perEntity = false).any { hasColors(it.value) }
    if (!hasColors(inner)) return null
    val scripts = IslandScripts.of(ctx.resources)
    fun walk(card: CardConfig, scope: IconColorScope, parent: CardConfig?): String? {
        if (card.drawsNothing || card.inIsland(scripts)) return null
        val next = scope.child(card, parent, ctx.scope.build.cardTheme)
        next.decision(card.ownIconColors())?.let { return it.reason }
        for (child in CardRouter.producedCards(card, perEntity = false)) {
            walk(child.value, next, card)?.let { return it }
        }
        return null
    }
    return walk(inner, IconColorScope(ctx.theme, ctx.cardVars), null)
}
