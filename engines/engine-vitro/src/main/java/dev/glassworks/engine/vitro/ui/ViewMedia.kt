/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.cards.layoutCardShows
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.SectionConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssMedia
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import org.json.JSONArray
import org.json.JSONObject

/**
 * The `@media` queries in a view's card_mod sheets, answered for the page's size as the view is built (#4016). The view's
 * native cards are built from sheets with the answers in them ([CssMedia]), so nothing asks again as states change. The
 * page of a web card answers its own.
 */
internal class ViewMedia(private val viewport: HostViewport) {
    private val queries = LinkedHashSet<String>()

    /** Whether each query met so far holds now: with another answer, the view is built again. */
    fun answers(): List<Boolean> = queries.map(::holds)

    // One Vitro can't read isn't known to hold: its rules stay out.
    private fun holds(query: String) = viewport.mediaEnv().holds(query)

    /** [view] as the page's size has it now; [view] itself when no sheet in it asks. */
    fun of(view: ViewConfig): ViewConfig {
        if (!view.asksMedia) return view
        return view.copy(
            cards = view.cards.map(::card),
            badges = view.badges.map(::card),
            sections = view.sections.map(::section),
            sidebar = view.sidebar?.let { it.copy(sections = it.sections.map(::section)) },
            header = view.header.copy(card = view.header.card?.let(::card)),
            footer = view.footer.copy(card = view.footer.card?.let(::card)),
        )
    }

    private fun section(s: SectionConfig): SectionConfig = s.copy(cards = s.cards.map(::card))

    /** [c] with its sheets answered, and those of the cards in it, also of the ones it builds later from its config. */
    private fun card(c: CardConfig): CardConfig {
        if (!CssMedia.asks(c.raw) || c.inIsland()) return c
        return c.copy(raw = answered(c.raw, null) as JSONObject, childCards = c.childCards.map(::card))
    }

    /** [value], the one of [key]: `card_mod`'s `style` is one sheet, or sheets by where they go, at any depth. */
    private fun answered(value: Any?, key: String?): Any? = when {
        !CssMedia.asks(value) || value is JSONObject && isWebCard(value) -> value
        value is JSONObject -> JSONObject().also { o ->
            for (k in value.keys()) o.put(k, answered(value.get(k), if (key == SHEET || key == "card_mod" && k == "style") SHEET else k))
        }
        value is JSONArray -> JSONArray().also { a -> for (i in 0 until value.length()) a.put(answered(value.get(i), null)) }
        value is String && key == SHEET -> CssMedia.resolve(value) { queries += it; holds(it) }
        else -> value
    }

    /** A web card that a container makes from its config (auto-entities' `options`): its page answers its own, and is found again by the config it has. */
    private fun isWebCard(config: JSONObject): Boolean =
        config.text("type")?.startsWith("custom:") == true && LovelaceParser.parseCard(config).inIsland()

    private companion object {
        const val SHEET = "card_mod.style"
    }
}

/**
 * Builds [view] for the page's size, and again once that size gives another answer to an `@media` in it or to whether one
 * of a layout-card view's pinned cards shows (#3883): the overlay a pinned card goes to is filled as the view is built.
 */
internal fun VitroView.buildViewForSize(view: ViewConfig, ctx: VitroCardContext): android.view.View {
    val media = ViewMedia(viewport)
    val now = media.of(view)
    val pinned = if (now.layoutCardType == null) emptyList() else now.cards.filter {
        it.raw.optJSONObject("view_layout")?.opt("show") is JSONObject && layoutStyle(it, ctx).positionFixed
    }
    val builtThemes = themes()
    val themeQueries = LinkedHashMap<String, Boolean?>(builtThemes.queriesOf(ctx.theme))
    var watchLateTheme: (() -> Unit)? = null
    // Wrap in place so PreparedViewInputs and UnfinishedBuild keep the same ViewBuildTag identity (parts, onPageRefused).
    ctx.scope.build.cardTheme?.let { base ->
        ctx.scope.build.cardTheme = { parent, name, vars ->
            base(parent, name, vars).also { resolved ->
                val added = builtThemes.queriesOf(resolved)
                if (added.isNotEmpty()) {
                    val wasEmpty = themeQueries.isEmpty()
                    for ((q, v) in added) if (q !in themeQueries) themeQueries[q] = v
                    if (wasEmpty) watchLateTheme?.invoke()
                }
            }
        }
    }
    val built = buildViewTree(now, ctx)
    val viewIndex = scheduler.buildingIndex
    fun answer(): Any {
        val env = viewport.mediaEnv()
        val themeChanged = themeQueries.any { (q, was) -> env.matches(q) != was }
        return Triple(media.answers(), pinned.map { layoutCardShows(ctx, it) }, themeChanged)
    }
    var watching = false
    fun watch() {
        if (watching) return
        watching = true
        rebuildWhenOther(built, viewIndex, ::answer)
    }
    watchLateTheme = ::watch
    if (media.answers().isNotEmpty() || pinned.isNotEmpty() || themeQueries.isNotEmpty()) watch()
    return built
}
