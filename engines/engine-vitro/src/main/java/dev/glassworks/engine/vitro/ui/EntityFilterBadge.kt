/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.Gravity
import android.view.View
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject

/**
 * HA's `hui-entity-filter-badge` (frontend 20261125.5): a badge of its own for each of its entities that passes the filter,
 * in the middle of a wrapping flex row, 8 px apart; in a row that scrolls they stay on one line. With none it stays in the
 * view's row, empty: its `hui-badge` isn't hidden, so the row keeps the gap beside it. [build] makes one badge, which its own
 * `visibility` hides and shows (each is a `hui-badge`).
 */
internal class EntityFilterBadge(
    private val ctx: VitroCardContext,
    config: CardConfig,
    private val build: (CardConfig) -> View?,
) : BadgeWrapRow(ctx.context, ctx.px(8f), Gravity.CENTER_HORIZONTAL), WaitsWithPage {
    private val states = PageStates(this, ctx)
    override val waits: Boolean get() = states.waits

    override fun setPageHidden(hidden: Boolean) = if (hidden) states.hide() else states.show()

    private val entries = EntityFilterConfig.prepareEntries(config.raw, badge = true)
    private val watched = EntityFilterConfig.watchedEntities(config.raw, badge = true)
    private val unsubs = ArrayList<() -> Unit>()
    private var shown: List<EntityFilterConfig.PreparedEntry>? = null

    init {
        subscribe()
        endOnDrop(::stop)
        refresh()
    }

    private fun subscribe() {
        if (unsubs.isEmpty()) {
            unsubs += states.follow(watched, ::follow)
            ctx.scope.gate?.whenPreparedViewOpens(::follow)?.let { unsubs += it }
        }
    }

    private fun follow() {
        if (unsubs.isNotEmpty()) refresh()
    }

    private fun stop() {
        unsubs.forEach { it() }
        unsubs.clear()
    }

    /** `update`: the badges are made again when others pass than before, and only then. */
    private fun refresh() {
        val january = ctx.januaryConditions()
        val passing = entries.filter { it.matches(ctx.store::get, january) }
        if (passing == shown) return
        shown = passing
        for (i in 0 until childCount) releaseBuildListeners(getChildAt(i))
        removeAllViews()
        for (entry in passing) {
            // `{type: "entity", ...badgeConfig}`
            val raw = JSONObject().put("type", "entity")
            entry.stripped.keys().forEach { raw.put(it, entry.stripped.get(it)) }
            build(LovelaceParser.parseCard(raw, strip = false))?.let(::addView)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        subscribe()
        refresh()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stop()
    }
}
