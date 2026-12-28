/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.widget.ScrollView
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONArray
import org.json.JSONObject

/**
 * Watches [built] for width changes that alter HA's `_maxColumns` or narrow/wide column gap. Reflows the sections grid
 * in place for sidebar dock width changes (window size unchanged) whenever the change cannot affect any `view_columns`
 * condition, layout-card sidebar filter, tabbed sidebar mode, pending sliced build, or built section span (including
 * hidden wide sections). If a window resize changes the column limit, gap or responsive header, rebuild the view
 * so pinned cards and chip rows pick up the new viewport. Other window resizes keep their existing behavior.
 */
internal fun VitroView.attachSectionsReflow(
    built: SectionsViewLayout,
    view: ViewConfig,
    ctx: VitroCardContext,
    initialViewportDp: Int,
    initialMaxColumns: Int,
    initialColGapPx: Float,
    reflowGrid: ((nextMaxColumns: Int, nextColGapPx: Float) -> Boolean)?,
) {
    val vars = ctx.theme.vars
    val initialViewportW = viewport.widthPx
    val initialViewportH = viewport.heightPx
    fun colGapPxFor(widthDp: Int): Float {
        val raw = if (widthDp <= 600) vars["ha-view-sections-narrow-column-gap"] else vars["ha-view-sections-column-gap"]
        val def = if (widthDp <= 600) 8f else 32f
        return ThemeResolver.parseDimensionDp(raw, def) * dp
    }
    var currentMaxColumns = initialMaxColumns
    var currentColGapPx = initialColGapPx
    var asked = false
    var cancelScrollRestore: (() -> Unit)? = null
    built.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (asked) return@addOnLayoutChangeListener
        val w = sectionsWidthDp()
        val vpNow = viewport.widthDp
        val headerChanged = view.header.layout == "responsive" && (initialViewportDp >= 768) != (vpNow >= 768)
        val nextMax = if (w > 0) sectionsMaxColumns(view, ctx, w) else currentMaxColumns
        val nextGap = if (w > 0) colGapPxFor(w) else currentColGapPx
        if (w <= 0 || (!headerChanged && nextMax == currentMaxColumns && nextGap == currentColGapPx)) return@addOnLayoutChangeListener
        asked = true
        post {
            if (!built.isAttachedToWindow) {
                asked = false
                built.requestLayout()
                return@post
            }
            val wNow = sectionsWidthDp()
            val vpPost = viewport.widthDp
            val windowChanged = viewport.widthPx != initialViewportW || viewport.heightPx != initialViewportH
            val headerChangedNow = view.header.layout == "responsive" && (initialViewportDp >= 768) != (vpPost >= 768)
            val targetMax = if (wNow > 0) sectionsMaxColumns(view, ctx, wNow) else currentMaxColumns
            val targetGap = if (wNow > 0) colGapPxFor(wNow) else currentColGapPx
            if (wNow <= 0 || (!headerChangedNow && targetMax == currentMaxColumns && targetGap == currentColGapPx)) {
                asked = false
                return@post
            }
            val tabbedModeChanged = view.sidebar?.tabbed == true && (currentMaxColumns <= 1) != (targetMax <= 1)
            val canReflow = !windowChanged &&
                !headerChangedNow &&
                !tabbedModeChanged &&
                view.index == currentViewIndex &&
                webViewIndex == null &&
                scheduler.building?.index != view.index &&
                view.viewColumnsStable(currentMaxColumns, targetMax)
            val grid = built.content as? HaGridLayout
            val oldColumns = grid?.columns
            val oldTotal = built.columnCount
            if (!canReflow || grid == null || reflowGrid?.invoke(targetMax, targetGap) != true) {
                rebuildForColumns(view.index)
                return@post
            }
            currentMaxColumns = targetMax
            currentColGapPx = targetGap
            ctx.scope.viewColumns = targetMax
            asked = false

            // More columns may fit than there are sections. Without a layout, a pending scroll restore
            // would run on an unrelated later layout and undo the user's scrolling.
            val single = targetMax <= 1
            if (grid.columns == oldColumns && built.columnCount == oldTotal &&
                built.singleColumn == single && built.colGap == targetGap
            ) return@post

            built.singleColumn = single
            built.colGap = targetGap
            // The grid has requested layout, but its height still describes the old scroll range.
            val scroll = generateSequence(built.parent) { it.parent }.filterIsInstance<ScrollView>().firstOrNull()
            val share = if (scroll != null) {
                val range = (scroll.getChildAt(0)?.height ?: 0) - scroll.height
                if (range > 0) scroll.scrollY.toFloat() / range else 0f
            } else 0f
            cancelScrollRestore?.invoke()
            // Abort any running fling from the old layout before restoring the proportional scroll share.
            scroll?.let { s ->
                s.fling(0)
                s.computeScroll()
            }
            (scroll as? ViewportCull.Scroller)?.cull?.onLayout()
            cancelScrollRestore = if (scroll != null) {
                finishReflowOnLayout(scroll, built, share, restoreScroll = share > 0f || scroll.scrollY > 0)
            } else {
                null
            }
            recheckLayers(built)
        }
    }
}

/**
 * The sections view [index] laid out at a width with another column count ([buildSectionsView]): built again, the one
 * on screen now, one kept aside (the cache) when it's shown next.
 */
internal fun VitroView.rebuildForColumns(index: Int) {
    if (index != currentViewIndex || webViewIndex != null) {
        viewCache.staleViews += index
        return
    }
    // HA re-lays its sections out in place, so the page stays about where it was: the new tree keeps the same share of
    // its scroll range, applied once it has laid out with a range to scroll.
    fun range(s: ScrollView) = (s.getChildAt(0)?.height ?: 0) - s.height
    val share = currentScroll()?.let { s -> range(s).takeIf { it > 0 }?.let { s.scrollY.toFloat() / it } } ?: 0f
    renderView(index, forceRebuild = true, pushHistory = false, inPlace = true)
    if (share <= 0f) return
    val scroll = currentScroll() ?: return
    scroll.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
            val now = range(scroll)
            if (now <= 0) return
            scroll.removeOnLayoutChangeListener(this)
            scroll.scrollTo(0, Math.round(share * now))
        }
    })
}

/** Re-evaluates hardware layer eligibility after an in-place reflow for cards whose size stayed capped while viewport width changed. */
private fun VitroView.recheckLayers(root: View) {
    layerPool.again(root)
    if (root is android.view.ViewGroup) {
        for (i in 0 until root.childCount) recheckLayers(root.getChildAt(i))
    }
}

/**
 * Checks whether every `view_columns` visibility condition anywhere in this sections [ViewConfig] (parsed conditions
 * and nested card JSON) evaluates identically at [from] and [to] columns. Fall back to a full build for unknown
 * `view_columns` conditions or layout-card children filtered by the sidebar, even when only the gap changes.
 */
internal fun ViewConfig.viewColumnsStable(from: Int, to: Int): Boolean {
    if (!jsonViewColumnsStable(raw, from, to)) return false
    if (header.card != null && !cardViewColumnsStable(header.card, from, to)) return false
    if (footer.card != null && !cardViewColumnsStable(footer.card, from, to)) return false
    for (badge in badges) if (!cardViewColumnsStable(badge, from, to)) return false
    for (card in cards) if (!cardViewColumnsStable(card, from, to)) return false
    for (sec in sections) {
        if (!conditionsViewColumnsStable(sec.visibility, from, to)) return false
        for (card in sec.cards) if (!cardViewColumnsStable(card, from, to)) return false
    }
    val sb = sidebar
    if (sb != null) {
        if (!conditionsViewColumnsStable(sb.visibility, from, to)) return false
        for (sec in sb.sections) {
            if (!conditionsViewColumnsStable(sec.visibility, from, to)) return false
            for (card in sec.cards) if (!cardViewColumnsStable(card, from, to)) return false
        }
    }
    return true
}

private fun cardViewColumnsStable(card: CardConfig, from: Int, to: Int): Boolean =
    conditionsViewColumnsStable(card.visibility, from, to) && jsonViewColumnsStable(card.raw, from, to)

private fun conditionsViewColumnsStable(conditions: List<VisibilityCondition>, from: Int, to: Int): Boolean {
    for (c in conditions) {
        when (c) {
            is VisibilityCondition.ViewColumns -> {
                val a = (c.min == null || from >= c.min) && (c.max == null || from <= c.max)
                val b = (c.min == null || to >= c.min) && (c.max == null || to <= c.max)
                if (a != b) return false
            }
            is VisibilityCondition.And -> if (!conditionsViewColumnsStable(c.conditions, from, to)) return false
            is VisibilityCondition.Or -> if (!conditionsViewColumnsStable(c.conditions, from, to)) return false
            is VisibilityCondition.Not -> if (!conditionsViewColumnsStable(c.conditions, from, to)) return false
            is VisibilityCondition.Unknown -> if (c.condition == "view_columns") return false
            else -> {}
        }
    }
    return true
}

private fun jsonViewColumnsStable(node: Any?, from: Int, to: Int): Boolean = when (node) {
    is JSONObject -> {
        // A grid layout-card filters children when built. Unlike its column layouts, it does not
        // reconsider the sidebar on measure. Rebuild even if the dock changed only the gap.
        if (node.optJSONObject("view_layout")?.optJSONObject("show")?.has("sidebar") == true) {
            false
        } else if (node.text("condition") == "view_columns") {
            val parsed = VisibilityCondition.parse(node)
            if (parsed !is VisibilityCondition.ViewColumns) {
                false
            } else {
                val a = (parsed.min == null || from >= parsed.min) && (parsed.max == null || from <= parsed.max)
                val b = (parsed.min == null || to >= parsed.min) && (parsed.max == null || to <= parsed.max)
                a == b
            }
        } else {
            var ok = true
            val keys = node.keys()
            while (keys.hasNext()) {
                if (!jsonViewColumnsStable(node.opt(keys.next()), from, to)) {
                    ok = false
                    break
                }
            }
            ok
        }
    }
    is JSONArray -> {
        var ok = true
        for (i in 0 until node.length()) {
            if (!jsonViewColumnsStable(node.opt(i), from, to)) {
                ok = false
                break
            }
        }
        ok
    }
    else -> true
}

/**
 * Finishes an in-place column reflow once [built] lays out at the new column count: aborts any fling, restores
 * [scroll]'s proportional vertical position ([share], 0..1) when [restoreScroll] is true, updates the sticky footer,
 * and refreshes [ViewportCull] synchronously so cards entering the viewport are never left culled on the next draw.
 * Returns a cancellation callback if a newer reflow supersedes this one before layout runs.
 */
internal fun finishReflowOnLayout(
    scroll: ScrollView,
    built: SectionsViewLayout,
    share: Float,
    restoreScroll: Boolean,
): () -> Unit {
    fun range(s: ScrollView) = (s.getChildAt(0)?.height ?: 0) - s.height
    var active = true
    val listener = object : View.OnLayoutChangeListener {
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
            if (!active) return
            active = false
            built.removeOnLayoutChangeListener(this)
            if (restoreScroll) {
                val now = range(scroll)
                val target = if (now > 0 && share > 0f) Math.round(share * now) else 0
                if (scroll.scrollY != target) scroll.scrollTo(0, target)
                // Re-anchor and settle any in-flight OverScroller at target so the next draw()'s
                // computeScroll() cannot snap scrollY back to the pre-reflow position.
                scroll.fling(0)
                scroll.computeScroll()
            }
            built.updateStickyFooter()
            (scroll as? ViewportCull.Scroller)?.cull?.let { c ->
                c.onLayout()
                c.update()
            }
        }
    }
    built.addOnLayoutChangeListener(listener)
    return {
        if (active) {
            active = false
            built.removeOnLayoutChangeListener(listener)
        }
    }
}
