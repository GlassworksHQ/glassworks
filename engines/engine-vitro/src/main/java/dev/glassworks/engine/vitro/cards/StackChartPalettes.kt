/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.EnergySeries
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.HaRootVars
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.styleVars
import java.util.Locale

/**
 * Immutable snapshot of resolved Energy series colors captured on the UI thread for off-main-thread
 * scene building (Power chart on [GraphWork]) and pointer overlays (#5443).
 */
internal data class EnergyColorSnapshot(
    val theme: ResolvedTheme,
    val resolved: Map<EnergyColor, Int>,
    val primaryText: Int,
) {
    fun colorOf(ec: EnergyColor): Int = resolved[ec] ?: ec.of(theme)
}

/**
 * Resolves Energy card series colors against the card's outer host scope (`getComputedStyle(this)` in HA's
 * Energy cards: stack/view variables plus the card's own `:host` rules, never inner `ha-card` rules).
 *
 * Caches both the parsed `:host` declarations and resolved colors until [CardSurface.activeCardCss] or the
 * host's [LiveColors] layer changes, so chart drags never re-parse `:host` CSS and plain cards without
 * card_mod do zero extra map allocations or lookups (#5443).
 */
internal class EnergyHostPalette(
    private val surface: CardSurface,
    private val host: VitroCardContext,
    private val card: VitroCardContext = host,
) {
    private var initialized = false
    private var cachedCss: String? = null
    private var cachedLive: CssVariables? = null
    private var cachedScope: CssVariables? = null
    private val colors = HashMap<EnergyColor, Int>()
    private var cachedPrimaryText: Int? = null
    private var cachedSecondaryText: Int? = null

    /** How many times `:host` CSS was parsed (tests: stays 1 across drags while style is unchanged). */
    internal var hostParseCount = 0
        private set

    /** How many times a series color was resolved past the cache (tests). */
    internal var colorLookups = 0
        private set

    val isLive: Boolean get() = host.scope.colors != null || card.scope.colors != null || surface.activeCardCss != null

    /** Re-checks host inputs; returns true when the host scope changed since the last sync. */
    fun sync(): Boolean {
        val css = surface.activeCardCss?.takeIf { ":host" in it }
        val live = host.scope.colors?.current()
        if (initialized && css === cachedCss && live === cachedLive) return false
        initialized = true
        cachedCss = css
        cachedLive = live
        colors.clear()
        cachedPrimaryText = null
        cachedSecondaryText = null
        val base: CssVariables? = live ?: host.cardVars.takeIf { it.isNotEmpty() }?.let {
            CssVariables(host.theme.elementInputs, CssVariables.cascade(host.theme.elementInputs, it))
        }
        cachedScope = if (css == null) base else {
            hostParseCount++
            val vars = live ?: host.styleVars()
            val hostDecls = ThemeResolver.parseCardMod(ThemeResolver.withoutHaCard(css), vars, host.theme).declarations
            if (hostDecls.isEmpty()) base
            else {
                val parent = base ?: host.theme.elementInputs
                CssVariables(parent, CssVariables.cascade(parent, hostDecls))
            }
        }
        return true
    }

    fun primaryText(): Int {
        sync()
        cachedPrimaryText?.let { return it }
        val scope = cachedScope
        val value = if (scope == null) host.primaryInk
            else resolveScopedColor(host.theme, scope, "primary-text-color", css = true) ?: host.primaryInk
        cachedPrimaryText = value
        return value
    }

    fun secondaryText(): Int {
        sync()
        cachedSecondaryText?.let { return it }
        val scope = cachedScope
        val value = if (scope == null) host.secondaryInk
            else resolveScopedColor(host.theme, scope, "secondary-text-color", css = true) ?: host.secondaryInk
        cachedSecondaryText = value
        return value
    }

    fun colorOf(ec: EnergyColor): Int {
        sync()
        val scope = cachedScope ?: return ec.of(host.theme)
        return colors.getOrPut(ec) {
            colorLookups++
            resolveEnergyColor(host, scope, ec, ::primaryText, ::secondaryText)
        }
    }

    fun snapshot(series: List<EnergySeries>): EnergyColorSnapshot {
        sync()
        val scope = cachedScope
        val map = if (scope == null) emptyMap() else {
            val out = HashMap<EnergyColor, Int>(series.size * 2)
            for (s in series) s.color?.let { out[it] = colorOf(it) }
            out
        }
        return EnergyColorSnapshot(host.theme, map, primaryText())
    }
}

/**
 * Resolves indexed graph colors (`--graph-color-N`, `--color-N`) and chart state variables for
 * `history-graph` and `statistics-graph` (whose chart components live inside `ha-card`, so they see both
 * surrounding stack declarations and card-local `ha-card` declarations).
 *
 * Plain cards without card_mod skip the cache completely (`lookups == 0`). Styled cards resolve each used
 * index once per variables change, avoiding repeated CSS lookups across minute redraws (#5443).
 */
class GraphPalette internal constructor(private val ctx: VitroCardContext) {
    private class ScopeCache(val scope: CssVariables) {
        private val indexCache = HashMap<Int, Int>()
        private val varCache = HashMap<String, Int?>()

        @Synchronized
        fun byIndex(theme: ResolvedTheme, index: Int, onMiss: () -> Unit): Int = indexCache.getOrPut(index) {
            onMiss()
            resolveGraphColor(theme, scope, index)
        }

        @Synchronized
        fun varColor(theme: ResolvedTheme, name: String, css: Boolean, onMiss: () -> Unit): Int? {
            if (name in varCache) return varCache[name]
            onMiss()
            val resolved = resolveScopedColor(theme, scope, name, css = css)
                ?: if (scope.local(name) != null) null else ThemeResolver.parseColor(theme.vars[name])
            varCache[name] = resolved
            return resolved
        }
    }

    private val isPlain = ctx.cardVars.isEmpty() && ctx.scope.colors == null
    private var initialized = false
    private var cachedLive: CssVariables? = null
    private var cache: ScopeCache? = null
    private var cachedEntityColors: Map<String, Int>? = null
    private val lookupCounter = java.util.concurrent.atomic.AtomicInteger(0)

    /** How many CSS variable lookups ran past the cache (tests: 0 on plain cards, once per index on redraws). */
    internal val lookups: Int get() = lookupCounter.get()

    fun sync(): Boolean {
        if (isPlain) return false
        val live = ctx.scope.colors?.current()
        if (initialized && live === cachedLive) return false
        initialized = true
        cachedLive = live
        cachedEntityColors = null
        val scope = live ?: ctx.cardVars.takeIf { it.isNotEmpty() }?.let {
            CssVariables(ctx.theme.elementInputs, CssVariables.cascade(ctx.theme.elementInputs, it))
        }
        cache = scope?.let(::ScopeCache)
        return true
    }

    fun byIndex(index: Int): Int {
        if (isPlain) return HaGraphColors.byIndex(ctx.theme, index)
        sync()
        val c = cache ?: return HaGraphColors.byIndex(ctx.theme, index)
        return c.byIndex(ctx.theme, index) { lookupCounter.incrementAndGet() }
    }

    fun resolveList(count: Int): List<Int> = List(count) { byIndex(it) }

    /** Main-thread snapshot for off-main-thread [HistoryWork]: shares the current [ScopeCache] thread-safely. */
    fun snapshot(): Pair<(Int) -> Int, ((String) -> Int?)?> {
        val theme = ctx.theme
        if (isPlain) return { i: Int -> HaGraphColors.byIndex(theme, i) } to null
        sync()
        val c = cache ?: return { i: Int -> HaGraphColors.byIndex(theme, i) } to null
        val byIdx: (Int) -> Int = { i -> c.byIndex(theme, i) { lookupCounter.incrementAndGet() } }
        val byVar: (String) -> Int? = { name -> c.varColor(theme, name, css = false) { lookupCounter.incrementAndGet() } }
        return byIdx to byVar
    }

    fun varColor(name: String): Int? {
        if (isPlain) return ThemeResolver.parseColor(ctx.theme.vars[name])
        sync()
        val c = cache ?: return ThemeResolver.parseColor(ctx.theme.vars[name])
        return c.varColor(ctx.theme, name, css = true) { lookupCounter.incrementAndGet() }
    }

    internal fun entityColors(entityIds: List<String>, config: CardConfig): Map<String, Int> {
        sync()
        cachedEntityColors?.let { return it }
        val scope = cache?.scope
        val rawEntities = config.raw.optJSONArray("entities")
        val out = entityIds.mapNotNull { id ->
            val rawColor = rawEntities?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.firstOrNull { it.text("entity") == id }
            }?.text("color")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val color = if (scope == null) HaStateColor.theme2hex(ctx.theme, rawColor)
                else theme2hexInScope(ctx.theme, scope, rawColor)
            color?.let { id to it }
        }.toMap()
        cachedEntityColors = out
        return out
    }
}

/** One-shot graph color lookup for callers without a cached [GraphPalette] (e.g., inline logbook rows). */
internal fun resolveGraphColorForContext(ctx: VitroCardContext, index: Int): Int {
    if (ctx.cardVars.isEmpty() && ctx.scope.colors == null) return HaGraphColors.byIndex(ctx.theme, index)
    val scope = ctx.scope.colors?.current()
        ?: CssVariables(ctx.theme.elementInputs, CssVariables.cascade(ctx.theme.elementInputs, ctx.cardVars))
    return resolveGraphColor(ctx.theme, scope, index)
}

internal fun resolveGraphColor(theme: ResolvedTheme, scope: CssVariables, index: Int): Int {
    val graphKey = "graph-color-${index + 1}"
    val localGraph = scope.local(graphKey)
    if (localGraph != null) {
        parseScopedChartValue(theme, scope, localGraph, css = false)?.let { return it }
    } else {
        HaStateColor.chart(theme, graphKey)?.let { return it }
    }
    val i = index % GRAPH_PALETTE_SIZE
    val colorKey = "color-${i + 1}"
    val localColor = scope.local(colorKey)
    if (localColor != null) {
        parseScopedChartValue(theme, scope, localColor, css = false)?.let { return it }
    } else {
        HaStateColor.chart(theme, colorKey)?.let { return it }
    }
    return HaGraphColors.byIndex(DEFAULT_GRAPH_THEME, i)
}

private const val GRAPH_PALETTE_SIZE = 54
private val DEFAULT_GRAPH_THEME: ResolvedTheme by lazy { ThemeResolver.resolve(ThemeCatalog(), false) }

private fun resolveEnergyColor(
    host: VitroCardContext,
    scope: CssVariables,
    ec: EnergyColor,
    primaryText: () -> Int,
    secondaryText: () -> Int,
): Int {
    val theme = host.theme
    return ec.of(
        theme = theme,
        scoped = { key, css -> resolveScopedColor(theme, scope, key, css) },
        hasLocal = { key -> scope.local(key) != null },
        primaryText = primaryText,
        secondaryText = secondaryText,
        graphColor = { idx -> resolveGraphColor(theme, scope, idx) },
    )
}

private fun resolveScopedColor(theme: ResolvedTheme, scope: CssVariables, key: String, css: Boolean): Int? {
    val local = scope.local(key) ?: return null
    return parseScopedChartValue(theme, scope, local, css)
}

private fun parseScopedChartValue(theme: ResolvedTheme, scope: CssVariables, raw: String, css: Boolean): Int? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.equals("initial", ignoreCase = true)) return null
    val resolved = if (CssVarCalls.contains(trimmed)) ThemeResolver.resolveValue(trimmed, scope, 0).trim() else trimmed
    if (resolved.isEmpty() || CssVarCalls.contains(resolved)) return null
    if (css) return CssColors.parse(resolved)
    return theme2hexInScope(theme, scope, resolved) ?: CssColors.parse(resolved)
}

private fun theme2hexInScope(theme: ResolvedTheme, scope: CssVariables, value: String, depth: Int = 0): Int? {
    if (depth > 4) return null
    val v = value.trim().takeIf { it.isNotEmpty() } ?: return null
    val key = v.lowercase(Locale.ROOT)
    val namedKey = "$key-color"
    val localNamed = scope.local(namedKey)
    if (localNamed != null) {
        val trimmed = localNamed.trim()
        if (trimmed.isNotEmpty() && !trimmed.equals("initial", ignoreCase = true)) {
            val resolved = if (CssVarCalls.contains(trimmed)) ThemeResolver.resolveValue(trimmed, scope, 0).trim() else trimmed
            if (resolved.isNotEmpty() && !resolved.equals(v, ignoreCase = true)) {
                theme2hexInScope(theme, scope, resolved, depth + 1)?.let { return it }
                if (resolved.equals("transparent", ignoreCase = true)) return null
                CssColors.parse(resolved)?.let { return it or 0xFF000000.toInt() }
                return null
            }
        }
    }
    return HaStateColor.theme2hex(theme, v, depth)
}
