/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowLayout
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.EventEndBox
import dev.glassworks.engine.vitro.cards.HaErrorCardView
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.device.ShownChars
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import android.text.Layout
import android.text.Spanned
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.HaStateDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.GeckoMarkerRun
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * Slice 3a of the core-card audit (HA frontend 20261125.1):
 * - 2026.12 `secondary_info` (state-display content strings and lists),
 * - special rows (`section`, `attribute`, explicit `simple-entity` and `toggle-entity`),
 * - newly claimed entity row domains (`device_tracker`, `person`, `group`, `remote`, `vacuum`, `alert`, `event`,
 *   `update`, `timer`), keeping the one-view fast path ([EntityRowView]) for plain rows.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class EntityRows3aTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<Triple<String, String, JSONObject?>>()
    private val moreInfo = ArrayList<String>()
    private var now = NOW
    private var fontScale = 1f
    private var haConfig = JSONObject().put("unit_system", JSONObject().put("temperature", "°C").put("length", "km"))

    @After fun reset() {
        EntityRowView.enabled = true
        fontScale = 1f
        activity.applicationInfo.flags = activity.applicationInfo.flags and ApplicationInfo.FLAG_SUPPORTS_RTL.inv()
        HaDisplay.reset()
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true).copy(fontScale = fontScale), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ -> calls += Triple(d, s, data) },
        navigate = {}, openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haConfig = { haConfig },
        now = { now },
        watchEntity = { watched += it },
    )

    /** The entities a card asked for once it was up ([VitroCardContext.watchEntity]). */
    private val watched = ArrayList<String>()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun shown(v: View, root: View): Boolean {
        var x: View? = v
        while (x != null && x !== root) {
            if (x.visibility != View.VISIBLE) return false
            x = x.parent as? View
        }
        return true
    }
    private fun texts(v: View): List<String> = all(v).filter { shown(it, v) }.flatMap(::drawnWords).filter { it.isNotEmpty() }
    private fun switches(v: View): List<HaSwitchView> = all(v).filterIsInstance<HaSwitchView>().filter { shown(it, v) }
    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>, lastChangedSec: Double = (NOW - 5 * 60_000) / 1000.0) =
        store.putLocal(EntityState(id, state, mapOf(*attrs), lastChanged = lastChangedSec, lastUpdated = lastChangedSec))
    private fun card(json: String): EntitiesCardView {
        val parsed = LovelaceParser.parseCard(JSONObject(json))
        return if (parsed.type == "entity-filter") EntitiesCardView(ctx(), EntityFilterConfig.innerCard(parsed), parsed.raw)
        else EntitiesCardView(ctx(), parsed)
    }
    private fun entities(vararg rows: String, title: String? = null): EntitiesCardView {
        val t = if (title != null) """"title": "$title", """ else ""
        return card("""{"type": "entities", $t"entities": [${rows.joinToString(",")}]}""")
    }
    private fun layout(v: View, wDp: Int = 500) {
        val dp = activity.resources.displayMetrics.density
        v.measure(View.MeasureSpec.makeMeasureSpec((wDp * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    @Test fun headerSwitchUsesTheDashboardsLanguage() {
        val language = HaText.language
        val previous = HaText.installed()
        try {
            HaText.install("es", mapOf("ui.panel.lovelace.editor.card.entities.toggle" to "Alternar entidades."))
            put("light.a", "on")
            put("light.b", "off")
            val card = entities("\"light.a\"", "\"light.b\"", title = "Luces")
            assertEquals("Alternar entidades", switches(card).first().contentDescription)
        } finally {
            if (language == null) HaText.reset() else HaText.install(language, previous)
        }
    }

    @Test fun entitiesGapUsesSpecificThenSharedThenDefaultSpacing() {
        put("sensor.a", "1")
        put("sensor.b", "2")
        put("sensor.c", "3")
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":["sensor.a","sensor.b","sensor.c"]}"""))
        fun checkGap(expected: Float, vars: Map<String, String>) {
            val c = ctx().apply { cardVars = vars }
            val card = EntitiesCardView(c, cfg)
            layout(card)
            val rows = all(card).filterIsInstance<EntityRowView>()
            assertEquals(3, rows.size)
            assertEquals(c.px(expected), rows[1].top - rows[0].bottom)
            card.setExternalRowFilter(booleanArrayOf(true, false, true))
            layout(card)
            assertEquals(c.px(expected), rows[2].top - rows[0].bottom)
        }
        val shared = mapOf("card-row-gap" to "4px")
        checkGap(8f, emptyMap())
        checkGap(4f, shared)
        checkGap(0f, mapOf("entities-card-row-gap" to "0px"))
        checkGap(2f, shared + ("entities-card-row-gap" to "2px"))
    }

    // ---- 1. secondary_info (HA 2026.12 state-display content & lists) ----

    @Test fun secondaryInfoAccepts202612LastChangedAndTicks() {
        put("sensor.door", "21", "friendly_name" to "Door Temp", "unit_of_measurement" to "°C", lastChangedSec = (NOW - 60_000) / 1000.0)
        val raw = JSONObject("""{"type": "entities", "entities": [{"entity": "sensor.door", "secondary_info": "last_changed"}]}""")
        assertTrue("native-options claims last_changed", NativeOptions.cardReasons("entities", raw).isEmpty())
        val c = card(raw.toString())
        activity.setContentView(c)
        layout(c)
        assertTrue("shows relative time: ${texts(c)}", texts(c).contains("1 minute ago"))
        now = NOW + 2 * 3_600_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertTrue("ticks as clock advances: ${texts(c)}", texts(c).contains("2 hours ago"))
    }

    @Test fun secondaryInfoAcceptsAttributesListsAndNameParts() {
        HaDisplay.applyFloors(JSONArray("""[{"floor_id": "up", "name": "Upstairs"}]"""))
        HaDisplay.applyAreas(JSONArray("""[{"area_id": "office", "name": "Office", "floor_id": "up"}]"""))
        HaDisplay.applyDevices(JSONArray("""[{"id": "d1", "name": "Desk Lamp Device", "area_id": "office"}]"""))
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray("""[{"ei": "light.desk", "di": "d1"}]""")))
        put("light.desk", "on", "friendly_name" to "Desk", "brightness" to 166, "color_temp_kelvin" to 3000, lastChangedSec = (NOW - 120_000) / 1000.0)
        put("sensor.t", "21.4", "friendly_name" to "Temp", "unit_of_measurement" to "°C")
        val raw = JSONObject("""{"type": "entities", "entities": [
            {"entity": "light.desk", "secondary_info": "color_temp_kelvin"},
            {"entity": "light.desk", "secondary_info": ["area_name", "brightness", "last_changed"]},
            {"entity": "light.desk", "secondary_info": ["floor_name", "device_name"]},
            {"entity": "sensor.t", "secondary_info": []}
        ]}""")
        assertTrue("native-options claims attribute, list, name parts, empty list: ${NativeOptions.cardReasons("entities", raw)}",
            NativeOptions.cardReasons("entities", raw).isEmpty())
        // Since 2027.1 two name parts read as one name, without the dot.
        for ((version, names) in listOf("2026.12.0" to "Upstairs · Desk Lamp Device", "2027.1.0" to "Upstairs Desk Lamp Device")) {
            haConfig.put("version", version)
            val c = card(raw.toString())
            layout(c)
            val t = texts(c)
            assertTrue("formatted attribute with unit: $t", t.contains("3,000\u00A0K"))
            assertTrue("list joined with dot separator: $t", t.contains("Office · 65% · 2 minutes ago"))
            assertTrue("$version floor and device name parts: $t", t.contains(names))
            // Empty list `[]` is truthy in JS -> shows secondary line falling back to state.
            assertEquals("empty list falls back to formatted state as secondary line: $t", 2, t.count { it == "21.4\u00A0°C" })
        }
    }

    @Test fun secondaryInfoEmptyStringAndNoneStayOnFastPath() {
        put("sensor.t", "21", "friendly_name" to "Temp", "unit_of_measurement" to "°C")
        val raw = JSONObject("""{"type": "entities", "entities": [
            {"entity": "sensor.t", "secondary_info": ""},
            {"entity": "sensor.t", "secondary_info": "none"}
        ]}""")
        assertTrue(NativeOptions.cardReasons("entities", raw).isEmpty())
        val c = card(raw.toString())
        layout(c)
        assertEquals("both use one-view fast path", 2, all(c).filterIsInstance<EntityRowView>().size)
    }

    // ---- 2. Special rows: section, attribute, simple-entity, toggle-entity ----

    @Test fun sectionRowMatchesHaDividerSpanAndFirstChildHiding() {
        put("light.a", "on", "friendly_name" to "Lamp A")
        put("light.b", "off", "friendly_name" to "Lamp B")
        // Section as FIRST row WITHOUT card title -> divider hidden, label topMargin 0.
        val noTitleRaw = JSONObject("""{"type": "entities", "entities": [
            {"type": "section", "label": "First Group"},
            "light.a",
            {"type": "section", "label": "Second Group"},
            "light.b"
        ]}""")
        assertTrue("native-options claims section row: ${NativeOptions.cardReasons("entities", noTitleRaw)}",
            NativeOptions.cardReasons("entities", noTitleRaw).isEmpty())
        val noTitle = card(noTitleRaw.toString())
        layout(noTitle, 324)
        val dp = activity.resources.displayMetrics.density
        val firstLabel = all(noTitle).filterIsInstance<TextView>().first { it.text == "First Group" }
        val secondLabel = all(noTitle).filterIsInstance<TextView>().first { it.text == "Second Group" }
        val firstSection = firstLabel.parent as ViewGroup
        val secondSection = secondLabel.parent as ViewGroup
        val col = firstSection.parent as View
        assertEquals("label starts 24px from column edge (16 + 8)", 24f * dp, (firstSection.left + firstLabel.left).toFloat(), 1.5f)
        // First section divider hidden when card has no header; second section divider visible and full column width (edge-to-edge).
        assertEquals("first section's divider is GONE without header", View.GONE, firstSection.getChildAt(0).visibility)
        assertEquals("second section's divider is VISIBLE", View.VISIBLE, secondSection.getChildAt(0).visibility)
        assertEquals("section divider spans full column width (margin -16px)", col.width, secondSection.getChildAt(0).width)
        assertTrue("first label left > 0 (${firstLabel.left})", firstLabel.left > 0)

        // Section as FIRST row WITH card title -> divider IS visible!
        val titled = entities("""{"type": "section", "label": "Under Title"}""", """"light.a"""", title = "Lights")
        layout(titled, 324)
        val titledLabel = all(titled).filterIsInstance<TextView>().first { it.text == "Under Title" }
        val titledSection = titledLabel.parent as ViewGroup
        assertEquals("first section's divider is VISIBLE under card header", View.VISIBLE, titledSection.getChildAt(0).visibility)
    }

    @Test fun attributeRowFormatsAttributePrefixSuffixHideUnitAndTimeFormat() {
        put("light.desk", "on", "friendly_name" to "Desk", "brightness" to 166, "color_mode" to "brightness", "null_attr" to null)
        put("sun.sun", "above_horizon", "friendly_name" to "Sun", "elevation" to 32.5, "next_rising" to "2026-11-12T19:08:00+00:00")
        val raw = JSONObject("""{"type": "entities", "entities": [
            {"type": "attribute", "entity": "sun.sun", "attribute": "elevation", "name": "Elevation"},
            {"type": "attribute", "entity": "light.desk", "attribute": "brightness", "prefix": "Level ", "suffix": " pct"},
            {"type": "attribute", "entity": "light.desk", "attribute": "missing_key", "name": "Missing"},
            {"type": "attribute", "entity": "light.desk", "attribute": "null_attr", "name": "NullAttr"},
            {"type": "attribute", "entity": "sun.sun", "attribute": "next_rising", "time_format": "relative", "name": "Sunrise"}
        ]}""")
        assertTrue("native-options claims attribute row: ${NativeOptions.cardReasons("entities", raw)}",
            NativeOptions.cardReasons("entities", raw).isEmpty())
        val c = card(raw.toString())
        activity.setContentView(c)
        layout(c)
        val t = texts(c)
        assertTrue("elevation formatted with unit: $t", t.contains("32.5°"))
        assertTrue("suffix hides default % unit and exposes separate Level/65/pct texts: $t", t.contains("Level") && t.contains("65") && t.contains("pct") && !t.contains("%"))
        assertTrue("missing attribute shows em-dash: $t", t.contains("—"))
        assertTrue("null attribute shows Unknown: $t", t.contains("Unknown"))
        assertTrue("time_format relative shows relative time: $t", t.contains("In 3 hours"))
        // Missing required config fields produce HA's error card.
        val errCard = entities("""{"type": "attribute", "entity": "sun.sun"}""", """{"type": "attribute", "attribute": "elevation"}""")
        layout(errCard)
        assertEquals("two config error cards", 2, all(errCard).filterIsInstance<HaErrorCardView>().size)
    }

    @Test fun firstSectionKeepsItsDividerAndSpacingUntilNovember() {
        fun heading(version: String): Pair<Int, Int> {
            haConfig.put("version", version)
            val c = entities("""{"type":"section","label":"Upstairs"}""")
            layout(c)
            val label = all(c).filterIsInstance<TextView>().single { it.text == "Upstairs" }
            val section = label.parent as ViewGroup
            return section.getChildAt(0).visibility to label.top
        }
        val october = heading("2026.10.4")
        val november = heading("2026.11.0")
        assertEquals(View.VISIBLE, october.first)
        assertEquals(View.GONE, november.first)
        assertEquals(november, heading("2026.12.0"))
        assertEquals(25f * activity.resources.displayMetrics.density, (october.second - november.second).toFloat(), 1f)
    }

    @Test fun explicitSimpleEntityAndToggleEntityTypes() {
        put("light.desk", "on", "friendly_name" to "Desk", "brightness" to 166)
        put("number.offset", "15", "friendly_name" to "Offset", "min" to 0, "max" to 100, "step" to 1, "mode" to "slider")
        put("binary_sensor.door", "on", "friendly_name" to "Door", "device_class" to "door")
        put("sensor.mode", "idle", "friendly_name" to "Mode")
        val raw = JSONObject("""{"type": "entities", "entities": [
            {"type": "simple-entity", "entity": "light.desk"},
            {"type": "simple-entity", "entity": "number.offset"},
            {"type": "toggle-entity", "entity": "binary_sensor.door"},
            {"type": "toggle-entity", "entity": "sensor.mode"}
        ]}""")
        assertTrue("native-options claims simple-entity and toggle-entity: ${NativeOptions.cardReasons("entities", raw)}",
            NativeOptions.cardReasons("entities", raw).isEmpty())
        val c = card(raw.toString())
        layout(c)
        val t = texts(c)
        // simple-entity on light draws plain state "On" (NOT brightness "65%", NOT a toggle!).
        assertTrue("simple-entity light shows On: $t", t.contains("On"))
        assertFalse("simple-entity light does not show 65%: $t", t.contains("65%"))
        // simple-entity on number draws plain state "15" (NOT a slider!).
        assertTrue("simple-entity number shows 15: $t", t.contains("15"))
        // toggle-entity on binary_sensor ("on") shows a switch; toggle-entity on sensor ("idle") shows plain state text!
        assertEquals("only binary_sensor (state=on) shows a switch", 1, switches(c).size)
        assertTrue("toggle-entity with non-on/off state falls back to text: $t", t.contains("Idle"))
        // All four stay on the one-view fast path!
        assertEquals("all four rows use EntityRowView fast path", 4, all(c).filterIsInstance<EntityRowView>().size)
        // Empty/unset entity on toggle-entity/simple-entity hides the row and shows HA's non-focusable warning card.
        val emptyRow = entities("""{"type": "toggle-entity", "entity": ""}""", """{"type": "simple-entity"}""")
        activity.setContentView(emptyRow)
        idle()
        layout(emptyRow)
        val warnings = all(emptyRow).filter { shown(it, emptyRow) && (it.contentDescription == ErrorCardView.WARNING_TITLE || it.contentDescription == "Entity not found") }
        assertEquals("empty/unset rows show two non-focusable warning cards", 2, warnings.size)
        assertTrue("warning cards are not clickable controls", warnings.none { it.isClickable })
        assertTrue("hidden missing rows expose no visible EntityRowView", all(emptyRow).filterIsInstance<EntityRowView>().none { it.visibility == View.VISIBLE })
    }

    // ---- 3. New domains in @rowEntity ----

    /** `_domain_not_found: "simple"`: a domain nobody listed, a new integration's, is HA's simple row.
     * Whatever the release: a made-up 2027.1 may give it a row of its own, and the simple row is the fair guess until then. */
    @Test fun aDomainHaHasNoRowForIsASimpleRow() {
        // HA has answered for the domains, with no words for their states: they show as they are.
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()), true, listOf("brand_new", "other_new"))
        put("brand_new.thing", "purring", "friendly_name" to "Thing")
        val raw = """{"type": "entities", "entities": ["brand_new.thing", {"entity": "other_new.one", "name": "One"}]}"""
        assertEquals(emptyList<String>(), NativeOptions.cardReasons("entities", JSONObject(raw)))
        val c = card(raw)
        layout(c)
        assertTrue(texts(c).toString(), texts(c).containsAll(listOf("Thing", "purring")))
    }

    @Test fun deviceTrackerAndPersonRowsDrawPlainStateOnFastPath() {
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
            .put("component.device_tracker.entity_component._.state.home", "Home")
            .put("component.device_tracker.entity_component._.state.not_home", "Away")), true, listOf("device_tracker"))
        put("device_tracker.phone", "home", "friendly_name" to "Phone")
        put("device_tracker.tablet", "not_home", "friendly_name" to "Tablet")
        put("person.robin", "Work", "friendly_name" to "Robin")
        val raw = JSONObject("""{"type": "entities", "entities": ["device_tracker.phone", "device_tracker.tablet", "person.robin"]}""")
        assertTrue("native-options claims device_tracker and person: ${NativeOptions.cardReasons("entities", raw)}",
            NativeOptions.cardReasons("entities", raw).isEmpty())
        val c = card(raw.toString())
        layout(c)
        val t = texts(c)
        assertTrue("device_tracker home -> Home: $t", t.contains("Home"))
        assertTrue("device_tracker not_home -> Away: $t", t.contains("Away"))
        assertTrue("person in zone -> Work: $t", t.contains("Work"))
        assertEquals("all three use EntityRowView fast path", 3, all(c).filterIsInstance<EntityRowView>().size)
    }

    @Test fun remoteVacuumAndAlertRowsFollowHuiToggleEntityRow() {
        put("remote.tv", "on", "friendly_name" to "TV Remote")
        put("vacuum.old", "off", "friendly_name" to "Old Vac")
        put("vacuum.robo", "docked", "friendly_name" to "Robo Vac")
        put("alert.garage", "idle", "friendly_name" to "Garage Idle")
        put("alert.leak", "on", "friendly_name" to "Leak Active")
        put("alert.ack", "off", "friendly_name" to "Leak Ack")
        val raw = JSONObject("""{"type": "entities", "entities": [
            "remote.tv", "vacuum.old", "vacuum.robo", "alert.garage", "alert.leak", "alert.ack"
        ]}""")
        assertTrue("native-options claims remote, vacuum, alert: ${NativeOptions.cardReasons("entities", raw)}",
            NativeOptions.cardReasons("entities", raw).isEmpty())
        val c = card(raw.toString())
        layout(c)
        val t = texts(c)
        val sw = switches(c)
        // Switches shown for: remote.tv (on), vacuum.old (off), alert.leak (on), alert.ack (off) -> 4 switches.
        // Plain text shown for: vacuum.robo (Docked), alert.garage (Idle).
        assertEquals("4 toggle rows show switches: ${sw.map { it.contentDescription }}", 4, sw.size)
        assertTrue("docked vacuum shows Docked: $t", t.contains("Docked"))
        assertTrue("idle alert shows Idle: $t", t.contains("Idle"))
        // Alert in "off" (acknowledged) has switch OFF (ha-entity-toggle isOn), NOT ON (stateActive)!
        val ackSwitch = sw.first { it.contentDescription.toString().contains("Leak Ack") }
        assertFalse("acknowledged alert switch is OFF", ackSwitch.isOn)
        val leakSwitch = sw.first { it.contentDescription.toString().contains("Leak Active") }
        assertTrue("active alert switch is ON", leakSwitch.isOn)
        // Clicking switches sends HA's ha-entity-toggle domain.turn_on / turn_off calls.
        leakSwitch.performClick()
        idle()
        assertEquals("alert" to "turn_off", calls.last().first to calls.last().second)
        val remoteSwitch = sw.first { it.contentDescription.toString().contains("TV Remote") }
        remoteSwitch.performClick()
        idle()
        assertEquals("remote" to "turn_off", calls.last().first to calls.last().second)
        val vacSwitch = sw.first { it.contentDescription.toString().contains("Old Vac") }
        vacSwitch.performClick()
        idle()
        assertEquals("vacuum" to "turn_on", calls.last().first to calls.last().second)
        // Dynamic transition: alert goes from idle -> on => switch appears!
        put("alert.garage", "on", "friendly_name" to "Garage Idle")
        idle()
        assertEquals("garage alert now shows switch", 5, switches(c).size)
        // All six rows stay on the one-view fast path!
        assertEquals("all 6 rows use EntityRowView fast path", 6, all(c).filterIsInstance<EntityRowView>().size)
    }

    @Test fun groupRowShowsToggleOnlyWhenAnyMemberIsToggleable() {
        put("light.a", "on", "friendly_name" to "Lamp A")
        put("person.robin", "home", "friendly_name" to "Robin")
        put("group.lights", "on", "friendly_name" to "All Lights", "entity_id" to listOf("light.a"))
        put("group.nested", "on", "friendly_name" to "Nested", "entity_id" to listOf("group.lights"))
        put("group.family", "home", "friendly_name" to "Family", "entity_id" to listOf("person.robin"))
        val raw = JSONObject("""{"type": "entities", "entities": ["group.lights", "group.nested", "group.family"]}""")
        assertTrue("native-options claims group: ${NativeOptions.cardReasons("entities", raw)}",
            NativeOptions.cardReasons("entities", raw).isEmpty())
        val c = card(raw.toString())
        layout(c)
        val sw = switches(c)
        val t = texts(c)
        assertEquals("toggleable and nested toggleable groups show switches", 2, sw.size)
        assertTrue("non-toggleable family group shows Home text: $t", t.contains("Home"))
        // Clicking group switch calls homeassistant.turn_off (ha-entity-toggle: stateDomain === "group" ? "homeassistant" : ...).
        sw.first().performClick()
        idle()
        assertEquals("homeassistant" to "turn_off", calls.last().first to calls.last().second)
        assertEquals("group.lights", calls.last().third!!.getString("entity_id"))
        assertEquals("all 3 group rows use EntityRowView fast path", 3, all(c).filterIsInstance<EntityRowView>().size)
    }

    @Test fun timerRowShowsLiveCountdownAndPausedAndIdleStates() {
        val finishesAt = "2026-11-12T16:12:30+00:00" // 4m30s after NOW (16:08:00 UTC)
        put("timer.pasta", "active", "friendly_name" to "Pasta", "remaining" to "0:04:30", "finishes_at" to finishesAt)
        put("timer.tea", "paused", "friendly_name" to "Tea", "remaining" to "0:02:00")
        put("timer.oven", "idle", "friendly_name" to "Oven", "remaining" to "0:10:00")
        val raw = JSONObject("""{"type": "entities", "entities": ["timer.pasta", "timer.tea", "timer.oven"]}""")
        assertTrue("native-options claims timer: ${NativeOptions.cardReasons("entities", raw)}",
            NativeOptions.cardReasons("entities", raw).isEmpty())
        val c = card(raw.toString())
        activity.setContentView(c)
        layout(c)
        val t = texts(c)
        assertTrue("active timer shows 4:30: $t", t.contains("4:30"))
        assertTrue("paused timer shows 2:00 (Paused): $t", t.contains("2:00 (Paused)"))
        assertTrue("idle timer shows Idle: $t", t.contains("Idle"))
        // Advance clock by 5 seconds -> live countdown ticks to 4:25!
        now = NOW + 5_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertTrue("active timer ticked down to 4:25: ${texts(c)}", texts(c).contains("4:25"))
        // All 3 stay on the one-view fast path!
        assertEquals("all 3 timer rows use EntityRowView fast path", 3, all(c).filterIsInstance<EntityRowView>().size)
    }

    @Test fun updateRowShowsHaUpdateStateDisplayText() {
        put("update.core", "on", "friendly_name" to "Core", "installed_version" to "2026.11.0", "latest_version" to "2026.12.0")
        put("update.ok", "off", "friendly_name" to "OS", "installed_version" to "14.0", "latest_version" to "14.0")
        put("update.skip", "off", "friendly_name" to "Skipped", "installed_version" to "1.0", "latest_version" to "2.0", "skipped_version" to "2.0")
        put("update.prog", "on", "friendly_name" to "Installing", "in_progress" to true, "supported_features" to 4, "update_percentage" to 40)
        put("update.prep", "on", "friendly_name" to "Preparing", "in_progress" to true, "supported_features" to 4, "update_percentage" to null)
        put("update.busy", "on", "friendly_name" to "Busy", "in_progress" to true, "supported_features" to 0)
        val raw = JSONObject("""{"type": "entities", "entities": [
            "update.core", "update.ok", "update.skip", "update.prog", "update.prep", "update.busy"
        ]}""")
        assertTrue("native-options claims update: ${NativeOptions.cardReasons("entities", raw)}",
            NativeOptions.cardReasons("entities", raw).isEmpty())
        val c = card(raw.toString())
        layout(c)
        val t = texts(c)
        assertTrue("skipped shows latest_version 2.0: $t", t.contains("2.0"))
        assertTrue("installing with progress shows 40%: $t", t.any { it.contains("40") && it.contains("%") })
        assertTrue("preparing: $t", t.contains("Preparing"))
        assertTrue("installing without progress: $t", t.contains("Installing"))
        assertEquals("all 6 update rows use EntityRowView fast path", 6, all(c).filterIsInstance<EntityRowView>().size)
    }

    @Test fun eventRowShowsTimestampOverEventType() {
        put("event.doorbell", "2026-11-12T16:03:00+00:00", "friendly_name" to "Doorbell", "event_type" to "ring")
        put("event.gone", "unavailable", "friendly_name" to "Broken", "event_type" to "ring")
        val raw = JSONObject("""{"type": "entities", "entities": ["event.doorbell", "event.gone"]}""")
        assertTrue("native-options claims event: ${NativeOptions.cardReasons("entities", raw)}",
            NativeOptions.cardReasons("entities", raw).isEmpty())
        val c = card(raw.toString())
        layout(c)
        val t = texts(c)
        assertTrue("event shows relative timestamp: $t", t.contains("5 minutes ago"))
        assertTrue("event shows event_type: $t", t.contains("ring"))
        assertTrue("unavailable event shows Unavailable: $t", t.contains("Unavailable"))
        assertEquals("unavailable event does not repeat event_type: $t", 1, t.count { it == "ring" })
    }

    @Test fun attributeRowPrefixSuffixExposesSeparateTextsForDeviceParity() {
        put("light.desk", "on", "friendly_name" to "Kitchen Pendant", "brightness" to 166)
        val c = entities(
            """{"type": "attribute", "entity": "light.desk", "attribute": "brightness", "name": "Brightness", "prefix": "Level", "suffix": "pct"}""",
            """{"type": "attribute", "entity": "light.desk", "attribute": "brightness", "prefix": "Lounge"}""",
            """{"type": "attribute", "entity": "light.desk", "attribute": "brightness", "suffix": "Lounge"}""",
        )
        layout(c, 324)
        val t = texts(c)
        assertTrue("prefix/value/suffix drawn as separate texts matching HA DOM: $t",
            t.contains("Level") && t.contains("65") && t.contains("pct") && !t.contains("Level65pct"))
        assertTrue("prefix-only exposes Lounge and 65%: $t", t.contains("Lounge") && t.contains("65%") && !t.contains("Lounge65%"))
        assertTrue("suffix-only exposes 65 and Lounge: $t", t.count { it == "65" } >= 2 && !t.contains("65Lounge"))
    }

    @Test fun attributeRowTimeFormatWrapsAndLeftAlignsOnNarrowInputRow() {
        // The brightness is read as milliseconds after 1970: "4:00 PM" the day before in Los Angeles, midnight in UTC.
        val zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        HaLocale.deviceZoneChanged(null)
        try {
            anAttributesTimeWraps()
        } finally {
            TimeZone.setDefault(zone)
            HaLocale.deviceZoneChanged(null)
        }
    }

    private fun anAttributesTimeWraps() {
        put("light.desk", "on", "friendly_name" to "Kitchen Pendant", "brightness" to 166)
        val dp = activity.resources.displayMetrics.density
        val timeCard = entities("""{"type": "attribute", "entity": "light.desk", "attribute": "brightness", "time_format": "time"}""")
        layout(timeCard, 150)
        val timeRow = all(timeCard).filterIsInstance<EntityRowView>().single()
        val timeState = timeRow.drawnTexts().last()
        assertEquals("input-row attribute timestamp is left-aligned (ALIGN_NORMAL)", Layout.Alignment.ALIGN_NORMAL, timeState.layout.alignment)
        assertEquals("the browser's plain space before PM, where the row wraps", "4:00 PM", timeState.text.toString())
        assertTrue("time wraps to 2 lines at w150 (lines=${timeState.layout.lineCount}, text=${timeState.text})", timeState.layout.lineCount >= 2)
        assertTrue("2-line time row grows past 40dp (h=${timeRow.height / dp})", timeRow.height / dp >= 44f)

        val dtCard = entities("""{"type": "attribute", "entity": "light.desk", "attribute": "brightness", "time_format": "datetime"}""")
        layout(dtCard, 150)
        val dtRow = all(dtCard).filterIsInstance<EntityRowView>().single()
        val dtState = dtRow.drawnTexts().last()
        assertTrue("datetime wraps to >= 3 lines at w150 (lines=${dtState.layout.lineCount}, h=${dtRow.height / dp})",
            dtState.layout.lineCount >= 3 && dtRow.height / dp >= 66f)
    }

    /**
     * hui-event-entity-row's `.when` over `.what`, two 22.4 px lines centered in the row: their baselines 11.2 px above
     * and below the name's (HA's reference for entities-domains-3a-state: "5 minutes ago" at y 500, "Front Doorbell" at
     * 511.19, "Ring" at 522.39). Vitro drew both 4-5 device px lower (#3101).
     */
    @Test fun eventRowCentersItsTwoLinesOnTheName() {
        put("event.doorbell", "2026-11-12T16:03:00+00:00", "friendly_name" to "Front Doorbell", "event_type" to "ring")
        val c = entities(""""event.doorbell"""")
        layout(c)
        val dp = activity.resources.displayMetrics.density
        // Each text's first baseline in the card, as the parity harness reads it (a row draws its own name).
        fun baseline(text: String): Float {
            val (view, drawn) = ParityViews.drawnTexts(c).first { it.second.text.toString().equals(text, ignoreCase = true) }
            var y = drawn.originY + drawn.layout!!.getLineBaseline(0)
            var v: View = view
            while (v !== c) { y += v.top + v.translationY; v = v.parent as View }
            return y
        }
        val name = baseline("Front Doorbell")
        assertEquals(-11.2f * dp, baseline("5 minutes ago") - name, 1f)
        assertEquals(11.2f * dp, baseline("ring") - name, 1f)
    }

    /**
     * At w150 the event's `.when` and a long event type wrap: their lines are still stacked 22.4 px apart and centered on
     * the name together, each text's first baseline where GeckoView snaps it (#3136). A wrapped line kept the old
     * placement, 4-5 device px low.
     */
    @Test fun aWrappedEventRowCentersAllItsLinesOnTheName() {
        put("event.doorbell", "2026-11-12T16:03:00+00:00", "friendly_name" to "Bell", "event_type" to "long_press_on_the_front_button")
        val c = entities(""""event.doorbell"""")
        layout(c, 150)
        val dp = activity.resources.displayMetrics.density
        val texts = ParityViews.drawnTexts(c)
        fun first(prefix: String): Pair<Float, Int> {
            val (view, drawn) = texts.first { it.second.text.toString().startsWith(prefix, ignoreCase = true) }
            var y = drawn.originY + drawn.layout!!.getLineBaseline(0)
            var v: View = view
            while (v !== c) { y += v.top + v.translationY; v = v.parent as View }
            return y to drawn.layout!!.lineCount
        }
        val (name, _) = first("Bell")
        val (whenAt, whenLines) = first("5 minutes")
        val (whatAt, whatLines) = first("long")
        assertTrue("the event type wraps (lines=$whatLines)", whatLines >= 2)
        val total = whenLines + whatLines
        assertEquals((-total / 2f + 0.5f) * 22.4f * dp, whenAt - name, 1f)
        assertEquals((-total / 2f + whenLines + 0.5f) * 22.4f * dp, whatAt - name, 1f)
    }

    @Test fun narrowEntityRowsWrapEventAndValueAndKeepUnitGlued() {
        put("event.doorbell", "2026-11-12T16:03:00+00:00", "friendly_name" to "Front Doorbell", "event_type" to "ring")
        put("update.speaker", "on", "friendly_name" to "Speaker firmware", "in_progress" to true, "supported_features" to 4, "update_percentage" to 40, "display_precision" to 0)
        put("sensor.temp", "12.4", "friendly_name" to "Outdoor temperature", "unit_of_measurement" to "°C", "state_class" to "measurement")
        val dp = activity.resources.displayMetrics.density
        val c = entities(
            """"event.doorbell"""",
            """{"entity": "update.speaker", "secondary_info": "install_status"}""",
            """{"type": "section", "label": "Explicit row types"}""",
            """{"type": "toggle-entity", "entity": "sensor.temp"}""",
        )
        layout(c, 150)
        val whenView = all(c).filterIsInstance<TextView>().first { it.text.toString() == "5 minutes ago" }
        assertTrue("event .when wraps on narrow w150 (lines=${whenView.layout.lineCount})", whenView.layout.lineCount >= 2)
        val updateEnd = all(c).filterIsInstance<TextView>().last { it.text.toString() == "Installing (40%)" }
        assertTrue("secondary_info row end value wraps on narrow w150 (lines=${updateEnd.layout.lineCount})", updateEnd.layout.lineCount >= 2)
        val tempRow = all(c).filterIsInstance<EntityRowView>().single()
        assertEquals("toggle-entity sensor keeps 12.4 °C glued on 1 line at w150", 1, tempRow.drawnTexts().last().layout.lineCount)
        val secLabel = all(c).filterIsInstance<TextView>().first { it.text.toString() == "Explicit row types" }
        val secRow = secLabel.parent as View
        assertTrue("2-line section label wraps at w150 (lines=${secLabel.lineCount})", secLabel.lineCount == 2)
        assertEquals("2-line section height matches exact CSS 9+16+44.8+8 = 77.8dp", 77.8f * dp, secRow.height.toFloat(), 1.5f)
    }

    @Test fun narrowSecondaryInfoRowKeepsEndPadSoSqueezedNameShowsFirstLetter() {
        put("update.speaker", "on", "friendly_name" to "Speaker firmware", "in_progress" to true, "supported_features" to 4, "update_percentage" to 40, "display_precision" to 0)
        val dp = activity.resources.displayMetrics.density
        val c = entities("""{"entity": "update.speaker", "secondary_info": "install_status"}""")
        layout(c, 150)
        val nameView = all(c).filterIsInstance<TextView>().first { it.text.toString() == "Speaker firmware" }
        val labels = nameView.parent as View
        val updateEnd = all(c).filterIsInstance<TextView>().last { it.text.toString() == "Installing (40%)" }
        assertTrue("TwoLineLabels keeps HA's 8dp padding when squeezed (w=${labels.width}, min=${(8f * dp).toInt()})",
            labels.width >= (8f * dp).toInt())
        assertTrue("end value starts after TwoLineLabels without overlapping 'S' (end.left=${updateEnd.left}, labels.right=${labels.right})",
            updateEnd.left >= labels.right)
        val l = nameView.layout
        val shown = (l.getLineStart(0) until l.getLineEnd(0)).filter { o ->
            val (a, b) = ShownChars.span(l, 0, o, 0f, 0f, null)
            ShownChars.shows(a, b, 0, nameView.width.toFloat())
        }.map { l.text[it] }.joinToString("").trim()
        assertEquals("squeezed secondary_info row shows 'S' as HA's .info padding box does (w=${nameView.width})", "S", shown)
    }

    @Test fun ellipsizedPNameUsesGeckoMarkerRunWithoutKerning() {
        put("timer.pasta", "active", "friendly_name" to "Pasta", "remaining" to "0:04:30", "finishes_at" to "2026-11-12T16:12:30+00:00")
        val c = entities(""""timer.pasta"""")
        layout(c, 150)
        val row = all(c).filterIsInstance<EntityRowView>().single()
        val nameLayout = row.drawnTexts().first().layout
        assertEquals("name ellipsizes to 'P…' at w150", "P…", nameLayout.text.toString())
        val spanned = nameLayout.text as? Spanned
        val markers = spanned?.getSpans(0, spanned.length, GeckoMarkerRun::class.java).orEmpty()
        assertTrue("ellipsized 'P…' isolates ellipsis in GeckoMarkerRun (text='${nameLayout.text}')", markers.isNotEmpty())
    }

    @Test fun rowVisibilityRestoresWhenEntityArrivesBeforeDeferredMissingCallback() {
        store.markSnapshot(emptySet())
        val c = entities(""""sensor.late"""")
        val row = all(c).filterIsInstance<EntityRowView>().single()
        assertEquals("missing row starts GONE before deferred callback", View.GONE, row.visibility)
        // Entity arrives before the deferred missing-entity runnable executes on main looper.
        put("sensor.late", "42", "friendly_name" to "Late Sensor")
        activity.setContentView(c)
        idle()
        layout(c)
        assertEquals("row visibility restores to VISIBLE when entity arrives before deferred callback", View.VISIBLE, row.visibility)
        assertTrue("row shows arrived entity state: ${texts(c)}", texts(c).contains("42"))
    }

    /** No config names a group inside a group, so Home Assistant sends it only once the row asks: level by level, once each. */
    @Test fun aGroupRowAsksForTheGroupsInsideItAndThenShowsItsSwitch() {
        put("group.root", "on", "friendly_name" to "Root", "entity_id" to listOf("sensor.temp", "group.mid"))
        val c = entities(""""group.root"""")
        activity.setContentView(c)
        idle()
        assertEquals(listOf("group.mid"), watched)
        assertEquals("nothing known to switch yet", 0, switches(c).size)
        put("group.mid", "on", "friendly_name" to "Mid", "entity_id" to listOf("group.leaf"))
        idle()
        assertEquals(listOf("group.mid", "group.leaf"), watched)
        put("group.leaf", "on", "friendly_name" to "Leaf", "entity_id" to listOf("light.lamp"))
        idle()
        layout(c)
        assertEquals("the switch is there", 1, switches(c).size)
        put("group.root", "off", "friendly_name" to "Root", "entity_id" to listOf("sensor.temp", "group.mid"))
        idle()
        assertEquals("asked once each", listOf("group.mid", "group.leaf"), watched)
    }

    @Test fun deeplyNestedGroupMembershipChangeUpdatesRootRowControl() {
        put("sensor.temp", "21", "friendly_name" to "Temp")
        put("light.lamp", "on", "friendly_name" to "Lamp")
        put("group.leaf", "on", "friendly_name" to "Leaf", "entity_id" to listOf("sensor.temp"))
        put("group.mid", "on", "friendly_name" to "Mid", "entity_id" to listOf("group.leaf"))
        put("group.root", "on", "friendly_name" to "Root", "entity_id" to listOf("group.mid"))
        val c = entities(""""group.root"""")
        activity.setContentView(c)
        idle()
        layout(c)
        assertEquals("non-toggleable deep group starts without a switch", 0, switches(c).size)
        // Updating the leaf group (2 levels deep) must re-evaluate the root row's toggleability.
        put("group.leaf", "on", "friendly_name" to "Leaf", "entity_id" to listOf("light.lamp"))
        idle()
        layout(c)
        assertEquals("root group row switches to a toggle after deep membership change", 1, switches(c).size)
    }

    @Test fun attributeSimpleAndToggleRowsHonorStructuredNames() {
        put("light.desk", "on", "friendly_name" to "Desk Lamp", "brightness" to 128)
        val spec = """[{"type": "entity"}, {"type": "text", "text": "custom"}]"""
        val c = entities(
            """{"type": "attribute", "entity": "light.desk", "attribute": "brightness", "name": $spec}""",
            """{"type": "simple-entity", "entity": "light.desk", "name": $spec}""",
            """{"type": "toggle-entity", "entity": "light.desk", "name": $spec}""",
        )
        layout(c)
        val names = all(c).filterIsInstance<EntityRowView>().map { it.nameText.toString() }
        assertEquals(listOf("Desk Lamp custom", "Desk Lamp custom", "Desk Lamp custom"), names)
    }

    @Test fun secondaryInfoListNormalizesOnlyLastChangedAndLastUpdated() {
        // String form runs HA's migrateSecondaryInfoConfig (all 6 legacy aliases).
        assertEquals(listOf("area_name"), EntityRowSupport.migrateSecondaryInfo("area"))
        assertEquals(listOf("current_position"), EntityRowSupport.migrateSecondaryInfo("position"))
        assertEquals(listOf("current_tilt_position"), EntityRowSupport.migrateSecondaryInfo("tilt-position"))
        assertEquals(listOf("last_triggered"), EntityRowSupport.migrateSecondaryInfo("last-triggered"))
        // List form skips migrateSecondaryInfoConfig; <state-display> only normalizes last-changed / last-updated.
        val migrated = EntityRowSupport.migrateSecondaryInfo(
            listOf("last-changed", "last-updated", "last-triggered", "position", "tilt-position", "area"),
        )
        assertEquals(
            listOf("last_changed", "last_updated", "last-triggered", "position", "tilt-position", "area"),
            migrated,
        )
    }

    @Test fun scaledThemeMultiViewRowUsesThemeFontScaleForWrappedEndHeight() {
        fontScale = 1.25f
        put("update.speaker", "on", "friendly_name" to "Speaker firmware", "in_progress" to true, "supported_features" to 4, "update_percentage" to 40, "display_precision" to 0)
        val dp = activity.resources.displayMetrics.density
        val c = entities("""{"entity": "update.speaker", "secondary_info": "install_status"}""")
        layout(c, 150)
        val row = all(c).filterIsInstance<EntityRowLayout>().single()
        val endTv = all(row).filterIsInstance<TextView>().last { it.text.toString() == "Installing (40%)" }
        val expected = endTv.layout.lineCount * 22.4f * dp * fontScale
        assertTrue("end text wraps at w150 (lines=${endTv.layout.lineCount})", endTv.layout.lineCount >= 2)
        assertEquals("fractionalHeight scales wrapped end height by theme.fontScale", expected, row.fractionalHeight(), 0.5f)
    }

    @Test fun rtlNumberRowClipsOverflowAtLeftPaddingEdge() {
        put("input_number.vol", "35", "min" to 0, "max" to 100, "step" to 5, "mode" to "slider", "friendly_name" to "Speaker volume")
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val root = FrameLayout(activity).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
        activity.setContentView(root)
        val d = activity.resources.displayMetrics.density
        val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["input_number.vol"]}""")))
        root.addView(card, FrameLayout.LayoutParams((150 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        idle()
        val bmp = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bmp))
        val row = all(card).filterIsInstance<EntityRowLayout>().single()
        var y = 0
        var p: View = row
        while (p !== card) { y += p.top; p = p.parent as View }
        val x = (8 * d).toInt()
        assertEquals("RTL slider stops at left content edge without painting card left padding",
            bmp.getPixel(x, y - 2), bmp.getPixel(x, y + row.height / 2))
    }

    @Test fun timeFormatIsNativelyClaimedOnPlainSimpleAndToggleRows() {
        val raw = JSONObject("""{"type": "entities", "entities": [
            {"entity": "sensor.boot", "secondary_info": "last_changed", "time_format": "relative"},
            {"type": "simple-entity", "entity": "sensor.boot", "time_format": "datetime"},
            {"type": "toggle-entity", "entity": "light.desk", "secondary_info": "last_changed", "time_format": "time"}
        ]}""")
        assertEquals("time_format is natively claimed on plain, simple-entity, and toggle-entity rows",
            emptyList<String>(), NativeOptions.cardReasons("entities", raw))
    }

    @Test fun frenchThousandsSeparatorNnbspDoesNotWrapAtNarrowWidth() {
        put("sensor.power", "1\u202F249", "friendly_name" to "Consommation", "unit_of_measurement" to "W")
        val c = entities(""""sensor.power"""")
        layout(c, 150)
        val row = all(c).filterIsInstance<EntityRowView>().single()
        val state = row.drawnTexts().last()
        assertEquals("French U+202F thousands separator stays on 1 line at w150 (text='${state.text}', lines=${state.layout.lineCount})",
            1, state.layout.lineCount)
    }

    @Test fun wrappedAttributeTimestampBreaksGreedilyLikeGeckoView() {
        put("media_player.den", "playing", "friendly_name" to "Den Speaker", "media_position_updated_at" to "2026-11-12T10:07:00+00:00")
        val c = entities("""{"type": "attribute", "entity": "media_player.den", "attribute": "media_position_updated_at"}""")
        layout(c, 150)
        val row = all(c).filterIsInstance<EntityRowView>().single()
        val l = row.drawnTexts().last().layout
        val lines = (0 until l.lineCount).map { l.text.subSequence(l.getLineStart(it), l.getLineEnd(it)).toString().trim() }
        assertTrue("greedy break keeps '12, 2026' together instead of balancing '12,' / '2026 at': $lines",
            lines.any { it.contains("12, 2026") })
    }

    @Test fun narrowSecondaryInfoToggleRowDrawsCutNameAcrossEndPadLikeGeckoView() {
        put("light.kitchen", "on", "friendly_name" to "Kitchen Pendant")
        val c = entities("""{"entity": "light.kitchen", "secondary_info": "last-changed"}""")
        // Exercise narrow -> wide -> narrow (same as device relayout when entity arrives or width changes).
        layout(c, 150)
        layout(c, 500)
        layout(c, 150)
        val nameView = all(c).filterIsInstance<TextView>().first { it.text.toString() == "Kitchen Pendant" }
        val labels = nameView.parent as View
        val l = nameView.layout
        val shown = (l.getLineStart(0) until l.getLineEnd(0)).filter { o ->
            val (a, b) = ShownChars.span(l, 0, o, 0f, 0f, null)
            ShownChars.shows(a, b, 0, minOf(nameView.width, labels.width).toFloat())
        }.map { l.text[it] }.joinToString("").trim()
        assertEquals("squeezed secondary_info toggle row shows 'Kitc' (lineCount=${l.lineCount}, nameW=${nameView.width}, labelsW=${labels.width}, line0='${l.text.subSequence(l.getLineStart(0), l.getLineEnd(0))}')",
            "Kitc", shown)
    }

    /** `white-space: nowrap`: GeckoView runs "Heating (Heat) - eco 21 °C" on out of a 150 px card, each line right-aligned to it. */
    @Test fun aClimatesLinesDontWrapInAVeryNarrowRow() {
        put("climate.room", "heat", "friendly_name" to "Living room", "current_temperature" to 19.5, "temperature" to 21, "preset_mode" to "eco", "hvac_action" to "heating")
        fun end(width: Int): EventEndBox {
            val c = entities("\"climate.room\"")
            layout(c, width)
            return all(c).filterIsInstance<EventEndBox>().single()
        }
        val wide = end(480)
        val narrow = end(150)
        assertEquals(wide.width, narrow.width)
        assertEquals(wide.height, narrow.height)
        assertEquals(listOf(1, 1), narrow.shownLines.map { it.lineCount })
    }

    @Test fun climateRowsSayTheirStateAndTargetOverWhatTheyAreAt() {
        put("climate.room", "heat", "friendly_name" to "Room", "current_temperature" to 19.5, "temperature" to 21, "preset_mode" to "eco", "hvac_action" to "heating")
        put("climate.bed", "heat_cool", "friendly_name" to "Bed", "current_temperature" to 22, "current_humidity" to 45, "target_temp_low" to 19, "target_temp_high" to 24, "temperature" to null, "preset_mode" to "none")
        put("climate.hall", "off", "friendly_name" to "Hall", "hvac_action" to "off")
        put("climate.loft", "unavailable", "friendly_name" to "Loft", "current_temperature" to 18)
        put("water_heater.boiler", "eco", "friendly_name" to "Boiler", "current_temperature" to 48, "temperature" to 55)
        put("humidifier.nursery", "on", "friendly_name" to "Nursery", "humidity" to 50, "current_humidity" to 42, "mode" to "sleep", "action" to "humidifying")
        fun end(id: String) = entities("\"$id\"").also(::layout).let(::texts).drop(1).map { it.replace('\u00A0', ' ') }
        assertEquals(listOf("heating (Heat) - eco 21 °C", "Currently: 19.5 °C"), end("climate.room"))
        assertEquals("a preset of none isn't said", listOf("Heat cool 19 °C-24 °C", "Currently: 22 °C/ 45%"), end("climate.bed"))
        assertEquals("nor what it does while it's off, and with no target the space before one stays (#3003)", listOf("Off "), end("climate.hall"))
        assertEquals("one that isn't there has neither", listOf("Unavailable"), end("climate.loft"))
        assertEquals(listOf("Eco 55 °C", "Currently: 48 °C"), end("water_heater.boiler"))
        assertEquals(listOf("humidifying (On) - sleep 50%", "Currently: 42%"), end("humidifier.nursery"))
    }

    @Test fun aValveRowHasAToggleUnlessItIsOnItsWay() {
        put("valve.garden", "open", "friendly_name" to "Garden")
        val card = entities("\"valve.garden\"").also(::layout)
        assertTrue(switches(card).single().isOn)
        switches(card).single().performClick()
        assertEquals("valve" to "close_valve", calls.last().let { it.first to it.second })
        put("valve.garden", "closing", "friendly_name" to "Garden")
        idle()
        layout(card)
        assertEquals(0, switches(card).size)
        assertEquals("Closing", texts(card).last())
        put("valve.garden", "closed", "friendly_name" to "Garden")
        idle()
        layout(card)
        assertFalse(switches(card).single().isOn)
        switches(card).single().performClick()
        assertEquals("valve" to "open_valve", calls.last().let { it.first to it.second })
        // `type: toggle-entity` knows only on and off.
        assertEquals("Closed", texts(entities("""{"type": "toggle-entity", "entity": "valve.garden"}""").also(::layout)).last())
    }

    /** `valve.toggle` is only for a valve that both opens (1) and closes (2), so Vitro asks for the one it means, as HA does. */
    private fun valveCalls(features: Int, state: String): List<String> {
        put("valve.v", state, "friendly_name" to "V", "supported_features" to features)
        calls.clear()
        val card = entities("\"valve.v\"").also(::layout)
        switches(card).single().performClick()
        ctx().performAction(dev.glassworks.engine.vitro.model.ActionConfig("toggle"), "valve.v")
        return calls.map { "${it.first}.${it.second}" }
    }

    @Test fun aValveThatOnlyOpensIsOpened() = assertEquals(listOf("valve.open_valve", "valve.open_valve"), valveCalls(features = 1, state = "closed"))

    @Test fun aValveThatOnlyClosesIsClosed() = assertEquals(listOf("valve.close_valve", "valve.close_valve"), valveCalls(features = 2, state = "open"))

    @Test fun aValveThatDoesBothIsOpenedOrClosed() {
        assertEquals(listOf("valve.open_valve", "valve.open_valve"), valveCalls(features = 3, state = "closed"))
        assertEquals(listOf("valve.close_valve", "valve.close_valve"), valveCalls(features = 3, state = "open"))
    }

    @Test fun outOfScopeDomainsAndCustomRowsStillFallBackToFrontend() {
        val headerView = LovelaceParser.parseView(0, JSONObject("""{"cards": [{"type": "entities", "header": {"type": "custom:banner"}, "entities": ["light.a"]}]}"""))
        // Buttons, graph and picture headers are drawn (#861); a type HA doesn't have isn't.
        assertNotNull("a header of another type stays out of scope", WebFallback.viewReason(headerView))
        val customView = LovelaceParser.parseView(0, JSONObject("""{"cards": [{"type": "entities", "entities": [{"type": "custom:template-entity-row", "entity": "light.a"}]}]}"""))
        assertNotNull("custom row stays out of scope", WebFallback.viewReason(customView))
    }

    @Test fun nestedGroupAddedWhileDetachedReattachesWithoutCmeAndUpdates() {
        put("sensor.x", "1", "friendly_name" to "X")
        put("sensor.y", "2", "friendly_name" to "Y")
        put("light.lamp", "on", "friendly_name" to "Lamp")
        put("group.mid", "off", "friendly_name" to "Mid", "entity_id" to listOf("sensor.x"))
        put("group.root", "off", "friendly_name" to "Root", "entity_id" to listOf("group.mid"))
        val c = entities(""""group.root"""")
        activity.setContentView(c)
        idle()
        layout(c)
        assertEquals(0, switches(c).size)
        // Detach, add a new nested group while detached, then re-attach (must not CME during catch-up).
        activity.setContentView(FrameLayout(activity))
        put("group.detached_leaf", "off", "friendly_name" to "Detached", "entity_id" to listOf("sensor.y"))
        put("group.root", "off", "friendly_name" to "Root", "entity_id" to listOf("group.mid", "group.detached_leaf"))
        activity.setContentView(c)
        idle()
        layout(c)
        assertEquals(0, switches(c).size)
        // Updating the newly discovered nested group must still re-evaluate the root row.
        put("group.detached_leaf", "on", "friendly_name" to "Detached", "entity_id" to listOf("light.lamp"))
        idle()
        layout(c)
        assertEquals("nested group added while detached updates root after re-attach", 1, switches(c).size)
    }

    @Test fun nestedGroupAddedWhileAttachedSurvivesDetachAndReattach() {
        put("sensor.x", "1", "friendly_name" to "X")
        put("sensor.y", "2", "friendly_name" to "Y")
        put("light.lamp", "on", "friendly_name" to "Lamp")
        put("group.root", "off", "friendly_name" to "Root", "entity_id" to listOf("sensor.x"))
        val c = entities(""""group.root"""")
        activity.setContentView(c)
        idle()
        layout(c)
        assertEquals(0, switches(c).size)
        // Add nested group while attached.
        put("group.dyn", "off", "friendly_name" to "Dyn", "entity_id" to listOf("sensor.y"))
        put("group.root", "off", "friendly_name" to "Root", "entity_id" to listOf("group.dyn"))
        idle()
        // Detach and re-attach: nested subscription must renew instead of being dropped permanently.
        activity.setContentView(FrameLayout(activity))
        activity.setContentView(c)
        idle()
        put("group.dyn", "on", "friendly_name" to "Dyn", "entity_id" to listOf("light.lamp"))
        idle()
        layout(c)
        assertEquals("nested group added while attached keeps updating after detach+reattach", 1, switches(c).size)
    }

    @Test fun entitiesAndGlanceUseTheSameStateBadgeColors() {
        put("light.desk", "on", "rgb_color" to listOf(255, 120, 0))
        put("switch.fan", "on")
        put("switch.off", "off")
        put("light.gone", "unavailable")
        val rows = card(
            """{"type":"entities","color":"red","entities":[
                "light.desk", {"entity":"switch.fan","color":"#12ab34"},
                {"entity":"light.desk","color":""}, {"entity":"switch.fan","color":""},
                "switch.off", "light.gone"
            ]}""",
        )
        layout(rows)
        val theme = ctx().theme
        assertEquals(
            listOf(0xFFF44336.toInt(), 0xFF12AB34.toInt(), 0xFFFF7800.toInt(), theme.stateIconColor,
                theme.stateIconColor, theme.disabledTextColor),
            all(rows).filterIsInstance<EntityRowView>().map { it.iconColor },
        )
    }

    @Test fun jsonNullOnSuffixStateColorAndColorMatchesHa() {
        put("sun.sun", "above_horizon", "friendly_name" to "Sun", "elevation" to 32.5)
        put("light.desk", "on", "friendly_name" to "Desk", "rgb_color" to listOf(255, 120, 0))
        put("switch.fan", "on", "friendly_name" to "Fan")
        put("light.gone", "unavailable", "friendly_name" to "Gone Light")
        put("switch.gone", "unavailable", "friendly_name" to "Gone Switch")
        val c0 = ctx()
        val themeIcon = c0.theme.stateIconColor
        val lightColored = HaStateColor.icon(c0, store["light.desk"], hvacOverRgb = true)
        val unavailTint = HaStateColor.of(c0, store["light.gone"]!!)!!
        assertTrue("sanity: unavailable color differs from default icon color", unavailTint != themeIcon)
        // suffix: null hides unit in HA (hui-attribute-row.ts:70-73).
        val attrCard = entities("""{"type": "attribute", "entity": "sun.sun", "attribute": "elevation", "suffix": null}""")
        layout(attrCard)
        assertTrue("suffix: null hides ° unit: ${texts(attrCard)}", texts(attrCard).contains("32.5") && texts(attrCard).none { it.contains("°") })
        // state_color: null -> color: "none" (uncolored even for light); color: null -> unset (falls through to domain default: colored for light, uncolored for switch).
        val rowNulls = entities(
            """{"entity": "light.desk", "state_color": null}""",
            """{"entity": "light.desk", "color": null}""",
            """{"entity": "switch.fan", "color": null}""",
            """{"entity": "light.gone", "state_color": null}""",
            """{"entity": "switch.gone", "color": null}""",
            """{"entity": "light.desk", "secondary_info": "last_changed", "state_color": null}""",
            """{"entity": "light.desk", "secondary_info": "last_changed", "color": null}""",
            """{"entity": "switch.fan", "secondary_info": "last_changed", "color": null}""",
        )
        layout(rowNulls)
        val flatIcons = all(rowNulls).filterIsInstance<EntityRowView>().map { it.iconColor }
        assertEquals(
            "flat rows: state_color:null uncolored, light color:null colored, switch color:null uncolored, unavailable keeps unavailable color",
            listOf(themeIcon, lightColored, themeIcon, unavailTint, unavailTint),
            flatIcons,
        )
        val viewIcons = all(rowNulls).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().map { it.tintColor }
        assertEquals(
            "multi-view rows: state_color:null uncolored, light color:null colored, switch color:null uncolored",
            listOf(themeIcon, lightColored, themeIcon),
            viewIcons,
        )
        // Card-level state_color: null -> NONE (even light is uncolored); card-level color: null -> UNSET (light colored, switch uncolored).
        val cardStateNull = card("""{"type": "entities", "state_color": null, "entities": ["light.desk"]}""")
        layout(cardStateNull)
        assertEquals("card-level state_color: null skips state tint on light", themeIcon, all(cardStateNull).filterIsInstance<EntityRowView>().single().iconColor)
        val cardColorNull = card("""{"type": "entities", "color": null, "entities": ["light.desk", "switch.fan"]}""")
        layout(cardColorNull)
        assertEquals(
            "card-level color: null falls back to domain default (light colored, switch uncolored)",
            listOf(lightColored, themeIcon),
            all(cardColorNull).filterIsInstance<EntityRowView>().map { it.iconColor },
        )
    }

    @Test fun conditionalRowPassesColorAndStateColorDownToInnerRow() {
        put("light.desk", "on", "friendly_name" to "Desk", "rgb_color" to listOf(255, 120, 0))
        put("switch.fan", "on", "friendly_name" to "Fan")
        val c0 = ctx()
        val themeIcon = c0.theme.stateIconColor
        val lightColored = HaStateColor.icon(c0, store["light.desk"], hvacOverRgb = true)
        val c = entities(
            """{"type": "conditional", "state_color": null, "conditions": [{"entity": "light.desk", "state": "on"}], "row": {"entity": "light.desk"}}""",
            """{"type": "conditional", "color": null, "conditions": [{"entity": "light.desk", "state": "on"}], "row": {"entity": "switch.fan"}}""",
            """{"type": "conditional", "state_color": null, "conditions": [{"entity": "light.desk", "state": "on"}], "row": {"entity": "light.desk", "color": "state"}}""",
        )
        layout(c)
        assertEquals(
            "conditional passes state_color/color down unless inner overrides",
            listOf(themeIcon, themeIcon, lightColored),
            all(c).filterIsInstance<EntityRowView>().map { it.iconColor },
        )
    }

    @Test fun aDeviceClassAttributeShowsTheIntegrationsNameForTheClass() {
        // HA's computeAttributeValueDisplay (frontend 20261125.1): a string `device_class` is the integration's
        // translated name for the class (`component.<domain>.entity_component.<class>.name`), when HA has one; else the
        // value as any other string. An attribute row and a row's `secondary_info` both write it.
        HaDisplay.applyTranslations(
            JSONObject("""{"resources": {"component.sensor.entity_component.temperature.name": "Temperature"}}"""),
            component = true, requested = listOf("sensor"),
        )
        put("sensor.t", "21", "friendly_name" to "Living", "unit_of_measurement" to "°C", "device_class" to "temperature")
        put("sensor.p", "40", "friendly_name" to "Power", "unit_of_measurement" to "W", "device_class" to "power")
        val raw = JSONObject("""{"type": "entities", "entities": [
            {"type": "attribute", "entity": "sensor.t", "attribute": "device_class", "name": "Kind"},
            {"type": "attribute", "entity": "sensor.p", "attribute": "device_class", "name": "Other"},
            {"entity": "sensor.t", "secondary_info": "device_class"}
        ]}""")
        assertTrue("native-options claims device_class: ${NativeOptions.cardReasons("entities", raw)}", NativeOptions.cardReasons("entities", raw).isEmpty())
        val view = LovelaceParser.parseView(0, JSONObject().put("cards", JSONArray().put(raw)))
        assertNull("its view stays native", WebFallback.viewReason(view))
        val c = card(raw.toString())
        activity.setContentView(c)
        layout(c)
        val t = texts(c)
        assertEquals("the class's name, in the attribute row and as secondary info: $t", 2, t.count { it == "Temperature" })
        assertTrue("a class without a name is its value: $t", t.contains("power"))
    }

    @Test fun sectionRowAndAttributeAffixBoxHonorRtlAndLtrValueDirection() {
        put("sensor.t", "21", "friendly_name" to "Temp", "battery_level" to 80)
        put("light.desk", "on", "friendly_name" to "Desk", "brightness" to 166)
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val root = FrameLayout(activity).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
        activity.setContentView(root)
        val dp = activity.resources.displayMetrics.density
        val c = card("""{"type": "entities", "title": "RTL", "entities": [
            {"type": "section", "label": "Group"},
            {"type": "attribute", "entity": "sensor.t", "attribute": "battery_level", "prefix": "P", "suffix": "S"},
            {"type": "attribute", "entity": "light.desk", "attribute": "brightness", "prefix": "P", "suffix": "S"}
        ]}""")
        root.addView(c, FrameLayout.LayoutParams((324 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        idle()
        val secLabel = all(c).filterIsInstance<TextView>().first { it.text == "Group" }
        val secParent = secLabel.parent as ViewGroup
        // HA hui-section-row .label has margin-inline-start: 8px inside 16px -> 24dp from right edge in RTL.
        assertEquals("RTL section label starts 24dp from right edge", 24f * dp, (secParent.width - secLabel.right).toFloat(), 1.5f)
        assertEquals("RTL section label ends 16dp from left edge", 16f * dp, secLabel.left.toFloat(), 1.5f)
        val affixBoxes = all(c).filter { it.javaClass.simpleName == "AttributeAffixBox" }.map { it as ViewGroup }
        assertEquals(2, affixBoxes.size)
        // Non-input domain (sensor): HA wraps in .value { direction: ltr }, so P is left of S.
        assertEquals("non-input attribute box forces LTR", View.LAYOUT_DIRECTION_LTR, affixBoxes[0].layoutDirection)
        assertTrue("non-input prefix sits left of suffix in RTL", affixBoxes[0].getChildAt(0).left < affixBoxes[0].getChildAt(2).left)
        // Input domain (light): slotted directly in .row, inherits RTL.
        assertEquals("input-domain attribute box inherits RTL", View.LAYOUT_DIRECTION_RTL, affixBoxes[1].layoutDirection)
    }

    @Test fun simpleEntityTimestampDomainAndToggleEntitySecondaryHonorTimeFormat() {
        val prevTz = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        HaLocale.deviceZoneChanged(null)
        try {
            put("button.restart", "2026-11-12T15:08:00+00:00", "friendly_name" to "Restart")
            put("light.desk", "on", "friendly_name" to "Desk", lastChangedSec = (NOW - 3_600_000L) / 1000.0)
            val expected = linkedMapOf(
                "relative" to "1 hour ago",
                "total" to "1 hour",
                "date" to "November 12, 2026",
                "time" to "3:08 PM",
                "datetime" to "November 12, 2026 at 3:08 PM",
            )
            for ((fmt, want) in expected) {
                val sc = entities("""{"type": "simple-entity", "entity": "button.restart", "time_format": "$fmt"}""")
                layout(sc)
                val gotSimple = all(sc).filterIsInstance<EntityRowView>().single().stateText.toString()
                assertEquals("simple-entity time_format=$fmt", want, gotSimple)
                val tc = entities("""{"type": "toggle-entity", "entity": "light.desk", "secondary_info": "last_changed", "time_format": "$fmt"}""")
                layout(tc)
                val gotToggle = all(tc).filterIsInstance<TextView>().filter { shown(it, tc) }.last { it.text.toString() != "Desk" }.text.toString()
                assertEquals("toggle-entity time_format=$fmt", want, gotToggle)
            }
            // button is in DOMAINS_INPUT_ROW, so hui-generic-entity-row skips .state { text-align: end } -> start-aligned.
            val wrappedSimple = entities("""{"type": "simple-entity", "entity": "button.restart", "time_format": "datetime"}""")
            layout(wrappedSimple, 150)
            val wrappedLayout = all(wrappedSimple).filterIsInstance<EntityRowView>().single().drawnTexts().last().layout
            assertTrue("datetime wraps at w150", wrappedLayout.lineCount > 1)
            assertEquals("input-domain simple-entity aligns wrapped state to start like HA", Layout.Alignment.ALIGN_NORMAL, wrappedLayout.alignment)
        } finally {
            TimeZone.setDefault(prevTz)
            HaLocale.deviceZoneChanged(null)
        }
    }

    @Test fun nonInputRowStateForcesLtrInRtlLayout() {
        put("sensor.temp", "21", "friendly_name" to "Temp", "unit_of_measurement" to "°")
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val root = FrameLayout(activity).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
        activity.setContentView(root)
        val dp = activity.resources.displayMetrics.density
        val c = entities(
            """"sensor.temp"""",
            """{"entity": "sensor.temp", "secondary_info": "last_changed"}""",
        )
        root.addView(c, FrameLayout.LayoutParams((324 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        idle()
        val flatState = all(c).filterIsInstance<EntityRowView>().single().drawnTexts().last().layout
        assertEquals("flat non-input row forces LTR paragraph direction for state in RTL", Layout.DIR_LEFT_TO_RIGHT, flatState.getParagraphDirection(0))
        val multiVal = all(c).filterIsInstance<TextView>().first { it.text.toString().contains("21") }
        assertEquals("multi-view non-input row sets TEXT_DIRECTION_LTR", View.TEXT_DIRECTION_LTR, multiVal.textDirection)
        assertEquals("multi-view non-input row lays out state LTR in RTL", Layout.DIR_LEFT_TO_RIGHT, multiVal.layout.getParagraphDirection(0))
    }

    @Test fun wrappedStateAlignsLeftInRtlAndRightInLtr() {
        // #1673: HA uses `.value { direction: ltr }` + `.state { text-align: var(--float-end) }`: in RTL, wrapped lines
        // align on the left (`ALIGN_NORMAL` / `Gravity.LEFT`), while in LTR they align on the right.
        put("sensor.alarm", "Armed away now", "friendly_name" to "Alarm")
        val savedFlags = activity.applicationInfo.flags
        activity.applicationInfo.flags = savedFlags or ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val dp = activity.resources.displayMetrics.density
            val rtlRoot = FrameLayout(activity).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
            activity.setContentView(rtlRoot)
            val rtlCard = entities(
                """"sensor.alarm"""",
                """{"entity": "sensor.alarm", "secondary_info": "last_changed"}""",
            )
            rtlRoot.addView(rtlCard, FrameLayout.LayoutParams((150 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
            idle()
            val flatRtl = all(rtlCard).filterIsInstance<EntityRowView>().single().drawnTexts().last().layout
            assertTrue("flat RTL state wraps (${flatRtl.lineCount})", flatRtl.lineCount >= 2)
            assertEquals("flat RTL state uses ALIGN_NORMAL with LTR text", Layout.Alignment.ALIGN_NORMAL, flatRtl.alignment)
            for (i in 0 until flatRtl.lineCount) {
                assertEquals("flat RTL wrapped line $i aligns left", 0f, flatRtl.getLineLeft(i), 0.5f)
            }
            val multiRtl = all(rtlCard).filterIsInstance<TextView>().first { it.text.toString().contains("Armed") }
            assertTrue("multi-view RTL state wraps (${multiRtl.layout.lineCount})", multiRtl.layout.lineCount >= 2)
            for (i in 0 until multiRtl.layout.lineCount) {
                assertEquals("multi-view RTL wrapped line $i aligns left", 0f, multiRtl.layout.getLineLeft(i), 0.5f)
            }
            // Control: in LTR, wrapped lines still align to the right edge (`var(--float-end)`).
            val ltrRoot = FrameLayout(activity).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
            activity.setContentView(ltrRoot)
            val ltrCard = entities(
                """"sensor.alarm"""",
                """{"entity": "sensor.alarm", "secondary_info": "last_changed"}""",
            )
            ltrRoot.addView(ltrCard, FrameLayout.LayoutParams((150 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
            idle()
            val flatLtr = all(ltrCard).filterIsInstance<EntityRowView>().single().drawnTexts().last().layout
            assertTrue("flat LTR state wraps (${flatLtr.lineCount})", flatLtr.lineCount >= 2)
            assertEquals("flat LTR state uses ALIGN_OPPOSITE", Layout.Alignment.ALIGN_OPPOSITE, flatLtr.alignment)
            assertTrue("flat LTR last line aligns right", flatLtr.getLineLeft(flatLtr.lineCount - 1) > 1f)
            val multiLtr = all(ltrCard).filterIsInstance<TextView>().first { it.text.toString().contains("Armed") }
            assertTrue("multi-view LTR state wraps (${multiLtr.layout.lineCount})", multiLtr.layout.lineCount >= 2)
            assertTrue("multi-view LTR last line aligns right", multiLtr.layout.getLineLeft(multiLtr.layout.lineCount - 1) > 1f)
        } finally {
            activity.applicationInfo.flags = savedFlags
        }
    }

    @Test fun nestedGroupWatcherDoesNotReplayStaleAfterDetachAndHandlesWorkerThreadUpdates() {
        put("sensor.x", "1", "friendly_name" to "X")
        put("light.lamp", "on", "friendly_name" to "Lamp")
        put("group.leaf", "off", "friendly_name" to "Leaf", "entity_id" to listOf("sensor.x"))
        put("group.root", "off", "friendly_name" to "Root", "entity_id" to listOf("group.leaf"))
        val c = entities(""""group.root"""")
        activity.setContentView(c)
        idle()
        layout(c)
        assertEquals(0, switches(c).size)
        // Pause, trigger nested update from a worker thread (simulating socket thread), then detach before unpausing.
        c.setViewHidden(true)
        val worker = Thread { put("group.leaf", "on", "friendly_name" to "Leaf", "entity_id" to listOf("light.lamp")) }
        worker.start(); worker.join()
        idle()
        assertEquals("nested update queued while paused", 1, c.nestedStaleCount)
        activity.setContentView(FrameLayout(activity))
        assertEquals("detach clears queued nested refresh", 0, c.nestedStaleCount)
        c.setViewHidden(false)
        idle()
        assertEquals("stale nested update does not run while detached", 0, switches(c).size)
        // Re-attaching catches up cleanly and switches to a toggle.
        activity.setContentView(c)
        idle()
        layout(c)
        assertEquals("re-attach catches up to toggleable nested group", 1, switches(c).size)
        // Hiding and un-hiding while attached has no stale entry left to replay.
        c.setViewHidden(true)
        c.setViewHidden(false)
        idle()
        assertEquals(0, c.nestedStaleCount)
    }

    @Test fun tickersStopWhenRowBecomesMissingOrFilteredOut() {
        put("sensor.boot", "2026-11-12T15:08:00+00:00", "friendly_name" to "Boot", "device_class" to "timestamp")
        put("sensor.door", "21", "friendly_name" to "Door", lastChangedSec = (NOW - 60_000L) / 1000.0)
        put("media_player.den", "playing", "friendly_name" to "Den", "media_position_updated_at" to "2026-11-12T15:08:00+00:00")
        put("event.bell", "2026-11-12T15:08:00+00:00", "friendly_name" to "Bell", "event_type" to "ring")
        store.markSnapshot(emptySet())
        val c = entities(
            """"sensor.boot"""",
            """{"entity": "sensor.door", "secondary_info": "last_changed"}""",
            """{"type": "attribute", "entity": "media_player.den", "attribute": "media_position_updated_at", "prefix": "At ", "time_format": "relative"}""",
            """"event.bell"""",
        )
        activity.setContentView(c)
        idle()
        layout(c)
        val tickingBefore = all(c).filter { TimestampText.isTicking(it) }
        assertEquals("all 4 timestamp/relative rows tick while present", 4, tickingBefore.size)
        // Removing entities replaces rows with hui-warning -> every ticker must stop.
        store.applyCompressedEvent(JSONObject().put("r", JSONArray(listOf("sensor.boot", "sensor.door", "media_player.den", "event.bell"))))
        idle()
        assertEquals("missing rows stop all tickers", emptyList<View>(), all(c).filter { TimestampText.isTicking(it) })

        // entity-filter hiding a row must also stop its ticker.
        put("sensor.filtered", "on", "friendly_name" to "Filtered", lastChangedSec = (NOW - 60_000L) / 1000.0)
        val fc = card("""{"type": "entity-filter", "state_filter": ["on"], "entities": [{"entity": "sensor.filtered", "secondary_info": "last_changed"}]}""")
        activity.setContentView(fc)
        idle()
        assertTrue("filtered-in row ticks", all(fc).any { TimestampText.isTicking(it) })
        put("sensor.filtered", "off", "friendly_name" to "Filtered", lastChangedSec = (NOW - 60_000L) / 1000.0)
        idle()
        assertFalse("filtered-out row stops ticking", all(fc).any { TimestampText.isTicking(it) })
    }

    @Test fun attributeOptionsListTranslatesCoverSupportedSpeedsAndEventTypes() {
        HaDisplay.applyTranslations(
            JSONObject().put(
                "resources",
                JSONObject()
                    .put("component.cover.entity_component._.state_attributes.speed.state.low", "Low")
                    .put("component.event.entity_component._.state_attributes.event_type.state.single_press", "Single press"),
            ),
            component = true,
            requested = listOf("cover", "event"),
        )
        val cover = EntityState("cover.blind", "open", mapOf("supported_speeds" to listOf("low")))
        val ev = EntityState("event.btn", "2026-11-12T15:08:00+00:00", mapOf("event_types" to listOf("single_press")))
        assertEquals("Low", HaStateDisplay.attributeValue(cover, "supported_speeds", listOf("low"), haConfig, translateOptionsList = true))
        assertEquals("Single press", HaStateDisplay.attributeValue(ev, "event_types", listOf("single_press"), haConfig, translateOptionsList = true))
    }

    private companion object {
        /** 2026-11-12 16:08:00 UTC, the parity harness's fixed instant. */
        const val NOW = 1_794_499_680_000L
    }
}
