/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.energy.EnergyRequests
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.panels.AskWhenBack
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.whileShown
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import kotlin.math.max
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.WaitingRoom

/**
 * HA's `statistic` card (`hui-statistic-card`): the entity card's layout (the name, 16 px medium and secondary, on a
 * 40 px line with the icon right of it; the value at 28 px with its unit at 16 px on one baseline) showing one
 * statistic of the entity or external statistic over its `period`: `recorder/statistic_during_period`'s `stat_type`
 * (`change`, `max`, `mean`, `min`), fetched again every five minutes. A blank value until it answers, from January with room for one; `?` when it has
 * no value, HA's error in place of the card when the call fails. With `energy_date_selection` it's the statistic over the
 * energy dashboard's period instead, read again with each of its updates ([EnergyFeed]). The card opens more-info, except for an external
 * statistic (an id with `:`).
 */
class StatisticCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val raw = config.raw
    private val statisticId = config.entity.orEmpty()
    private val external = ':' in statisticId
    /** `--ha-font-size-l`, the name's and the unit's. */
    private val largeCss = ctx.pageSize(PageSize.L)
    private val nameView = smallText(ctx, largeCss, ctx.secondaryInk, ctx.pageWeight(PageWeight.MEDIUM)).apply { gravity = Gravity.CENTER_VERTICAL }
    private val iconView = MdiIconView(ctx.context)
    private val valueCss = ctx.pageSize(PageSize.XXXL)
    private val valueView = smallText(ctx, valueCss, ctx.cardInk)
    private val unitView = smallText(ctx, largeCss, ctx.secondaryInk)
    private val body = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    // On error HA returns ha-alert instead of ha-card. Its message inherits the host's color.
    private fun alertInk() = ctx.scope.hostInk?.invoke() ?: ctx.theme.hostText
    private val error = smallText(ctx, ctx.pageSize(PageSize.M), alertInk()).apply {
        maxLines = 3
        visibility = GONE
        val p = ctx.px(16f)
        setPadding(p, p, p, p)
    }
    private var metadata: JSONObject? = null

    /** What the last fetch gave: null before it answered, NaN for HA's `null` (shown as `?`). */
    internal var value: Double? = null
        private set
    private var running = false

    /** `!_statisticLoaded`, from January: HA's "000" has the number's room until the first answer, an error's too. */
    private var firstRead = HaRelease.hasReported(HaChange.CARD_READ_SPACE, ctx.haConfig())
    internal val standIn: View get() = valueView
    internal override val room = WaitingRoom(this) { valueView }

    /** `energy_date_selection`: the energy collection's period, from its first data while the card follows it. */
    private var energyPeriod: JSONObject? = null
    private val energy = if (!truthy(raw.opt("energy_date_selection"))) null else EnergyFeed(ctx, EnergyFeed.key(ctx, config)) { d ->
        guarded("energy") {
            // The period's last day ends at 23:59:59.999, which `statistic_during_period` would read an hour short.
            val end = d.end?.let { if (it % 1000 == 999L) it + 1 else it }
            energyPeriod = if (end == null) null else JSONObject().put("start_time", EnergyRequests.isoString(d.start)).put("end_time", EnergyRequests.isoString(end))
            fetch()
            // An entity Home Assistant has no state for any more, or an answer that never came.
            if (metadata == null && ctx.store[statisticId] == null) fetchMetadata()
        }
    }

    /**
     * The value is read again every five minutes while attached. It waits while the card does ([paused]), and reads at
     * once on resume if five minutes went by meanwhile.
     */
    private val refetch = PausableTimer(ctx.main) {
        // Hidden by its conditions: it reads as it shows again.
        if (ctx.whileShown.now) fetch()
        scheduleRefetch()
    }

    init {
        ctx.onColors(this) {
            nameView.setTextColor(ctx.secondaryInk)
            unitView.setTextColor(ctx.secondaryInk)
            valueView.setTextColor(ctx.cardInk)
            error.setTextColor(alertInk())
            iconView.tintColor = ctx.iconInk
        }
        for (t in listOf(nameView, valueView, unitView)) (t as? GeckoCutText)?.pageParagraph = true
        val header = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(16f), ctx.px(8f), ctx.px(16f), 0)
            addView(nameView, LinearLayout.LayoutParams(0, ctx.px(40f), 1f))
            addView(iconView, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)))
        }
        body.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val info = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = true
            setPadding(ctx.px(16f), 0, ctx.px(16f), ctx.px(16f))
            addView(valueView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(unitView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(4f) })
        }
        lineBox(valueView, valueCss)
        lineBox(unitView, largeCss)
        // `ha-card { height: 100%; flex-direction: column; justify-content: space-between }`: in a taller slot (a
        // sections grid's two rows) the value sits at the bottom.
        body.addView(View(ctx.context), LinearLayout.LayoutParams(0, 0, 1f))
        body.addView(info, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = -ctx.px(4f) })
        addView(body, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(error, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (!external) {
            isClickable = true
            setGuardedClickListener { ctx.openMoreInfo(statisticId) }
            VitroAccess.role(this, A11yRole.BUTTON)
        }
        if (statisticId.isNotEmpty() && !external) observe(statisticId) { render() } else render()
        // What HA's card names a statistic without a state by: on the energy period too, where whether it asks depends on
        // which of its scripts came first. The statistic itself is read there once the collection has its period.
        if (energy == null || external) renewing { ctx.whileShown.eachTime { if (metadata == null) fetchMetadata() } }
        // Read again each time it's back on the page too (a layout that moved the card), as HA does on reconnect.
        if (energy == null) renewing { ctx.whileShown.eachTime(::fetch) }
        // Back from the shelf as well, as a card built now would: the day may be another by then. The value stays until it's here.
        if (energy == null) renewing {
            ctx.whileShown.onUnshelved {
                if (ctx.whileShown.now) fetch()
                scheduleRefetch() // also hidden by its conditions: the next ones go on from here
            }
        }
        renewing { { back.cancel() } }
        if (firstRead) renewing { room.follow { firstRead } }
    }

    private fun lineBox(tv: TextView, cssPx: Float) {
        val fm = tv.paint.fontMetrics
        val half = ((1.2f * cssPx * ctx.dp * ctx.theme.fontScale - (fm.descent - fm.ascent)) / 2f).coerceAtLeast(0f).toInt()
        tv.setPadding(0, half, 0, half)
    }

    /** The `period` HA sends: the config's object, else `{calendar: {period: month}}` when it has none. */
    internal fun periodFields(msg: JSONObject) {
        energyPeriod?.let { return msg.put("fixed_period", it).let { } }
        val period = raw.optJSONObject("period") ?: JSONObject().put("calendar", JSONObject().put("period", "month"))
        period.optJSONObject("fixed_period")?.let { fp ->
            msg.put("fixed_period", JSONObject().apply {
                fp.opt("start")?.let { put("start_time", it) }
                fp.opt("end")?.let { put("end_time", it) }
            })
        }
        period.optJSONObject("calendar")?.let { c ->
            val cal = JSONObject(c.toString())
            if (cal.optString("period") == "week" && !cal.has("first_weekday")) {
                // HA's first weekday for the user's locale; the panel's locale stands in for it.
                val first = Calendar.getInstance(Locale.getDefault()).firstDayOfWeek
                cal.put("first_weekday", listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")[(first - 1).coerceIn(0, 6)])
            }
            msg.put("calendar", cal)
        }
        period.optJSONObject("rolling_window")?.let { msg.put("rolling_window", it) }
    }

    /** Bumped by each fetch: a reply to an older one (still in flight across a detach) is dropped. */
    private var fetchGeneration = 0

    private fun fetch() {
        if (statisticId.isEmpty()) return
        val msg = JSONObject().put("type", "recorder/statistic_during_period").put("statistic_id", statisticId)
        periodFields(msg)
        val generation = ++fetchGeneration
        val epoch = ctx.haConnectionEpoch()
        ctx.callWs(msg) { ok, result, err ->
            ctx.main.post {
                if (generation != fetchGeneration) return@post
                if (!ok) {
                    // No connection: the value it has stays, and it's read again once there is one.
                    if (err == null || AskWhenBack.isLost(err)) return@post back.begin(epoch, ::readAgain)
                    showError(err.optString("message", "").ifEmpty { "Unknown error" })
                    answered()
                    return@post
                }
                val stats = result as? JSONObject
                val type = raw.truthyText("stat_type").orEmpty()
                value = when {
                    stats == null || !stats.has(type) || stats.isNull(type) -> Double.NaN
                    else -> stats.optDouble(type, Double.NaN)
                }
                showError(null)
                answered()
            }
        }
    }

    private fun answered() {
        firstRead = false
        render()
        room.end()
    }

    /** A read the connection didn't let through waits here for the next one. */
    private val back = AskWhenBack(ctx)

    /** Hidden by its conditions, it reads as it shows. */
    private fun readAgain() {
        if (!ctx.whileShown.now) return
        fetch()
        if (metadata == null) fetchMetadata()
    }

    private fun fetchMetadata() {
        if (statisticId.isEmpty()) return
        val msg = JSONObject().put("type", "recorder/get_statistics_metadata").put("statistic_ids", JSONArray().put(statisticId))
        val epoch = ctx.haConnectionEpoch()
        ctx.callWs(msg) { ok, result, err ->
            ctx.main.post {
                if (!ok) {
                    if (err == null || AskWhenBack.isLost(err)) back.begin(epoch, ::readAgain)
                    return@post
                }
                metadata = (result as? JSONArray)?.optJSONObject(0)
                render()
            }
        }
    }

    private fun showError(message: String?) {
        error.text = message.orEmpty()
        error.visibility = if (message == null) GONE else VISIBLE
        body.visibility = if (message == null) VISIBLE else INVISIBLE
    }

    private fun render() {
        val s = if (external) null else ctx.store[statisticId]
        // hui-statistic-card: `(name ? formatEntityName(stateObj, name) : "") || getStatisticLabel(…)`, and
        // getStatisticLabel names an entity HA has a state for by DEFAULT_ENTITY_NAME (which may be empty), anything
        // else by the statistic's metadata name or its id.
        nameView.text = config.nameFor(statisticId, s)?.ifEmpty { null }
            ?: s?.let { HaEntityName.formatDefault(statisticId, it.friendlyName) }
            ?: metadata?.optString("name", "")?.takeIf { it.isNotEmpty() && metadata?.isNull("name") == false }
            ?: statisticId
        // ha-state-icon draws nothing without a state (an entity that doesn't exist, an external statistic) unless the
        // card sets an icon, and its `.icon` box then has no width: the name takes the whole header (a statistic whose
        // entity HA removed shows "Average today" where a 24 px gap would cut it).
        iconView.visibility = if (s == null && config.icon == null) GONE else VISIBLE
        iconView.setIcon(MdiIcons.resolveIconName(config.icon, s), ctx.iconInk)
        valueView.visibility = if (firstRead) INVISIBLE else VISIBLE
        valueView.text = if (firstRead) "000" else when (val v = value) {
            null -> ""
            // `formatNumber(value, locale, getNumberFormatOptions(undefined, entity))`: the user's number format and
            // the entity's display precision.
            else -> if (v.isNaN()) "?" else dev.glassworks.engine.vitro.data.HaFormat.formatNumber(
                v, options = HaDisplay.displayPrecision(statisticId)?.let { dev.glassworks.engine.vitro.data.HaFormat.NumberOptions(it, it) },
            )
        }
        val unit = raw.truthyText("unit")
            ?: (s?.attributes?.get("unit_of_measurement") as? String)
            ?: metadata?.optString("statistics_unit_of_measurement", "")?.takeIf { metadata?.isNull("statistics_unit_of_measurement") == false }
        unitView.text = unit.orEmpty()
        unitView.visibility = if (unit.isNullOrEmpty()) GONE else VISIBLE
        contentDescription = nameView.text
    }

    private fun scheduleRefetch() {
        if (running && energy == null) refetch.schedule(5 * 60_000L) else refetch.cancel()
    }

    /** Whether the next read is posted (tests: nothing is while the card waits). */
    internal val refetchPosted: Boolean get() = refetch.isPosted

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        // Due on the shelf or not, it's read once as it's back.
        if (!paused && ctx.whileShown.isShelved) refetch.cancel()
        refetch.setPaused(paused)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        refetch.setPaused(paused)
        scheduleRefetch()
        followEnergy()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        followEnergy()
    }

    override fun onCardFailed() {
        super.onCardFailed()
        followEnergy()
    }

    private fun followEnergy() {
        if (energy == null) return
        if (running && failure == null && isShown) energy.start() else {
            energy.stop()
            energyPeriod = null
        }
    }

    override fun onDetachedFromWindow() {
        running = false
        refetch.cancel()
        followEnergy()
        super.onDetachedFromWindow()
    }
}

// ---------------------------------------------------------------------------------------------
// plant-status
// ---------------------------------------------------------------------------------------------

internal object StatisticCardSpec : CardSpec(
    type = "statistic",
    configError = { SmallCardConfigs.statisticError(raw, entity) },
    build = { StatisticCardView(ctx, card) },
    masonry = MasonrySize.Static { 2 + (if (has("footer")) 3 else 0) },
    // hui-statistic-card: 6 columns, 2 rows, and never less.
    gridDefaults = { HaGridSize(6, 2) },
    gridMinimums = { HaGridSize(6, 2) },
    fullHeight = true,
)
