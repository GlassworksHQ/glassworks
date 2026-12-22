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
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import dev.glassworks.engine.vitro.ui.releaseIslandsIn
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Native HA `entity-filter` card (`hui-entity-filter-card.ts`, #3351): filters its configured `entities` by
 * `conditions` (state, numeric_state, logical groups, including conditions referencing other entities or entity-id
 * values) or `state_filter` (equality, numeric/string comparison, `in` / `not in`, `regex`, `attribute`), and renders
 * the passing entries in its inner `card` (`entities` by default, or any native card that accepts `entities` such as
 * `glance`, `history-graph`, `logbook`, ...). With `show_empty: false` and no passing entities, hides itself.
 */
class EntityFilterCardView(
    private val ctx: VitroCardContext,
    private val config: CardConfig,
    private val build: CardBuilder,
) : FrameLayout(ctx.context) {
    private val watched = EntityFilterConfig.watchedEntities(config.raw)
    private val unsubs = ArrayList<() -> Unit>()
    private var subscribed = false
    private val pending = AtomicBoolean(false)
    private var signature: String? = null

    /**
     * When true (default), hides with [GONE] when empty with `show_empty: false`, collapsing stack gaps as `hui-card`
     * does. Inside a `horizontal: true` `custom:vertical-stack-in-card` (which builds cards without `hui-card`), HA's
     * wrapper keeps its flex slot blank, so the stack sets this to false.
     */
    internal var collapseWhenEmpty: Boolean = true
        set(v) {
            field = v
            if (signature == HIDDEN) visibility = if (v) GONE else VISIBLE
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
        try {
            refresh()
        } catch (t: Throwable) {
            stop()
            throw t
        }
    }

    private fun subscribe() {
        if (subscribed) return
        subscribed = true
        for (id in watched) unsubs += ctx.store.subscribe(id) { scheduleRefresh() }
    }

    private fun stop() {
        subscribed = false
        for (u in unsubs) u()
        unsubs.clear()
    }

    private fun scheduleRefresh() {
        if (!pending.compareAndSet(false, true)) return
        ctx.main.post {
            pending.set(false)
            if (subscribed) refresh()
        }
    }

    /** Re-evaluates the filter against current states and rebuilds the inner card only when visibility or matches change. */
    fun refresh() {
        val passing = EntityFilterConfig.passingEntities(config.raw, ctx.store::get)
        val hidden = passing.isEmpty() && config.raw.opt("show_empty") == false
        val sig = if (hidden) HIDDEN else passing.joinToString("\n") { it.toString() }
        if (sig == signature) return
        signature = sig
        val replaced = if (childCount > 0) getChildAt(0) else null
        removeAllViews()
        replaced?.let {
            releaseIslandsIn(it)
            releaseBuildListeners(it)
        }
        if (hidden) {
            visibility = if (collapseWhenEmpty) GONE else VISIBLE
            return
        }
        visibility = VISIBLE
        val innerConfig = EntityFilterConfig.buildInnerCard(config.raw, passing)
        val inner = build(innerConfig)
        onInnerBuilt?.invoke(inner)
        addView(inner, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        ViewportCull.contentChanged(this)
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

    companion object {
        private const val HIDDEN = "\u0000hidden"
    }
}
