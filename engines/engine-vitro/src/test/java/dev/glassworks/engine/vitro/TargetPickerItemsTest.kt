/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.panels.TargetPickerItems
import dev.glassworks.engine.vitro.panels.search.FuseKey
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * Vitro's add-target picker rows ([TargetPickerItems]) against HA's own lists (`getEntities`, `getDevices`,
 * `getAreasAndFloors`, `getLabels`), grouped and searched as `ha-target-picker` does: `target-picker/history.json`,
 * whose `expected` tools/vitro-parity/target-picker-oracle.mjs writes. On Robolectric: Android's `JSONObject` keeps its
 * keys in the order they came, as HA's registries (JS objects) list them; the plain JVM's `org.json` doesn't.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TargetPickerItemsTest {
    private val fx = JSONObject(javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/target-picker/history.json")!!.readBytes().toString(Charsets.UTF_8))

    private fun inputs(logbook: Boolean = false): TargetPickerItems.Inputs {
        val hass = fx.getJSONObject("hass")
        val states = hass.getJSONObject("states").let { s -> s.keys().asSequence().associateWith { s.getJSONObject(it) } }
        val registries = hass.getJSONObject("registries")
        val strings = fx.getJSONObject("strings")
        val entries = hass.getJSONObject("configEntryLookup")
        return TargetPickerItems.Inputs(
            states = LinkedHashMap(states),
            logbook = logbook,
            entities = registries.getJSONObject("entities"),
            devices = registries.getJSONObject("devices"),
            areas = registries.getJSONObject("areas"),
            floors = registries.getJSONObject("floors"),
            labels = hass.getJSONArray("labels"),
            configEntryDomains = entries.keys().asSequence().associateWith { entries.getJSONObject(it).getString("domain") },
            // HA's `localize`: its placeholders filled from the arguments, as HaText.ui fills them.
            localize = { key, args -> args.entries.fold(strings.optString(key, "")) { s, (k, v) -> s.replace("{$k}", v.toString()) } },
            locale = Locale.forLanguageTag(hass.getString("language")),
        )
    }

    /** One collator for the picker, not one per comparison: every query, every section, sorted with the same one. */
    @Test
    fun oneCollatorServesEverySort() {
        val inputs = inputs()
        val before = dev.glassworks.engine.vitro.model.HaStringCompare.built
        for (i in 0 until fx.getJSONArray("queries").length()) {
            val q = fx.getJSONArray("queries").getJSONObject(i)
            TargetPickerItems.rows(inputs, q.getString("search"), null)
        }
        org.junit.Assert.assertEquals(1, dev.glassworks.engine.vitro.model.HaStringCompare.built - before)
    }

    private fun row(r: TargetPickerItems.Row): String = when (r) {
        is TargetPickerItems.Row.Title -> "title ${r.text}"
        is TargetPickerItems.Row.Nothing -> "nothing for ${r.term}"
        is TargetPickerItems.Row.Item -> {
            val type = if (r.type == TargetPickerItems.Type.FLOOR) "floor" else r.type.key
            "${type}________${r.target} | ${r.primary} | ${r.secondary?.ifEmpty { null }} | ${r.domainName?.ifEmpty { null }} | child=${r.isChild} last=${r.last}"
        }
    }

    private fun expectedRow(o: JSONObject): String =
        if (o.has("title")) "title ${o.getString("title")}"
        else "${o.getString("id")} | ${o.getString("primary")} | ${o.opt("secondary").takeIf { it != JSONObject.NULL }} | " +
            "${o.opt("domain_name").takeIf { it != JSONObject.NULL }} | child=${o.getBoolean("is_child")} last=${o.getBoolean("last")}"

    @Test
    fun unnamedDevicesUseTheirEntryTypeForDisplayAndSearch() {
        val picker = inputs()
        fun device(id: String, entryType: String?) {
            picker.devices.put(id, JSONObject().put("id", id).put("name", "  ").put("entry_type", entryType))
        }
        device("weather", "service")
        device("hall", null)
        device("kitchen", "")
        val devices = TargetPickerItems.devices(picker).associateBy { it.target }
        assertEquals("Unnamed service", devices.getValue("weather").primary)
        assertEquals("Unnamed device", devices.getValue("hall").primary)
        assertEquals("Unnamed device", devices.getValue("kitchen").primary)
        val hits = TargetPickerItems.rows(picker, "service", TargetPickerItems.Type.DEVICE)
        assertTrue(hits.filterIsInstance<TargetPickerItems.Row.Item>().any { it.target == "weather" })
    }

    @Test
    fun logbookFiltersAllFourGroupsAsHaDoes() {
        val want = fx.getJSONArray("logbook")
        assertEquals((0 until want.length()).map { expectedRow(want.getJSONObject(it)) },
            TargetPickerItems.rows(inputs(logbook = true), "").map(::row))
    }

    @Test
    fun everyQueryListsWhatHasPickerLists() {
        val inputs = inputs()
        val queries = fx.getJSONArray("queries")
        val mismatches = ArrayList<String>()
        for (i in 0 until queries.length()) {
            val q = queries.getJSONObject(i)
            val section = q.optString("section").ifEmpty { null }?.let { s -> TargetPickerItems.Type.entries.first { it.key == s } }
            val search = q.getString("search")
            val got = TargetPickerItems.rows(inputs, search, section).map(::row)
            val want = fx.getJSONObject("expected").getJSONArray("${section?.key ?: "all"}|$search").let { a -> (0 until a.length()).map { expectedRow(a.getJSONObject(it)) } }
                // The picker's own items; its list adds the row that says there are none (ha-picker-combo-box, `_getItems`).
                .ifEmpty { listOf("nothing for ${search.trim()}") }
            if (got != want) mismatches += "\"$search\" (${section?.key ?: "all"}):\n  HA:    ${want.joinToString("\n         ")}\n  Vitro: ${got.joinToString("\n         ")}"
        }
        assertTrue("every query checked", queries.length() > 10)
        assertEquals(mismatches.joinToString("\n"), 0, mismatches.size)
    }

    @Test
    fun theSearchKeysAreHas() {
        // The keys the Fuse fixture's oracle read from HA's source (`*ComboBoxKeys`).
        val fuse = JSONObject(javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/fuse/multi-term.json")!!.readBytes().toString(Charsets.UTF_8)).getJSONObject("keys")
        fun keys(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it).let { k -> FuseKey(k.getString("name"), k.getDouble("weight")) } }
        assertEquals(keys(fuse.getJSONArray("entity")), TargetPickerItems.ENTITY_KEYS)
        assertEquals(keys(fuse.getJSONArray("device")), TargetPickerItems.DEVICE_KEYS)
        assertEquals(keys(fuse.getJSONArray("area")), TargetPickerItems.AREA_KEYS)
        assertEquals(keys(fuse.getJSONArray("label")), TargetPickerItems.LABEL_KEYS)
    }
}
