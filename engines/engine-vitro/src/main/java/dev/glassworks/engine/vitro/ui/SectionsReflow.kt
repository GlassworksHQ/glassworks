/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.widget.ScrollView
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONArray
import org.json.JSONObject

/**
 * Watches [built] for width changes that alter HA's `_maxColumns` or narrow/wide column gap. Reflows the sections grid
 * in place whenever the change cannot affect any `view_columns` condition, responsive header layout, tabbed sidebar
 * mode, pending sliced build, or multi-column section span; falls back to [VitroView.rebuildForColumns] otherwise.
 */
internal fun VitroView.attachSectionsReflow(
    built: SectionsViewLayout,
    view: ViewConfig,
    ctx: VitroCardContext,
    initialViewportDp: Int,
    initialMaxColumns: Int,
    initialColGapPx: Int,
    reflowGrid: ((nextMaxColumns: Int, nextColGapPx: Int) -> Boolean)?,
) {
    val vars = ctx.theme.vars
    fun colGapPxFor(widthDp: Int): Int {
        val raw = if (widthDp <= 600) vars["ha-view-sections-narrow-column-gap"] else vars["ha-view-sections-column-gap"]
        val def = if (widthDp <= 600) 8f else 32f
        return px(ThemeResolver.parseDimensionDp(raw, def))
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
            if (!built.isAttachedToWindow) return@post
            val wNow = sectionsWidthDp()
            val vpPost = viewport.widthDp
            val headerChangedNow = view.header.layout == "responsive" && (initialViewportDp >= 768) != (vpPost >= 768)
            val targetMax = if (wNow > 0) sectionsMaxColumns(view, ctx, wNow) else currentMaxColumns
            val targetGap = if (wNow > 0) colGapPxFor(wNow) else currentColGapPx
            if (wNow <= 0 || (!headerChangedNow && targetMax == currentMaxColumns && targetGap == currentColGapPx)) {
                asked = false
                return@post
            }
            val tabbedModeChanged = view.sidebar?.tabbed == true && (currentMaxColumns <= 1) != (targetMax <= 1)
            val canReflow = !headerChangedNow &&
                !tabbedModeChanged &&
                view.index == currentViewIndex &&
                webViewIndex == null &&
                scheduler.building?.index != view.index &&
                view.viewColumnsStable(currentMaxColumns, targetMax)
            val scroll = if (canReflow) generateSequence(built.parent) { it.parent }.filterIsInstance<ScrollView>().firstOrNull() else null
            val share = if (scroll != null) {
                val range = (scroll.getChildAt(0)?.height ?: 0) - scroll.height
                if (range > 0) scroll.scrollY.toFloat() / range else 0f
            } else 0f
            if (canReflow && reflowGrid?.invoke(targetMax, targetGap) == true) {
                currentMaxColumns = targetMax
                currentColGapPx = targetGap
                ctx.scope.viewColumns = targetMax
                built.singleColumn = targetMax <= 1
                built.colGap = targetGap
                cancelScrollRestore?.invoke()
                cancelScrollRestore = if (scroll != null && (share > 0f || scroll.scrollY > 0)) {
                    restoreScrollShareAfterReflow(scroll, built, share)
                } else {
                    null
                }
                recheckLayers(built)
                asked = false
            } else {
                rebuildForColumns(view.index)
            }
        }
    }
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
 * and any nested raw card JSON) evaluates identically at [from] and [to] columns. Fails closed (returns false) on any
 * unparseable `view_columns` object so callers fall back to a full view rebuild whenever visibility could differ.
 */
internal fun ViewConfig.viewColumnsStable(from: Int, to: Int): Boolean {
    if (from == to) return true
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
        if (node.optString("condition") == "view_columns") {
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
 * Restores [scroll]'s proportional vertical position ([share], 0..1) once [built] finishes laying out after an
 * in-place column reflow, matching [VitroView.rebuildForColumns] pixel-for-pixel while scrolled.
 * Returns a cancellation callback if a newer reflow supersedes this one before layout runs.
 */
internal fun restoreScrollShareAfterReflow(scroll: ScrollView, built: SectionsViewLayout, share: Float): () -> Unit {
    fun range(s: ScrollView) = (s.getChildAt(0)?.height ?: 0) - s.height
    var active = true
    val listener = object : View.OnLayoutChangeListener {
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
            if (!active) return
            active = false
            built.removeOnLayoutChangeListener(this)
            val now = range(scroll)
            val target = if (now > 0 && share > 0f) Math.round(share * now) else 0
            if (scroll.scrollY != target) scroll.scrollTo(0, target)
            built.updateStickyFooter()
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
