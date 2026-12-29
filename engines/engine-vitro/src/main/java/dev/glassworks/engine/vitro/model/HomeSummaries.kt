/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import org.json.JSONArray
import org.json.JSONObject

/**
 * HA's home summaries (`strategies/home/helpers/home-summaries.ts`) and what `hui-home-summary-card.ts`
 * (`_computeSummaryState`) says under each one's label, from the frontend the build pins. The entity lists come from
 * the filters HA's own panels use (`lightEntityFilters`, `securityEntityFilters`, `maintenanceEntityFilters`, ...),
 * matched as `generateEntityFilter` matches them ([Filter.matches]; [HomeEntityFilters] is the port of all of `common/entity/entity_filter.ts`,
 * and these filters use `domain`, `device_class` and `entity_category`, and an entity hidden in HA never matches), in
 * `hass.states`' order.
 *
 * `energy` (today's consumption, from HA's energy statistics) isn't worked out here: its card reads HA's energy
 * collection ([dev.glassworks.engine.vitro.energy.EnergyCollection]).
 */
object HomeSummaries {
    /** `HOME_SUMMARIES`. */
    val ALL = listOf("alerts", "light", "climate", "security", "media_players", "maintenance", "energy", "persons")

    /** `HOME_SUMMARIES_ICONS`. */
    val ICONS = mapOf(
        "alerts" to "mdi:alarm-plus", "light" to "mdi:lamps", "climate" to "mdi:home-thermometer", "security" to "mdi:security",
        "media_players" to "mdi:multimedia", "maintenance" to "mdi:wrench", "energy" to "mdi:lightning-bolt",
        "persons" to "mdi:account-multiple",
    )

    /** `HOME_SUMMARIES_COLORS`: HA color names (`computeCssColor`). */
    val COLORS = mapOf(
        "alerts" to "red", "light" to "amber", "climate" to "deep-orange", "security" to "blue-grey", "media_players" to "blue",
        "maintenance" to "grey", "energy" to "amber", "persons" to "green",
    )

    /** One `EntityFilter` of the keys these summaries use; null matches anything. */
    data class Filter(val domains: Set<String>? = null, val deviceClasses: Set<String>? = null, val categories: Set<String>? = null) {
        private val prefixes = domains?.map { "$it." }

        fun inDomain(entityId: String): Boolean = prefixes == null || prefixes.any { entityId.startsWith(it) }

        /** `generateEntityFilter` for these keys: [s] is in one of [domains], of one of the classes and categories, and not hidden in HA by its [entry]. */
        fun matches(s: EntityState, entry: HaDisplay.Entry?): Boolean {
            if (!inDomain(s.entityId)) return false
            // `stateObj.attributes.device_class || "none"`.
            if (deviceClasses != null && s.attributes["device_class"].let { if (jsTruthy(it)) it.toString() else "none" } !in deviceClasses) return false
            return entry?.hidden != true && (categories == null || (entry?.category ?: "none") in categories)
        }

        /** The same filter as [HomeEntityFilters] takes it. */
        val entityFilter: HomeEntityFilters.EntityFilter get() = HomeEntityFilters.EntityFilter(domains = domains, deviceClasses = deviceClasses, categories = categories)
    }

    private val NONE = setOf("none")
    private const val CHARGING = "battery_charging"

    /** `lightEntityFilters` (light-view-strategy.ts). */
    val LIGHT = listOf(Filter(setOf("light"), categories = NONE))

    /** `securityEntityFilters` (security-view-strategy.ts), the tamper sensors that are diagnostic included. */
    val SECURITY = listOf(
        Filter(setOf("camera"), categories = NONE),
        Filter(setOf("alarm_control_panel"), categories = NONE),
        Filter(setOf("lock"), categories = NONE),
        Filter(setOf("cover"), setOf("door", "garage", "gate", "window"), NONE),
        Filter(
            setOf("binary_sensor"),
            setOf("lock", "door", "window", "garage_door", "opening", "carbon_monoxide", "gas", "glass_break", "moisture", "safety", "smoke", "tamper"),
            NONE,
        ),
        Filter(setOf("binary_sensor"), setOf("tamper"), setOf("diagnostic")),
    )

    /** `HOME_SUMMARIES_FILTERS.media_players`. */
    val MEDIA_PLAYERS = listOf(Filter(setOf("media_player"), categories = NONE))

    /** `maintenanceEntityFilters` (maintenance-view-strategy.ts). */
    val MAINTENANCE = listOf(Filter(setOf("sensor"), setOf("battery")), Filter(setOf("binary_sensor"), setOf("battery", "problem")))

    /** `HOME_SUMMARIES_FILTERS.persons`. */
    val PERSONS = listOf(Filter(setOf("person")))

    /**
     * What the summaries read: `hass.states` ([ids] in HA's order, [state] for one), and the entity and area registries. Nothing of it is
     * copied: a card works its summary out again with each change it follows, in a home of some thousand entities (#4654).
     */
    class Sources internal constructor(
        val ids: List<String>,
        private val state: (String) -> EntityState?,
        private val entries: HaDisplay.Entries,
        val areas: Collection<HaDisplay.Area>,
    ) {
        /** Over [states] and a registry of their own (tests). */
        constructor(states: List<EntityState>, registry: Map<String, HaDisplay.Entry>, areas: Collection<HaDisplay.Area>) :
            this(states.map { it.entityId }, states.associateBy { it.entityId }::get, HaDisplay.Entries(registry), areas)

        operator fun get(entityId: String): EntityState? = state(entityId)

        /** [entityId]'s registry entry. */
        fun entry(entityId: String): HaDisplay.Entry? = entries.all[entityId]

        /** [deviceId]'s entities, in the registry's order. */
        fun ofDevice(deviceId: String): List<String> = entries.ofDevice(deviceId)

        companion object {
            /** The home as it's now. */
            fun now(store: EntityStore) = Sources(store.orderedIds(), store::get, HaDisplay.entries, HaDisplay.areas.values)
        }
    }

    /** One of the card's `alert_entities` (`SecurityAlertEntityConfig`): an entity and, optionally, its severity. */
    data class AlertEntity(val entity: String, val severity: String?)

    fun alertEntities(arr: JSONArray?): List<AlertEntity> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            // A JSON null is no value (org.json's optString would give "null"): no entity, the default severity.
            fun text(key: String) = if (o.isNull(key)) null else o.optString(key, "").ifEmpty { null }
            AlertEntity(text("entity") ?: "", text("severity"))
        }

    /** `getSummaryLabel`'s keys: the panel's own name for four of them, the Home strategy's list for the rest. */
    private val LABEL_KEYS = mapOf(
        "light" to "panel.light", "climate" to "panel.climate", "security" to "panel.security", "maintenance" to "panel.maintenance",
        "alerts" to "ui.panel.lovelace.strategy.home.summary_list.alerts",
        "media_players" to "ui.panel.lovelace.strategy.home.summary_list.media_players",
        "energy" to "ui.panel.lovelace.strategy.home.summary_list.energy",
        "persons" to "ui.panel.lovelace.strategy.home.summary_list.persons",
    )

    /** `getSummaryLabel`. */
    fun label(summary: String, localize: (String) -> String): String = LABEL_KEYS[summary]?.let(localize) ?: ""

    /** `generateEntityFilter(...)(entityId)` for [f]. */
    fun matches(f: Filter, s: EntityState, src: Sources): Boolean = f.matches(s, src.entry(s.entityId))

    /** `findEntities`: each filter's matches in states' order, an entity once. */
    fun findEntities(src: Sources, filters: List<Filter>): List<String> =
        HomeEntityFilters.findEntities(src.ids, filters.map { f -> { id -> f.inDomain(id) && src[id]?.let { s -> matches(f, s, src) } == true } })

    /** The classes the maintenance summary counts, or looks for beside a low battery ([lowBattery]). */
    private val MAINTENANCE_CLASSES = setOf("battery", "problem", CHARGING)

    /**
     * Whether a change of [entityId], [s] by now, can change what the maintenance summary says, which last read [counted]
     * ([maintenanceEntities]): one it counts, or one that would be now.
     */
    fun concernsMaintenance(entityId: String, s: EntityState?, counted: Set<String>): Boolean =
        (entityId.startsWith("sensor.") || entityId.startsWith("binary_sensor.")) &&
            (entityId in counted || s?.attributes?.get("device_class").let { it is String && it in MAINTENANCE_CLASSES })

    /** All the maintenance summary goes by: what it counts, and the charging sensors of their devices. */
    fun maintenanceEntities(src: Sources): Set<String> {
        val counted = findEntities(src, MAINTENANCE)
        return counted.mapNotNullTo(HashSet(counted)) { id -> charging(src, id) }
    }

    /** `findBatteryChargingEntity` over the entities of [entityId]'s device, in the registry's order. */
    private fun charging(src: Sources, entityId: String): String? =
        src.entry(entityId)?.deviceId?.let { device -> src.ofDevice(device).firstOrNull { src[it]?.attributes?.get("device_class") == CHARGING } }

    /** `computeGroupMemberIds` with no registry entry: `group_entities`, else `entity_id`, when it's a list. */
    private fun memberIds(s: EntityState?): List<String>? =
        ((s?.attributes?.get("group_entities") ?: s?.attributes?.get("entity_id")) as? List<*>)?.map { it.toString() }

    /**
     * `filterGroupsWithListedMembers` (data/group.ts): drops a group with a member listed in [ids], at any depth, so a
     * light group and its bulbs count once. Of two groups that contain each other, one stays.
     */
    fun groupsWithListedMembers(ids: List<String>, src: Sources): List<String> {
        val listed = LinkedHashSet(ids)
        fun hasListedDescendant(groupId: String): Boolean {
            val seen = hashSetOf(groupId)
            val queue = ArrayDeque(listOf(groupId))
            while (queue.isNotEmpty()) {
                for (m in memberIds(src[queue.removeFirst()]).orEmpty()) {
                    if (m in seen) continue
                    if (m in listed) return true
                    seen += m
                    queue += m
                }
            }
            return false
        }
        return ids.filter { id ->
            if (!hasListedDescendant(id)) true else false.also { listed -= id }
        }
    }

    /** `computeAlertActiveStates` (common/entity/alert_active.ts). */
    fun alertActiveStates(entityId: String): List<String> = when (entityId.substringBefore('.')) {
        "alarm_control_panel" -> listOf("triggered")
        "cover" -> listOf("open")
        "lock" -> listOf("jammed", "unlocked", "open")
        else -> listOf("on")
    }

    /** `isSecurityAlertActive`. */
    fun alertActive(src: Sources, entityId: String): Boolean = src[entityId]?.let { it.state in alertActiveStates(entityId) } == true

    private val DANGER_CLASSES = setOf("carbon_monoxide", "gas", "glass_break", "moisture", "safety", "smoke")

    /** `resolveSecurityAlertSeverity`: the config's, else `computeDefaultSecurityAlertSeverity`. */
    fun severity(alert: AlertEntity, s: EntityState?): String = alert.severity ?: when {
        s == null -> "warning"
        s.entityId.substringBefore('.') == "alarm_control_panel" -> "alert"
        s.entityId.substringBefore('.') == "binary_sensor" && s.attributes["device_class"] in DANGER_CLASSES -> "alert"
        else -> "warning"
    }

    /** `filterLowBatteryEntities`: on binary battery sensors, and battery levels at most 20 % on a device not charging. */
    fun lowBattery(src: Sources, ids: List<String>): List<String> = ids.filter { id ->
        val s = src[id]
        val state = s?.state ?: ""
        if (id.substringBefore('.') == "binary_sensor") return@filter state == "on" && s?.attributes?.get("device_class") == "battery"
        val v = jsParseFloat(state)
        if (v.isNaN() || v > 20) return@filter false
        charging(src, id)?.let { src[it]?.state } != "on"
    }

    /** January applies these exclusions to the candidates, before counting and before deduplicating groups. */
    class Exclusions(val hidden: Set<String>, val storage: Set<String> = emptySet()) {
        fun allows(id: String, platform: String?) = id !in hidden && id !in storage && platform != "mobile_app"
    }

    fun ids(list: JSONArray?): Set<String> = if (list == null) emptySet() else
        (0 until list.length()).mapNotNullTo(linkedSetOf()) { list.opt(it) as? String }

    /** `getHomeBatteryStateOfChargeEntities` in HA's data/energy-battery.ts. */
    fun homeBatteries(prefs: JSONObject?): Set<String> {
        val sources = prefs?.optJSONArray("sources") ?: return emptySet()
        return (0 until sources.length()).mapNotNullTo(hashSetOf()) { i ->
            sources.optJSONObject(i)?.takeIf { it.opt("type") == "storage" }?.opt("stat_soc") as? String
        }
    }

    /**
     * The line under the summary's label (`_computeSummaryState`), or "" for none. [localize] fills HA's message (a
     * `count`, when given); [formatDegrees] writes a temperature with one decimal in the user's number format.
     */
    fun state(
        summary: String,
        alerts: List<AlertEntity>,
        src: Sources,
        localize: (key: String, count: Int?) -> String,
        formatDegrees: (Double) -> String,
        exclusions: Exclusions? = null,
    ): String {
        fun visible(id: String) = exclusions == null || id !in exclusions.hidden
        fun t(key: String, count: Int? = null) = localize(key, count)
        return when (summary) {
            "light" -> {
                val on = groupsWithListedMembers(findEntities(src, LIGHT).filter(::visible), src).count { src[it]?.state == "on" }
                if (on > 0) t("ui.card.home-summary.count_lights_on", on) else t("ui.card.home-summary.all_lights_off")
            }
            "climate" -> {
                // Before January, HA used `parseFloat(state) || NaN` and discarded zero.
                val values = src.areas.mapNotNull { it.temperatureEntityId }.filter(::visible)
                    .map { jsParseFloat(src[it]?.state ?: "") }
                    .filter { if (exclusions == null) !it.isNaN() && it != 0.0 else it.isFinite() }
                if (values.isEmpty()) return ""
                val min = formatDegrees(values.min())
                val max = formatDegrees(values.max())
                if (min == max) "$min°" else "$min - $max°"
            }
            "alerts" -> {
                val n = alerts.count {
                    (exclusions == null || severity(it, src[it.entity]) == "alert") && alertActive(src, it.entity)
                }
                if (n > 0) t("ui.card.home-summary.count_active_alerts", n) else ""
            }
            "security" -> {
                val entities = findEntities(src, SECURITY).filter(::visible)
                val locks = entities.filter { it.substringBefore('.') == "lock" }
                val alarms = entities.filter { it.substringBefore('.') == "alarm_control_panel" }
                val disarmed = alarms.count { src[it]?.state == "disarmed" }
                val warnings = alerts.count { severity(it, src[it.entity]) == "warning" && alertActive(src, it.entity) }
                val warningText = if (warnings > 0) t("ui.card.home-summary.count_warnings", warnings) else null
                if (locks.isEmpty() && alarms.isEmpty()) return warningText ?: ""
                val unlocked = locks.count { src[it]?.state in setOf("unlocked", "jammed", "open") }
                val status = when {
                    unlocked > 0 -> t("ui.card.home-summary.count_locks_unlocked", unlocked)
                    disarmed > 0 -> t("ui.card.home-summary.count_alarms_disarmed", disarmed)
                    warningText != null -> null
                    else -> t("ui.card.home-summary.all_secure")
                }
                listOfNotNull(warningText, status).joinToString(", ")
            }
            "media_players" -> {
                val playing = findEntities(src, MEDIA_PLAYERS).count { src[it]?.state == "playing" }
                if (playing > 0) t("ui.card.home-summary.count_media_playing", playing) else t("ui.card.home-summary.no_media_playing")
            }
            "maintenance" -> {
                val entities = findEntities(src, MAINTENANCE).filter { id ->
                    exclusions == null || exclusions.allows(id, src.entry(id)?.platform)
                }
                val low = lowBattery(src, entities).size
                val problems = entities.count { src[it]?.attributes?.get("device_class") == "problem" && src[it]?.state == "on" }
                val unavailable = entities.count { src[it]?.state == "unavailable" }
                val parts = listOfNotNull(
                    if (low > 0) t("ui.card.home-summary.count_maintenance_low_battery_issues", low) else null,
                    if (problems > 0) t("ui.card.home-summary.count_maintenance_problem_issues", problems) else null,
                    if (unavailable > 0) t("ui.card.home-summary.count_maintenance_issues_unavailable_battery_entities", unavailable) else null,
                )
                if (parts.isNotEmpty()) parts.joinToString(", ") else t("ui.card.home-summary.all_maintenance_good")
            }
            "persons" -> {
                val home = findEntities(src, PERSONS).count { src[it]?.state == "home" }
                if (home > 0) t("ui.card.home-summary.count_persons_home", home) else t("ui.card.home-summary.nobody_home")
            }
            else -> ""
        }
    }

    /** JavaScript's `parseFloat`: the longest number at the start of [s] (after white space), else NaN. */
    fun jsParseFloat(s: String): Double = HaFormat.jsParseFloat(s)
}
