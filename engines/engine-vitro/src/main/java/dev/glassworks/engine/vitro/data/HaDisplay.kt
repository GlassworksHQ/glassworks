/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * What HA's frontend knows about showing an entity, read from HA itself: the entity registry's display entries
 * (`config/entity_registry/list_for_display`: platform, translation key, display precision, custom icon), the
 * icon translations (`frontend/get_icons`) and the state translations (`frontend/get_translations`, in the user's language).
 * [icon] and [stateLabel] follow HA's `entityIcon` and `computeStateDisplay`; until the data arrives they return
 * null and callers keep their own defaults. One HA per process, so this is a process-wide holder; the client
 * fills it off the main thread and the store re-renders once it lands.
 */
object HaDisplay {
    /** One `list_for_display` entry. */
    data class Entry(
        val platform: String?,
        val translationKey: String?,
        val displayPrecision: Int?,
        val icon: String?,
        val deviceId: String? = null,
        /** The entity's own name (`en`): null for a device's main entity, which takes the device's name. */
        val name: String? = null,
        /** The entity's own area (`ai`); null when it follows its device's. */
        val areaId: String? = null,
        /** True for a config or diagnostic entity (`ec`), which area summaries leave out. */
        val categorized: Boolean = false,
        /** True for an entity hidden in HA (`hb`). */
        val hidden: Boolean = false,
        /** `np`, HA's `next_name_part`: "device" when the device's name comes before the entity's own. */
        val nextNamePart: String? = null,
        /** `ec` by name (`entity_categories[ec]`): "config" or "diagnostic", null for none. */
        val category: String? = null,
        /** Its labels' ids (`lb`). */
        val labels: List<String> = emptyList(),
    )

    /** One area of `config/area_registry/list`: what HA's area card draws. */
    data class Area(
        val name: String,
        val icon: String?,
        val picture: String?,
        val temperatureEntityId: String?,
        val humidityEntityId: String?,
        val floorId: String? = null,
        /** Its labels' ids. */
        val labels: List<String> = emptyList(),
    )

    /** `config/device_registry/list`, read whole: published at once, so nobody sees its ids without their areas. */
    internal class Devices(
        val names: Map<String, String>,
        val areas: Map<String, String>,
        val parents: Map<String, String>,
        val namingParent: Set<String>,
        /** Every device's id, the ones without a name too. */
        val ids: Set<String>,
        /** Device id to its labels' ids, for the devices that have some. */
        val labels: Map<String, List<String>>,
        /** The ones that are services (`entry_type`), not things. */
        val services: Set<String> = emptySet(),
        /** The ones whose maker's model (`model`, never the name people gave them) says it's a doorbell or an intercom. */
        val doorbells: Set<String> = emptySet(),
    ) {
        companion object {
            /** Before Home Assistant sent the list, or when it refused to. */
            val NONE = Devices(emptyMap(), emptyMap(), emptyMap(), emptySet(), emptySet(), emptyMap())
        }
    }

    @Volatile internal var deviceRegistry: Devices = Devices.NONE
        private set(value) {
            field = value
            areaIndex = newAreaIndex()
        }

    /** Device id to its name (`name_by_user`, else `name`), from `config/device_registry/list`. */
    val devices: Map<String, String> get() = deviceRegistry.names

    /** Device id to its area id, from `config/device_registry/list`. */
    val deviceAreas: Map<String, String> get() = deviceRegistry.areas

    /** Device id to its parent device's id (`parent_device_id`), from `config/device_registry/list`. */
    val deviceParents: Map<String, String> get() = deviceRegistry.parents

    /** Devices whose name includes their parent (`next_name_part` is `parent_device`). */
    val devicesNamingParent: Set<String> get() = deviceRegistry.namingParent

    /** The registries a `target` is resolved with; null until Home Assistant sent all three. */
    internal fun targetRegistries(): HaTarget.Registries? =
        registriesNow().takeIf { it.entities.isNotEmpty() && it.devicesKnown && areasIn }

    /** [targetRegistries] as far as they're in: Home Assistant may have refused one. */
    internal fun registriesNow() = HaTarget.Registries(registry, deviceRegistry, areas)

    /** Whether this Home Assistant's area list has arrived: an area it lacks doesn't exist, where before nothing is known. */
    @Volatile internal var areasIn = false
        private set

    private fun labels(a: org.json.JSONArray?): List<String> =
        if (a == null || a.length() == 0) emptyList() else (0 until a.length()).map { a.optString(it) }

    /** Area id to the area, from `config/area_registry/list`. */
    @Volatile var areas: Map<String, Area> = emptyMap()
        private set

    /** Floor id to its name, from `config/floor_registry/list`. */
    @Volatile var floors: Map<String, String> = emptyMap()
        private set

    /** One floor of `config/floor_registry/list`: its name, and what `ha-floor-icon` draws (its icon, else its level's). */
    data class Floor(val name: String, val icon: String?, val level: Int?)

    /** Floor id to the floor, in the registry's order (`hass.floors`', which a vacuum's clean-areas view follows). */
    @Volatile var floorEntries: Map<String, Floor> = emptyMap()
        private set

    /** The entity registry as it came, [all] in HA's order, and what's looked up in it by device: worked out once, when it's first asked for. */
    internal class Entries(val all: Map<String, Entry>) {
        private val byDevice: Map<String, List<String>> by lazy {
            val ids = HashMap<String, MutableList<String>>()
            for ((id, entry) in all) entry.deviceId?.let { ids.getOrPut(it) { ArrayList(4) }.add(id) }
            ids
        }

        /** The entities of [deviceId] in the registry's order, hidden and diagnostic ones too. */
        fun ofDevice(deviceId: String): List<String> = byDevice[deviceId].orEmpty()
    }

    @Volatile internal var entries = Entries(emptyMap())
        private set(value) {
            field = value
            areaIndex = newAreaIndex()
        }

    /** The registry in HA's order (an area card's sensors and camera follow it). */
    val registry: Map<String, Entry> get() = entries.all
    private val componentIcons = ConcurrentHashMap<String, JSONObject>()
    private val platformIcons = ConcurrentHashMap<String, JSONObject>()
    private val stateLabels = ConcurrentHashMap<String, String>()
    // Sets over a ConcurrentHashMap through Collections, which API 23 has (the map's own key-set view is API 24).
    private val translatedDomains = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val translatedPlatforms = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val iconDomains = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val iconPlatforms = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    /** Words (`t`) and icons (`i`) of domains (`d:`) and integrations (`p:`) HA refused this connection: not waited for. */
    private val refused = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** Held by [connectionTo] and [reset] (which it calls): a leaf ([OrderedLock.LEAF]). */
    private val connectionLock = OrderedLock(OrderedLock.LEAF, "HaDisplay", leaf = true)

    /** The Home Assistant (its origin, and in Pocket its home) whose data this holds, set by [connectionTo]. */
    @Volatile private var origin: String? = null

    /**
     * A connection to Home Assistant at [origin] begins. Another Home Assistant's data goes at once ([reset]). The same
     * one's stays, so cards keep their names, precision and translated states while the new connection's entity
     * snapshot draws them, and the connection's answers replace it as they arrive: only what was loaded is forgotten,
     * so every domain's and integration's icons and words are asked for again.
     */
    fun connectionTo(origin: String?) = connectionLock.locked {
        // Two homes in Pocket may be at one address. On a wall panel the space is always "".
        val here = origin?.let { dev.glassworks.web.HaPageData.space + it }
        if (here == null || here != this.origin) {
            reset()
            this.origin = here
            return@locked
        }
        translatedDomains.clear(); translatedPlatforms.clear(); iconDomains.clear(); iconPlatforms.clear(); refused.clear()
    }

    /** Forgets everything (a new Home Assistant, or tests). */
    fun reset() = connectionLock.locked {
        origin = null
        entries = Entries(emptyMap())
        deviceRegistry = Devices.NONE
        areasIn = false
        areas = emptyMap()
        floors = emptyMap()
        floorEntries = emptyMap()
        componentIcons.clear(); platformIcons.clear(); stateLabels.clear()
        labelRevision++
        translatedDomains.clear(); translatedPlatforms.clear(); iconDomains.clear(); iconPlatforms.clear(); refused.clear()
    }

    /**
     * The user's language changed: the next [missingFor] asks for every domain's and integration's translations
     * again. The labels in hand stay until the new ones replace them (HA's backend fills a missing key with English,
     * so every label is replaced).
     */
    fun forgetTranslations() {
        translatedDomains.clear(); translatedPlatforms.clear(); refused.removeAll { it.startsWith("t") }
    }

    /**
     * HA refused [names]' [icons] (`frontend/get_icons`) or words (`get_translations`), for `entity_component`
     * ([component]) or `entity`: nothing more of that kind comes for them on this connection, so [missingFor] no longer
     * counts it (a More Info sheet waits for what's missing, MoreInfoWords); the other kind is still waited for. Their
     * states keep Vitro's own words, as before HA's answer ([stateLabel]).
     */
    fun refused(component: Boolean, icons: Boolean, names: Collection<String>) {
        names.forEach { refused += (if (icons) "i" else "t") + (if (component) "d:" else "p:") + it }
    }

    /** The integration that made [entityId] (`platform`, as `hue`), or null for one not in the registry. */
    fun platform(entityId: String): String? = registry[entityId]?.platform

    /** Reads `list_for_display`'s result (`entities: [{ei, pl, tk, dp, ic}, ...]`). */
    fun applyRegistry(result: JSONObject) {
        val arr = result.optJSONArray("entities") ?: return
        val categories = result.optJSONObject("entity_categories")
        val out = LinkedHashMap<String, Entry>(arr.length() * 2)
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val id = e.optString("ei")
            if (id.isEmpty()) continue
            out[id] = Entry(
                platform = e.optString("pl").ifEmpty { null },
                translationKey = e.optString("tk").ifEmpty { null },
                displayPrecision = if (e.has("dp") && !e.isNull("dp")) e.optInt("dp") else null,
                icon = e.optString("ic").ifEmpty { null },
                deviceId = if (e.isNull("di")) null else e.optString("di").ifEmpty { null },
                name = if (e.has("en") && !e.isNull("en")) e.optString("en").ifEmpty { null } else null,
                areaId = if (e.isNull("ai")) null else e.optString("ai").ifEmpty { null },
                categorized = e.has("ec") && !e.isNull("ec"),
                hidden = e.optBoolean("hb", false),
                nextNamePart = if (e.isNull("np")) null else e.optString("np").ifEmpty { null },
                category = if (e.has("ec") && !e.isNull("ec")) categories?.optString(e.optString("ec"))?.ifEmpty { null } else null,
                labels = labels(e.optJSONArray("lb")),
            )
        }
        entries = Entries(out)
    }

    /**
     * Whether the maker's model names a doorbell or an intercom: in words, as Dahua's VTO (its door stations), or as one
     * of TP-Link's Tapo doorbells: D130, D230, TD21 and so on, where its cameras are C and TC. In python-kasa's list of
     * tested devices (0.13.0, the one HA 2026.12 uses) the only other D model is D100C, a chime without a camera.
     */
    private fun isDoorbell(device: JSONObject): Boolean {
        val model = device.optString("model").replace(" ", "")
        return DOORBELL_MODEL.containsMatchIn(model) ||
            (device.optString("manufacturer").equals("TP-Link", ignoreCase = true) && TAPO_DOORBELL.containsMatchIn(model))
    }

    private val DOORBELL_MODEL = Regex("doorbell|intercom|(?<![a-z])vto(?![a-z])", RegexOption.IGNORE_CASE)
    private val TAPO_DOORBELL = Regex("^(tapo)?t?d[0-9]", RegexOption.IGNORE_CASE)

    /** A device list's [device] by the name people see: `name_by_user`, else `name`. */
    internal fun deviceNameOf(device: JSONObject): String? =
        device.optString("name_by_user").takeIf { it.isNotEmpty() && !device.isNull("name_by_user") }
            ?: device.optString("name").takeIf { it.isNotEmpty() && !device.isNull("name") }

    /** Reads `config/device_registry/list`'s result, keeping each device's display name. */
    fun applyDevices(result: org.json.JSONArray) {
        val out = HashMap<String, String>(result.length() * 2)
        val inArea = HashMap<String, String>()
        val parents = HashMap<String, String>()
        val namingParent = HashSet<String>()
        val ids = HashSet<String>(result.length() * 2)
        val labeled = HashMap<String, List<String>>()
        val services = HashSet<String>()
        val doorbells = HashSet<String>()
        for (i in 0 until result.length()) {
            val d = result.optJSONObject(i) ?: continue
            ids += d.optString("id")
            if (d.optString("entry_type") == "service") services += d.optString("id")
            if (isDoorbell(d)) doorbells += d.optString("id")
            labels(d.optJSONArray("labels")).takeIf { it.isNotEmpty() }?.let { labeled[d.optString("id")] = it }
            if (!d.isNull("area_id")) d.optString("area_id").takeIf { it.isNotEmpty() }?.let { inArea[d.optString("id")] = it }
            if (d.optString("next_name_part") == "parent_device") namingParent += d.optString("id")
            if (d.has("parent_device_id") && !d.isNull("parent_device_id")) {
                d.optString("parent_device_id").takeIf { it.isNotEmpty() }?.let { parents[d.optString("id")] = it }
            }
            val name = deviceNameOf(d) ?: continue
            out[d.optString("id")] = name
        }
        deviceRegistry = Devices(out, inArea, parents, namingParent, ids, labeled, services, doorbells)
    }

    /** Reads `config/area_registry/list`'s result, in its order (`hass.areas`', which a vacuum's areas follow). */
    fun applyAreas(result: org.json.JSONArray) {
        val out = LinkedHashMap<String, Area>(result.length() * 2)
        fun JSONObject.str(key: String) = if (isNull(key)) null else optString(key).ifEmpty { null }
        for (i in 0 until result.length()) {
            val a = result.optJSONObject(i) ?: continue
            val id = a.str("area_id") ?: continue
            out[id] = Area(
                a.str("name") ?: id, a.str("icon"), a.str("picture"), a.str("temperature_entity_id"), a.str("humidity_entity_id"),
                a.str("floor_id"), labels(a.optJSONArray("labels")),
            )
        }
        areas = out
        areasIn = true
    }

    /** Reads `config/floor_registry/list`'s result, keeping each floor's name, icon and level, in its order. */
    fun applyFloors(result: org.json.JSONArray) {
        val out = HashMap<String, String>(result.length() * 2)
        val entries = LinkedHashMap<String, Floor>(result.length() * 2)
        for (i in 0 until result.length()) {
            val f = result.optJSONObject(i) ?: continue
            val id = f.optString("floor_id").ifEmpty { continue }
            if (f.isNull("name")) continue
            val name = f.optString("name").takeIf { it.isNotEmpty() } ?: continue
            out[id] = name
            val icon = if (f.isNull("icon")) null else f.optString("icon").ifEmpty { null }
            val level = if (!f.has("level") || f.isNull("level")) null else f.optInt("level")
            entries[id] = Floor(name, icon, level)
        }
        floors = out
        floorEntries = entries
    }

    /** [areaId]'s name, or null before the area registry is in (or for an unknown area). */
    fun areaName(areaId: String): String? = areas[areaId]?.name

    /** [areaId]'s icon, or null. */
    fun areaIcon(areaId: String): String? = areas[areaId]?.icon

    /** [deviceId]'s name (`name_by_user`, else `name`), or null. */
    fun deviceName(deviceId: String): String? = devices[deviceId]

    /** HA's computeDeviceName trims each name before the formatter joins the nonempty parts. */
    internal fun deviceNamePart(deviceId: String?): String? = deviceId?.let { devices[it] }?.trim()?.takeIf { it.isNotEmpty() }

    fun areaOf(entityId: String): String? = areaOf(registry[entityId])

    /** HA's `getEntityAreaId` and `getDeviceAreaId` stop at the immediate parent, regardless of the name chain. */
    internal fun areaOf(entry: Entry?): String? = areaOf(entry, deviceRegistry)

    private fun areaOf(entry: Entry?, devices: Devices): String? =
        entry?.areaId ?: entry?.deviceId?.let { device ->
            devices.areas[device] ?: devices.parents[device]?.let { devices.areas[it] }
        }

    /**
     * The entities of [areaId] an area card counts, in HA's registry order: not hidden, no entity category
     * (`generateEntityFilter` with `entity_category: "none"`).
     */
    fun areaEntityIds(areaId: String): List<String> =
        areaIndex.value[areaId].orEmpty()

    // Replace the lazy itself on either registry write. A concurrent build can only fill the old lazy.
    @Volatile private var areaIndex = newAreaIndex()

    private fun newAreaIndex() = lazy {
        val entities = registry
        val devices = deviceRegistry
        val byArea = HashMap<String, MutableList<String>>()
        for ((id, entry) in entities) {
            if (entry.hidden || entry.categorized) continue
            val area = areaOf(entry, devices) ?: continue
            byArea.getOrPut(area) { ArrayList() }.add(id)
        }
        byArea.mapValues { Collections.unmodifiableList(it.value) }
    }

    /** HA keeps context names in order and flips the separator for the current frontend language. */
    internal val contextSeparator: String
        get() = if (HaFrontend.isRtl(HaLocale.current.language)) " ◂ " else " ▸ "

    /**
     * HA's DEFAULT_ENTITY_NAME follows the registry's name links. Callers supply the friendly name
     * when none of the parent device, device or entity contributes a name.
     */
    fun deviceEntityName(entityId: String): String? {
        val parts = nameParts(entityId, "")
        val own = parts.entity?.ifEmpty { null }
        if (parts.parentDevice == null && parts.device == null) return own
        return listOfNotNull(parts.parentDevice, parts.device, own).joinToString(" ")
    }

    /** An entity's name in parts, as HA's `computeEntityNameParts` gives them: null where it has none. */
    data class NameParts(val area: String?, val device: String?, val entity: String?, val parentDevice: String? = null)

    /**
     * HA's `computeEntityEntryNameParts` follows `next_name_part` from entity to device to parent. A device
     * still names its unnamed main entity. The area can come from the parent even when its name is omitted.
     */
    fun nameParts(entityId: String, friendlyName: String): NameParts =
        nameParts(registry[entityId], friendlyName)

    internal fun nameParts(entry: Entry?, friendlyName: String): NameParts {
        if (entry == null) return NameParts(null, null, friendlyName)
        val ownName = entry.name?.trim()?.takeIf { it.isNotEmpty() }
        val linked = entry.nextNamePart == "device"
        val deviceId = entry.deviceId
        val device = if (ownName == null || linked) deviceNamePart(deviceId) else null
        val own = ownName ?: if (device == null) friendlyName else null
        val parentId = deviceId?.let { deviceParents[it] }
        val parent = if (linked && deviceId != null && deviceId in devicesNamingParent) deviceNamePart(parentId) else null
        return NameParts(areaOf(entry)?.let { areas[it]?.name }, device, own, parent)
    }

    /** The domains and platforms among [entityIds] whose icons and translations aren't loaded yet. */
    fun missingFor(entityIds: Collection<String>): Pair<Set<String>, Set<String>> {
        val domains = HashSet<String>()
        val platforms = HashSet<String>()
        for (id in entityIds) {
            val d = id.substringBefore('.', "")
            if (d.isNotEmpty() && ((d !in translatedDomains && "td:$d" !in refused) || (d !in iconDomains && "id:$d" !in refused))) domains += d
            registry[id]?.takeIf { it.translationKey != null }?.platform?.let { p ->
                if ((p !in translatedPlatforms && "tp:$p" !in refused) || (p !in iconPlatforms && "ip:$p" !in refused)) platforms += p
            }
        }
        return domains to platforms
    }

    /** Whether [domain]'s `entity_component` words are in, or HA refused them: nothing more of them to wait for. */
    fun hasWords(domain: String): Boolean = domain in translatedDomains || "td:$domain" in refused

    /** Whether [platform]'s `entity` words are in, or HA refused them: nothing more of them to wait for. */
    fun hasPlatformWords(platform: String): Boolean = platform in translatedPlatforms || "tp:$platform" in refused

    /**
     * The integrations of the registry's entities that have a `translation_key` (#1793): their `entity` words name those
     * entities' states, and the other integrations' words name nothing Vitro shows.
     */
    fun keyedPlatforms(): Set<String> = registry.values.mapNotNullTo(HashSet()) { e -> e.platform?.takeIf { e.translationKey != null } }

    /**
     * Whether some of [entityIds] still lack their state words: their domain's, or their integration's for one with a
     * translation key. Words only, not icons: HA's dialog draws its text with them and doesn't wait for an icon.
     */
    fun wordsMissing(entityIds: Collection<String>): Boolean = entityIds.any { id ->
        val d = id.substringBefore('.', "")
        (d.isNotEmpty() && !hasWords(d)) ||
            registry[id]?.takeIf { it.translationKey != null }?.platform?.let { p -> p !in translatedPlatforms && "tp:$p" !in refused } == true
    }

    /** `frontend/get_icons` for `entity_component` ([domains]) or `entity` ([platforms]). */
    fun applyIcons(result: JSONObject, component: Boolean, requested: Collection<String>) {
        val res = result.optJSONObject("resources") ?: JSONObject()
        val keys = res.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = res.optJSONObject(k) ?: continue
            if (component) componentIcons[k] = v else platformIcons[k] = v
        }
        if (component) iconDomains += requested else iconPlatforms += requested
    }

    /**
     * `frontend/get_translations` for `entity_component` or `entity`: only the `.state.` labels and the attributes'
     * names (`.state_attributes.<name>.name`) are kept, and an integration's units (`.unit_of_measurement`).
     */
    fun applyTranslations(result: JSONObject, component: Boolean, requested: Collection<String>) {
        val res = result.optJSONObject("resources") ?: JSONObject()
        val keys = res.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (".state." in k || (".entity." in k && k.endsWith(".unit_of_measurement")) || ((".state_attributes." in k || ".entity_component." in k) && k.endsWith(".name"))) {
                res.optString(k).takeIf { it.isNotEmpty() }?.let { if (stateLabels.put(k, it) != it) labelRevision++ }
            }
        }
        if (component) translatedDomains += requested else translatedPlatforms += requested
    }

    /** HA's `entityIcon` after the card's and the state's own icon: the registry's, the integration's, the domain's. */
    fun icon(s: EntityState): String? {
        val entry = registry[s.entityId]
        entry?.icon?.let { return it }
        val domain = s.domain
        if (entry?.translationKey != null && entry.platform != null) {
            platformIcons[entry.platform]?.optJSONObject(domain)?.optJSONObject(entry.translationKey)
                ?.let { fromTranslations(it, s) }?.let { return it }
        }
        stateIcon(s)?.let { return it }
        val comp = componentIcons[domain] ?: return null
        val byClass = s.deviceClass?.let { comp.optJSONObject(it) } ?: comp.optJSONObject("_") ?: return null
        return fromTranslations(byClass, s)
    }

    /**
     * HA's `stateIcon` (`common/entity/state_icon.ts`), between the integration's icons and the domain's: an update
     * installing, a device tracker by how it's tracked, the sun, a date-only or time-only input_datetime.
     */
    internal fun stateIcon(s: EntityState): String? {
        val a = s.attributes
        return when (s.domain) {
            "update" -> when {
                a["in_progress"].let { it != null && it != false && it != 0 && it != "" } -> "mdi:package-down"
                s.state == "on" -> "mdi:package-up"
                else -> "mdi:package"
            }
            "device_tracker" -> when (a["source_type"]) {
                "router" -> if (s.state == "home") "mdi:lan-connect" else "mdi:lan-disconnect"
                "bluetooth", "bluetooth_le" -> if (s.state == "home") "mdi:bluetooth-connect" else "mdi:bluetooth"
                else -> if (s.state == "not_home") "mdi:account-arrow-right" else "mdi:account"
            }
            "sun" -> if (s.state == "above_horizon") "mdi:white-balance-sunny" else "mdi:weather-night"
            "input_datetime" -> when {
                // One made up to ask for the domain's own icon (the logbook's causes, the History panel's filter).
                a.isEmpty() -> null
                a["has_date"].let { it == null || it == false } -> "mdi:clock"
                a["has_time"].let { it == null || it == false } -> "mdi:calendar"
                else -> null
            }
            else -> null
        }
    }

    /**
     * HA's `attributeIcon` (`data/icons.ts`): the icon of [attribute]'s [value] (a climate's `hvac_action`), from the
     * integration's icons for the entity's translation key, else the domain's for its device class or its default.
     * Null until HA's icons are loaded, or when none is set.
     */
    fun attributeIcon(s: EntityState, attribute: String, value: String, since202612: Boolean = true): String? {
        val entry = registry[s.entityId]
        val domain = s.domain
        if (entry?.translationKey != null && entry.platform != null) {
            platformIcons[entry.platform]?.optJSONObject(domain)?.optJSONObject(entry.translationKey)
                ?.optJSONObject("state_attributes")?.optJSONObject(attribute)
                ?.let { fromAttributeTranslations(it, value) }?.let { return it }
        }
        // HA 2026.12: a group has no icons for its members' values (a light group's effects): a member's icon for
        // that value, never a member's default.
        if (since202612) {
            for (m in groupMembers(s)) {
                platformIcons[m.platform]?.optJSONObject(domain)?.optJSONObject(m.translationKey)
                    ?.optJSONObject("state_attributes")?.optJSONObject(attribute)?.optJSONObject("state")
                    ?.optString(value)?.takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        val comp = componentIcons[domain] ?: return null
        val t = s.deviceClass?.let { comp.optJSONObject(it)?.optJSONObject("state_attributes")?.optJSONObject(attribute) }
            ?: comp.optJSONObject("_")?.optJSONObject("state_attributes")?.optJSONObject(attribute)
            ?: return null
        return fromAttributeTranslations(t, value)
    }

    /** HA's `getIconFromTranslations` for an attribute value: its `state` match, else `default`. */
    private fun fromAttributeTranslations(t: JSONObject, value: String): String? =
        t.optJSONObject("state")?.optString(value)?.takeIf { it.isNotEmpty() } ?: t.optString("default").takeIf { it.isNotEmpty() }

    /** The domain's own icon for [s]'s state and device class, skipping the entity's and its integration's. */
    fun domainIcon(s: EntityState): String? {
        val comp = componentIcons[s.domain] ?: return null
        val byClass = s.deviceClass?.let { comp.optJSONObject(it) } ?: comp.optJSONObject("_") ?: return null
        return fromTranslations(byClass, s)
    }

    /** `state` match, then the `range` step at or under a numeric state, then `default`. */
    private fun fromTranslations(t: JSONObject, s: EntityState): String? {
        t.optJSONObject("state")?.optString(s.state)?.takeIf { it.isNotEmpty() }?.let { return it }
        val range = t.optJSONObject("range")
        val n = s.state.toDoubleOrNull()
        if (range != null && n != null) {
            var best: Double? = null
            var icon: String? = null
            val keys = range.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = k.toDoubleOrNull() ?: continue
                if (v <= n && (best == null || v > best)) { best = v; icon = range.optString(k) }
            }
            icon?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return t.optString("default").takeIf { it.isNotEmpty() }
    }

    /**
     * HA's translated state ([computeStateDisplay]'s lookup): the integration's label for the entity's translation
     * key, then the domain's label for its device class, then the domain's own. Null when HA hasn't sent the
     * translations yet; [state] itself when they're loaded and have no label, as HA shows it.
     */
    fun stateLabel(s: EntityState): String? {
        val entry = registry[s.entityId]
        val domain = s.domain
        ownWords(entry, domain)?.let { own -> stateLabels["$own.state.${s.state}"] }?.let { return it }
        s.deviceClass?.let { dc -> stateLabels["component.$domain.entity_component.$dc.state.${s.state}"]?.let { return it } }
        stateLabels["component.$domain.entity_component._.state.${s.state}"]?.let { return it }
        return if (domain in translatedDomains) s.state else null
    }

    /**
     * HA's `formatEntityAttributeValue` lookup for a string attribute ([attribute] `hvac_action` = `heating`): the
     * integration's label, the device class's, the domain's. Null when none is loaded.
     */
    fun attributeLabel(s: EntityState, attribute: String, value: String, since202612: Boolean = true): String? {
        val entry = registry[s.entityId]
        val domain = s.domain
        if (entry?.translationKey != null && entry.platform != null) {
            stateLabels["component.${entry.platform}.entity.$domain.${entry.translationKey}.state_attributes.$attribute.state.$value"]?.let { return it }
        }
        // HA 2026.12 (`computeMemberAttributeValueDisplay`): a group has no words for its members' values, so a
        // member's (in its domain, with a translation key), before the domain's.
        if (since202612) {
            for (m in groupMembers(s)) {
                stateLabels["component.${m.platform}.entity.$domain.${m.translationKey}.state_attributes.$attribute.state.$value"]?.let { return it }
            }
        }
        s.deviceClass?.let { dc -> stateLabels["component.$domain.entity_component.$dc.state_attributes.$attribute.state.$value"]?.let { return it } }
        return stateLabels["component.$domain.entity_component._.state_attributes.$attribute.state.$value"]
    }

    private class Member(val platform: String, val translationKey: String)

    /**
     * `computeGroupMemberEntries`: [s]'s members (`group_entities`, else `entity_id`) in its own domain whose registry
     * entries have a platform and a translation key; none when [s] isn't a group. A member's translations are there
     * when its integration's were loaded (an entity of it on the dashboard).
     */
    private fun groupMembers(s: EntityState): List<Member> {
        val ids = (s.attributes["group_entities"] ?: s.attributes["entity_id"]).let { v ->
            when (v) {
                is List<*> -> v.mapNotNull { it as? String }
                is org.json.JSONArray -> (0 until v.length()).mapNotNull { v.opt(it) as? String }
                else -> return emptyList()
            }
        }
        return ids.filter { it.substringBefore('.') == s.domain }.mapNotNull { id ->
            val e = registry[id] ?: return@mapNotNull null
            val p = e.platform ?: return@mapNotNull null
            val k = e.translationKey ?: return@mapNotNull null
            Member(p, k)
        }
    }

    private val idWord = Regex("""\bid\b""")
    private val ipWord = Regex("""\bip\b""")
    private val macWord = Regex("""\bmac\b""")
    private val gpsWord = Regex("""\bgps\b""")

    /**
     * HA's `formatEntityAttributeName` ([attribute] `fan_speed` = "Fan speed"): the integration's name for it, the
     * device class's, the domain's, else the attribute's own words, capitalized, as `computeAttributeNameDisplay`.
     */
    fun attributeName(s: EntityState, attribute: String): String {
        val entry = registry[s.entityId]
        val domain = s.domain
        if (entry?.translationKey != null && entry.platform != null) {
            stateLabels["component.${entry.platform}.entity.$domain.${entry.translationKey}.state_attributes.$attribute.name"]?.let { return it }
        }
        s.deviceClass?.let { dc -> stateLabels["component.$domain.entity_component.$dc.state_attributes.$attribute.name"]?.let { return it } }
        stateLabels["component.$domain.entity_component._.state_attributes.$attribute.name"]?.let { return it }
        return attribute.replace('_', ' ').replace(idWord, "ID").replace(ipWord, "IP")
            .replace(macWord, "MAC").replace(gpsWord, "GPS")
            .replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
    }

    /**
     * Every state label read so far (`component.<domain>.entity_component.<class>.state.<state>`, and an
     * integration's `component.<platform>.entity.…`), keyed as HA's `localize` reads them: for web islands.
     */
    fun stateLabels(): Map<String, String> = HashMap(stateLabels)

    /** Counts changes to the state labels (one added or replaced, or all forgotten): [stateLabels] differ after one. */
    @Volatile var labelRevision: Long = 0
        private set

    fun domainStateLabel(domain: String, state: String): String? = stateLabels["component.$domain.entity_component._.state.$state"]

    /** The localized name for [deviceClass] under [domain] (`component.<domain>.entity_component.<deviceClass>.name`), when loaded. */
    fun deviceClassName(domain: String, deviceClass: String): String? = stateLabels["component.$domain.entity_component.$deviceClass.name"]

    /** The unit [s]'s integration translates (`component.<platform>.entity.<domain>.<key>.unit_of_measurement`), when loaded. */
    fun translatedUnit(s: EntityState): String? {
        val own = ownWords(registry[s.entityId], s.domain) ?: return null
        return stateLabels["$own.unit_of_measurement"]
    }

    /** Where an integration's own words for [entry] start (`component.<platform>.entity.<domain>.<key>`), or null without a key. */
    private fun ownWords(entry: Entry?, domain: String): String? {
        if (entry?.translationKey == null || entry.platform == null) return null
        return "component.${entry.platform}.entity.$domain.${entry.translationKey}"
    }

    fun displayPrecision(entityId: String): Int? = registry[entityId]?.displayPrecision

    /**
     * HA's `formatNumber` for a state string with `getNumberFormatOptions`: the display precision when the registry
     * has one, no decimals when the step and the value are whole, else the decimals the string carries; in the
     * user's number format ([HaFormat]).
     */
    fun formatState(raw: String, displayPrecision: Int?, step: Double?): String =
        HaFormat.formatNumber(raw, HaLocale.current, HaFormat.numberOptions(raw, step, displayPrecision))

    /** HA's `formatNumber` for a number value: up to 2 decimals (or [maxDigits]), trailing zeros dropped. */
    fun formatValue(v: Double, maxDigits: Int = 2): String =
        HaFormat.formatNumber(v, HaLocale.current, HaFormat.NumberOptions(maximumFractionDigits = maxDigits))

    /** HA's `formatNumber` with fixed decimals ([digits] minimum and maximum), as cards pass `display_precision`. */
    fun formatFixed(v: Double, digits: Int): String =
        HaFormat.formatNumber(v, HaLocale.current, HaFormat.NumberOptions(digits, digits))
}
