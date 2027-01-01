/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

/**
 * A state of a line chart (`LineChartState`): its value text, when it took it (ms), and for climate, humidifier and
 * water-heater entities the attributes their charts draw (`LINE_ATTRIBUTES_TO_KEEP`); null for every other entity.
 */
class LineState(val state: String, val lastChanged: Double, val attributes: JSONObject? = null)

/** One entity of a line chart (`LineChartEntity`), with the statistics that come before its first state. */
class LineEntity(val entityId: String, val name: String, val states: List<LineState>, var statistics: List<LineState>? = null)

/**
 * One line chart (`LineChartUnit`): entities sharing a unit, and with `split_device_classes` (the history panel's
 * charts) a device class too, which HA keeps only to group and merge by ([HaHistory.groupKey]).
 */
class LineUnit(val unit: String, val data: MutableList<LineEntity>, val deviceClass: String? = null)

/** One timeline row (`TimelineEntity`). */
class TimelineRow(val entityId: String, val name: String, val data: List<TimelineState>)
class TimelineState(val state: String, val label: String, val lastChanged: Double)

/**
 * What a history draws. [HaHistory.compute] copies every state out of the stream's own lists, which its next answer adds to and
 * takes from, and nobody changes a result later: so its lines are made on one thread ([HistoryWork]) while the next answer is
 * joined on another.
 */
class HistoryResult(val line: List<LineUnit>, val timeline: List<TimelineRow>)

/** `src/data/history.ts` and the chart data modules of `src/components/chart/`, for the history and statistics cards. */
object HaHistory {
    private const val BLANK_UNIT = " "
    private val NUMERIC_DOMAINS = setOf("counter", "input_number", "number")
    private val USE_LAST_UPDATED = setOf("climate", "humidifier", "water_heater")

    /** HA's numeric sensor device classes (`isNumericSensorDeviceClass`): every one but these. */
    private val NON_NUMERIC_SENSOR_CLASSES = setOf("date", "enum", "timestamp")

    /** `SPECIAL_DOMAIN_CLASSES`: the device class a domain's line charts group by, whatever its entities say. */
    private val SPECIAL_DOMAIN_CLASSES = mapOf("climate" to "temperature", "humidifier" to "humidity", "water_heater" to "temperature")

    /**
     * `computeHistory`: line charts per unit, timelines for the rest. [splitDeviceClasses] (the history graph card's
     * `split_device_classes`, the history panel's charts) gives each device class of a unit its own chart.
     * [forceNumeric] for statistics.
     */
    fun compute(
        store: (String) -> EntityState?, history: Map<String, List<HistoryState>>, entityIds: List<String>, temperatureUnit: String?,
        forceNumeric: Boolean = false, splitDeviceClasses: Boolean = false,
    ): HistoryResult {
        val local = LinkedHashMap<String, List<HistoryState>>()
        for (id in LinkedHashSet(entityIds + history.keys)) {
            val h = history[id]
            if (h != null) local[id] = h
            // limitedHistoryFromStateObj: the current state with its attributes, which a climate's chart draws.
            else store(id)?.let { st -> local[id] = listOf(HistoryState(st.state, st.lastUpdated, attributesJson(st.attributes))) }
        }
        val lineGroups = LinkedHashMap<String, LinkedHashMap<String, MutableList<HistoryState>>>()
        val timeline = ArrayList<TimelineRow>()
        for ((id, states) in local) {
            if (states.isEmpty()) continue
            val domain = id.substringBefore('.')
            val current = store(id)
            val fromHistory = if (current != null || domain in NUMERIC_DOMAINS) null
                else states.firstOrNull { it.a != null && (it.a.has("unit_of_measurement") || it.a.has("state_class")) }
            val numeric = forceNumeric || domain in NUMERIC_DOMAINS ||
                (current != null && (current.attributes.containsKey("unit_of_measurement") || current.attributes.containsKey("state_class"))) ||
                (current != null && domain == "sensor" && current.deviceClass != null && current.deviceClass !in NON_NUMERIC_SENSOR_CLASSES) ||
                fromHistory != null
            val unit: String? = if (numeric) {
                current?.unit ?: fromHistory?.a?.optString("unit_of_measurement")?.takeIf { it.isNotEmpty() } ?: BLANK_UNIT
            } else when (domain) {
                "climate", "water_heater" -> temperatureUnit
                "humidifier" -> "%"
                // A zone's state is how many people are in it (`ui.dialogs.more_info_control.zone.graph_unit`).
                "zone" -> HaText.ui("ui.dialogs.more_info_control.zone.graph_unit")
                else -> null
            }
            // `SPECIAL_DOMAIN_CLASSES[domain] || (currentState?.attributes || numericStateFromHistory?.a)?.device_class`
            val deviceClass: Any? = SPECIAL_DOMAIN_CLASSES[domain]
                ?: if (current != null) current.attributes["device_class"] else fromHistory?.a?.opt("device_class")
            if (unit == null) {
                timeline += timelineRow(id, states, current)
            } else {
                lineGroups.getOrPut(groupKey(unit, deviceClass, splitDeviceClasses)) { LinkedHashMap() }.getOrPut(id) { ArrayList() }.addAll(states)
            }
        }
        // HA's groups are an object's keys: an array index ("10") comes before the rest, in numeric order.
        val lines = jsKeyOrder(lineGroups.keys).map { key ->
            // `key.split("_")`: the unit is the part before the first "_", the device class the rest (none when empty).
            val parts = key.split('_')
            LineUnit(parts[0], lineGroups.getValue(key).map { (id, states) -> lineEntity(id, states, store(id)) }.toMutableList(),
                parts.drop(1).joinToString("_").ifEmpty { null })
        }
        return HistoryResult(lines, timeline)
    }

    /** `computeGroupKey`: the unit, and with [split] the device class after a "_" (empty when it has none). */
    fun groupKey(unit: String, deviceClass: Any?, split: Boolean): String = if (split) unit + "_" + jsOrEmpty(deviceClass) else unit

    /** JavaScript's `${v || ""}`: a falsy value (missing, null, "", 0, false) is empty, anything else its text. */
    private fun jsOrEmpty(v: Any?): String = when (v) {
        null, JSONObject.NULL, false -> ""
        is Number -> if (v.toDouble() == 0.0 || v.toDouble().isNaN()) "" else jsString(v)
        else -> v.toString()
    }

    /** The order JavaScript lists an object's [keys] in: array indices (canonical, below 2^32 - 1) first and ascending. */
    private fun jsKeyOrder(keys: Collection<String>): List<String> {
        fun index(k: String): Long? = k.toLongOrNull()?.takeIf { it in 0 until 4_294_967_295L && it.toString() == k }
        val (indices, rest) = keys.partition { index(it) != null }
        return indices.sortedBy { index(it) } + rest
    }

    /** The attributes a climate, humidifier or water-heater chart draws (`LINE_ATTRIBUTES_TO_KEEP`). */
    val LINE_ATTRIBUTES_TO_KEEP = listOf(
        "temperature", "current_temperature", "target_temp_low", "target_temp_high", "hvac_action", "humidity", "mode",
        "action", "current_humidity",
    )

    /**
     * `processLineChartEntities`: a state is dropped only when it repeats the two before it, attributes included
     * (`equalState`), so a climate whose mode stays the same keeps every recorded temperature.
     */
    /** An entity's attributes as the JSON a history state carries (a null stays a JSON null). */
    private fun attributesJson(attrs: Map<String, Any?>): JSONObject {
        val o = JSONObject()
        for ((k, v) in attrs) o.put(k, if (v == null) JSONObject.NULL else JSONObject.wrap(v) ?: JSONObject.NULL)
        return o
    }

    private fun lineEntity(id: String, states: List<HistoryState>, current: EntityState?): LineEntity {
        val useLu = id.substringBefore('.') in USE_LAST_UPDATED
        val out = ArrayList<LineState>(states.size)
        for (s in states) {
            val p = if (useLu) {
                val kept = JSONObject()
                s.a?.let { a -> for (k in LINE_ATTRIBUTES_TO_KEEP) if (a.has(k)) kept.put(k, a.opt(k)) }
                LineState(s.s, s.lu * 1000, kept)
            } else {
                LineState(s.s, (s.lc.takeIf { !it.isNaN() && it != 0.0 } ?: s.lu) * 1000)
            }
            val n = out.size
            if (n > 1 && equalState(p, out[n - 1]) && equalState(p, out[n - 2])) continue
            out += p
        }
        return LineEntity(id, chartName(id, current, states), out)
    }

    /** `equalState`: the same state and, when both have them, the same kept attributes. */
    fun equalState(a: LineState, b: LineState): Boolean {
        if (a.state != b.state) return false
        val aa = a.attributes ?: return true
        val ba = b.attributes ?: return true
        return LINE_ATTRIBUTES_TO_KEEP.all { jsStrictEquals(aa.opt(it), ba.opt(it)) }
    }

    /** JavaScript's `===` on JSON values: a missing value (null) equals only another missing one, numbers by value. */
    fun jsStrictEquals(x: Any?, y: Any?): Boolean {
        if (x == null || y == null) return x === y
        if (x === JSONObject.NULL || y === JSONObject.NULL) return x === y
        if (x is Number && y is Number) return x.toDouble() == y.toDouble()
        if (x is JSONObject || x is JSONArray || y is JSONObject || y is JSONArray) return x === y
        return x == y
    }

    private fun timelineRow(id: String, states: List<HistoryState>, current: EntityState?): TimelineRow {
        val data = ArrayList<TimelineState>()
        for (s in states) {
            if (data.isNotEmpty() && data.last().state == s.s) continue
            val label = current?.copy(state = s.s)?.plainState() ?: s.s
            data += TimelineState(s.s, label, (s.lc.takeIf { !it.isNaN() && it != 0.0 } ?: s.lu) * 1000)
        }
        return TimelineRow(id, chartName(id, current, states), data)
    }

    /**
     * history.ts explicitly requests DEFAULT_ENTITY_NAME, including the parent even when the name links stop. Without a
     * state it's `computeStateNameFromEntityAttributes`: the name the history came with, else the id's words.
     */
    private fun chartName(id: String, current: EntityState?, states: List<HistoryState>): String {
        if (current != null) return HaEntityName.formatDefault(id, current.friendlyName, HaDisplay.contextSeparator).ifEmpty { id }
        val a = states.firstOrNull()?.a
        return if (a != null && a.has("friendly_name")) a.text("friendly_name").orEmpty() else id.substringAfter('.').replace('_', ' ')
    }

    /** `isExternalStatistic`: a statistic no entity has (`energy:solar`). `history/stream` refuses a request that names one. */
    fun isExternal(id: String): Boolean = ':' in id

    /** `statisticAttributes`: the name and unit [metadata] gives an external statistic, as an entity's attributes. */
    private fun statisticAttributes(metadata: JSONObject?): JSONObject = JSONObject().apply {
        metadata?.text("name")?.let { put("friendly_name", it) }
        metadata?.text("statistics_unit_of_measurement")?.let { put("unit_of_measurement", it) }
    }

    /**
     * `convertStatisticsToHistory`: hourly means (or states) as the statistics part of line charts. [metadata]: what
     * `recorder/get_statistics_metadata` says of the external ones, by id.
     */
    fun statisticsToHistory(
        store: (String) -> EntityState?, statistics: JSONObject, statisticIds: List<String>, splitDeviceClasses: Boolean = false,
        metadata: Map<String, JSONObject> = emptyMap(),
    ): HistoryResult {
        val hist = LinkedHashMap<String, List<HistoryState>>()
        for (id in statisticIds) {
            val rows = statistics.optJSONArray(id) ?: continue
            val list = ArrayList<HistoryState>(rows.length())
            val attributes = if (isExternal(id)) statisticAttributes(metadata[id]) else JSONObject()
            for (i in 0 until rows.length()) {
                val r = rows.optJSONObject(i) ?: continue
                val v = if (r.has("mean") && !r.isNull("mean")) r.opt("mean") else r.opt("state")
                val end = r.optDouble("end") / 1000.0
                list += HistoryState(jsString(v), end, attributes).also { it.lc = end }
            }
            hist[id] = list
        }
        val res = compute(store, hist, emptyList(), null, forceNumeric = true, splitDeviceClasses = splitDeviceClasses)
        for (u in res.line) for (e in u.data) {
            e.statistics = e.states
        }
        return HistoryResult(res.line.map { u -> LineUnit(u.unit, u.data.map { LineEntity(it.entityId, it.name, emptyList(), it.statistics) }.toMutableList(), u.deviceClass) }, res.timeline)
    }

    /** JavaScript's `String(number)` for the values HA turns back into numbers. */
    private fun jsString(v: Any?): String = when (v) {
        null, JSONObject.NULL -> "null"
        is Number -> v.toDouble().let { d -> if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString() else d.toString() }
        else -> v.toString()
    }

    /**
     * `mergeHistoryResults` (its `splitDeviceClasses` left true): statistics fill each entity's line before its first
     * recorded state. A line is keyed by its unit and device class, which only a split history has.
     */
    fun merge(history: HistoryResult, lts: HistoryResult?): HistoryResult {
        if (lts == null) return history
        fun key(u: LineUnit) = groupKey(u.unit, u.deviceClass, split = true)
        val lookup = LinkedHashMap<String, Pair<LineUnit?, LineUnit?>>()
        for (u in history.line) lookup[key(u)] = u to null
        fun addLts(u: LineUnit) {
            val key = key(u)
            val e = lookup[key]
            if (e?.second != null) e.second!!.data.addAll(u.data)
            else lookup[key] = (e?.first) to LineUnit(u.unit, u.data.toMutableList(), u.deviceClass)
        }
        // Statistics fetched before an entity's state arrived have no unit: each takes the unit and device class of the
        // history line its entity is in (or stays apart when there is none).
        val historyLineOf = HashMap<String, LineUnit>()
        for (u in history.line) for (e in u.data) historyLineOf[e.entityId] = u
        for (u in lts.line) {
            if (u.unit != BLANK_UNIT) { addLts(u); continue }
            for (e in u.data) {
                val h = historyLineOf[e.entityId]
                addLts(LineUnit(h?.unit ?: u.unit, mutableListOf(e), if (h != null) h.deviceClass else u.deviceClass))
            }
        }
        val out = ArrayList<LineUnit>()
        for ((h, l) in lookup.values) {
            if (h == null || l == null) { out += (h ?: l)!!; continue }
            val merged = LineUnit(h.unit, ArrayList(), h.deviceClass)
            val hBy = h.data.associateBy { it.entityId }
            val lBy = l.data.associateBy { it.entityId }
            for (id in LinkedHashSet(hBy.keys + lBy.keys)) {
                val hd = hBy[id]
                val ld = lBy[id]
                if (hd == null || ld == null) { merged.data += (hd ?: ld)!!; continue }
                val stats = ld.statistics.orEmpty()
                val oldest = hd.states.firstOrNull()?.lastChanged?.takeIf { it != 0.0 } ?: ((stats.lastOrNull()?.lastChanged ?: 0.0) + 1)
                val kept = stats.takeWhile { it.lastChanged < oldest }
                merged.data += if (kept.isEmpty()) hd else LineEntity(hd.entityId, hd.name, hd.states, kept)
            }
            out += merged
        }
        return HistoryResult(out, history.timeline)
    }

    /** JavaScript's `parseFloat` as `safeParseFloat` uses it: the leading number, or null when there's none. */
    fun parseFloatOrNull(s: String): Double? = HaFormat.jsParseFloat(s).takeIf { it.isFinite() }
}

/** One series of a history line chart: its points (ms, value; NaN for `null`), and whether it's a fill. */
class HistorySeries(val id: String, val entityId: String, val name: String, val color: Int, val fill: Boolean) {
    val xs = ArrayList<Double>()
    val ys = ArrayList<Double>()

    fun add(x: Double, y: Double) { xs += x; ys += y }
}

/**
 * `generateStateHistoryChartLineData` (`state-history-chart-line-data.ts`): one entity's series. A climate or water
 * heater draws its current temperature, a fill under it while it heats, cools, dries or runs its fan, and its target
 * temperature (or the high and low ends of a target range); a humidifier its target and current humidity and a fill
 * while it humidifies, dries or is on; anything else its numeric state, with gaps for the states that aren't numbers.
 */
object HaHistoryLines {
    /** `CLIMATE_MODE_CONFIGS`: the HVAC mode, its action, and the theme variable of its fill. */
    private class ModeConfig(val mode: String, val action: String, val cssVar: String, val nameKey: String, val plainName: String)

    private val CLIMATE_MODES = listOf(
        ModeConfig("heat", "heating", "state-climate-heat-color", "ui.card.climate.heating", "Heating"),
        ModeConfig("cool", "cooling", "state-climate-cool-color", "ui.card.climate.cooling", "Cooling"),
        ModeConfig("dry", "drying", "state-climate-dry-color", "ui.card.climate.drying", "Drying"),
        ModeConfig("fan_only", "fan", "state-climate-fan_only-color", "ui.card.climate.fan", "Fan"),
    )

    /** `CLIMATE_HVAC_ACTION_TO_MODE`. */
    private val HVAC_ACTION_TO_MODE = mapOf(
        "cooling" to "cool", "defrosting" to "heat", "drying" to "dry", "fan" to "fan_only", "heating" to "heat",
        "idle" to "off", "off" to "off", "preheating" to "heat",
    )

    /** The series' ids that show a temperature attribute in the legend (`state-history-chart-line`), by suffix. */
    private val LEGEND_ATTRIBUTE = listOf(
        "-current_temperature" to "current_temperature",
        "-target_temperature_mode_low" to "target_temp_low",
        "-target_temperature_mode" to "target_temp_high",
        "-target_temperature" to "temperature",
    )

    /** JavaScript's truthiness of a JSON value: missing, null, false, 0, NaN and "" are false. */
    private fun truthy(v: Any?): Boolean = when (v) {
        null, JSONObject.NULL -> false
        is Boolean -> v
        is Number -> v.toDouble().let { it != 0.0 && !it.isNaN() }
        is String -> v.isNotEmpty()
        else -> true
    }

    /** `safeParseFloat`: `parseFloat` of a JSON value, null unless it's a finite number. */
    fun safeParseFloat(v: Any?): Double? = when (v) {
        null, JSONObject.NULL, is Boolean -> null
        is Number -> v.toDouble().takeIf { it.isFinite() }
        else -> HaHistory.parseFloatOrNull(v.toString())
    }

    /**
     * The series of [entity] up to [endMs]; [colorIndex] is the chart's next graph color, shared by its entities.
     * [current] is the entity's state now ([nowMs]), which a sensor's line ends on.
     */
    fun series(
        entity: LineEntity, endMs: Double, nowMs: Double, name: String, color: Int?, showNames: Boolean,
        theme: ResolvedTheme, colorIndex: IntArray, current: EntityState?,
        graphColor: (Int) -> Int = { HaGraphColors.byIndex(theme, it) },
        themeVar: (String, () -> Int) -> Int? = { _, fallback -> fallback() },
    ): List<HistorySeries> {
        val domain = entity.entityId.substringBefore('.')
        val data = ArrayList<HistorySeries>()
        var prevValues: DoubleArray? = null
        fun pushData(t: Double, values: DoubleArray?) {
            if (values == null || t > endMs) return
            val prev = prevValues
            for (i in data.indices) {
                // A null after a value ends that value's line here, so the gap starts where the value stopped.
                if (values[i].isNaN() && prev != null && !prev[i].isNaN()) data[i].add(t, prev[i])
                data[i].add(t, values[i])
            }
            prevValues = values
        }
        fun addDataSet(id: String, label: String, clr: Int? = null, fill: Boolean = false) {
            val c = clr ?: graphColor(colorIndex[0]++)
            data += HistorySeries(id, entity.entityId, label, c, fill)
        }
        // The name alone until HA's words are in.
        fun said(key: String, mode: String = "") = HaText.ui(key, "name" to name, "mode" to mode).ifEmpty { name }
        val id = entity.entityId
        val states = entity.states
        if (domain == "climate" || domain == "water_heater") {
            val hasHvacAction = states.any { truthy(it.attributes?.opt("hvac_action")) }
            fun isActive(m: ModeConfig, st: LineState): Boolean =
                if (domain == "climate" && hasHvacAction) HVAC_ACTION_TO_MODE[st.attributes?.opt("hvac_action") as? String] == m.mode
                else st.state == m.mode
            val active = CLIMATE_MODES.filter { m -> states.any { isActive(m, it) } }
            val hasTargetRange = states.any { st ->
                val a = st.attributes
                a != null && !HaHistory.jsStrictEquals(a.opt("target_temp_high"), a.opt("target_temp_low"))
            }
            addDataSet("$id-current_temperature", if (showNames) said("ui.card.climate.current_temperature") else "Current temperature")
            for (m in active) {
                addDataSet("$id-${m.action}", if (showNames) said(m.nameKey) else m.plainName, themeVar(m.cssVar) { theme.color(m.cssVar) }, fill = true)
            }
            if (hasTargetRange) {
                addDataSet("$id-target_temperature_mode", if (showNames) said("ui.card.climate.target_temperature_mode", HaText.ui("ui.card.climate.high")) else "Upper target temperature")
                addDataSet("$id-target_temperature_mode_low", if (showNames) said("ui.card.climate.target_temperature_mode", HaText.ui("ui.card.climate.low")) else "Lower target temperature")
            } else {
                addDataSet("$id-target_temperature", if (showNames) said("ui.card.climate.target_temperature_entity") else "Target temperature")
            }
            for (st in states) {
                val a = st.attributes ?: continue
                val curTemp = safeParseFloat(a.opt("current_temperature")) ?: Double.NaN
                val values = DoubleArray(data.size)
                var i = 0
                values[i++] = curTemp
                for (m in active) values[i++] = if (isActive(m, st)) curTemp else Double.NaN
                if (hasTargetRange) {
                    values[i++] = safeParseFloat(a.opt("target_temp_high")) ?: Double.NaN
                    values[i] = safeParseFloat(a.opt("target_temp_low")) ?: Double.NaN
                } else {
                    values[i] = safeParseFloat(a.opt("temperature")) ?: Double.NaN
                }
                pushData(st.lastChanged, values)
            }
        } else if (domain == "humidifier") {
            val hasAction = states.any { truthy(it.attributes?.opt("action")) }
            val hasCurrent = states.any { truthy(it.attributes?.opt("current_humidity")) }
            val hasHumidifying = hasAction && states.any { it.attributes?.opt("action") == "humidifying" }
            val hasDrying = hasAction && states.any { it.attributes?.opt("action") == "drying" }
            val onColor = themeVar("state-humidifier-on-color") { theme.color("state-humidifier-on-color") }
            addDataSet("$id-target_humidity", if (showNames) said("ui.card.humidifier.target_humidity_entity") else "Target humidity")
            if (hasCurrent) addDataSet("$id-current_humidity", if (showNames) said("ui.card.humidifier.current_humidity_entity") else "Current humidity")
            when {
                hasHumidifying -> addDataSet("$id-humidifying", if (showNames) said("ui.card.humidifier.humidifying") else "Humidifying", onColor, fill = true)
                hasDrying -> addDataSet("$id-drying", if (showNames) said("ui.card.humidifier.drying") else "Drying", onColor, fill = true)
                else -> addDataSet("$id-on", if (showNames) said("ui.card.humidifier.on_entity") else "On", null, fill = true)
            }
            for (st in states) {
                val a = st.attributes ?: continue
                val target = safeParseFloat(a.opt("humidity")) ?: Double.NaN
                // Without a current humidity, the fill goes up to the target.
                val cur = if (hasCurrent) safeParseFloat(a.opt("current_humidity")) ?: Double.NaN else target
                val values = ArrayList<Double>(3)
                values += target
                if (hasCurrent) values += cur
                values += when {
                    hasHumidifying -> if (a.opt("action") == "humidifying") cur else Double.NaN
                    hasDrying -> if (a.opt("action") == "drying") cur else Double.NaN
                    else -> if (st.state == "on") cur else Double.NaN
                }
                pushData(st.lastChanged, values.toDoubleArray())
            }
        } else {
            addDataSet(id, name, color)
            var lastValue: Double? = null
            var lastDate = 0.0
            var lastNull: Double? = null
            fun pushValue(t: Double, v: Double) {
                if (t > endMs) return
                data[0].add(t, v)
                prevValues = doubleArrayOf(v)
            }
            fun process(st: LineState) {
                val v = HaHistory.parseFloatOrNull(st.state)
                val date = st.lastChanged
                val ln = lastNull
                if (v != null && ln != null) {
                    val lv = lastValue ?: v
                    val tmp = (v - lv) * ((ln - lastDate) / (date - lastDate)) + lv
                    pushData(ln, doubleArrayOf(tmp))
                    pushData(ln + 1, doubleArrayOf(Double.NaN))
                    pushData(date, doubleArrayOf(v))
                    lastDate = date; lastValue = v; lastNull = null
                } else if (v != null) {
                    pushValue(date, v)
                    lastDate = date; lastValue = v
                } else if (lastNull == null && lastValue != null) {
                    lastNull = date
                }
            }
            val stop = states.firstOrNull()?.lastChanged ?: 0.0
            for (st in entity.statistics.orEmpty()) {
                if (stop != 0.0 && st.lastChanged >= stop) break
                process(st)
            }
            states.forEach(::process)
            lastNull?.let { pushData(it, doubleArrayOf(Double.NaN)) }
        }
        // The last values held to the end of the window.
        pushData(endMs, prevValues)
        // A sensor's line ends on its current state when the chart reaches now (a second's leeway).
        if (domain == "sensor" && nowMs - endMs <= 1000 && data.size == 1) {
            current?.state?.let(HaHistory::parseFloatOrNull)?.let { data[0].add(max(nowMs, endMs), it) }
        }
        return data
    }

    /**
     * The legend's value for a series (`state-history-chart-line`): a climate's temperature series show the attribute
     * they draw (`computeAttributeValueDisplay`, "Unknown" when it's missing), every other one the entity's state.
     */
    fun legendValue(seriesId: String, current: EntityState?, temperatureUnit: String?): String? {
        current ?: return null
        val attr = LEGEND_ATTRIBUTE.firstOrNull { seriesId.endsWith(it.first) }?.second ?: return current.formattedState()
        return when (val v = current.attributes[attr]) {
            null, JSONObject.NULL -> HaText.ui("state.default.unknown")
            is Number -> {
                val number = HaChartFormat.number(v.toDouble(), 0, 2)
                val unit = temperatureUnit?.takeIf { it.isNotEmpty() }
                if (unit == null) number else number + (if (unit == "°") "" else "\u00A0") + unit
            }
            else -> v.toString()
        }
    }
}

/** The history panel's address for [entityIds] from [startMs], as the cards' header links build it (`createSearchParam`). */
internal fun historyPath(entityIds: List<String>, startMs: Long): String {
    fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
    return "/history?entity_id=" + enc(entityIds.joinToString(",")) + "&back=1&start_date=" + enc(HaGraph.isoString(startMs))
}

// ---------------------------------------------------------------------------------------------
// Shared views: the card header and the chart legend
// ---------------------------------------------------------------------------------------------

/**
 * A card's statistics as [lines], and the units its entities had when they were asked for. Home Assistant gives the values in
 * those units, so once an entity has another they're asked for again: merged, they'd be a second chart in the old one.
 */
internal class HistoryStatistics(val lines: HistoryResult, private val asked: Map<String, EntityState?>) {
    fun outdated(now: Map<String, EntityState?>): Boolean = asked.any { (id, before) ->
        val was = before?.unit() ?: return@any false
        val unit = now[id]?.unit() ?: return@any false
        unit != was
    }

    private fun EntityState.unit() = attributes["unit_of_measurement"] as? String
}
