/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Cards made as their page opens, never ahead ([readyAhead]). Every other card Vitro draws itself asks Home Assistant
 * for nothing while its page is hidden, and is right on its first frame however long it waited: PreparedCardsTest holds
 * each type to that, and a new type has to pass it or be named here.
 */
private val madeOnOpening = setOf(
    // They pick their cards or rows from states that may not be known yet, or belong to another page.
    "custom:auto-entities", "entity-filter", "iframe",
    // A web card without the home's place, or with colors from the theme or a card around it: known only as it's built.
    "custom:horizon-card",
)

/** What one step may build. A tap that comes meanwhile waits for it, so it's about one long list. */
internal const val MOST_AT_ONCE = 8
private const val ROWS_PER_CARD = 3

/** The cards a step builds with this one, a list counted by its rows; over [MOST_AT_ONCE] when one can't be built ahead. */
private fun CardConfig.stepSize(): Int {
    if (type in madeOnOpening || CardSpecs[type] == null) return MOST_AT_ONCE + 1
    if (type != "entities" && childCards.isNotEmpty()) return childCards.sumOf(CardConfig::stepSize)
    if (BuildScheduler.isHeavyCard(this) || namesCamera(raw) || childCards.any { !it.readyAhead() }) return MOST_AT_ONCE + 1
    val rows = raw.optJSONArray("entities")?.length() ?: 0
    return ((rows + ROWS_PER_CARD - 1) / ROWS_PER_CARD).coerceAtLeast(1)
}

/** Whether something in [value] is a camera: its picture is made for the moment it's seen. */
private fun namesCamera(value: Any?): Boolean = when (value) {
    is String -> value.startsWith("camera.")
    is JSONObject -> value.keys().asSequence().any { namesCamera(value.opt(it)) }
    is JSONArray -> (0 until value.length()).any { namesCamera(value.opt(it)) }
    else -> false
}

/** Whether idle time builds this card before its page opens. */
internal fun CardConfig.readyAhead(): Boolean {
    if (stepSize() <= MOST_AT_ONCE) return true
    if (!splittableContainer() || type == "entities" && namesCamera(raw)) return false
    return childCards.all(CardConfig::readyAhead)
}

internal fun CardConfig.needsParts(): Boolean =
    splittableContainer() && (stepSize() > MOST_AT_ONCE || (type == "entities" && (raw.optJSONArray("entities")?.length() ?: 0) >= 4))

// A wrapper that finishes by inspecting or restyling its children must still fit in one step.
internal fun CardConfig.splittableContainer(): Boolean = when (type) {
    "vertical-stack", "horizontal-stack", "grid", "conditional", "entities" -> true
    else -> false
}

private fun cardSet(): MutableSet<CardConfig> = Collections.newSetFromMap(IdentityHashMap())

/**
 * The cards of [view] that are web cards or hold one, now that [icons] and the theme say which are. They open a browser
 * page as they're made, so they wait for their page to open, however simple their type is. [asked]: the ones that turned
 * out to be web cards as they were built.
 */
internal fun VitroView.webCards(view: ViewConfig, icons: IconSetRoute, asked: Set<Any>): Set<CardConfig> {
    val verdict = islands.scriptVerdict(view, resourcesList)
    val routed = cardSet()
    icons.islands.mapTo(routed) { it.card }
    bubbleWebCards(view, verdict.bubbles).mapTo(routed) { it.root }
    if (verdict.islands == 0 && routed.isEmpty() && asked.isEmpty()) return emptySet()
    val scripts = IslandScripts.of(resourcesList)
    fun holds(card: CardConfig): Boolean = !card.drawsNothing && (
        card in routed || card in asked || CardRouter.tier(card, scripts) == CardTier.WEB_ISLAND || IslandBudget.hasIframePage(card) ||
            CardRouter.producedCards(card, perEntity = false).any { holds(it.value) }
        )
    return CardRouter.viewRoots(view).map { it.card }.filterTo(cardSet(), ::holds)
}

/**
 * The cards of this page idle time builds, none of the [web] ones. A section with conditions waits as a whole, as it may not show at all, but
 * for one that goes by the page's columns: the page is prepared again when those change.
 */
internal fun VitroView.cardsAhead(view: ViewConfig, web: Set<CardConfig> = emptySet()): Set<CardConfig> {
    // A panel renders only its first card, even when it warns about extra cards.
    if (view.type == "panel") return cardsAhead(view.cards.take(1), web)
    if (!view.isSectionsLayout) return cardsAhead(view.cards, web)
    val columns by lazy {
        cardContext(resolveViewTheme(view), view.index, view.type)?.also { it.scope.viewColumns = sectionsMaxColumns(view, it, sectionsWidthDp()) }
    }
    fun shows(conditions: List<VisibilityCondition>) =
        conditions.isEmpty() || conditions.all { it.dependsOnColumnsAlone() } && columns?.holds(conditions) == true
    return cardsAhead(view.sections.filter { shows(it.visibility) }.flatMap { it.cards }, web)
}

internal fun cardsAhead(cards: List<CardConfig>, web: Set<CardConfig> = emptySet()): Set<CardConfig> =
    cards.filterTo(cardSet()) { it !in web && it.readyAhead() }

internal fun VitroView.canPrepare(view: ViewConfig, web: Set<CardConfig> = emptySet()): Boolean {
    if (view.type != "masonry" && view.type != "sections" && view.type != "panel") return false
    if (view.layoutCardType != null || view.strategy || view.sidebar != null) return false
    if (view.sections.any { it.strategy }) return false
    val context by lazy { cardContext(resolveViewTheme(view), view.index, view.type) }
    fun pinned(card: CardConfig): Boolean {
        if (!cardModStyles(card)) return false
        return layoutStyle(card, context ?: return true).positionFixed
    }
    // Built with the page's frame, before its first step.
    val frame = view.badges + listOfNotNull(view.header.card, view.footer.card)
    if (!frame.all { it !in web && it.stepSize() <= MOST_AT_ONCE && !pinned(it) }) return false
    fun allowed(card: CardConfig): Boolean =
        !mayHideItself(card) && !pinned(card) && card.childCards.all(::allowed)

    return CardRouter.viewRoots(view).all { allowed(it.card) } && cardsAhead(view, web).isNotEmpty()
}

/** Only the cards built while idle should wait for states or wake the planner. */
internal fun VitroView.idleInputs(view: ViewConfig, web: Set<CardConfig>): ViewConfig {
    val ahead = cardsAhead(view, web)
    if (!view.isSectionsLayout) return if (ahead.size == view.cards.size) view else view.copy(cards = view.cards.filter(ahead::contains))
    if (ahead.size == view.sections.sumOf { it.cards.size }) return view
    return view.copy(sections = view.sections.map { section -> section.copy(cards = section.cards.filter(ahead::contains)) })
}

/** Controls are chosen when a card is built. Rebuild on first open if that choice could have changed. */
internal class PreparedViewInputs(val admin: Boolean, val tag: ViewBuildTag, val web: Set<CardConfig>) {
    /** A card asked for a browser page, against its route: this tree has a hole where the page would be. */
    var pageRefused = false
        private set

    init {
        tag.onPageRefused = { pageRefused = true }
    }

    /** Null when idle time builds every card. */
    var partial: PreparedPartial? = null

    /** Whether the cards would still go where they are if the page were built now. Null when that can't change. */
    var stillFits: (() -> Boolean)? = null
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
        !changed && !pageRefused && admin == isAdmin && controls.all { (id, before) -> before == capabilities(store, id) }

    private fun capabilities(store: EntityStore, id: String): Pair<Any?, Any?>? {
        val state = store[id] ?: return null
        return state.attributes["supported_features"] to state.attributes["supported_color_modes"]
    }
}

internal fun VitroView.isAdminForBuild(): Boolean = session?.haUser?.invoke()?.optBoolean("is_admin") == true
