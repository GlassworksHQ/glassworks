/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.ContainedCard
import dev.glassworks.engine.vitro.ui.SlotHeightFrame
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.engine.vitro.ui.isPanelCard
import dev.glassworks.engine.vitro.ui.pageStates
import org.json.JSONObject

/**
 * HA's `shopping-list` card (`hui-shopping-list-card`): the to-do list card on its `entity`, else on the first to-do
 * list by name (the one the Shopping list integration provides, when there are several), picked once the first time
 * the card finds one, as HA picks it on its first update.
 */
class ShoppingListCardView(private val ctx: VitroCardContext, private val config: CardConfig) : FrameLayout(ctx.context) {
    private var unsubscribe: (() -> Unit)? = null

    /** The list the card shows, or null before it has one. Declared before `init`, which may set it. */
    internal var shown: String? = null
        private set

    /** True once the pick can't change: the config names the list, or the entity registry is in. */
    private var settled = false

    init {
        if (ctx.scope.ownColors) ctx.scope.colors?.claimSubscription()
        watch()
        // Watching from the build: a view dropped without ever being attached (never detached) stops it then.
        endOnDrop(::stopWatching)
    }

    /**
     * Until the pick is settled: every state change looks again. A list taken before the entity registry says which
     * one is the Shopping list integration's is swapped for it once the registry knows ([settled]).
     */
    private fun watch() {
        if (unsubscribe != null) return
        if (tryBuild() && settled) return
        // States as they change, and HA's display data (the entity registry) when it lands.
        unsubscribe = pageStates(ctx).followIn(
            listen = { changed -> listOf(ctx.store.subscribeAny { changed() }, ctx.store.subscribe(EntityStore.DISPLAY_KEY) { changed() }) },
            draw = { if (tryBuild() && settled) stopWatching() },
        )
        // A list that arrived between the first look and the listener reached no listener: look again.
        if (tryBuild() && settled) stopWatching()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        watch()
    }

    private fun stopWatching() {
        unsubscribe?.invoke()
        unsubscribe = null
    }

    /** Builds (or swaps) the inner card for the list HA would pick now; true once the card shows a list. */
    private fun tryBuild(): Boolean {
        if (settled) return true
        val explicit = config.entity
        val lists = ctx.store.all().values.filter { it.domain == "todo" && it.state != "unavailable" }
        val entity = explicit ?: pick(lists) ?: return false
        // Settled once the config names the list or the entity registry is in: a list it has no entry for gets none.
        settled = explicit != null || HaDisplay.registry.isNotEmpty()
        // Before that the pick may still move, and an item added to a provisional list would seem to vanish: the
        // editable card shows only once the pick is settled.
        if (!settled) return false
        if (entity == shown) return true
        shown = entity
        removeAllViews()
        val raw = JSONObject(config.raw.toString()).put("type", "todo-list").put("entity", entity)
        val inner = TodoListCardView(ctx, CardConfig(type = "todo-list", raw = raw))
        inner.applyCardMod(config)
        addView(inner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // HA inherits the to-do card directly. Its frame already knows the margin while a template is pending.
        val fill = (parent as? ContainedCard)?.parent is SlotHeightFrame || isPanelCard()
        getChildAt(0)?.layoutParams?.height = if (fill) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDetachedFromWindow() {
        stopWatching()
        super.onDetachedFromWindow()
    }

    companion object {
        /** `getEntityId`: the available to-do lists sorted by name, the `shopping_list` one first among several. */
        fun pick(states: Collection<EntityState>): String? {
            val lists = states.filter { it.domain == "todo" && it.state != "unavailable" }
                .sortedWith(compareBy(java.text.Collator.getInstance()) { it: EntityState -> it.displayName })
            if (lists.size > 1) lists.firstOrNull { HaDisplay.registry[it.entityId]?.platform == "shopping_list" }?.let { return it.entityId }
            return lists.firstOrNull()?.entityId
        }
    }
}

internal object ShoppingListCardSpec : CardSpec(
    type = "shopping-list",
    build = { ShoppingListCardView(ctx, card) },
    masonry = MasonrySize.Static { (if (titled()) 2 else 0) + 3 },
)
