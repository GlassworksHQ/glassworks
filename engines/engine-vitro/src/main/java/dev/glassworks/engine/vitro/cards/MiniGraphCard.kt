/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.HaRootVars
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.CardGate
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HoldsStill
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.whileShown
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Inter
import org.json.JSONObject
import dev.glassworks.engine.vitro.model.text
import kotlin.math.abs

private val T = Catalog("vitro")

/**
 * `custom:mini-graph-card` 0.13.0 drawn natively (kalkih/mini-graph-card, `src/main.js`, `src/style.js`): its header
 * (name and icon), the entities' states, the extrema, the legend, the graph ([MiniGraphChart], from [MiniGraphGraph])
 * and its bound labels, laid out in CSS px as the card's stylesheet places them ([MiniGraphLayout]). It reads each
 * entity's history with HA's WebSocket equivalent of the card's `GET /api/history/period`. `native-options.json` lists the options drawn here; any other sends the card to its island.
 */
class MiniGraphCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight, HoldsStill {
    private val mg = MiniGraphConfig(config.raw)
    private val colors = MiniGraphColors(mg, ::cssColor)

    /** Read off the main thread too, for a dense graph's colors. */
    private val cssVars by lazy { HaRootVars.of(ctx.theme.dark) + ctx.theme.vars }
    private val text = ctx.theme.primaryTextColor
    private val fs = mg.fontSize.toFloat()
    private val fh = mg.fontSizeHeader.toFloat()

    /** The entities' states, by index ([observe]). */
    private val states = arrayOfNulls<EntityState>(mg.entities.size)
    private var missingWarning: String? = null

    private val texts = MiniGraphStates(mg)
    private val attributes = mg.entities.indices.filter { mg.entities[it].showGraph && mg.entities[it].attribute != null }
        .groupBy { mg.entities[it].entity }
        .map { (id, indices) -> MiniGraphAttributeHistory(id, indices, mg, texts) }

    /** Off the main thread for a dense graph ([buildGraph]), so nothing here may touch it but that. */
    private val build = MiniGraphBuild(mg, colors)

    /** What a touch shows in place of the state, until the next one elsewhere ([MiniGraphTouch]). */
    private var tip: MiniGraphTip? = null

    /** The card was touched last: a browser then hovers it, which shows its `hover` points and labels (`style.js:25-40`). */
    private var hovered = false

    private val layout = MiniGraphLayout(ctx, mg)
    /** Its rows before rounding, and the graph's shape in the cell's exact width (#3469); NaN with no exact width. */
    override val exactHeightPx: Float
        get() = if (actionsBlocked) Float.NaN else ExactOrigin.exactWidthOf(this)?.let { layout.exactHeightPx(it - paddingLeft - paddingRight) + paddingTop + paddingBottom } ?: Float.NaN

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        layout.graphReachesDown(bottom - top - measuredHeight)
    }

    private val name = layout.text(1.2f * fh, text, Inter.MEDIUM, 1.6f, cut = true)
    private val icon = MdiIconView(ctx.context)
    private val primary = StateViews(0)
    private val secondary: List<StateViews> = mg.entities.indices.drop(1).filter { mg.entities[it].showState }.let { shown ->
        shown.map { StateViews(it, if (shown.size > 1) MiniGraphLayout.SMALL else 1f, dotted = shown.size > 1) }
    }
    private val chart = MiniGraphChart(ctx.context, ctx.theme.backgroundColor, mg.height)
    private val legend = ArrayList<MiniGraphLayout.LegendItem>()
    private val info = ArrayList<MiniGraphLayout.InfoItem>()
    private val labels = layout.Labels(ctx.theme.backgroundColor, 0.15f * fs + 8.5f)
    private val labelsSecondary = layout.Labels(ctx.theme.backgroundColor, 0.15f * fs + 8.5f)

    /** One entity's state: an indicator, the value and its unit (`renderState`, `main.js:287-313`). */
    private inner class StateViews(val index: Int, scale: Float = 1f, dotted: Boolean = index == 0) {
        val value: TextView = layout.text(2.4f * scale * fs, text, Inter.LIGHT, 1.2f, cut = true)
        val uom: TextView = layout.text(1.4f * scale * fs, text, Inter.REGULAR, 1.6f, cut = true).apply { alpha = 0.6f }

        /** A lone secondary state has none (`:only-child svg { display: none }`, `style.js:189-191`). */
        val indicator: MiniGraphLayout.Dot? = if (dotted && mg.entities.any { it.showIndicator }) MiniGraphLayout.Dot(ctx.context) else null

        /** Another entity's state is one control, its value, unit and dot together; between two of them a tap is the card's. */
        val hit: View? = if (index == 0) null else View(ctx.context).apply {
            for (tv in listOf(value, uom)) tv.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setGuardedClickListener { tap(mg.entities[index].entity) }
        }

        /** `.state__time` (`style.js:219-229`): the touched interval's times. */
        val under: TextView? = if (index == 0) layout.text(MiniGraphLayout.UNDER, text, Inter.MEDIUM, 1.6f).apply { alpha = 0.75f; visibility = GONE } else null
    }

    // History reads: the newest answer per entity wins, and one that comes back after the card stopped showing doesn't.
    @Volatile private var historyGeneration = 0
    private val historyRequest = IntArray(mg.entities.size)
    private val historyApplied = IntArray(mg.entities.size)
    private val history = arrayOfNulls<List<HistoryPoint>>(mg.entities.size)

    /** A graph is being worked out, and a history that came meanwhile wants another. */
    private var building = false
    private var buildAgain = false

    /** A history came and its graph isn't drawn yet: a card hidden meanwhile draws it when it's back. */
    private var undrawn = false
    private val changedSeries = BooleanArray(mg.entities.size)
    private var stateReadAt = Long.MAX_VALUE
    private var stateReadAllowedAt = 0L
    private val historyRefresh = Runnable { loadHistory(changesOnly = stateReadAt < lastReadAt + HISTORY_REFRESH_MS) }

    /**
     * When the last read started ([VitroCardContext.now]), so a card that resumes reads only once a refresh is due.
     * Declared before `init`, whose read sets it: an initializer after `init` would run later and reset it to 0, and the
     * card's first resume would then read again at once.
     */
    private var lastReadAt = 0L

    /** It has been hidden for a while: an answer on its way says nothing any more, and it reads anew when it shows. */
    private var left = false

    // style.js:49–53. ha-card[group] beats a plain ha-card, but yields to card-mod's !important.
    override fun withOwnCss(style: String?): String? =
        if (mg.group && style != null) "$style\n$GROUP_STYLE" else style

    init {
        if (mg.group) applyStyleCss(GROUP_STYLE)
        layout.header = if (mg.showName || mg.showIcon) MiniGraphLayout.Header(if (mg.showName) name else null, if (mg.showIcon) icon else null) else null
        layout.primary = if (mg.showState) MiniGraphLayout.StateRow(primary.indicator, primary.value, primary.uom, primary.under) else null
        layout.secondary = if (mg.showState) secondary.map { MiniGraphLayout.StateRow(it.indicator, it.value, it.uom, hit = it.hit) } else emptyList()
        layout.chart = chart
        layout.labels = if (mg.labelsDrawn) labels else null
        layout.labelsSecondary = if (mg.labelsSecondaryDrawn) labelsSecondary else null
        chart.pointsShown = mg.pointsVisible
        chart.onTap = ::tapGraph
        layout.addAll()
        showLabels()
        // The extrema's lines keep their room until their states are read, so the card doesn't grow then.
        if (mg.extremaEntity >= 0) showExtrema(null)
        addView(layout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        buildLegend()
        // An attribute read can span several days. Until the first complete reply, even after a failed slice,
        // main.js:329–346 still shows the loading indicator.
        if (attributes.isNotEmpty()) showSpinner()

        mg.entities.forEachIndexed { i, e ->
            observe(e.entity) { s ->
                val changed = if (e.attribute == null) states[i]?.state != s?.state else states[i] != s
                states[i] = s
                if (s == null || missingWarning != null) updateWarning()
                render()
                // main.js:57-82,905-910 queues the changed series for one second. Space out reads
                // on a busy panel, keeping the first deadline so new changes can't postpone it.
                if (changed && s != null && e.showGraph && lastReadAt != 0L) {
                    changedSeries[i] = true
                    if (stateReadAt == Long.MAX_VALUE) {
                        // It hears this only as it's back from the shelf: on screen it would have read by now.
                        val late = ctx.whileShown.isShelved && !left
                        stateReadAt = if (late) ctx.now() else maxOf(ctx.now() + STATE_READ_DELAY_MS, stateReadAllowedAt)
                        scheduleHistory()
                    }
                }
            }
        }
        isClickable = true
        setGuardedClickListener { tap(mg.tapAction.text("entity") ?: mg.entities.firstOrNull()?.entity) }
        for (tv in listOf(primary.value, primary.uom)) {
            // The card says the main state itself: TalkBack would read it three times, in pieces (#4059).
            tv.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            tv.setGuardedClickListener { tap(mg.entities.firstOrNull()?.entity) }
        }
        // As it's built, each time it's back on the page, and each time its conditions let it show again. Out of sight on
        // the page it reads as it comes into it ([onVisibilityChanged], [onPausedChanged]): a kept view that comes back
        // doesn't make all its graphs read at once.
        renewing {
            ctx.whileShown.eachTime {
                if (isAttachedToWindow && (!isShown || paused)) return@eachTime
                left = false
                loadHistory()
            }
        }
    }

    /** handleClick.js: the card's `tap_action` for [entityId]; mini-graph-card runs no hold or double tap. */
    private fun tap(entityId: String?) {
        if (actionsBlocked) return
        val a = mg.tapAction
        val action = when (a.optString("action", "more-info")) {
            "more-info" -> ActionConfig("more-info")
            // A path, url or service left empty (JSON null) is none, never the text "null" (#1659).
            "navigate" -> a.text("navigation_path")?.let { ActionConfig("navigate", navigationPath = it) }
            "url" -> a.text("url")?.let { ActionConfig("url", urlPath = it) }
            "call-service" -> a.text("service")?.let { ActionConfig("call-service", service = it, serviceData = a.optJSONObject("service_data") ?: JSONObject()) }
            else -> null
        } ?: return
        ctx.performAction(action, entityId)
    }

    private fun buildLegend() {
        val shown = mg.visibleEntities.filter { mg.entities[it].showLegend }
        if (shown.size <= 1 || !mg.showLegend) return
        for (i in shown) {
            val item = layout.legendItem(fs, text)
            val id = mg.entities[i].entity
            // main.js:378–385 binds the whole item, including the dot. Keep one TalkBack stop on the name.
            item.hit.setGuardedClickListener { item.text.callOnClick() }
            VitroAccess.notAControl(item.hit)
            item.text.setGuardedClickListener {
                // TalkBack activates it with no touch on the card: the time it shows for starts here as well.
                hover()
                // Its own state while it's touched (`mouseenter`, main.js:386), under what the tap opens.
                show(MiniGraphTip(i, -1, Double.NaN, current(i), "Current"))
                tap(id)
            }
            item.index = i
            legend += item
        }
        layout.legend = legend
    }

    /** A CSS color as the card's page resolves it (`var(--accent-color)`, CSS's names, `#hex`, `rgb()`). */
    private fun cssColor(raw: String): Int? {
        val v = raw.trim()
        when (CssVarCalls.singleName(v)) {
            "accent-color" -> return ctx.theme.accentColor
            "primary-color" -> return ctx.theme.primaryColor
        }
        if (v.equals("currentColor", ignoreCase = true)) return text
        ButtonCardCss.color(v, cssVars)?.let { return it }
        // The page draws a real color for `color-mix()` and the like; black, as for one nobody sets, could vanish on a dark card.
        return ctx.theme.accentColor.takeIf { MiniGraphCompat.unreadColor(ThemeResolver.resolveValue(v, cssVars, 0)) }
    }

    /** `computeName(i)` (`main.js:695-699`): the entity's own `name`, else its friendly name, else its id. */
    private fun computeName(i: Int): String {
        val e = mg.entities[i]
        return e.name ?: (states[i]?.attributes?.get("friendly_name") as? String)?.ifEmpty { null } ?: states[i]?.entityId ?: e.entity
    }

    /** `computeUom(i)` (`main.js:710-724`). */
    private fun computeUom(i: Int): String =
        mg.entities[i].unit ?: mg.unit ?: if (mg.entities[i].attribute != null) "" else
            (states[i]?.attributes?.get("unit_of_measurement") as? String).orEmpty()

    private fun current(i: Int): Any? {
        val state = states.getOrNull(i) ?: return null
        val path = mg.entities[i].attribute ?: return state.state
        return path.read(state.attributes)
    }

    private fun stateText(raw: Any?): String = texts.text(raw, HaLocale.current.language)
    private fun valueText(value: Double): String = texts.text(value, HaLocale.current.language)

    /** The tip of a legend's name is a state, a bar's or a point's a value. */
    private fun tipText(t: MiniGraphTip) = if (t.point < 0) stateText(t.state) else valueText(t.value)
    private fun tipColor(t: MiniGraphTip) = if (t.point < 0) colors.of(t.state, t.entity) else colors.of(t.value, t.entity)

    /** `setTooltip` (`main.js:565-600`) for the touched bar or point, or none where a tap found neither (`mouseout`). */
    private fun tapGraph(hit: MiniGraphChart.Hit?) {
        if (hit == null) return show(null)
        val zone = HaLocale.deviceTimeZone()
        val span = MiniGraphTip.interval(mg, hit.interval, ctx.now(), zone.toZoneId())
        fun time(ms: Long) = MiniGraphTip.time(mg, ms, HaLocale.current.language, zone)
        show(MiniGraphTip(hit.series.entity, hit.at, hit.value, null, "${time(span.first)} - ${time(span.last)}"))
    }

    private fun show(t: MiniGraphTip?) {
        if (t == null && tip == null) return
        tip = t
        chart.touched(t?.entity ?: -1, t?.point ?: -1)
        render()
    }

    /** A finger lifted where it went down on the card: the browser's `:hover`, which stays there until the next touch. */
    private fun hover() {
        MiniGraphTouch.show(this)
        removeCallbacks(untouched)
        postDelayed(untouched, Attention.AWAY_MS)
        if (hovered) return
        hovered = true
        chart.pointsShown = mg.pointsDrawn
        showLabels()
    }

    /**
     * Back to the state now: after a touch elsewhere, when the card goes off the screen, and once nobody has touched it for a
     * minute. The card has no such minute; on a wall, whoever looks next must see the state, not what somebody left.
     */
    internal fun clearTouch() {
        removeCallbacks(untouched)
        MiniGraphTouch.gone(this)
        show(null)
        if (!hovered) return
        hovered = false
        chart.pointsShown = mg.pointsVisible
        showLabels()
    }

    override fun holdStill() { removeCallbacks(untouched) }

    private val untouched = guardedRunnable("untouched") { clearTouch() }

    /** The bounds' labels are drawn always or while the card is touched, and wholly opaque then (`style.js:25-40`, `333`). */
    private fun showLabels() {
        if (layout.spinner != null) return
        labels.alpha = if (hovered) 1f else 0.75f
        labelsSecondary.alpha = labels.alpha
        labels.visibility = if (hovered || mg.labelsVisible) VISIBLE else INVISIBLE
        labelsSecondary.visibility = if (hovered || mg.labelsSecondaryVisible) VISIBLE else INVISIBLE
    }

    private var touchX = 0f
    private var touchY = 0f

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (actionsBlocked) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchX = ev.x
                touchY = ev.y
                MiniGraphTouch.on(this)
            }
            MotionEvent.ACTION_UP -> {
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                if (abs(ev.x - touchX) <= slop && abs(ev.y - touchY) <= slop) runGuarded("touch") {
                    hover()
                    // `mouseout`: the graph and a legend's name say themselves what a tap on them shows.
                    if (!layout.showsByTouch(ev.x, ev.y)) show(null)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /** main.js:178-212 renders a hui-warning in place of the entire card. Wait for HA's
     * snapshot before calling a series missing; "unavailable" is still a real entity. */
    private fun updateWarning() {
        val missing = mg.entities.filter { ctx.store.isMissing(it.entity) }
        val warning = if (missing.isEmpty()) null else missing.joinToString("\n", prefix = "mini-graph-card\n") {
            T("vitro.error.entity_unavailable", "entity" to it.entity)
        }
        if (warning == missingWarning) return
        if (missingWarning != null) showEntityNotFound(false)
        missingWarning = warning
        if (warning != null) {
            showEntityNotFound(true, warning)
            contentDescription = null
            clearTouch()
        }
    }

    /** Everything that follows the states and the [tip]: the texts, the adaptive colors and the legend's dots. */
    private fun render() {
        if (actionsBlocked) return
        val s0 = states.getOrNull(0)
        val t = tip
        val i0 = t?.entity ?: 0
        // `this.color`: the shown entity's color for its shown value (`shouldUpdate`, main.js:150-159).
        val color0 = t?.let(::tipColor) ?: colors.of(current(0), 0)
        val value0 = t?.let(::tipText) ?: stateText(current(0))
        val name0 = if (t != null) computeName(i0) else mg.name ?: computeName(0)
        // The card is one control (its tap): TalkBack reads its name and state even when it shows neither, and a touched
        // value with its times.
        if (mg.entities.isNotEmpty()) {
            val label = "$name0, $value0 ${computeUom(i0)}".trimEnd() + t?.let { ", ${it.under}" }.orEmpty()
            if (contentDescription?.toString() != label) contentDescription = label
        }
        if (mg.showName) {
            setText(name, name0)
            name.setTextColor(if (mg.nameAdaptiveColor && colors.known(i0)) color0 else text)
            name.alpha = if (mg.nameAdaptiveColor) 1f else 0.65f
        }
        if (mg.showIcon) icon.setIcon(MiniGraphStates.icon(mg.icon, s0), when {
            !mg.iconAdaptiveColor -> ctx.theme.stateIconColor
            colors.known(i0) -> color0
            // Invalid inline color leaves .icon's rule in force. An unresolved var() instead inherits the text color.
            colors.invalidPaint(i0) -> ctx.theme.stateIconColor
            else -> text
        })
        for (sv in listOf(primary) + secondary) {
            val main = sv === primary
            val i = if (main) i0 else sv.index
            val color = if (main) color0 else colors.of(current(i), i)
            setText(sv.value, if (main) value0 else stateText(current(i)))
            setText(sv.uom, computeUom(i))
            val c = if (mg.entities.getOrNull(i)?.stateAdaptiveColor == true && colors.known(i)) color else text
            sv.value.setTextColor(c)
            sv.uom.setTextColor(c)
            // An empty one keeps its place and isn't a control: a door has no unit to tap.
            for (tv in listOf(sv.value, sv.uom)) tv.visibility = if (tv.text.isEmpty()) INVISIBLE else VISIBLE
            sv.hit?.let { hit ->
                val label = "${computeName(i)}, ${sv.value.text} ${sv.uom.text}".trimEnd()
                if (hit.contentDescription?.toString() != label) hit.contentDescription = label
            }
            sv.indicator?.let { it.color = color; it.visibility = if (mg.entities[i].showIndicator) VISIBLE else GONE }
            sv.under?.let {
                it.visibility = if (t == null) GONE else VISIBLE
                it.setTextColor(c)
                setText(it, t?.under.orEmpty())
            }
        }
        for (item in legend) {
            setText(item.text, computeName(item.index))
            item.dot.color = colors.of(current(item.index), item.index)
        }
        layout.requestLayout()
    }

    private fun setText(tv: TextView, value: String) {
        if (tv.tag == value) return
        tv.tag = value
        tv.text = value
        layout.lineBoxOf(tv)
    }

    /**
     * Reads each graphed entity's history (`updateEntity`, `main.js:905-1008`), one request per entity as the card's
     * REST reads are; while the card shows and is drawn, again every [HISTORY_REFRESH_MS], and once more when it
     * shows again. A card in a hidden cached view or culled out of the drawn band ([paused]) doesn't read on a timer.
     */
    private fun loadHistory(changesOnly: Boolean = false) {
        // Hidden by its conditions: it reads as it shows.
        if (!ctx.whileShown.now) return
        val gen = historyGeneration
        if (changesOnly) stateReadAllowedAt = ctx.now() + STATE_READ_INTERVAL_MS
        else lastReadAt = ctx.now()
        stateReadAt = Long.MAX_VALUE
        scheduleHistory()
        for (group in attributes) {
            val first = group.indices.first()
            if (changesOnly && group.indices.none { changedSeries[it] } || ctx.store.isMissing(mg.entities[first].entity)) continue
            for (i in group.indices) changedSeries[i] = false
            val seq = ++historyRequest[first]
            group.read(ctx, windowEnd(), history.copyOf(), { gen == historyGeneration && seq > historyApplied[first] }) { series ->
                historyApplied[first] = seq
                for ((i, pts) in series) if (pts.isNotEmpty() || history[i] == null) history[i] = pts
                applyHistory()
            }
        }
        mg.entities.forEachIndexed { i, e ->
            if (e.attribute != null || !e.showGraph || changesOnly && !changedSeries[i] || ctx.store.isMissing(e.entity)) return@forEachIndexed
            changedSeries[i] = false
            val seq = ++historyRequest[i]
            val read = { map: Map<String, List<HistoryPoint>> ->
                val pts = map[e.entity].orEmpty()
                ctx.main.post {
                    if (gen != historyGeneration || seq <= historyApplied[i]) return@post
                    historyApplied[i] = seq
                    // The card keeps the graph it has when an answer holds no state it can draw (main.js:994).
                    if (pts.isNotEmpty() || history[i] == null) history[i] = pts
                    applyHistory()
                }
                Unit
            }
            val grouped = mg.groupBy == "date" || mg.groupBy == "hour"
            if (mg.stateMap.isNotEmpty()) {
                ctx.fetchStateHistory(e.entity, mg.hours.toInt(), if (grouped) windowEnd() else null, texts::number) { pts -> read(mapOf(e.entity to pts)) }
                return@forEachIndexed
            }
            // A graph up to now reads a minute past it, so a panel whose clock is behind Home Assistant's still gets the
            // newest change; a day's or an hour's window ends where the card's does.
            if (grouped) ctx.fetchHistoryUntil(listOf(e.entity), mg.hours.toInt(), windowEnd(), read)
            else ctx.fetchHistory(listOf(e.entity), mg.hours.toInt(), read)
        }
    }

    /** Where the graph's window ends: now, or the next midnight or hour in the browser's zone. */
    private fun windowEnd(): Long = MiniGraphData.windowEnd(mg.groupBy, ctx.now(), HaLocale.deviceTimeZone().toZoneId())

    private fun showSpinner() {
        if (layout.spinner == null) layout.spinner = HaSpinner(ctx, MiniGraphLayout.SPINNER).apply { restsWhenAway = true }
    }

    /** Draws the histories once every graphed entity's is in (`renderGraph` waits for them all, `main.js:330-334`). */
    private fun applyHistory() {
        val graphed = mg.visibleEntities
        if (graphed.any { history[it] == null }) return
        if (graphed.any { history[it]!!.isEmpty() }) {
            if (history.getOrNull(mg.extremaEntity).isNullOrEmpty()) layout.info = emptyList()
            showSpinner()
            return
        }
        if (layout.spinner != null) {
            layout.spinner = null
            showLabels()
        }
        buildGraph()
    }

    /** `updateData` (`main.js:772-823`): on the main thread for a light graph, else on the graphs' own ([GraphWork]). */
    private fun buildGraph() {
        undrawn = true
        if (building) { buildAgain = true; return }
        val read = history.copyOf()
        val end = windowEnd().toDouble()
        if (!MiniGraphBuild.heavy(mg, read)) {
            build.run(read, end) { true }?.let(::draw)
            return
        }
        building = true
        val gen = historyGeneration
        GraphWork.run(ctx.main, { runCatching { build.run(read, end) { historyGeneration == gen } } }) { result ->
            building = false
            runGuarded("graph") {
                // A run nobody waits for any more, or one a newer history overtook, isn't drawn; a failed one fails the card.
                val again = buildAgain
                buildAgain = false
                if (again) buildGraph() else result.getOrThrow()?.takeIf { historyGeneration == gen }?.let(::draw)
            }
        }
    }

    private fun draw(r: MiniGraphBuild.Result) {
        undrawn = false
        chart.setGraph(r.series, mg.height, mg.lineWidth, mg.showFill, mg.fade)
        // `renderLabels` draws an axis' labels only when a visible entity is on it (main.js:602-620).
        val visible = mg.visibleEntities
        if (visible.any { !mg.entities[it].secondary }) labels.set(valueText(r.bound[1]), valueText(r.bound[0]))
        if (visible.any { mg.entities[it].secondary }) labelsSecondary.set(valueText(r.boundSecondary[1]), valueText(r.boundSecondary[0]))
        r.extrema?.let(::showExtrema)
        render()
    }

    /** `updateExtrema` (`main.js:1021-1037`): entity 0's lowest, mean and highest state over the window, with times; blank lines without [ex]. */
    private fun showExtrema(ex: MiniGraphData.Extrema?) {
        val uom = computeUom(0)
        val zone = HaLocale.deviceTimeZone()
        fun time(p: HistoryPoint) = MiniGraphTip.time(mg, (p.epochSec * 1000).toLong(), HaLocale.current.language, zone)
        // `${computeState(state)} ${computeUom(0)}`: the space stays when the unit is empty.
        fun line(v: Double) = "${valueText(v)} $uom".trimEnd()
        val none = Triple(BLANK, BLANK, BLANK)
        val entries = buildList {
            if (mg.showExtrema) add(ex?.let { Triple("min", line(it.min.value), time(it.min)) } ?: none)
            if (mg.showAverage) add(ex?.let { Triple("avg", line(it.avg), "") } ?: none)
            if (mg.showExtrema) add(ex?.let { Triple("max", line(it.max.value), time(it.max)) } ?: none)
        }
        if (info.isEmpty()) entries.forEach { _ -> info += layout.infoItem(fs, text) }
        if (layout.info.isEmpty()) layout.info = info
        entries.forEachIndexed { k, (type, value, t) ->
            val item = info[k]
            // `text-transform: capitalize` (style.js:380).
            setText(item.type, HaFormat.capitalize(type))
            setText(item.value, value)
            setText(item.time, t)
        }
    }

    /** No answer still on its way counts any more: with one, the card reads again as soon as it's back. */
    private fun dropReads() {
        historyGeneration++
        if (historyRequest.indices.any { historyRequest[it] != historyApplied[it] }) lastReadAt = 0
    }

    private var historyShown = false
    private val leave = Runnable {
        left = true
        dropReads()
    }

    /**
     * Hidden (a cached view not shown) or culled: the refresh stops, and an answer already on its way still lands. On
     * resume it reads at once if a refresh came due meanwhile, else when it does, so a card scrolled in and out of the
     * drawn band doesn't read its history each time.
     */
    private fun scheduleHistory() {
        ctx.main.removeCallbacks(historyRefresh)
        if (paused || !isAttachedToWindow || !isShown) return
        val wait = minOf(lastReadAt + HISTORY_REFRESH_MS, stateReadAt) - ctx.now()
        if (wait <= 0) historyRefresh.run() else ctx.main.postDelayed(historyRefresh, wait)
    }

    override fun onPausedChanged(paused: Boolean) {
        if (paused) clearTouch()
        if (!paused && isAttachedToWindow && isShown && left) {
            left = false
            return loadHistory()
        }
        scheduleHistory()
        if (!paused && isAttachedToWindow && isShown && undrawn) buildGraph()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        historyShown = isShown
        scheduleHistory()
    }

    override fun onDetachedFromWindow() {
        ctx.main.removeCallbacks(historyRefresh)
        ctx.main.removeCallbacks(leave)
        left = true
        clearTouch()
        dropReads()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isAttachedToWindow) return
        val shown = isShown
        if (shown == historyShown) return
        historyShown = shown
        ctx.main.removeCallbacks(leave)
        if (!shown) {
            ctx.main.removeCallbacks(historyRefresh)
            clearTouch()
            left = false
            ctx.main.postDelayed(leave, CardGate.KEEP_MS)
        } else if (!paused) {
            // Back at once: its history is as it was, and is read again when it's due.
            if (left) loadHistory() else onPausedChanged(paused = false)
        }
    }

    private companion object {
        // Spell out the style so the border reader cascades width, style and color separately.
        const val GROUP_STYLE = "ha-card{box-shadow:none;border:none;border-style:none;padding:0}"

        /** A line's worth of nothing. */
        const val BLANK = "\u00A0"

        /** How often a shown graph reads its history again. */
        const val HISTORY_REFRESH_MS = 5 * 60_000L

        const val STATE_READ_DELAY_MS = 1_000L
        const val STATE_READ_INTERVAL_MS = 15_000L
    }
}

internal object MiniGraphCardSpec : CardSpec(
    type = "custom:mini-graph-card",
    // HA fixes the grid slot's height, while the card itself keeps its natural height (style.js:4–15).
    build = { OwnHeightSlot.of(ctx, card, MiniGraphCardView(ctx, card)) },
    // `getCardSize() { return 3; }` (main.js:1075-1077).
    masonry = MasonrySize.Static { 3 },
    configError = { MiniGraphCompat.refused(raw) },
    optionCheck = { MiniGraphCompat.check(raw, reasons) },
)
