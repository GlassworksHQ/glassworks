/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.whileShown
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.max

/** Definition matching HA's `NumericFavoriteCardFeatureDefinition` (`hui-numeric-favorite-card-feature-base.ts`). */
internal class NumericFavoriteSpec(
    val domain: String,
    val supportsPosition: (EntityState) -> Boolean,
    val registryDomainKey: String,
    val registryOptionKey: String,
    val stateAttribute: String,
    val defaultPositions: List<Double>,
    val service: String,
    val serviceDataKey: String,
    val setPositionLabel: (String) -> String,
    val featureLabel: () -> String,
)

/** JavaScript `Number(raw)` for finite numbers (null returns null; non-numeric text returns null). */
internal fun jsFiniteNumber(raw: Any?): Double? = when (raw) {
    is Number -> raw.toDouble().takeIf { it.isFinite() }
    is String -> raw.trim().let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull()?.takeIf { d -> d.isFinite() } }
    is Boolean -> if (raw) 1.0 else 0.0
    else -> null
}

/** HA's `normalizeFavoritePositions` (`data/favorite_positions.ts`): JS Number(null)===0, skips NaN, clamps 0..100, deduplicates in order. */
internal fun normalizeFavoritePositions(raw: List<Any?>?): List<Double> {
    if (raw == null) return emptyList()
    val seen = HashSet<Double>()
    val out = ArrayList<Double>(raw.size)
    for (item in raw) {
        val value = if (item == null) 0.0 else jsFiniteNumber(item) ?: continue
        val clamped = value.coerceIn(0.0, 100.0)
        if (seen.add(clamped)) out += clamped
    }
    return out
}

/** Reads `entry.options.<domainKey>.<optionKey>` as a list of raw JSON values, or null when absent. */
internal fun registryFavoritePositions(entry: JSONObject?, domainKey: String, optionKey: String): List<Any?>? {
    val arr = entry?.optJSONObject("options")?.optJSONObject(domainKey)?.optJSONArray(optionKey) ?: return null
    return List(arr.length()) { i -> arr.opt(i)?.takeUnless { it === JSONObject.NULL } }
}

private const val FAVORITE_OPTION_MIN_WIDTH_CSS = 30f

/**
 * Shared builder for HA's `HuiNumericFavoriteCardFeatureBase` (`cover-position-favorite`,
 * `cover-tilt-favorite`, `valve-position-favorite`).
 *
 * Uses [dev.glassworks.engine.vitro.ui.EntityRegistryEntries] on the session so multiple features
 * targeting the same entity share its registry subscription.
 */
internal fun TileCardView.buildNumericFavoriteFeature(entityId: String, spec: NumericFavoriteSpec): View {
    val ctx = cardContext
    val select = HaControlSelect(ctx, guardTap = true)
    var latestState: EntityState? = null
    var waiting = HaRelease.hasReported(HaChange.REGISTRY_STREAMS, ctx.haConfig())
    var registryEntry: JSONObject? = null
    var optimisticPosition: Double? = null
    var hasOptimistic = false
    var maxVisible: Int? = null
    var shownValues: List<Double>? = null
    var callGen = 0
    var detached = false
    lateinit var holder: FrameLayout

    fun setShown(visible: Boolean, fromMeasure: Boolean) {
        val vis = when {
            !visible -> GONE
            waiting -> View.INVISIBLE
            else -> VISIBLE
        }
        select.visibility = vis
        val changed = holder.visibility != vis
        holder.visibility = vis
        if (changed && !fromMeasure) refreshFeatureLayout?.invoke()
    }

    fun renderNow(fromMeasure: Boolean = false) {
        val s = latestState
        val supported = s != null && s.domain == spec.domain && spec.supportsPosition(s)
        if (!supported) {
            setShown(false, fromMeasure)
            return
        }
        // HA's skeleton makes the default positions inert until it knows the user's own.
        if (waiting) {
            setShown(true, fromMeasure)
            return
        }
        val state = s
        val rawFavs = registryFavoritePositions(registryEntry, spec.registryDomainKey, spec.registryOptionKey)
        val positions = normalizeFavoritePositions(rawFavs ?: spec.defaultPositions)
        if (positions.isEmpty()) {
            setShown(false, fromMeasure)
            return
        }
        setShown(true, fromMeasure)
        val visible = maxVisible?.let { positions.take(it) } ?: positions
        if (visible != shownValues) {
            shownValues = visible
            select.setOptions(
                visible.map { pos ->
                    val numText = MoreInfoCoverView.jsNumber(pos).toString()
                    val pctLabel = "$numText%"
                    HaControlSelect.Option(
                        value = numText,
                        icon = null,
                        label = pctLabel,
                        ariaLabel = spec.setPositionLabel(pctLabel).ifEmpty { pctLabel },
                        singleLine = true,
                    ) {
                        val cur = ctx.store[entityId] ?: return@Option
                        if (cur.state == "unavailable" || cur.domain != spec.domain || !spec.supportsPosition(cur)) return@Option
                        val oldRaw = cur.attributes[spec.stateAttribute]
                        val oldNum = if (oldRaw is Number) oldRaw.toDouble().takeIf { d -> d.isFinite() } else null
                        // Different on purpose from HA: skip only when nothing is pending and the real position matches,
                        // so 100% then quickly 0% on a closed cover sends both and a stuck motor can always be retried.
                        if (!hasOptimistic && oldNum != null && pos == oldNum) return@Option
                        val gen = ++callGen
                        optimisticPosition = pos
                        hasOptimistic = true
                        val payload = JSONObject()
                            .put("entity_id", entityId)
                            .put(spec.serviceDataKey, MoreInfoCoverView.jsNumber(pos))
                        ctx.callServiceThen(spec.domain, spec.service, payload, null) { ok ->
                            if (!ok) {
                                ctx.main.post {
                                    if (!detached && gen == callGen) {
                                        hasOptimistic = false
                                        optimisticPosition = null
                                        renderNow()
                                    }
                                }
                            }
                        }
                    }
                },
            )
        }
        // Current selected option matches HA's `String(this._currentPosition)` (null -> none selected).
        val currentValue = when {
            hasOptimistic -> optimisticPosition?.let { MoreInfoCoverView.jsNumber(it).toString() }
            else -> {
                val raw = state.attributes[spec.stateAttribute]
                when (raw) {
                    null -> null
                    is Number -> raw.toDouble().takeIf { it.isFinite() }?.let { MoreInfoCoverView.jsNumber(it).toString() }
                    else -> raw.toString()
                }
            }
        }
        val color = featureCssColor() ?: HaStateColor.of(ctx, state) ?: ctx.theme.stateInactiveColor
        select.contentDescription = spec.featureLabel()
        select.bind(currentValue, color, state.state == "unavailable", background = disabledColor(ctx))
    }

    holder = object : FrameLayout(ctx.context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && w > 0) {
                val nextMax = max(1, floor(w / (FAVORITE_OPTION_MIN_WIDTH_CSS * ctx.dp)).toInt())
                if (nextMax != maxVisible) {
                    maxVisible = nextMax
                    renderNow(fromMeasure = true)
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply {
        addView(select, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    renewingSubscription {
        detached = false
        val unsub = ctx.whileShown.hold {
            ctx.session.entityRegistryEntries.watch(entityId) { entry ->
                if (!detached) {
                    waiting = false
                    registryEntry = entry
                    renderNow()
                }
            }
        }
        ({
            detached = true
            callGen++
            unsub()
        })
    }

    featureBinders += PendingFeature { s, colorsOnly ->
        if (!colorsOnly) {
            latestState = s
            hasOptimistic = false
            optimisticPosition = null
        }
        renderNow()
    }

    return holder
}
