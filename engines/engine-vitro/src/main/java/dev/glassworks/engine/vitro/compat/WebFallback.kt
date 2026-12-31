/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.cards.AutoEntitiesFilter
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.AutoEntitiesConfig
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.NATIVE_VIEW_TYPES
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.i18n.Catalog
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private val T = Catalog("vitro")

/**
 * What Vitro hands to Home Assistant's own frontend (the fallback page) instead of drawing it, so a panel never shows
 * an empty page, an empty card, a missing row or a card drawn differently from HA's.
 *
 * - **Strategies.** A dashboard, view or section saved as a `strategy:` holds no cards: HA's frontend generates them
 *   in JavaScript (its built-in strategies, or a custom one from a Lovelace resource), and no WebSocket command returns
 *   what it generates. Vitro can't know the cards, so the whole dashboard (or the view) goes to HA's page. The one
 *   exception, `original-states`, never gets here: [dev.glassworks.engine.vitro.data.GeneratedDashboards] generates it
 *   before the config is handed on.
 * - **View layouts Vitro doesn't draw**: a view `type` other than HA's masonry, panel, sidebar and sections and
 *   layout-card's four ([NATIVE_VIEW_TYPES]). Vitro never guesses another layout as masonry.
 * - **Built-in cards Vitro doesn't draw** (`map`, the energy graphs, ...). A web island runs a custom card's
 *   own script but has no HA frontend, so a built-in card there is an empty element that still costs a browser
 *   session. A view with one goes to HA's page, which draws every card in it. So does a `shortcut` card whose
 *   default label or icon is a panel's, a view's or an action's name, which only HA's frontend knows.
 * - **The strict compat rule** ([NativeOptions]): a built-in card Vitro draws claims its config only when it draws
 *   every option and value in it as HA does (an `entities` row of a domain whose control Vitro doesn't draw, a tile
 *   feature, an analog clock, ...). So does a custom card that holds built-in cards ([CardCompat.staysNative]),
 *   which the island can't draw, and the view's own config: its header, footer and sidebar, its sections and badges.
 *   Anything else sends the view to HA's page. A custom card the island can draw goes there instead ([CardCompat]).
 *
 * A custom card's island runs its own script, so it draws as in HA, with four exceptions that come here: a custom card
 * Vitro draws natively that wraps a built-in card Vitro doesn't draw (the reason walks every card a card builds,
 * [CardRouter.producedCards]), an unknown custom card whose config wraps a built-in HA card under `card:` or `cards:`
 * ([wrappedBuiltIn], since islands can't draw HA's built-in cards), one that follows HA's energy date picker
 * ([energyFollower], since an island has no energy collection), and one whose island found it drawing with elements
 * of HA's own frontend that an island page doesn't have ([IslandFrontend], the `learned` reasons of [viewReason]). But
 * for the cards that follow the picker without saying so ([VitroSupport.ENERGY_FOLLOWERS]), no card is named: the config
 * and the island find them themselves.
 *
 * - **Bubble Card pop-ups that open themselves** ([BubblePopUps.opensItself], a `trigger`): only Bubble's own script does
 *   that. Any other pop-up draws nothing until its link opens it, and what's in it is checked then
 *   ([dev.glassworks.engine.vitro.ui.PopUpHost]).
 *
 * - **auto-entities' matches** ([matchedReason], [matchedRowsReason]): auto-entities picks its rows (or cards) at run
 *   time, so its config can't say whether Vitro draws every one. Vitro draws it natively, and when what it matched
 *   includes a row the strict rule doesn't claim (a row of a domain whose control Vitro doesn't draw, say), the view
 *   goes to HA's page, as it would with that row in its config. It's checked again whenever the matches change.
 */
object WebFallback {
    enum class Rule(val code: String) {
        VIEW_CONFIG("view-config"), UNSUPPORTED_CARD("unsupported-card"), CARD_OPTIONS("card-options"), HA_IFRAME("ha-iframe"),
    }

    /** The card type that triggered the hand-off, if any, and the explanation shown in Labs. */
    data class Decision(
        val reason: String,
        val cardType: String? = null,
        val position: String? = null,
        val rule: Rule = if (cardType == null) Rule.VIEW_CONFIG else Rule.CARD_OPTIONS,
    )

    /** Why the whole [dashboard] goes to HA's page, or null when Vitro draws it. */
    fun dashboardReason(dashboard: DashboardConfig): String? =
        if (dashboard.strategy) "a strategy dashboard (HA's frontend generates its views)" else null

    /**
     * Why [view] goes to HA's page, or null when Vitro draws it. [learned]: what this session found about a card
     * ([IslandFrontend]): a reason for a card an island found drawing with HA's own elements, or null.
     */
    fun viewReason(view: ViewConfig, learned: ((CardConfig) -> String?)? = null): String? = viewDecision(view, learned)?.reason

    internal fun viewDecision(view: ViewConfig, learned: ((CardConfig) -> String?)? = null): Decision? {
        fun strategy(what: String) = Decision("a strategy $what (HA's frontend generates its cards)")
        if (view.strategy) return strategy("view")
        if (view.type !in NATIVE_VIEW_TYPES) return Decision("a `${view.type}` view (a layout Vitro doesn't draw)")
        if (view.allSections.any { it.strategy }) return strategy("section")
        NativeOptions.viewReasons(view.raw).firstOrNull()?.let { return Decision(it) }
        // Only the cards the view builds: a panel view's first card, a sections view's section cards.
        for (root in CardRouter.viewRoots(view)) {
            cardDecision(root.card, learned, true)?.let { return it.copy(position = CompatChecker.position(root)) }
        }
        // A `#…` link is Vitro's when a pop-up on the view answers it. Another card's own page may be what listens for any other.
        val hashes = BubblePopUps.hashes(view)
        CardRouter.viewRoots(view).firstOrNull { BubblePopUps.hasStrayLink(it.card.raw, hashes) }?.let {
            return Decision(T("vitro.handoff.pop_up_missing"), it.card.type, CompatChecker.position(it))
        }
        // Static `custom:mod-card` wrapper setting an unsupported face background on an analog clock.
        if (analogClockCards(view).any { (_, card, inherited) ->
                inherited.isNotEmpty() && hasUnsupportedAnalogFaceBackground(card, emptyMap(), inherited, deferUnresolvedVar = true)
            }) {
            return Decision(T("vitro.fallback.analogFaceBackground"), "clock")
        }
        return null
    }

    /**
     * Why [card], or a card it builds, needs HA's frontend, or null when Vitro or an island draws all of it.
     * [learned]: as for [viewReason].
     */
    fun cardReason(card: CardConfig, learned: ((CardConfig) -> String?)? = null): String? = cardDecision(card, learned, true)?.reason

    /** A built-in card Vitro has no renderer for. */
    internal fun unsupportedCard(type: String, position: String? = null) =
        Decision("the built-in `$type` card", type, position, Rule.UNSUPPORTED_CARD)

    /**
     * [cardReason]; [options]: false for a config Vitro made itself (entity-filter's and auto-entities' inner card),
     * whose keys aren't all the user's.
     */
    private fun ownDecision(card: CardConfig, learned: ((CardConfig) -> String?)?, options: Boolean): Decision? {
        val type = card.type
        // Drawn as HA draws it: its error card ([HaConfigErrors]).
        if (VitroSupport.isUnknownBuiltIn(type)) return null
        if (!type.startsWith("custom:") && type !in VitroSupport.CORE_CARD_TYPES) {
            return unsupportedCard(type)
        }
        learned?.invoke(card)?.let { return Decision(it, type) }
        if (type.startsWith("custom:") && type !in VitroSupport.HACS_CARD_TYPES) {
            wrappedBuiltIn(card.raw)?.let { return Decision("`$type`, a custom card Vitro doesn't have: a browser view can't draw the built-in `$it` card in it", type) }
        }
        energyFollower(card.raw)?.let { return Decision("a `$it` card that follows Home Assistant's energy date picker", it) }
        // cards/sub-buttons/create.js reserves space on the dashboard outside the card's own slot.
        if (type == BubblePopUps.TYPE && card.raw.opt("card_type") == "sub-buttons" && truthy(card.raw.opt("footer_mode"))) {
            val rule = NativeOptions.schema.getJSONObject("cards").getJSONObject(type).getJSONObject("cases")
                .getJSONObject("sub-buttons").getJSONObject("keys").getJSONObject("footer_mode")
            return Decision(rule.getString("why"), type)
        }
        if (type == "shortcut") shortcutReason(card)?.let { return Decision(it, type) }
        // An iframe of HA's own pages (a relative or root-relative `url`) needs HA's origin: HA sends
        // `X-Frame-Options: SAMEORIGIN`, so a frame in a loopback island page is refused. HA's frontend draws it.
        // hui-iframe-card.ts:54–57 (20261125.1) throws "URL required" for every falsy URL.
        // All three skip the origin check. NativeOptions below skips missing and null values, so Vitro
        // draws their errors. The iframe URL pattern rejects an explicit "", so HA draws that error.
        if (type == "iframe" && sameOriginIframe(card.raw.truthyText("url"))) {
            return Decision(HA_IFRAME, type, rule = Rule.HA_IFRAME)
        }
        // The island can't draw this card (it's built in, or holds built-in cards): what its native card doesn't draw
        // as HA does goes to HA's frontend.
        if (options && card.nativeOnly) {
            card.unsupportedOptions.firstOrNull()?.let { return Decision(it, type) }
            // A mod-card exists to style its wrapped card: when it holds a built-in card, an island can't draw it
            // and keeping it native would drop the wrapper's unsupported card_mod (shadow paths, pseudo-elements,
            // at-rules, border-image, keyframes, etc.), so the view goes to HA's frontend.
            if (type == "custom:mod-card") CardCompat.cardModReasons(card).firstOrNull()?.let { return Decision(it, type) }
        }
        if (type == "picture-elements") buttonElementReason(card.raw, card.hasButtonCardTemplatesUrl)?.let { return Decision(it, type) }
        if (type == "markdown") CardCompat.markdownReasons(card.raw.optString("content", "")).firstOrNull()?.let { return Decision(it, type) }
        if (type == "clock" && card.raw.text("clock_style") == "analog" &&
            hasUnsupportedAnalogFaceBackground(card, deferUnresolvedVar = true)) {
            return Decision(T("vitro.fallback.analogFaceBackground"), type)
        }
        if (type == "entity-filter" && EntityFilterConfig.hasUnsafeRegex(card.raw)) return Decision(T("vitro.fallback.nestedRegex"), type)
        if (type == AUTO_ENTITIES && AutoEntitiesConfig.hasUnsafeRegex(card.raw)) return Decision(T("vitro.fallback.autoEntitiesNestedRegex"), type)
        if (type == AUTO_ENTITIES && AutoEntitiesConfig.hasDynamicOptions(card.raw)) return Decision(T("vitro.fallback.autoEntitiesDynamicOptions"), type)
        return null
    }

    /**
     * Why a `custom:button-card` in a picture-elements card's elements ([raw]) isn't Vitro's to draw, or null. No island takes it:
     * a page is opaque, so it would cover the picture.
     */
    private fun buttonElementReason(raw: JSONObject, hasTemplateUrls: Boolean): String? {
        val elements = raw.optJSONArray("elements") ?: return null
        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val why = when (el.text("type")) {
                "conditional" -> buttonElementReason(el, hasTemplateUrls)
                "custom:button-card" -> LovelaceParser.parseCard(el, hasTemplateUrls = hasTemplateUrls).compat.takeIf { it.route == CardRoute.ISLAND }
                    ?.let { "a `custom:button-card` on a picture-elements card that Vitro doesn't draw itself: ${it.reasons.first()}" }
                else -> null
            }
            if (why != null) return why
        }
        return null
    }

    private fun cardDecision(card: CardConfig, learned: ((CardConfig) -> String?)?, options: Boolean): Decision? {
        val type = card.type
        // Closed, it draws nothing, and what's in it is checked as it opens. One that opens itself (`trigger`) needs Bubble's
        // own script to do so.
        if (card.drawsNothing) return if (BubblePopUps.opensItself(card)) Decision(T("vitro.handoff.pop_up_trigger"), BubblePopUps.TYPE) else null
        ownDecision(card, learned, options)?.let { return it }
        // Only a generated field needs special handling. Check a fixed inner list like any other card.
        val written = if (type == AUTO_ENTITIES) AutoEntitiesConfig.generatedParam(card.raw) else null
        val inner = if (written != null) CardRouter.builtChildren(card).size else -1
        for (child in CardRouter.producedCards(card)) {
            if (written != null && child.index == inner) {
                val own = JSONObject(child.value.raw.toString()).apply {
                    remove(written)
                    if (written != "cards") card.raw.optJSONArray("entities")?.let { put(written, JSONArray(it.toString())) }
                }
                if (child.value.nativeOnly) NativeOptions.cardReasons(child.value.type, own).firstOrNull()?.let {
                    return Decision(it, child.value.type)
                }
                cardDecision(child.value, learned, false)?.let { return it }
            } else {
                cardDecision(child.value, learned, true)?.let { return it }
            }
        }
        return null
    }

    /**
     * What the checkers say about a native `custom:auto-entities` card: they can't know which rows it matches, so the
     * view is native only if those are ([matchedRowsReason]). The site checker and the audit script say the same.
     */
    const val MATCHED_ROWS_NOTE =
        "auto-entities picks its rows at run time: the view is native if the rows it matches are, and a row Vitro " +
            "doesn't draw natively opens the view in Home Assistant's frontend"

    /**
     * Why [inner], the card auto-entities built from what it matched ([AutoEntitiesFilter.innerCard]), needs HA's
     * frontend, or null when Vitro (or an island) draws all of it. The whole card is the user's now, the rows Vitro
     * wrote in its `card_param` field included, so every option of it is checked, the matches' own `options` too.
     */
    fun matchedReason(inner: CardConfig): String? =
        cardReason(inner)?.let { "a row `custom:auto-entities` matched: $it" }

    /**
     * [matchedReason] for every `custom:auto-entities` card Vitro draws natively in [view], over [states] now (an
     * island runs the real card, which draws its own matches), nested ones (one used as another's `card:`) included. Null when [view] has none, or each one's matches are
     * drawn natively. Read whenever the view is shown, so a view whose matches changed is decided again.
     */
    fun matchedRowsReason(
        view: ViewConfig,
        scripts: IslandScripts,
        states: Collection<EntityState>,
        lookup: (String) -> EntityState?,
    ): String? = matchedRowsDecision(view, scripts, states, lookup, null)?.reason

    /** Reuse the actual matches for theme checks. A view without suspect colors needs no path or second evaluation. */
    internal fun matchedRowsDecision(
        view: ViewConfig,
        scripts: IslandScripts,
        states: Collection<EntityState>,
        lookup: (String) -> EntityState?,
        inspect: ((List<CardConfig>) -> Decision?)?,
    ): Decision? {
        if (!view.hasAutoEntities) return null
        val path = if (inspect == null) null else ArrayList<CardConfig>()
        fun walk(card: CardConfig, generated: Boolean, visible: Boolean): Decision? {
            if (card.inIsland(scripts)) return null
            path?.add(card)
            val shown = visible && path != null && !card.drawsNothing
            if (card.type == AUTO_ENTITIES) {
                val matches = AutoEntitiesFilter.evaluate(card.raw, states, lookup)
                val inner = AutoEntitiesFilter.innerCard(card.raw, matches)
                matchedReason(inner)?.let { return Decision(it, AUTO_ENTITIES) }
                val displays = shown && (card.raw.optBoolean("show_empty", true) || matches.any { !it.isHiddenRow() })
                walk(inner, true, displays)?.let { return it }
            } else {
                if (generated && shown && path != null) inspect?.invoke(path)?.let { return it }
                for (child in CardRouter.producedCards(card, perEntity = false)) walk(child.value, generated, shown)?.let { return it }
            }
            if (path != null) path.removeAt(path.lastIndex)
            return null
        }
        for (root in CardRouter.viewRoots(view)) walk(root.card, false, true)?.let { return it }
        return null
    }

    internal const val AUTO_ENTITIES = "custom:auto-entities"

    /**
     * True when `--ha-clock-card-analog-face-background` is an image or unsupported gradient (`url()`, `image-set()`,
     * `conic-gradient()`, `repeating-*`, or a layered/gradient background [CssBackground.parse] cannot draw completely).
     * Solid colors and fully supported `linear-gradient()` / `radial-gradient()` values are drawn natively by
     * [dev.glassworks.engine.vitro.ui.CssBackgroundDrawable].
     */
    internal fun isUnsupportedAnalogFaceBackground(value: String?): Boolean {
        val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val v = raw.lowercase(Locale.ROOT)
        if ("url(" in v || "image-set(" in v || "conic-gradient" in v || "repeating-" in v) return true
        return "gradient(" in v && CssBackground.parse(raw, strict = true) == null
    }

    private val FACE_BG_DECL = Regex("""--ha-clock-card-analog-face-background\s*:\s*([^;{}]+)""", RegexOption.IGNORE_CASE)

    private fun hasUnresolvedVar(raw: String, vars: Map<String, String>): Boolean =
        CssVarCalls.anyName(raw) { it !in vars }

    /**
     * Analog `clock` cards in [view] with their inherited theme name and inherited static `custom:mod-card` CSS
     * blocks, for theme- and wrapper-dependent face-background checks.
     */
    internal fun analogClockCards(view: ViewConfig): List<Triple<String?, CardConfig, List<String>>> {
        val out = ArrayList<Triple<String?, CardConfig, List<String>>>()
        fun walk(card: CardConfig, inheritedTheme: String?, inheritedCss: List<String>) {
            val t = card.theme ?: inheritedTheme
            val nextCss = if (card.type == "custom:mod-card") {
                val css = ThemeResolver.cardStyle(card.raw, emptyMap())?.takeIf { "{{" !in it && "{%" !in it }
                if (css != null) inheritedCss + css else inheritedCss
            } else {
                inheritedCss
            }
            if (card.type == "clock" && card.raw.text("clock_style") == "analog") out += Triple(t, card, nextCss)
            CardRouter.producedCards(card, perEntity = false).forEach { walk(it.value, t, nextCss) }
        }
        CardRouter.viewRoots(view).forEach { walk(it.card, null, emptyList()) }
        return out
    }

    internal fun hasUnsupportedAnalogFaceBackground(
        card: CardConfig,
        themeVars: Map<String, String> = emptyMap(),
        inheritedCss: List<String> = emptyList(),
        deferUnresolvedVar: Boolean = false,
    ): Boolean {
        var vars = themeVars
        var rawFaceDecl: String? = null
        for (css in inheritedCss) {
            FACE_BG_DECL.findAll(css).lastOrNull()?.let { rawFaceDecl = it.groupValues[1].trim() }
            val modVars = ThemeResolver.parseCardMod(css, vars).customProperties
            if (modVars.isNotEmpty()) vars = vars + modVars
        }
        val css = ThemeResolver.cardStyle(card.raw, vars)?.takeIf { "{{" !in it && "{%" !in it }
        if (css != null) {
            FACE_BG_DECL.findAll(css).lastOrNull()?.let { rawFaceDecl = it.groupValues[1].trim() }
            val modVars = ThemeResolver.parseCardMod(css, vars).customProperties
            if (modVars.isNotEmpty()) vars = vars + modVars
        }
        val resolvedBg = vars["ha-clock-card-analog-face-background"] ?: return false
        if (deferUnresolvedVar && rawFaceDecl?.let { hasUnresolvedVar(it, vars) } == true) return false
        return isUnsupportedAnalogFaceBackground(ThemeResolver.resolveValue(resolvedBg, vars, 0))
    }

    private const val MAX_WRAP_DEPTH = 32

    /**
     * The first built-in HA card type nested under any `card:` or `cards:` key inside a custom card Vitro doesn't draw
     * natively, recursively (including inside nested lists/maps such as `tabs: [{ card: ... }]`), or null when every
     * nested card is `custom:`. Islands can't draw Home Assistant's built-in cards, so an unknown custom wrapper around
     * one goes straight to HA's frontend up front instead of starting an island that will fail. Non-card objects with a
     * `type` key (such as `series: [{ type: "column" }]`) are not treated as cards unless under `card:` / `cards:`.
     */
    internal fun wrappedBuiltIn(raw: JSONObject, depth: Int = 0): String? {
        if (depth > MAX_WRAP_DEPTH) return null
        fun inspectCard(child: JSONObject): String? {
            val childType = (child.opt("type") as? String)?.trim().orEmpty()
            if (childType.isNotEmpty() && !childType.startsWith("custom:")) return childType
            return wrappedBuiltIn(child, depth + 1)
        }
        fun walk(value: Any?, d: Int): String? {
            if (d > MAX_WRAP_DEPTH) return null
            return when (value) {
                is JSONObject -> wrappedBuiltIn(value, d)
                is JSONArray -> {
                    for (i in 0 until value.length()) walk(value.opt(i), d + 1)?.let { return it }
                    null
                }
                else -> null
            }
        }
        raw.optJSONObject("card")?.let { inspectCard(it)?.let { return it } }
        raw.optJSONArray("cards")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { inspectCard(it)?.let { return it } }
        }
        for (k in raw.keys()) {
            if (k == "card" || k == "cards") continue
            walk(raw.opt(k), depth + 1)?.let { return it }
        }
        return null
    }

    /**
     * The first custom card in [raw], itself or anywhere inside it (a stack's, a condition's, an `entities` row, a
     * button-card field), that takes its period from Home Assistant's energy collection, or null. An island's
     * `hass.connection` has none, so the card would wait for a date picker that's right there: HA's frontend draws the
     * view, with its own picker. It asks for it (`energy_date_selection`, or the `collection_key` it's kept under), or it's
     * one of [VitroSupport.ENERGY_FOLLOWERS]. The cards Vitro draws read neither.
     */
    internal fun energyFollower(raw: JSONObject, depth: Int = 0): String? {
        if (depth > MAX_WRAP_DEPTH) return null
        val type = (raw.opt("type") as? String)?.trim().orEmpty()
        if (type.startsWith("custom:") && type !in VitroSupport.HACS_CARD_TYPES) {
            val off = VitroSupport.ENERGY_FOLLOWERS[type]
            if (truthy(raw.opt("energy_date_selection")) || truthy(raw.opt("collection_key")) || off != null && raw.opt(off) != false) return type
        }
        fun walk(value: Any?, d: Int): String? = when (value) {
            is JSONObject -> energyFollower(value, d)
            is JSONArray -> if (d > MAX_WRAP_DEPTH) null else (0 until value.length()).firstNotNullOfOrNull { walk(value.opt(it), d + 1) }
            else -> null
        }
        return raw.keys().asSequence().firstNotNullOfOrNull { walk(raw.opt(it), depth + 1) }
    }

    private const val HA_IFRAME = "an `iframe` card of a Home Assistant page"

    /**
     * Why [view] goes to HA's page for an `iframe` card (in it, or in a card it builds) whose absolute `url` is on Home
     * Assistant's own origin [haBase]: HA's `X-Frame-Options: SAMEORIGIN` refuses it in a loopback island page, as it
     * does a relative one ([cardReason]). Null when there is none, or [haBase] isn't known. Apart from [viewReason]:
     * that one is the view's own, kept with its config, and it can't know the server.
     */
    fun haIframeReason(view: ViewConfig, haBase: String?): String? = haIframeRoot(view, haBase)?.let { HA_IFRAME }

    internal fun haIframeDecision(view: ViewConfig, haBase: String?): Decision? =
        haIframeRoot(view, haBase)?.let { Decision(HA_IFRAME, "iframe", CompatChecker.position(it), Rule.HA_IFRAME) }

    private fun haIframeRoot(view: ViewConfig, haBase: String?): CardRouter.ViewRoot? {
        if (haBase.isNullOrEmpty()) return null
        fun holds(card: CardConfig): Boolean =
            (card.type == "iframe" && sameOriginIframe(card.raw.truthyText("url"), haBase)) ||
                CardRouter.producedCards(card).any { holds(it.value) }
        return CardRouter.viewRoots(view).firstOrNull { holds(it.card) }
    }

    private val ABSOLUTE = Regex("""^[A-Za-z][A-Za-z0-9+.\-]*://""")

    /**
     * An iframe `url` HA resolves on its own origin: a relative or root-relative one, and, with [haBase] (HA's origin),
     * an absolute one on that origin. A scheme-relative one (`//host/...`) takes HA's scheme; without [haBase] it
     * counts as HA's, and an absolute one never does.
     */
    internal fun sameOriginIframe(url: String?, haBase: String? = null): Boolean {
        // A missing URL draws HA's configuration error. There is no page to frame.
        val u = url?.trim() ?: return false
        if (u.startsWith("//")) return haBase == null || VitroCardContext.sameOrigin(haBase.substringBefore("//") + u, haBase)
        if (!ABSOLUTE.containsMatchIn(u)) return true
        return haBase != null && VitroCardContext.sameOrigin(u, haBase)
    }

    /**
     * Why a `shortcut` card needs HA's frontend: with no `label` (or no `icon`), HA shows its action's own one, which
     * for a dashboard, view or panel path is that page's title and icon, and for an action the service's translated
     * name and icon. Vitro draws the defaults it knows the same way: none, `url`, `assist`, and area, device and
     * settings paths.
     */
    private fun shortcutReason(card: CardConfig): String? {
        val raw = card.raw
        val tap = raw.actionOf("tap_action")
        val action = tap?.optString("action", "none") ?: "none"
        val needsLabel = raw.truthyText("label") == null
        val needsIcon = raw.truthyText("icon") == null
        if (!needsLabel && !needsIcon) return null
        return when (action) {
            "perform-action", "call-service" -> "a `shortcut` card that shows its action's name or icon"
            "navigate" -> if (ShortcutDefaults.navigation(tap?.optString("navigation_path", "").orEmpty()) == null) {
                "a `shortcut` card that shows the page it opens by its title or icon"
            } else {
                null
            }
            else -> null
        }
    }
}

/**
 * The label and icon HA's `shortcut` card shows when its config has none (`getShortcutCardDefaults`), for the
 * actions whose defaults Vitro knows without HA's frontend. A navigation path to a dashboard, a view or a panel is
 * named by that page, which [navigation] doesn't know (null): such a card goes to HA's frontend ([WebFallback]).
 */
object ShortcutDefaults {
    /**
     * A default: [label] is literal (`"text"`), an HA frontend translation key (`"key"`, falling back to [fallback]
     * when untranslated — only `/config/<subPath>` sets a non-empty fallback, matching `compute-navigation-path-info.ts`),
     * or the id of an area or device (`"area"` or `"device"`) to look up.
     */
    data class Default(val label: String, val icon: String, val kind: String = "text", val fallback: String = "")

    /** `none` and any action without a default of its own: no label, the link icon. */
    val NONE = Default("", "mdi:link")

    private val CONFIG_ROUTES = mapOf(
        "automation" to ("ui.components.navigation-picker.route.automations" to "mdi:robot"),
        "scene" to ("ui.components.navigation-picker.route.scenes" to "mdi:palette"),
        "script" to ("ui.components.navigation-picker.route.scripts" to "mdi:script-text"),
        "tools" to ("ui.components.navigation-picker.route.tools" to "mdi:hammer"),
        "integrations" to ("ui.components.navigation-picker.route.integrations" to "mdi:puzzle"),
        "devices" to ("ui.components.navigation-picker.route.devices" to "mdi:devices"),
        "entities" to ("ui.components.navigation-picker.route.entities" to "mdi:shape"),
    )

    /** The default for [tap] (the card's `tap_action`), or null when only HA's frontend knows it. */
    fun of(tap: org.json.JSONObject?): Default? = when (tap?.optString("action", "none") ?: "none") {
        "navigate" -> navigation(tap?.optString("navigation_path", "").orEmpty())
        "assist" -> Default("ui.panel.lovelace.editor.action-editor.actions.assist", "mdi:microphone", kind = "key")
        "url" -> Default(tap?.optString("url_path", "").orEmpty(), "mdi:open-in-new")
        "perform-action", "call-service" -> null
        else -> NONE
    }

    /**
     * `computeNavigationPathInfo` for the paths it resolves without panels or a dashboard's config: an area
     * (`/config/areas/area/<id>`, `/<dashboard>/areas-<id>`), a device (`/config/devices/device/<id>`) and the
     * settings pages it names. An empty path is HA's default (no label, the link icon).
     */
    fun navigation(path: String): Default? {
        if (path.isEmpty()) return NONE
        val segments = path.removePrefix("/").split('/', '?')
        val panel = segments.getOrNull(0).orEmpty()
        val sub = segments.getOrNull(1)
        if (panel == "config" && sub == "areas" && segments.getOrNull(2) == "area" && !segments.getOrNull(3).isNullOrEmpty()) {
            return Default(segments[3], "mdi:texture-box", kind = "area")
        }
        if (panel == "config" && sub == "devices" && segments.getOrNull(2) == "device" && !segments.getOrNull(3).isNullOrEmpty()) {
            return Default(segments[3], "mdi:devices", kind = "device")
        }
        if (panel == "config" && sub != null) CONFIG_ROUTES[sub]?.let { (key, icon) -> return Default(key, icon, kind = "key", fallback = sub) }
        if (sub != null && sub.startsWith("areas-")) return Default(sub.removePrefix("areas-"), "mdi:texture-box", kind = "area")
        return null
    }
}
