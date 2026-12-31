/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.EnergySeries
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.styleVars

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
 * card_mod do zero extra map allocations or lookups. Exposes a monotonic [version] so multiple consumers
 * (chart, legend, tooltip) each compare for themselves without one read consuming the change (#5443).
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

    /** Monotonic counter incremented whenever host CSS or [LiveColors] changes; never consumed by a read. */
    var version: Long = 0L
        private set

    /** How many times `:host` CSS was parsed (tests: stays 1 across drags while style is unchanged). */
    internal var hostParseCount = 0
        private set

    /** How many times a series color was resolved past the cache (tests). */
    internal var colorLookups = 0
        private set

    val isLive: Boolean get() = host.scope.colors != null || card.scope.colors != null || surface.activeCardCss != null

    /** Re-checks host inputs and returns the current monotonic [version]. */
    fun sync(): Long {
        val css = surface.activeCardCss?.takeIf { ":host" in it }
        val live = host.scope.colors?.current()
        if (initialized && css === cachedCss && live === cachedLive) return version
        initialized = true
        version++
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
        return version
    }

    fun primaryText(): Int {
        sync()
        cachedPrimaryText?.let { return it }
        val scope = cachedScope
        val value = if (scope == null) host.primaryInk
        else when (val local = resolveLocal(host.theme, scope, "primary-text-color", css = true)) {
            is ScopedVar.Color -> local.argb
            ScopedVar.Empty -> host.scope.hostInk?.invoke() ?: host.theme.hostText
            ScopedVar.Unset -> host.primaryInk
        }
        cachedPrimaryText = value
        return value
    }

    fun secondaryText(): Int {
        sync()
        cachedSecondaryText?.let { return it }
        val scope = cachedScope
        val value = if (scope == null) host.secondaryInk
        else when (val local = resolveLocal(host.theme, scope, "secondary-text-color", css = true)) {
            is ScopedVar.Color -> local.argb
            ScopedVar.Empty -> primaryText()
            ScopedVar.Unset -> host.secondaryInk
        }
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

/** Tracks last-drawn Energy chart, legend, and pointer palettes so redundant redraws are skipped. */
internal class EnergyPaletteTracker(val palette: EnergyHostPalette) {
    private var seenVersion = -1L
    var drawnChart: EnergyColorSnapshot? = null
    var drawnLegend: EnergyColorSnapshot? = null
    var drawnPointer: EnergyColorSnapshot? = null

    inline fun refresh(
        series: List<EnergySeries>?,
        hasChart: Boolean,
        tipOpen: Boolean,
        onLegend: () -> Unit,
        onChart: () -> Unit,
        onPointer: (EnergyColorSnapshot) -> Unit,
        onRepaintTip: () -> Unit,
    ) {
        val v = palette.sync()
        if (v == seenVersion) return
        seenVersion = v
        if (series != null) {
            val next = palette.snapshot(series)
            if (next != drawnLegend) onLegend()
            if (hasChart && next != drawnChart) onChart()
            if (tipOpen) {
                if (next != drawnPointer) {
                    drawnPointer = next
                    onPointer(next)
                }
                onRepaintTip()
            }
        } else if (tipOpen) {
            onRepaintTip()
        }
    }
}

/**
 * Resolves indexed graph colors (`--graph-color-N`, `--color-N`) and chart state variables for
 * `history-graph` and `statistics-graph` (whose chart components live inside `ha-card`, so they see both
 * surrounding stack declarations and card-local `ha-card` declarations).
 *
 * Plain cards without card_mod skip the cache completely (`lookups == 0`). Styled cards resolve each used
 * index once per variables change, avoiding repeated CSS lookups across minute redraws. Exposes a monotonic
 * [version] and snapshot comparison so callers skip resampling when resolved colors did not change (#5443).
 */
class GraphPalette internal constructor(private val ctx: VitroCardContext) {
    internal class ScopeCache(val scope: CssVariables) {
        private val indexCache = HashMap<Int, Int>()
        private val varCache = HashMap<VarKey, ScopedVar>()

        private data class VarKey(val name: String, val css: Boolean)

        @Synchronized
        fun byIndex(theme: ResolvedTheme, pageTheme: ResolvedTheme, index: Int, onMiss: () -> Unit): Int = indexCache.getOrPut(index) {
            onMiss()
            resolveGraphColor(theme, pageTheme, scope, index)
        }

        @Synchronized
        fun scopedVar(theme: ResolvedTheme, pageTheme: ResolvedTheme, name: String, css: Boolean, onMiss: () -> Unit): ScopedVar {
            val key = VarKey(name, css)
            varCache[key]?.let { return it }
            onMiss()
            return resolveLocal(pageTheme, scope, name, css).also { varCache[key] = it }
        }

        @Synchronized
        fun entries(): Pair<Map<Int, Int>, Map<Pair<String, Boolean>, ScopedVar>> =
            HashMap(indexCache) to varCache.entries.associate { (k, v) -> (k.name to k.css) to v }
    }

    /** Captured per-render palette handle so a card can check whether any resolved color actually changed. */
    internal class Snapshot(
        val byIndex: (Int) -> Int,
        val byVar: (String, () -> Int) -> Int?,
        internal val cache: ScopeCache?,
    )

    private val isPlain = ctx.cardVars.isEmpty() && ctx.scope.colors == null
    private var initialized = false
    private var cachedLive: CssVariables? = null
    private var cache: ScopeCache? = null
    private val lookupCounter = java.util.concurrent.atomic.AtomicInteger(0)

    /** Monotonic counter incremented whenever [LiveColors] changes; never consumed by a read. */
    var version: Long = 0L
        private set

    /** How many CSS variable lookups ran past the cache (tests: 0 on plain cards, once per index on redraws). */
    internal val lookups: Int get() = lookupCounter.get()

    fun sync(): Long {
        if (isPlain) return version
        val live = ctx.scope.colors?.current()
        if (initialized && live === cachedLive) return version
        initialized = true
        version++
        cachedLive = live
        val scope = live ?: ctx.cardVars.takeIf { it.isNotEmpty() }?.let {
            CssVariables(ctx.theme.elementInputs, CssVariables.cascade(ctx.theme.elementInputs, it))
        }
        cache = scope?.let(::ScopeCache)
        return version
    }

    fun byIndex(index: Int): Int {
        if (isPlain) return HaGraphColors.byIndex(ctx.theme, index)
        sync()
        val c = cache ?: return HaGraphColors.byIndex(ctx.theme, index)
        return c.byIndex(ctx.theme, ctx.graphPageTheme(), index) { lookupCounter.incrementAndGet() }
    }

    fun resolveList(count: Int): List<Int> = List(count) { byIndex(it) }

    /** Main-thread snapshot for off-main-thread [HistoryWork]: shares the current [ScopeCache] thread-safely. */
    internal fun snapshot(): Snapshot {
        val theme = ctx.theme
        val pageTheme = ctx.graphPageTheme()
        if (isPlain) return Snapshot({ i -> HaGraphColors.byIndex(theme, i) }, { _, fallback -> fallback() }, null)
        sync()
        val c = cache ?: return Snapshot({ i -> HaGraphColors.byIndex(theme, i) }, { _, fallback -> fallback() }, null)
        val byIdx: (Int) -> Int = { i -> c.byIndex(theme, pageTheme, i) { lookupCounter.incrementAndGet() } }
        // HA's state-history-chart-line passes getPropertyValue(--state-climate-*-color / --state-humidifier-on-color)
        // straight to ECharts as CSS (preserving alpha and CSS named colors like `red`).
        val byVar: (String, () -> Int) -> Int? = { name, fallback ->
            when (val local = c.scopedVar(theme, pageTheme, name, css = true) { lookupCounter.incrementAndGet() }) {
                is ScopedVar.Color -> local.argb
                ScopedVar.Empty -> null
                ScopedVar.Unset -> fallback()
            }
        }
        return Snapshot(byIdx, byVar, c)
    }

    /** Exact CSS variable lookup without HA default fallback (for `computeTimelineColor` zone/custom states). */
    fun varColor(name: String): Int? {
        if (isPlain) return ThemeResolver.parseColor(ctx.theme.vars[name])
        sync()
        val c = cache ?: return ThemeResolver.parseColor(ctx.theme.vars[name])
        return when (val local = c.scopedVar(ctx.theme, ctx.graphPageTheme(), name, css = true) { lookupCounter.incrementAndGet() }) {
            is ScopedVar.Color -> local.argb
            ScopedVar.Empty -> null
            ScopedVar.Unset -> ThemeResolver.parseColor(ctx.theme.vars[name])
        }
    }

    /** True when any index or variable resolved during [previous] now produces a different color. */
    internal fun changedSince(previous: Snapshot?): Boolean {
        val prev = previous?.cache ?: return true
        sync()
        val next = cache
        if (next === prev) return false
        val theme = ctx.theme
        val pageTheme = ctx.graphPageTheme()
        val (indices, vars) = prev.entries()
        for ((idx, old) in indices) {
            val now = next?.byIndex(theme, pageTheme, idx) { lookupCounter.incrementAndGet() } ?: HaGraphColors.byIndex(theme, idx)
            if (now != old) return true
        }
        for ((key, old) in vars) {
            val (name, css) = key
            val now = next?.scopedVar(theme, pageTheme, name, css) { lookupCounter.incrementAndGet() } ?: ScopedVar.Unset
            if (now != old) return true
        }
        return false
    }
}

/** Tracks last-rendered History palette and timeline bars so unrelated template edits skip resampling. */
internal class HistoryPaletteTracker(val palette: GraphPalette) {
    private var seenVersion = -1L
    var rendered: GraphPalette.Snapshot? = null
    var timelineBars: TimelineBars? = null

    fun needsRefresh(hasLines: Boolean): Boolean {
        val v = palette.sync()
        if (v == seenVersion) return false
        seenVersion = v
        val linesChanged = hasLines && palette.changedSince(rendered)
        val timelineChanged = timelineBars?.anyColorChanged(palette) == true
        return linesChanged || timelineChanged
    }
}

/** Page theme (`document.body`), which HA's `theme2hex()` reads regardless of card/view `theme:`. */
internal fun VitroCardContext.graphPageTheme(): ResolvedTheme =
    scope.build.pageTheme?.takeIf { scope.beside == null }?.invoke() ?: theme

/**
 * Per-entity `color:` options in `history-graph` and `statistics-graph` (`_computeColors`), resolved via HA's
 * `theme2hex` against the page theme (`document.body`). Later entries for the same entity win, and an entry
 * without `color:` clears an earlier one, matching HA's `forEach`.
 */
internal fun entityConfigColors(theme: ResolvedTheme, entityIds: List<String>, config: CardConfig): Map<String, Int> {
    val raw = config.raw.optJSONArray("entities") ?: return emptyMap()
    val allowed = entityIds.toHashSet()
    val out = LinkedHashMap<String, Int>()
    for (i in 0 until raw.length()) {
        when (val item = raw.opt(i)) {
            is String -> out.remove(item)
            is org.json.JSONObject -> {
                val id = item.text("entity") ?: continue
                if (id !in allowed) continue
                val color = item.text("color")?.takeIf { it.isNotEmpty() }?.let { HaStateColor.theme2hex(theme, it) }
                if (color != null) out[id] = color else out.remove(id)
            }
        }
    }
    return out
}

/** One-shot graph color lookup for callers without a cached [GraphPalette] (e.g., inline logbook rows). */
internal fun resolveGraphColorForContext(ctx: VitroCardContext, index: Int): Int {
    if (ctx.cardVars.isEmpty() && ctx.scope.colors == null) return HaGraphColors.byIndex(ctx.theme, index)
    val scope = ctx.scope.colors?.current()
        ?: CssVariables(ctx.theme.elementInputs, CssVariables.cascade(ctx.theme.elementInputs, ctx.cardVars))
    return resolveGraphColor(ctx.theme, ctx.graphPageTheme(), scope, index)
}

internal fun resolveGraphColor(theme: ResolvedTheme, pageTheme: ResolvedTheme, scope: CssVariables, index: Int): Int {
    val graphKey = "graph-color-${index + 1}"
    when (val localGraph = resolveLocal(pageTheme, scope, graphKey, css = false)) {
        is ScopedVar.Color -> return localGraph.argb
        ScopedVar.Unset -> HaStateColor.chart(theme, graphKey)?.let { return it }
        // A local `initial`, empty, or unresolvable `var()` hides the theme's `--graph-color-N` and falls through to `--color-N`.
        ScopedVar.Empty -> Unit
    }
    val i = index % GRAPH_PALETTE_SIZE
    val colorKey = "color-${i + 1}"
    return when (val localColor = resolveLocal(pageTheme, scope, colorKey, css = false)) {
        is ScopedVar.Color -> localColor.argb
        ScopedVar.Unset -> HaStateColor.chart(theme, colorKey) ?: HaGraphColors.byIndex(DEFAULT_GRAPH_THEME, i)
        // A local `initial`, empty, or unresolvable `var()` hides the theme's and root's `--color-N`.
        ScopedVar.Empty -> Color.BLACK
    }
}

private const val GRAPH_PALETTE_SIZE = 54
private val DEFAULT_GRAPH_THEME: ResolvedTheme by lazy { ThemeResolver.resolve(ThemeCatalog(), false) }

internal sealed class ScopedVar {
    /** Not declared in the local scope: inherit from the dashboard theme. */
    object Unset : ScopedVar()
    /** Declared locally as `initial`, empty, unresolvable `var()`, or invalid: hides the theme's value. */
    object Empty : ScopedVar()
    data class Color(val argb: Int) : ScopedVar()
}

private fun resolveEnergyColor(
    host: VitroCardContext,
    scope: CssVariables,
    ec: EnergyColor,
    primaryText: () -> Int,
    secondaryText: () -> Int,
): Int {
    val theme = host.theme
    val pageTheme = host.graphPageTheme()
    return ec.of(
        theme = theme,
        scoped = { key, css -> (resolveLocal(pageTheme, scope, key, css) as? ScopedVar.Color)?.argb },
        hasLocal = { key -> scope.local(key) != null },
        primaryText = primaryText,
        secondaryText = secondaryText,
        graphColor = { idx -> resolveGraphColor(theme, pageTheme, scope, idx) },
    )
}

/**
 * Resolves a custom property declared on [scope] above the theme.
 *
 * Literal theme color names (`primary`, `red`) inside `theme2hex` (`css == false`) always ask `document.body`
 * ([theme]) rather than the card/stack scope, matching HA's `theme2hex` -> `resolveThemeColor(color)` without
 * a style argument (`common/color/convert-color.ts` / `compute-color.ts`). A `var(--primary-color)` reference
 * is still resolved by CSS against [scope] first.
 */
private fun resolveLocal(theme: ResolvedTheme, scope: CssVariables, key: String, css: Boolean): ScopedVar {
    val local = scope.local(key) ?: return ScopedVar.Unset
    val trimmed = local.trim()
    if (trimmed.isEmpty() || trimmed.equals("initial", ignoreCase = true)) return ScopedVar.Empty
    val resolved = if (CssVarCalls.contains(trimmed)) ThemeResolver.resolveValue(trimmed, scope, 0).trim() else trimmed
    if (resolved.isEmpty() || CssVarCalls.contains(resolved)) return ScopedVar.Empty
    val parsed = if (css) CssColors.parse(resolved) else HaStateColor.theme2hex(theme, resolved) ?: CssColors.parse(resolved)
    return parsed?.let(ScopedVar::Color) ?: ScopedVar.Empty
}
