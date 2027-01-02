/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.januaryConditions
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.engine.vitro.ui.pageStates
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import dev.glassworks.engine.vitro.ui.releaseIslandsIn
import dev.glassworks.engine.vitro.ui.unwrapMarginFrame
import org.json.JSONObject
import java.util.Arrays

/**
 * Native HA `entity-filter` card (`hui-entity-filter-card.ts`, #3351): filters its configured `entities` by
 * `conditions` (state, numeric_state, logical groups, including conditions referencing other entities or entity-id
 * values) or `state_filter` (equality, numeric/string comparison, `in` / `not in`, `regex`, `attribute`), and renders
 * the passing entries in its inner `card` (`entities` by default, or any native card that accepts `entities` such as
 * `glance`, `history-graph`, `logbook`, ...). With `show_empty: false` and no passing entities, hides itself.
 *
 * For a plain `entities` inner card, the inner [EntitiesCardView] is built once and row visibility is toggled in place
 * on match flips so touch state and TalkBack focus survive updates.
 */
class EntityFilterCardView(
    private val ctx: VitroCardContext,
    private val config: CardConfig,
    private val build: CardBuilder,
) : FrameLayout(ctx.context) {
    private val watched = EntityFilterConfig.watchedEntities(config.raw)
    private val entries = EntityFilterConfig.prepareEntries(config.raw)

    /** An entities card of entity rows alone, which it can show and hide itself; a button or another special row has it built again. */
    private val plainEntitiesCard: Boolean = config.raw.optJSONObject("card")?.text("type").let { it == null || it == "entities" } &&
        entries.all { EntityRowConfig.parse(it.stripped)?.isEntity == true }
    private val unsubs = ArrayList<() -> Unit>()
    private var subscribed = false
    private var lastMask: BooleanArray? = null
    private var lastHidden: Boolean? = null
    private var retainedEntitiesCard: EntitiesCardView? = null

    /**
     * When true (default), hides with [GONE] when empty with `show_empty: false`, collapsing stack gaps as `hui-card`
     * does. Inside a `horizontal: true` `custom:vertical-stack-in-card` (which builds cards without `hui-card`), HA's
     * wrapper keeps its flex slot blank, so the stack sets this to false.
     */
    internal var collapseWhenEmpty: Boolean = true
        set(v) {
            field = v
            if (lastHidden == true) visibility = if (v) GONE else VISIBLE
        }

    /**
     * Runs on every inner card built from now on, and on the one shown now: an enclosing stack-in-card takes its
     * surface off a replacement as it did the first.
     */
    var onInnerBuilt: ((View) -> Unit)? = null
        set(v) {
            field = v
            if (v != null && childCount > 0) v(getChildAt(0))
        }

    init {
        subscribe()
        endOnDrop { stop() }
        var built = false
        try {
            refresh()
            built = true
        } finally {
            if (!built) stop()
        }
    }

    private fun subscribe() {
        if (subscribed) return
        subscribed = true
        unsubs += pageStates(ctx).follow(watched, draw = { if (subscribed) refresh() })
        ctx.scope.gate?.whenPreparedViewOpens { if (subscribed) refresh() }?.let { unsubs += it }
    }

    private fun stop() {
        subscribed = false
        for (u in unsubs) u()
        unsubs.clear()
    }

    /** Re-evaluates the filter against current states and updates or rebuilds the inner card only when matches change. */
    fun refresh() {
        val january = ctx.januaryConditions()
        val mask = BooleanArray(entries.size)
        var matchCount = 0
        for (i in entries.indices) {
            if (entries[i].matches(ctx.store::get, january)) {
                mask[i] = true
                matchCount++
            }
        }
        val hidden = matchCount == 0 && config.raw.opt("show_empty") == false
        if (hidden == lastHidden && lastMask != null && (hidden || Arrays.equals(mask, lastMask))) return
        lastHidden = hidden
        lastMask = mask
        if (hidden) {
            retainedEntitiesCard = null
            val replaced = if (childCount > 0) getChildAt(0) else null
            removeAllViews()
            replaced?.let {
                releaseIslandsIn(it)
                releaseBuildListeners(it)
            }
            val nextVis = if (collapseWhenEmpty) GONE else VISIBLE
            if (visibility != nextVis) {
                visibility = nextVis
                notifyGridVisibilityChanged()
            }
            return
        }
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            notifyGridVisibilityChanged()
        }
        if (plainEntitiesCard) {
            val existing = retainedEntitiesCard
            if (existing != null) {
                existing.setExternalRowFilter(mask)
                ViewportCull.contentChanged(this)
                return
            }
            val fullInnerConfig = EntityFilterConfig.buildInnerCard(config.raw, entries.map { it.stripped })
            val inner = build(fullInnerConfig)
            val replaced = if (childCount > 0) getChildAt(0) else null
            removeAllViews()
            replaced?.let {
                releaseIslandsIn(it)
                releaseBuildListeners(it)
            }
            val entitiesView = inner.unwrapMarginFrame() as? EntitiesCardView
            if (entitiesView != null) {
                retainedEntitiesCard = entitiesView
                entitiesView.setExternalRowFilter(mask)
            }
            onInnerBuilt?.invoke(inner)
            addView(inner, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            ViewportCull.contentChanged(this)
            return
        }
        val replaced = if (childCount > 0) getChildAt(0) else null
        removeAllViews()
        replaced?.let {
            releaseIslandsIn(it)
            releaseBuildListeners(it)
        }
        val passing = ArrayList<JSONObject>(matchCount)
        for (i in entries.indices) {
            if (mask[i]) passing += entries[i].stripped
        }
        val innerConfig = EntityFilterConfig.buildInnerCard(config.raw, passing)
        val inner = build(innerConfig)
        onInnerBuilt?.invoke(inner)
        addView(inner, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        ViewportCull.contentChanged(this)
    }

    private fun notifyGridVisibilityChanged() {
        val grid = parent as? HaGridLayout ?: (parent as? View)?.parent as? HaGridLayout
        grid?.childVisibilityChanged(snap = true)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stop()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!subscribed) {
            subscribe()
            refresh()
        }
    }
}
