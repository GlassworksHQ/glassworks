/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.IslandGrid
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun cssPx(n: Int) = if (n == 0) "0" else "${n}px"

/** HA's default `--ha-box-shadow-l` (`haStyle`, frontend 20261125.5): `0 6px 12px -3px …, 0 16px 32px -6px …`. */
private fun defaultFooterBoxShadow(dark: Boolean): String {
    val l1 = listOf(cssPx(0), cssPx(6), cssPx(12), cssPx(-3), if (dark) "#0006" else "#0000001f").joinToString(" ")
    val l2 = listOf(cssPx(0), cssPx(16), cssPx(32), cssPx(-6), if (dark) "#00000080" else "#0003").joinToString(" ")
    return "$l1, $l2"
}

/**
 * HA's sections view footer (`hui-view-footer.ts`, frontend 20261125.5), or null when the view has no footer card:
 * the card built in `grid` layout with `--ha-card-box-shadow: var(--ha-view-footer-box-shadow, var(--ha-box-shadow-l))`,
 * centered up to `max_width` (default 600 px), padded `8px 0 max(8px, safeBottom)` and capped at `25dvh`, pinned
 * sticky at `bottom: var(--row-gap)` by [SectionsViewLayout].
 */
internal fun VitroView.buildViewFooter(view: ViewConfig, ctx: VitroCardContext): ViewFooterLayout? {
    val card = view.footer.card ?: return null
    val vars = ctx.theme.vars
    fun dim(name: String, def: Float) = ThemeResolver.parseDimensionDp(vars[name], def)
    val rowHeight = dim("ha-section-grid-row-height", 56f)
    val rowGap = dim("ha-section-grid-row-gap", 8f)
    val shadowCss = vars["ha-view-footer-box-shadow"] ?: vars["ha-box-shadow-l"] ?: defaultFooterBoxShadow(ctx.theme.dark)
    val elevationDp = ThemeResolver.parseBoxShadowElevationDp(shadowCss)
    val extraVars = buildMap {
        put("ha-card-box-shadow", shadowCss)
        put("row-height", vars["ha-section-grid-row-height"] ?: "56px")
        put("row-gap", vars["ha-section-grid-row-gap"] ?: "8px")
        put("column-gap", vars["ha-section-grid-column-gap"] ?: "8px")
    }
    val cardCtx = VitroCardContext(
        ctx.session,
        ctx.scope.withTheme(ctx.theme.copy(cardElevationDp = elevationDp)).copy(cardVars = ctx.scope.cardVars + extraVars),
    )
    fun fitHeightCss(rowSize: Double?): Float? = rowSize?.let { r -> (r * (rowHeight + rowGap) - rowGap).toFloat().coerceAtLeast(0f) }
    val collapsible = card.type in HaGridSize.MUSHROOM_BASE_CARDS && card.raw.optBoolean("collapsible_controls") &&
        card.raw.optJSONObject("grid_options")?.has("rows") != true && card.raw.optJSONObject("layout_options")?.has("grid_rows") != true
    val planned = HaGridSize.of(card, stateForBuild(card), haConfig = ctx.haConfig(), missing = isMissing(card))
    val islandAnswered = IslandCardSizes.gridOptions(card.raw) != null
    val islandGrid = IslandGrid(
        if (collapsible && !islandAnswered) null else fitHeightCss(planned.rowSize),
        if (collapsible && !islandAnswered) null else planned.rowSize,
        12,
    )
    val built = buildCard(card, cardCtx, fillViewport = false, layout = "grid", islandGrid = islandGrid)
    (built as? CardSurface)?.drawOpaqueBoxShadow()
    val inIsland = collapsible && !islandAnswered && islandsIn(built).isNotEmpty()
    val size = when {
        built is ErrorCardView -> HaGridSize.of(card.copy(type = ErrorCardView.TYPE), stateForBuild(card), element = null)
        inIsland -> planned.copy(rows = null, rowSize = null)
        else -> planned
    }
    val cardView = wrapVisibility(card, built, cardCtx)
    val clarityIndex = view.allSections.sumOf { it.cards.size } + (if (view.header.card != null) 1 else 0)
    clarity?.cardBuilt(scheduler.buildingIndex, clarityIndex, card, cardView)
    cacheCardAsLayer(cardView, card, cardCtx)
    startCamerasEarly(cardView)
    val layout = ViewFooterLayout(
        context = context,
        card = cardView,
        maxWidthPx = (view.footer.maxWidth * dp).roundToInt().coerceAtLeast(0),
        padV = px(8f),
        fitHeightPx = fitHeightCss(size.rowSize)?.let { (it * dp).roundToInt() },
        viewportHeightPx = {
            when {
                measuredViewportHeightPx > 0 -> measuredViewportHeightPx
                else -> viewport.heightPx
            }
        },
    )
    (islandsIn(built).singleOrNull() as? WebIslandCardView)
        ?.takeIf { it.config.raw.toString() == card.raw.toString() }
        ?.let { island ->
            island.onGridOptions = { options ->
                val next = HaGridSize.of(card, stateForBuild(card), options, ctx.haConfig())
                val nextCss = fitHeightCss(next.rowSize)
                layout.fitHeightPx = nextCss?.let { (it * dp).roundToInt() }
                island.setGridSlot(IslandGrid(nextCss, next.rowSize, 12))
            }
        }
    val eid = card.entity
    if ((collapsible && !inIsland || HaGridSize.mushroomFollowsState(card) && islandsIn(built).isEmpty()) && built !is ErrorCardView && eid != null) {
        var current = size.rowSize
        fun update() {
            val next = HaGridSize.of(card, store[eid], haConfig = ctx.haConfig(), missing = isMissing(card)).rowSize
            if (next == current) return
            current = next
            layout.fitHeightPx = fitHeightCss(next)?.let { (it * dp).roundToInt() }
        }
        fun subscribe() = store.subscribe(eid) { _ -> post { cardView.runGuarded("update") { update() } } }
        var unsub: (() -> Unit)? = subscribe()
        cardView.endOnDrop {
            unsub?.invoke()
            unsub = null
        }
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (unsub == null) {
                    unsub = subscribe()
                    update()
                }
            }
            override fun onViewDetachedFromWindow(v: View) {
                unsub?.invoke()
                unsub = null
            }
        }.let { l ->
            cardView.addOnAttachStateChangeListener(l)
            if (cardView.isAttachedToWindow) l.onViewAttachedToWindow(cardView)
        }
    }
    return layout
}

/**
 * `hui-view-footer`'s `.wrapper` and `.container`: centers [card] up to [maxWidthPx], pads [padV] on top and
 * `max(padV, bottomInsetPx)` on the bottom, and caps the card height at `25dvh` (`fit-rows` when [fitHeightPx] is set).
 * Hidden (0 height, not laid out) while [card] is hidden (`:host([hidden]) { display: none !important }`).
 */
internal class ViewFooterLayout(
    context: Context,
    val card: View,
    val maxWidthPx: Int,
    private val padV: Int,
    fitHeightPx: Int?,
    private val viewportHeightPx: () -> Int,
) : ViewGroup(context) {
    var fitHeightPx: Int? = fitHeightPx
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    /** Edge-to-edge bottom safe area inset (`--safe-area-inset-bottom`): `padding-bottom: max(8px, safeBottom)`. */
    var bottomInsetPx: Int = 0
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    init {
        clipChildren = false
        clipToPadding = false
        addView(card)
    }

    /** `hui-view-footer`'s `_checkHidden`: hidden when the card is hidden. */
    fun shown(): Boolean = card.visibility == View.VISIBLE

    /** Sticky footer is already pinned in the viewport; never scroll the dashboard to its flow bottom. */
    override fun requestChildRectangleOnScreen(child: View, rectangle: Rect, immediate: Boolean): Boolean = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availW = MeasureSpec.getSize(widthMeasureSpec)
        if (!shown()) {
            card.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY))
            setMeasuredDimension(availW, 0)
            return
        }
        val boxW = min(availW, maxWidthPx)
        val maxCardH = (viewportHeightPx() * 0.25f).roundToInt().coerceAtLeast(0)
        val widthSpec = MeasureSpec.makeMeasureSpec(boxW, MeasureSpec.EXACTLY)
        val fit = fitHeightPx
        if (fit != null) {
            card.measure(widthSpec, MeasureSpec.makeMeasureSpec(min(fit, maxCardH), MeasureSpec.EXACTLY))
        } else {
            // Measure without a height limit first so cards with MATCH_PARENT background views
            // (media-control, alert) report their natural height instead of stretching to 25dvh.
            card.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (card.measuredHeight > maxCardH) {
                card.measure(widthSpec, MeasureSpec.makeMeasureSpec(maxCardH, MeasureSpec.EXACTLY))
            }
        }
        val cardH = min(card.measuredHeight, maxCardH)
        setMeasuredDimension(availW, padV + cardH + max(padV, bottomInsetPx))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (!shown()) return
        val availW = r - l
        val left = (availW - card.measuredWidth + 1) / 2
        val maxCardH = (viewportHeightPx() * 0.25f).roundToInt().coerceAtLeast(0)
        val cardH = min(card.measuredHeight, maxCardH)
        card.layout(left, padV, left + card.measuredWidth, padV + cardH)
    }
}
