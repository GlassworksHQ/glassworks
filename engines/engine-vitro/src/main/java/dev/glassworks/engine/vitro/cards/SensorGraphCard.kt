/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.VitroClock
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.ui.Inter

/**
 * Native Canvas sparkline / multi-series line graph for `custom:mini-graph-card`. HA's own `sensor` and
 * `history-graph` cards are drawn as HA draws them: [EntityCardView] with [GraphFooterView], and
 * [HistoryGraphCardView].
 */
class SensorGraphCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val titleView = graphLabel(ctx, 14f, ctx.theme.secondaryTextColor, Inter.MEDIUM)
    private val valueView = graphLabel(ctx, 24f, ctx.theme.primaryTextColor, Inter.LIGHT)
    private val chart = SparklineCanvasView(ctx.context, ctx.theme.primaryColor, ctx.theme.accentColor, ctx.theme.secondaryTextColor, ctx.now)

    // Declared before `init`, which sets them: an initializer after it would reset them.
    private var historyIds: List<String> = emptyList()
    private var historyHours = 24

    /** Bumped per history request and when the card stops showing: only the newest answer is drawn. */
    private var historyGeneration = 0

    /** The number of the last history read started, and of the newest one whose answer is on screen. */
    private var historyRequest = 0
    private var historyApplied = 0
    private val historyRefresh = Runnable { loadHistory() }

    init {
        val col = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(14f), ctx.px(14f), ctx.px(14f), ctx.px(12f))
        }
        val header = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val icon = MdiIconView(ctx.context)
        header.addView(titleView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(icon, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)))
        col.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(valueView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.px(4f) })
        val legend = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
        }
        col.addView(
            HorizontalScrollView(ctx.context).apply {
                isHorizontalScrollBarEnabled = false
                addView(legend, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(6f) },
        )
        col.addView(chart, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(72f)).apply { topMargin = ctx.px(8f) })
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val entityIds = buildList {
            config.entity?.let(::add)
            config.entities().forEach { if (it.isEntity && it.entity !in this) add(it.entity) }
        }
        val primaryId = entityIds.firstOrNull()
        val hours = config.raw.optInt("hours_to_show", 24).coerceIn(1, 168)

        if (primaryId != null) {
            observe(primaryId) { s ->
                // Resolved for the entity the graph names and its state: an entity on no registry entry is its
                // friendly name, as in HA.
                // mini-graph-card's renderName: `config.name || computeName(0)`, so an empty name falls back too.
                titleView.text = config.nameFor(primaryId, s)?.ifEmpty { null } ?: config.title ?: s?.friendlyName ?: primaryId
                valueView.text = s?.formattedState() ?: "…"
                icon.setIcon(MdiIcons.resolveIconName(config.icon, s), ctx.theme.primaryColor)
            }
        }
        if (entityIds.size > 1) buildLegend(legend, entityIds)

        if (entityIds.isNotEmpty()) {
            val showGraph = config.raw.optString("graph", "line") != "none"
            if (showGraph) {
                historyIds = entityIds
                historyHours = hours
                loadHistory()
            } else {
                chart.visibility = GONE
            }
            isClickable = true
            setOnClickListener { ctx.performAction(ActionConfig.parse(config.raw.optJSONObject("tap_action")), primaryId) }
            bindHoldAction(holdFor(config.raw, primaryId), primaryId)
            bindDoubleTapAction(ActionConfig.doubleTap(config.raw), primaryId)
        }
    }

    /**
     * Reads the graph's history and draws it; while the card shows, again every [HISTORY_REFRESH_MS] (HA's graphs
     * follow the history live), and once more when a hidden cached view shows again.
     */
    private fun loadHistory() {
        ctx.main.removeCallbacks(historyRefresh)
        if (historyIds.isEmpty()) return
        val ids = historyIds
        // Answers from this showing all count (a later read that fails doesn't discard an earlier one); hiding the
        // card bumps the generation, which drops the ones still on their way.
        val gen = historyGeneration
        // Reads can overlap (the refresh doesn't wait for a slow one): only an answer newer than the one on screen lands.
        val seq = ++historyRequest
        // The next read is set now, not when this one answers: a failed request (which answers nothing) mustn't stop
        // the refresh while the card shows.
        if (isAttachedToWindow && isShown) ctx.main.postDelayed(historyRefresh, HISTORY_REFRESH_MS)
        ctx.fetchHistory(ids, historyHours) { map ->
            // One slot per entity, empty when it has too little history, so each keeps its legend color.
            val series = ids.map { id -> map[id]?.takeIf { it.size >= 2 } ?: emptyList() }
            ctx.main.post {
                if (gen != historyGeneration || seq <= historyApplied) return@post
                historyApplied = seq
                chart.setSeries(if (series.all { it.isEmpty() }) emptyList() else series)
            }
        }
    }

    /** Whether the card showed the last time its visibility was looked at: only a hidden → shown change reloads. */
    private var historyShown = false

    /** Attached before: the constructor's read is long gone, and a return reads the history again at once. */
    private var attachedBefore = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        historyShown = isShown
        val again = attachedBefore
        attachedBefore = true
        if (historyIds.isNotEmpty() && isShown) {
            if (again) {
                // Back on screen: fresh history now (loadHistory sets the next refresh), not five minutes on.
                loadHistory()
            } else {
                ctx.main.removeCallbacks(historyRefresh)
                ctx.main.postDelayed(historyRefresh, HISTORY_REFRESH_MS)
            }
        }
    }

    override fun onDetachedFromWindow() {
        ctx.main.removeCallbacks(historyRefresh)
        // A read still on its way belongs to the showing that ended: it doesn't land.
        historyGeneration++
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isAttachedToWindow || historyIds.isEmpty()) return
        val shown = isShown
        if (shown == historyShown) return // attaching (already loaded by the constructor), or no change
        historyShown = shown
        if (shown) {
            loadHistory()
        } else {
            ctx.main.removeCallbacks(historyRefresh)
            historyGeneration++
        }
    }

    /** mini-graph-card's legend: a colored dot and name per series; tapping one opens its more-info. */
    private fun buildLegend(legend: LinearLayout, entityIds: List<String>) {
        legend.visibility = VISIBLE
        entityIds.forEachIndexed { idx, id ->
            val color = SparklineCanvasView.seriesColor(idx, ctx.theme.primaryColor, ctx.theme.accentColor)
            val item = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, ctx.px(4f), ctx.px(12f), ctx.px(4f))
                isClickable = true
                setOnClickListener { ctx.performAction(ActionConfig("more-info"), id) }
            }
            item.addView(View(ctx.context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                }
            }, LinearLayout.LayoutParams(ctx.px(8f), ctx.px(8f)).apply { marginEnd = ctx.px(6f) })
            // mini-graph-card's legend `span.ellipsis`: `overflow: hidden; text-overflow: ellipsis; white-space: nowrap`
            // (v0.13.0 src/style.js:390-394).
            val name = graphLabel(ctx, 12f, ctx.theme.secondaryTextColor, cut = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            item.addView(name)
            // mini-graph-card's computeName: the series' own `name`, else its friendly name, else its id.
            val row = config.entities().firstOrNull { it.isEntity && it.entity == id }
            observe(id) { s -> name.text = row?.nameFor(s)?.ifEmpty { null } ?: s?.friendlyName ?: id }
            legend.addView(item)
        }
    }

    private companion object {
        /** How often a shown graph reads its history again. */
        const val HISTORY_REFRESH_MS = 5 * 60_000L
    }
}

private class SparklineCanvasView(
    context: Context,
    primaryColor: Int,
    secondaryColor: Int,
    private val labelColor: Int,
    /** The card's clock (VitroCardContext.now): the time axis runs up to it. */
    private val now: () -> Long = VitroClock::now,
) : View(context) {
    private val dp = resources.displayMetrics.density
    private val colors = intArrayOf(primaryColor, secondaryColor, EXTRA_COLORS[0], EXTRA_COLORS[1])
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CardSurface.withAlpha(labelColor, 0.55f)
        textSize = 9f * dp
        textAlign = Paint.Align.LEFT
    }
    private var series: List<List<HistoryPoint>> = emptyList()

    // Built once per data or size change, never in onDraw: one line path per series, the first one's fill and its
    // gradient, and the min/max labels.
    private val linePaths = ArrayList<Path>()
    private val lineColors = ArrayList<Int>()
    private val fillPath = Path()
    private var hasFill = false
    private var minText = ""
    private var maxText = ""
    private var builtW = -1
    private var builtH = -1

    fun setSeries(data: List<List<HistoryPoint>>) {
        series = data
        builtW = -1
        invalidate()
    }

    private fun formatValue(v: Double): String =
        HaDisplay.formatFixed(v, if (kotlin.math.abs(v) >= 100.0 || v == Math.rint(v)) 0 else 1)

    private fun rebuild(w: Float, h: Float) {
        builtW = width
        builtH = height
        linePaths.clear()
        lineColors.clear()
        fillPath.reset()
        hasFill = false
        var minV = Double.POSITIVE_INFINITY
        var maxV = Double.NEGATIVE_INFINITY
        for (s in series) {
            for (p in s) {
                if (p.value < minV) minV = p.value
                if (p.value > maxV) maxV = p.value
            }
        }
        val span = (maxV - minV).takeIf { it > 1e-6 } ?: 1.0
        val padY = 4f * dp
        val usableH = (h - padY * 2f).coerceAtLeast(1f)
        // A time axis shared by every series, up to now as HA draws it; sample order only when a time is missing.
        var tMin = Double.POSITIVE_INFINITY
        var tMax = Double.NEGATIVE_INFINITY
        var timed = true
        for (s in series) for (p in s) {
            if (p.epochSec <= 0.0) timed = false
            if (p.epochSec < tMin) tMin = p.epochSec
            if (p.epochSec > tMax) tMax = p.epochSec
        }
        tMax = maxOf(tMax, now() / 1000.0)
        val tSpan = tMax - tMin
        if (tSpan <= 0.0) timed = false
        series.forEachIndexed { idx, pts ->
            if (pts.size < 2) return@forEachIndexed
            val color = colors[idx % colors.size]
            val linePath = Path()
            val n = pts.size
            var prevX = 0f
            var prevY = 0f
            for (i in 0 until n) {
                val x = if (timed) (((pts[i].epochSec - tMin) / tSpan).toFloat() * w) else (i.toFloat() / (n - 1).toFloat()) * w
                val norm = ((pts[i].value - minV) / span).toFloat()
                val y = h - padY - norm * usableH
                if (i == 0) {
                    linePath.moveTo(x, y)
                    if (idx == 0) { fillPath.moveTo(x, h); fillPath.lineTo(x, y) }
                } else {
                    // Smooth S-curve with horizontal tangents at each sample: no overshoot past min/max.
                    val midX = (prevX + x) / 2f
                    linePath.cubicTo(midX, prevY, midX, y, x, y)
                    if (idx == 0) fillPath.cubicTo(midX, prevY, midX, y, x, y)
                }
                prevX = x
                prevY = y
            }
            if (timed && prevX < w) {
                // The last state holds until now.
                linePath.lineTo(w, prevY)
                if (idx == 0) fillPath.lineTo(w, prevY) // the fill is series zero's alone
            }
            if (idx == 0) {
                fillPath.lineTo(w, h)
                fillPath.close()
                hasFill = true
                fillPaint.shader = LinearGradient(0f, 0f, 0f, h, CardSurface.withAlpha(color, 0.28f), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            }
            linePaths += linePath
            lineColors += color
        }
        minText = formatValue(minV)
        maxText = formatValue(maxV)
    }

    override fun onDraw(canvas: Canvas) {
        if (series.isEmpty() || width <= 4 || height <= 4) return
        val h = height.toFloat()
        if (builtW != width || builtH != height) rebuild(width.toFloat(), h)
        if (hasFill) canvas.drawPath(fillPath, fillPaint)
        for (i in linePaths.indices) {
            linePaint.color = lineColors[i]
            canvas.drawPath(linePaths[i], linePaint)
        }
        // Faint min/max labels in the left-hand corners.
        canvas.drawText(maxText, 2f * dp, labelPaint.textSize, labelPaint)
        canvas.drawText(minText, 2f * dp, h - 2f * dp, labelPaint)
    }

    companion object {
        private val EXTRA_COLORS = intArrayOf(0xFF4CAF50.toInt(), 0xFFE91E63.toInt())

        /** The line color of series [index], shared with the history-graph legend. */
        fun seriesColor(index: Int, primaryColor: Int, secondaryColor: Int): Int = when (index % 4) {
            0 -> primaryColor
            1 -> secondaryColor
            else -> EXTRA_COLORS[index % 4 - 2]
        }
    }
}

internal object MiniGraphCardSpec : CardSpec(
    type = "custom:mini-graph-card",
    build = { SensorGraphCardView(ctx, card) },
)
