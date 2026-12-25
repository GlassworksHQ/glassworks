/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.cards.HaBrandPictures
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.HaStringCompare
import dev.glassworks.engine.vitro.panels.search.FuseIndex
import dev.glassworks.engine.vitro.panels.search.FuseKey
import dev.glassworks.engine.vitro.panels.search.MultiTermSearch
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * The rows of HA's add-target picker (`ha-target-picker`'s `_getItemsMemoized`, frontend 20261125.1) as the History
 * panel opens it: no domain, device class or entity filter, the targets already picked left out. Four groups, each a
 * section with its title while no section chip is on: entities (`getEntities`), devices (`getDevices`, nested),
 * areas and floors (`getAreasAndFloors`) and labels (`getLabels`), each searched as `_filterGroup` searches it
 * ([MultiTermSearch]: sorted for entities and labels, in list order for devices and areas).
 *
 * The registries are HA's frontend's (`hass.entities`, `hass.devices`, `hass.areas`, `hass.floors`, as
 * [dev.glassworks.engine.vitro.data.HassRegistries] builds them), the label registry's list, and the config entries'
 * domains by entry id (`configEntryLookup`).
 */
object TargetPickerItems {
    /** `TargetType` without floors, as the section chips have them. */
    enum class Type(val key: String) { ENTITY("entity"), DEVICE("device"), AREA("area"), FLOOR("floor"), LABEL("label") }

    /** A row: a section's title, or a target. */
    sealed class Row {
        data class Title(val text: String) : Row()

        /** Nothing to pick (`NO_ITEMS_AVAILABLE_ID`): of what was searched for ([term]), or with an empty one nothing at all. */
        data class Nothing(val term: String) : Row()
        data class Item(
            val type: Type,
            /** The target's own id (entity id, device id, area id, floor id, label id). */
            val target: String,
            val primary: String,
            val secondary: String? = null,
            /** An entity's or device's integration name, at the row's end (`domain_name`). */
            val domainName: String? = null,
            /** An area's, floor's or label's own icon (`mdi:…`), if it has one. */
            val icon: String? = null,
            /** A label's color. */
            val color: String? = null,
            /** A device under its parent (`is_child`), and the last of them (`last`); an area under its floor. */
            val isChild: Boolean = false,
            val last: Boolean = false,
            internal val searchLabels: Map<String, Any?> = emptyMap(),
            internal val sortingLabel: String = "",
            /** Only a device's primary config entry supplies a brand, independent of its translated title. */
            val brandDomain: String? = null,
        ) : Row()
    }

    /** HA's `*ComboBoxKeys` (`src/data/` picker modules): what each group's search reads, and how much each counts. */
    val ENTITY_KEYS = listOf(FuseKey("search_labels.entityName", 10.0), FuseKey("search_labels.friendlyName", 8.0),
        FuseKey("search_labels.deviceName", 7.0), FuseKey("search_labels.parentDeviceName", 6.0),
        FuseKey("search_labels.areaName", 6.0), FuseKey("search_labels.domainName", 6.0), FuseKey("search_labels.entityId", 3.0))
    val DEVICE_KEYS = listOf(FuseKey("search_labels.deviceName", 10.0), FuseKey("search_labels.areaName", 8.0),
        FuseKey("search_labels.domainName", 4.0), FuseKey("search_labels.domain", 4.0), FuseKey("search_labels.viaDeviceName", 3.0),
        FuseKey("search_labels.viaDeviceArea", 3.0), FuseKey("search_labels.parentDeviceName", 3.0), FuseKey("search_labels.childDeviceNames", 3.0))
    val AREA_KEYS = listOf(FuseKey("search_labels.name", 10.0), FuseKey("search_labels.aliases", 8.0),
        FuseKey("search_labels.floorName", 6.0), FuseKey("search_labels.relatedAreas", 4.0), FuseKey("search_labels.id", 3.0))
    val LABEL_KEYS = listOf(FuseKey("search_labels.name", 10.0), FuseKey("search_labels.description", 5.0), FuseKey("search_labels.id", 4.0))

    /** What the picker is built from. [states] by entity id: its state's attributes as HA's `hass.states` has them. */
    class Inputs(
        val states: Map<String, JSONObject>,
        val entities: JSONObject,
        val devices: JSONObject,
        val areas: JSONObject,
        val floors: JSONObject,
        val labels: JSONArray,
        /** The config entries' domains by entry id (`configEntryLookup[id].domain`). */
        val configEntryDomains: Map<String, String>,
        /**
         * HA's `localize` for the keys the picker reads (`component.<domain>.title`, the section titles, …), with its
         * placeholders' values.
         */
        val localize: (String, Map<String, Any?>) -> String,
        val locale: Locale = Locale.getDefault(),
        /** The picked targets, left out of the list (`targetValue`). */
        val picked: Map<String, List<String>> = emptyMap(),
        val logbook: Boolean = false,
    ) {
        /** ha-panel-logbook's filterLogbookCompatibleEntities. Explicit targets in the URL remain selected. */
        internal val compatible by lazy {
            states.filter { (id, state) -> HaLogbook.compatible(EntityStore.stateOf(id, state)) }.keys
        }

        /** Filtered registry groups are independent of the current search and section. */
        internal val groups by lazy { if (logbook) compatibleGroups(this) else null }

        /**
         * `caseInsensitiveStringCompare` in the user's language: one collator for every sort while the picker is open
         * (building one is costly, and a sort compares thousands of times).
         */
        internal val compare: Comparator<String> by lazy { HaStringCompare(locale, caseInsensitive = true) }
    }

    /**
     * The picker's rows for [search] and the section chip on ([section], or null for all): `_getItemsMemoized`.
     */
    fun rows(inputs: Inputs, search: String, section: Type? = null): List<Row> {
        val out = ArrayList<Row>()
        val term = search.trim()
        fun group(type: Type, titleKey: String, items: List<Row.Item>) {
            if (section == null && items.isNotEmpty()) out += Row.Title(inputs.localize(titleKey, emptyMap()))
            out += items
        }
        if (section == null || section == Type.ENTITY) {
            var items = entities(inputs).sortedWith { a, b -> inputs.compare.compare(a.sortingLabel, b.sortingLabel) }
            if (term.isNotEmpty()) items = filter(items, term, ENTITY_KEYS, sorted = true)
            group(Type.ENTITY, "ui.components.target-picker.type.entities", items)
        }
        if (section == null || section == Type.DEVICE) {
            var items = devices(inputs)
            if (term.isNotEmpty()) items = filter(items, term, DEVICE_KEYS, sorted = false)
            // The tree's "last child" again, over what the search left.
            items = items.mapIndexed { i, item ->
                if (!item.isChild) item else item.copy(last = items.getOrNull(i + 1)?.isChild != true)
            }
            group(Type.DEVICE, "ui.components.target-picker.type.devices", items)
        }
        if (section == null || section == Type.AREA) {
            var items = areasAndFloors(inputs)
            if (term.isNotEmpty()) items = filter(items, term, AREA_KEYS, sorted = false)
            items = items.mapIndexed { i, item ->
                val next = items.getOrNull(i + 1)
                if (next == null || (item.type == Type.AREA && next.type == Type.FLOOR)) item.copy(last = true) else item
            }
            group(Type.AREA, "ui.components.target-picker.type.areas", items)
        }
        if (section == null || section == Type.LABEL) {
            var items = labels(inputs).sortedWith { a, b -> inputs.compare.compare(a.sortingLabel, b.sortingLabel) }
            if (term.isNotEmpty()) items = filter(items, term, LABEL_KEYS, sorted = true)
            group(Type.LABEL, "ui.components.target-picker.type.labels", items)
        }
        if (out.isEmpty()) out += Row.Nothing(term)
        return out
    }

    /** `_filterGroup`: [items] indexed by [keys] and searched for [term], best first ([sorted]) or in their order. */
    private fun filter(items: List<Row.Item>, term: String, keys: List<FuseKey>, sorted: Boolean): List<Row.Item> {
        val docs = items.map { mapOf("id" to idOf(it), "primary" to it.primary, "secondary" to it.secondary, "search_labels" to it.searchLabels) }
        val index = FuseIndex(keys, docs)
        val found = if (sorted) MultiTermSearch.sorted(index, term) { idOf(items[it]) } else MultiTermSearch.unsorted(index, term, keys)
        return found.map { items[it] }
    }

    /** The row's id as the picker has it: its type and target, joined (`${type}________${id}`). */
    private fun idOf(item: Row.Item) = "${if (item.type == Type.FLOOR) "floor" else item.type.key}$SEPARATOR${item.target}"

    private const val SEPARATOR = "________"

    // --- Entities ------------------------------------------------------------------------------------------------

    internal class Groups(val devices: Set<String>, val areas: Set<String>, val labels: Set<String>)

    /** getDevices includes a matching child's parent. getAreasAndFloors and getLabels use direct membership. */
    private fun compatibleGroups(inputs: Inputs): Groups {
        val entities = jsObjectValues(inputs.entities).filter { str(it, "entity_id") in inputs.compatible }
        val deviceIds = entities.mapNotNull { str(it, "device_id") }.toSet()
        val devices = jsObjectValues(inputs.devices).filter { str(it, "id") in deviceIds }
        val areas = (entities + devices).mapNotNull { str(it, "area_id") }.toSet()
        val labels = mutableSetOf<String>()
        fun collect(item: JSONObject) {
            val ids = item.optJSONArray("labels") ?: return
            for (i in 0 until ids.length()) labels += ids.optString(i)
        }
        devices.forEach(::collect)
        entities.forEach(::collect)
        // getLabels starts with labeled entities, plus devices and the areas of those two sets.
        val labeled = entities.filter { (it.optJSONArray("labels")?.length() ?: 0) > 0 }
        for (item in devices + labeled) {
            str(item, "area_id")?.let { inputs.areas.optJSONObject(it) }?.let(::collect)
        }
        return Groups(deviceIds + devices.mapNotNull { str(it, "parent_device_id") }, areas, labels)
    }

    /** `getEntities`: every entity with a state, but the picked ones, with its picker display and search labels. */
    internal fun entities(inputs: Inputs): List<Row.Item> {
        val picked = inputs.picked["entity_id"].orEmpty().toSet()
        val domainNames = HashMap<String, String>()
        return inputs.states.keys.filter { it !in picked && (!inputs.logbook || it in inputs.compatible) }.map { entityId ->
            val stateObj = inputs.states.getValue(entityId)
            val domain = entityId.substringBefore('.')
            val domainName = domainNames.getOrPut(domain) { domainToName(inputs, domain) }
            val (primary, secondary) = pickerDisplay(inputs, entityId, stateObj)
            val parts = nameParts(inputs, entityId, stateObj, followContext = false)
            Row.Item(
                type = Type.ENTITY, target = entityId, primary = primary, secondary = secondary, domainName = domainName,
                sortingLabel = listOfNotNull(primary.ifEmpty { null }, secondary?.ifEmpty { null }).joinToString("_"),
                searchLabels = mapOf(
                    "entityName" to parts.entity?.ifEmpty { null },
                    "friendlyName" to computeStateName(entityId, stateObj).ifEmpty { null },
                    "deviceName" to parts.device?.ifEmpty { null },
                    "parentDeviceName" to parts.parentDevice?.ifEmpty { null },
                    "areaName" to parts.area?.ifEmpty { null },
                    "domainName" to domainName.ifEmpty { null },
                    "entityId" to entityId,
                ),
            )
        }
    }

    /** `computeEntityNameParts`'s parts. */
    internal data class NameParts(val entity: String?, val device: String? = null, val parentDevice: String? = null, val area: String? = null)

    /**
     * `computeEntityNameParts` (`compute_entity_name_display.ts`): without a registry entry, the state's name alone;
     * else its own name, and its device's and parent device's as `next_name_part` reaches them ([followContext]), or
     * always without, and its area (its own, else its device's, else the parent's).
     */
    internal fun nameParts(inputs: Inputs, entityId: String, stateObj: JSONObject, followContext: Boolean = true): NameParts {
        val entry = inputs.entities.optJSONObject(entityId) ?: return NameParts(computeStateName(entityId, stateObj))
        val device = str(entry, "device_id")?.let { inputs.devices.optJSONObject(it) }
        val parent = device?.let { str(it, "parent_device_id") }?.let { inputs.devices.optJSONObject(it) }
        val areaId = str(entry, "area_id") ?: device?.let { deviceAreaId(inputs, it) }
        val area = areaId?.let { inputs.areas.optJSONObject(it) }
        // `computeEntityEntryName`: `entry.name ?? original_name`, empty as none.
        val entityName = (if (entry.has("name") && !entry.isNull("name")) entry.optString("name") else str(entry, "original_name"))?.ifEmpty { null }
        val nameDevice = device.takeIf { !followContext || str(entry, "next_name_part") == "device" || entityName == null }
        val nameParent = parent.takeIf {
            !followContext || (str(entry, "next_name_part") == "device" && device?.let { d -> str(d, "next_name_part") } == "parent_device")
        }
        return NameParts(entityName, nameDevice?.let(::deviceName), nameParent?.let(::deviceName), area?.let { str(it, "name")?.trim() })
    }

    /**
     * `computeEntityPickerDisplay`: the entity's own name (else its device's, else its id), and under it its area,
     * parent device and device (the device only when the name is the entity's own), joined by " ▸ ".
     */
    internal fun pickerDisplay(inputs: Inputs, entityId: String, stateObj: JSONObject): Pair<String, String?> {
        val parts = nameParts(inputs, entityId, stateObj)
        val primary = parts.entity?.ifEmpty { null } ?: parts.device?.ifEmpty { null } ?: entityId
        val secondary = listOfNotNull(parts.area, parts.parentDevice, if (!parts.entity.isNullOrEmpty()) parts.device else null)
            .filter { it.isNotEmpty() }.joinToString(" ▸ ").ifEmpty { null }
        return primary to secondary
    }

    /** `computeStateName`: the friendly name as a string, or the object id's words when it has none. */
    internal fun computeStateName(entityId: String, stateObj: JSONObject): String {
        val attrs = stateObj.optJSONObject("attributes") ?: JSONObject()
        if (!attrs.has("friendly_name")) return entityId.substringAfter('.').replace('_', ' ')
        val v = attrs.opt("friendly_name")
        return if (v == null || v == JSONObject.NULL) "" else v.toString()
    }

    /** `domainToName`: the integration's `component.<domain>.title`, else its domain. */
    internal fun domainToName(inputs: Inputs, domain: String): String = inputs.localize("component.$domain.title", emptyMap()).ifEmpty { domain }

    // --- Devices -------------------------------------------------------------------------------------------------

    /**
     * `getDevices({ nested: true })`: every enabled device but the picked ones and their children, named
     * (`computeDeviceNameDisplay`), with its area (inherited from its parent, else its via device's), its integration;
     * the top-level ones by name, each followed by its children by name.
     */
    internal fun devices(inputs: Inputs): List<Row.Item> {
        val picked = inputs.picked["device_id"].orEmpty().toSet()
        val all = jsObjectValues(inputs.devices)
        val exclude = if (picked.isEmpty()) emptySet() else picked + all.filter { str(it, "parent_device_id") in picked }.mapNotNull { str(it, "id") }
        val groups = inputs.groups
        val input = all.filter { str(it, "disabled_by") == null && str(it, "id") !in exclude &&
            (groups == null || str(it, "id") in groups.devices) }
        val itemById = LinkedHashMap<String, Row.Item>()
        for (device in input) {
            val id = str(device, "id") ?: continue
            val name = deviceNameDisplay(inputs, device)
            val (areaName, viaName, viaAreaName, parentName) = deviceAreaLabel(inputs, device)
            val domain = str(device, "primary_config_entry")?.let { inputs.configEntryDomains[it] }
            val domainName = domain?.let { domainToName(inputs, it) }
            val primary = name.ifEmpty { inputs.localize("ui.components.device-picker.unnamed_device", emptyMap()) }
            itemById[id] = Row.Item(
                type = Type.DEVICE, target = id, primary = primary, secondary = areaName, domainName = domainName,
                brandDomain = domain?.takeIf(HaBrandPictures.INTEGRATION_DOMAIN::matches),
                sortingLabel = listOfNotNull(primary, areaName, domainName).filter { it.isNotEmpty() }.joinToString("_"),
                searchLabels = mapOf("deviceName" to name, "areaName" to areaName?.ifEmpty { null }, "domain" to domain?.ifEmpty { null },
                    "domainName" to domainName?.ifEmpty { null }, "viaDeviceName" to viaName?.ifEmpty { null },
                    "viaDeviceArea" to viaAreaName?.ifEmpty { null }, "parentDeviceName" to parentName?.ifEmpty { null }),
            )
        }
        val present = itemById.keys
        val children = LinkedHashMap<String, MutableList<String>>()
        val top = ArrayList<String>()
        for (device in input) {
            val id = str(device, "id") ?: continue
            val parent = str(device, "parent_device_id")
            if (parent != null && parent in present) children.getOrPut(parent) { ArrayList() } += id else top += id
        }
        val byName = Comparator<String> { a, b -> inputs.compare.compare(itemById.getValue(a).primary, itemById.getValue(b).primary) }
        val out = ArrayList<Row.Item>()
        for (id in top.sortedWith(byName)) {
            val parentItem = itemById.getValue(id)
            val kids = children[id]?.sortedWith(byName)
            if (kids == null) { out += parentItem; continue }
            out += parentItem.copy(searchLabels = parentItem.searchLabels + ("childDeviceNames" to kids.joinToString(" ") { itemById.getValue(it).primary }))
            kids.forEachIndexed { i, kid -> out += itemById.getValue(kid).copy(isChild = true, last = i == kids.size - 1) }
        }
        return out
    }

    /** `computeDeviceName`: the user's name for it, else its own, trimmed. */
    private fun deviceName(device: JSONObject): String? = (str(device, "name_by_user")?.ifEmpty { null } ?: str(device, "name"))?.trim()

    /** `computeDeviceNameDisplay`: its name, else "Unnamed <type>". */
    private fun deviceNameDisplay(inputs: Inputs, device: JSONObject): String =
        deviceName(device)?.ifEmpty { null } ?: inputs.localize(
            "ui.panel.config.devices.unnamed_device",
            // The type goes in as the template's own argument, so a translation places it (compute_device_name.ts).
            mapOf("type" to inputs.localize("ui.panel.config.devices.type.${str(device, "entry_type")?.ifEmpty { null } ?: "device"}", emptyMap())),
        )

    /** `getDeviceAreaId`: its own area, else its parent's. */
    private fun deviceAreaId(inputs: Inputs, device: JSONObject): String? =
        str(device, "area_id") ?: str(device, "parent_device_id")?.let { inputs.devices.optJSONObject(it) }?.let { str(it, "area_id") }

    /** `computeDeviceAreaLabel`: its area's name, else its via device's area ▸ via device, else the via device. */
    private fun deviceAreaLabel(inputs: Inputs, device: JSONObject): List<String?> {
        val area = deviceAreaId(inputs, device)?.let { inputs.areas.optJSONObject(it) }
        val via = str(device, "via_device_id")?.let { inputs.devices.optJSONObject(it) }
        val viaName = via?.let { deviceNameDisplay(inputs, it) }
        val viaArea = via?.let { deviceAreaId(inputs, it) }?.let { inputs.areas.optJSONObject(it) }
        val viaAreaName = viaArea?.let { str(it, "name")?.trim() }
        val parentName = str(device, "parent_device_id")?.let { inputs.devices.optJSONObject(it) }?.let { deviceNameDisplay(inputs, it) }
        val areaName = if (area != null) str(area, "name")?.trim()
            else if (!viaAreaName.isNullOrEmpty()) "$viaAreaName ▸ $viaName"
            else viaName?.ifEmpty { null }
        return listOf(areaName, viaName, viaAreaName, parentName)
    }

    // --- Areas and floors ----------------------------------------------------------------------------------------

    /** `getAreasAndFloors`: each floor, then its areas, the picked ones left out; then the areas with no floor. */
    internal fun areasAndFloors(inputs: Inputs): List<Row.Item> {
        val pickedAreas = inputs.picked["area_id"].orEmpty().toSet()
        val pickedFloors = inputs.picked["floor_id"].orEmpty().toSet()
        val groups = inputs.groups
        val areas = jsObjectValues(inputs.areas).filter { str(it, "area_id") !in pickedAreas }
            .filter { groups == null || str(it, "area_id") in groups.areas }
            .filter { str(it, "floor_id") == null || str(it, "floor_id") !in pickedFloors }
        val floors = jsObjectValues(inputs.floors).filter { str(it, "floor_id") !in pickedFloors }
        val byFloor = LinkedHashMap<String, MutableList<JSONObject>>()
        val unassigned = ArrayList<JSONObject>()
        for (area in areas) {
            val f = str(area, "floor_id")
            if (f != null) byFloor.getOrPut(f) { ArrayList() } += area else unassigned += area
        }
        fun aliases(o: JSONObject) = o.optJSONArray("aliases")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        fun areaItem(area: JSONObject, floorName: String?, child: Boolean): Row.Item {
            val id = str(area, "area_id")!!
            val name = str(area, "name")?.trim()
            val labels = linkedMapOf<String, Any?>("id" to id, "name" to name?.ifEmpty { null }, "aliases" to aliases(area).joinToString(", ").ifEmpty { null })
            if (child) labels["floorName"] = floorName?.ifEmpty { null }
            return Row.Item(type = Type.AREA, target = id, primary = name?.ifEmpty { null } ?: id, icon = str(area, "icon"), searchLabels = labels)
        }
        val out = ArrayList<Row.Item>()
        for (floor in floors) {
            val id = str(floor, "floor_id") ?: continue
            val floorAreas = byFloor[id].orEmpty()
            if (groups != null && floorAreas.isEmpty()) continue
            val floorName = str(floor, "name")?.trim()
            val related = floorAreas.flatMap { a -> listOfNotNull(str(a, "area_id"), str(a, "name")?.trim()?.ifEmpty { null }) + aliases(a) }
            out += Row.Item(type = Type.FLOOR, target = id, primary = floorName ?: "", icon = str(floor, "icon"),
                searchLabels = mapOf("id" to id, "name" to floorName?.ifEmpty { null }, "aliases" to aliases(floor).joinToString(", ").ifEmpty { null },
                    "relatedAreas" to related.joinToString(" ").ifEmpty { null }))
            for (area in floorAreas) out += areaItem(area, floorName, child = true)
        }
        for (area in unassigned) out += areaItem(area, null, child = false)
        return out
    }

    // --- Labels --------------------------------------------------------------------------------------------------

    /** `getLabels`: every label but the picked ones, by name. */
    internal fun labels(inputs: Inputs): List<Row.Item> {
        val picked = inputs.picked["label_id"].orEmpty().toSet()
        val groups = inputs.groups
        return (0 until inputs.labels.length()).mapNotNull { inputs.labels.optJSONObject(it) }
            .filter { str(it, "label_id") !in picked && (groups == null || str(it, "label_id") in groups.labels) }
            .map { label ->
                val id = str(label, "label_id")!!
                val name = label.optString("name")
                Row.Item(type = Type.LABEL, target = id, primary = name, secondary = str(label, "description") ?: "", icon = str(label, "icon"),
                    color = str(label, "color"), sortingLabel = name,
                    searchLabels = mapOf("name" to name, "description" to str(label, "description"), "id" to id))
            }
    }

    // --- Helpers -------------------------------------------------------------------------------------------------

    /** A string field, or null when it's absent or null. */
    private fun str(o: JSONObject, key: String): String? = if (o.has(key) && !o.isNull(key)) o.optString(key) else null

    /** `Object.values(obj)` of a registry keyed by id: integer-like keys first, ascending, then the rest as inserted. */
    internal fun jsObjectValues(obj: JSONObject): List<JSONObject> {
        val keys = obj.keys().asSequence().toList()
        fun isIndex(s: String) = s.isNotEmpty() && s.all { it in '0'..'9' } && (s == "0" || s[0] != '0') && s.length <= 10 && s.toLong() < 4294967295L
        val (ints, rest) = keys.partition(::isIndex)
        return (ints.sortedBy { it.toLong() } + rest).mapNotNull { obj.optJSONObject(it) }
    }
}
