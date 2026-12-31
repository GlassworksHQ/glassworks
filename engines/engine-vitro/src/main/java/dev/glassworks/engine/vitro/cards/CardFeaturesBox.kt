/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.span

/**
 * `hui-card-features` as the thermostat's and the humidifier's card have it under the dial (`width: 100%; flex: none;
 * padding: 0 12px 12px 12px`): a one-column grid of 42 px rows 12 px apart by default. A feature the entity doesn't support renders
 * nothing, but its `hui-card-feature` is still a grid item: a row 0 px tall, with the gaps beside it.
 */
internal class CardFeaturesBox(private val ctx: VitroCardContext, private val rows: List<View>) : ViewGroup(ctx.context) {
    init {
        rows.forEach(::addView)
    }

    private val side get() = ctx.px(FEATURE_SIDE_PAD_CSS)
    private val gap = ctx.featureRowGapCss()

    /** Where row [index] starts with [above] rows shown over it, CSS px. Each edge is rounded where it falls (#3493). */
    private fun top(index: Int, above: Int) = above * FEATURE_HEIGHT_CSS + index * gap

    /** The box's height as its features show now. */
    val heightNow: Int get() = ctx.span(0f, top(rows.size - 1, rows.count { it.visibility != GONE }) + FEATURE_BOTTOM_PAD_CSS)

    private inline fun eachShown(row: (view: View, fromCss: Float) -> Unit) {
        var above = 0
        for ((index, v) in rows.withIndex()) if (v.visibility != GONE) row(v, top(index, above++))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val row = MeasureSpec.makeMeasureSpec((w - 2 * side).coerceAtLeast(0), MeasureSpec.EXACTLY)
        eachShown { v, from -> v.measure(row, MeasureSpec.makeMeasureSpec(ctx.span(from, from + FEATURE_HEIGHT_CSS), MeasureSpec.EXACTLY)) }
        setMeasuredDimension(w, heightNow)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        eachShown { v, from ->
            val top = ctx.span(0f, from)
            v.layout(side, top, side + v.measuredWidth, top + v.measuredHeight)
        }
    }
}

/** The card's `features` for [entityId] in their box, kept current by the binders [host] collects; null without any. */
internal fun cardFeaturesBox(host: FeatureHost, config: CardConfig, entityId: String): CardFeaturesBox? {
    val features = config.raw.optJSONArray("features") ?: return null
    val rows = (0 until features.length()).map { i ->
        val cfg = features.optJSONObject(i)
        // A type Vitro doesn't draw goes to HA's frontend with its card (native-options.json): an empty row if it gets here.
        cfg?.text("type")?.let { host.buildClimateFeature(it, cfg, entityId) } ?: View(host.ctx.context).apply { visibility = View.GONE }
    }
    if (rows.isEmpty()) return null
    return CardFeaturesBox(host.ctx, rows).also { box ->
        // Tiles already refresh their controls with the icon. Thermostat and Humidifier own this box.
        host.ctx.onColors(box) {
            val state = host.ctx.store[entityId]
            host.featureBinders.forEach { it(state) }
        }
    }
}

/** The host for a state-control card's features: `--feature-color` is the entity's `stateColorCss`. */
internal fun stateControlFeatureHost(
    ctx: VitroCardContext,
    binders: MutableList<(EntityState?) -> Unit>,
    renew: (subscribe: () -> (() -> Unit)) -> Unit,
) = FeatureHost(ctx, binders, { s -> s?.let { HaStateColor.of(ctx, it) } ?: ctx.theme.stateIconColor }, renew)
