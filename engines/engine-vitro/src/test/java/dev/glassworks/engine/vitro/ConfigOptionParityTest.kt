/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.cards.PlantStatusCardView
import dev.glassworks.engine.vitro.cards.ShortcutCardView
import dev.glassworks.engine.vitro.cards.StatisticCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.EmptyCardView
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule

/**
 * Config options HA's cards honor that Vitro misread (the branch sweep's `s-*` cases): an empty `name`, the shortcut's
 * lone `description`, the toggle feature's own icons, picture-glance's footer, an empty heading and Mushroom's empty
 * card, and the alert card's vertical layout and reduced-motion pulse. Each test follows the HA source the fix ports.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConfigOptionParityTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @Before
    fun setUp() {
        fun put(id: String, state: String, attrs: Map<String, Any?>) = store.putLocal(EntityState(id, state, attrs))
        put("light.kitchen", "on", mapOf("friendly_name" to "Kitchen Pendant", "brightness" to 200))
        put("switch.kettle", "on", mapOf("friendly_name" to "Kettle"))
        put("climate.hall", "heat", mapOf("friendly_name" to "Hall", "temperature" to 21, "current_temperature" to 19.5, "hvac_modes" to listOf("off", "heat")))
        put("sensor.humidity", "48", mapOf("friendly_name" to "Humidity", "unit_of_measurement" to "%"))
        put("sensor.unnamed", "21.5", mapOf("friendly_name" to "Living Room Temperature", "unit_of_measurement" to "°C", "state_class" to "measurement"))
        put("binary_sensor.back_door", "on", mapOf("friendly_name" to "Back Door", "device_class" to "door"))
        put("input_select.mode", "Away", mapOf("friendly_name" to "Mode", "options" to listOf("Home", "Away")))
        put("plant.fern", "ok", mapOf("friendly_name" to "Fern", "moisture" to 40, "temperature" to 21))
        // An entity with a registry entry but no name of its own and no device: HA's DEFAULT_ENTITY_NAME parts are empty.
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray("""[{"ei": "sensor.unnamed", "pl": "esphome"}]""")))
    }

    @After
    fun forget() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The words drawn by views that take room (not GONE, nor under a GONE parent). */
    private fun shownTexts(v: View): List<String> =
        if (v.visibility == View.GONE) emptyList()
        else drawnWords(v).filter { it.isNotEmpty() } + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { shownTexts(g.getChildAt(it)) } } ?: emptyList())

    private fun View.measureAt(wPx: Int, hPx: Int? = null): View = apply {
        measure(
            MeasureSpec.makeMeasureSpec(wPx, MeasureSpec.EXACTLY),
            if (hPx == null) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else MeasureSpec.makeMeasureSpec(hPx, MeasureSpec.EXACTLY),
        )
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun px(v: View, css: Float) = (css * v.resources.displayMetrics.density).toInt()

    // --- name: "" and name: [] (#1036) ---

    @Test
    fun anEmptyNameIsAnEmptyNameNotTheEntitysAsHaFormatsIt() {
        val s = store["light.kitchen"]
        assertEquals("", card("""{"type": "tile", "entity": "light.kitchen", "name": ""}""").name(s))
        assertEquals("", card("""{"type": "tile", "entity": "light.kitchen", "name": []}""").name(s))
        assertNull(card("""{"type": "tile", "entity": "light.kitchen"}""").name(s))
        assertEquals("Desk", card("""{"type": "tile", "entity": "light.kitchen", "name": "Desk"}""").name(s))
    }

    @Test
    fun aTileWithAnEmptyNameShowsItsStateAlone() {
        for (name in listOf("\"\"", "[]")) {
            val tile = TileCardView(ctx(), card("""{"type": "tile", "entity": "light.kitchen", "name": $name}"""))
            assertFalse(shownTexts(tile).toString(), "Kitchen Pendant" in shownTexts(tile))
            // The state ("78%", the brightness) alone.
            assertEquals(listOf("78%"), shownTexts(tile))
        }
        val named = TileCardView(ctx(), card("""{"type": "tile", "entity": "light.kitchen"}"""))
        assertTrue("Kitchen Pendant" in shownTexts(named))
    }

    @Test
    fun theButtonCardsEmptyNameTakesNoLineButKeepsItsMarginUnderTheIcon() {
        val empty = ButtonCardView(ctx(), card("""{"type": "button", "entity": "light.kitchen", "name": ""}""")).measureAt(300)
        val named = ButtonCardView(ctx(), card("""{"type": "button", "entity": "light.kitchen"}""")).measureAt(300)
        val label = all(empty).filterIsInstance<TextView>().first()
        assertEquals(0, label.measuredHeight)
        // Nothing drawn, but TalkBack still reads the entity's name.
        assertEquals("Kitchen Pendant", empty.contentDescription)
        assertNull(named.contentDescription)
        assertTrue(named.measuredHeight > empty.measuredHeight)
    }

    @Test
    fun theThermostatsEmptyTitleKeepsOnlyItsPaddingAndTheMoreInfoButtonStays() {
        val empty = ThermostatCardView(ctx(), card("""{"type": "thermostat", "entity": "climate.hall", "name": ""}"""))
        empty.measureAt(px(empty, 400f), px(empty, 400f))
        val title = all(empty).filterIsInstance<TextView>().first { it.parent?.parent is ViewGroup && (it.parent as View).height > 0 }
        assertEquals(px(empty, 16f), (title.parent as View).height)
        assertTrue(all(empty).any { it.contentDescription != null && it.isClickable && it.width == px(empty, 48f) })
        val named = ThermostatCardView(ctx(), card("""{"type": "thermostat", "entity": "climate.hall"}"""))
        named.measureAt(px(named, 400f), px(named, 400f))
        assertTrue("Hall" in shownTexts(named))
    }

    @Test
    fun theLightCardsEmptyNameLeavesTheBrightnessAlone() {
        val l = LightCardView(ctx(), card("""{"type": "light", "entity": "light.kitchen", "name": ""}""")).measureAt(400)
        val named = LightCardView(ctx(), card("""{"type": "light", "entity": "light.kitchen"}""")).measureAt(400)
        assertFalse("Kitchen Pendant" in shownTexts(l))
        assertTrue(named.measuredHeight > l.measuredHeight)
    }

    @Test
    fun theGaugesEmptyNameHasNoLine() {
        val g = GaugeCardView(ctx(), card("""{"type": "gauge", "entity": "sensor.humidity", "name": ""}""")).measureAt(400)
        val named = GaugeCardView(ctx(), card("""{"type": "gauge", "entity": "sensor.humidity"}""")).measureAt(400)
        assertEquals(px(g, 28f), named.measuredHeight - g.measuredHeight)
    }

    @Test
    fun thePlantsEmptyNameLeavesTheHeadersPaddingAlone() {
        val p = PlantStatusCardView(ctx(), card("""{"type": "plant-status", "entity": "plant.fern", "name": ""}""")).measureAt(400)
        val named = PlantStatusCardView(ctx(), card("""{"type": "plant-status", "entity": "plant.fern"}""")).measureAt(400)
        assertFalse("Fern" in shownTexts(p))
        assertTrue(named.measuredHeight > p.measuredHeight)
    }

    @Test
    fun theStatisticCardFallsBackToHaStatisticLabelWhichMayBeEmpty() {
        // getStatisticLabel: formatEntityName(stateObj, DEFAULT_ENTITY_NAME), empty for an unnamed, deviceless entry.
        assertEquals("", HaEntityName.formatDefault("sensor.unnamed", "Living Room Temperature"))
        for (name in listOf("", """"name": "",""", """"name": [],""")) {
            val json = """{"type": "statistic", $name "entity": "sensor.unnamed", "stat_type": "mean"}"""
            val c = StatisticCardView(ctx(), card(json))
            assertFalse(json, "Living Room Temperature" in shownTexts(c))
        }
        // A name of its own is drawn.
        val named = StatisticCardView(ctx(), card("""{"type": "statistic", "name": "Lounge", "entity": "sensor.unnamed", "stat_type": "mean"}"""))
        assertTrue("Lounge" in shownTexts(named))
    }

    @Test
    fun theAreaCardsEmptyNameIsTheAreasAsHaUsesOr() {
        assertEquals("Living room", AreaCardView.areaName(card("""{"type": "area", "area": "living_room", "name": ""}""")))
    }

    @Test
    fun entityButtonAndWeblinkRowsKeepAnEmptyNameAndRowsThatNeedOneRefuseIt() {
        fun row(json: String) = EntityRowConfig.parse(JSONObject(json))
        assertEquals("", row("""{"entity": "light.kitchen", "name": ""}""")!!.nameFor(store["light.kitchen"]))
        assertEquals("", row("""{"type": "button", "entity": "light.kitchen", "name": ""}""")!!.nameFor(store["light.kitchen"]))
        // hui-weblink-row: `{name: url, ...config}`, so an empty name stays empty.
        assertEquals("", row("""{"type": "weblink", "url": "/config", "name": ""}""")!!.name)
        assertEquals("/config", row("""{"type": "weblink", "url": "/config"}""")!!.name)
        // hui-call-service-row and hui-text-row need a name; HA refuses an empty one and draws its error card as the row.
        assertEquals(EntityRowConfig.ERROR_ROW, row("""{"type": "call-service", "name": "", "action": "light.turn_on"}""")!!.rowType)
        assertEquals(EntityRowConfig.ERROR_ROW, row("""{"type": "text", "name": "", "text": "Hi"}""")!!.rowType)
        assertNull(row("""{"type": "button", "name": ""}"""))
        // `name: []` is truthy in HA's JS: the row stands, with an empty name.
        assertEquals("", row("""{"type": "call-service", "name": [], "action": "light.turn_on"}""")!!.nameFor(null))
        val entities = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": [{"entity": "light.kitchen", "name": ""}]}"""))
        assertFalse(shownTexts(entities).toString(), "Kitchen Pendant" in shownTexts(entities))
        // The row keeps the entity's name for TalkBack, and its toggle says what it toggles.
        val rowView = all(entities).filterIsInstance<dev.glassworks.engine.vitro.cards.EntityRowView>().single()
        assertEquals("Kitchen Pendant", rowView.accessibleName.toString())
        assertTrue(all(entities).any { it.contentDescription?.toString() == "Toggle Kitchen Pendant" })
    }

    @Test
    fun aSelectRowsLabelFollowsTheDrawnNameEvenWhenItIsAnEmptyList() {
        fun labelShown(name: String): Boolean {
            val c = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": [{"entity": "input_select.mode" $name}]}"""))
            return "Mode" in shownTexts(c)
        }
        assertTrue(labelShown(""))
        assertFalse(labelShown(", \"name\": \"\""))
        // `name: []` resolves to "" through formatEntityName, so the label stays empty as well.
        assertFalse(labelShown(", \"name\": []"))
    }

    // --- shortcut `description` (#1052) ---

    @Test
    fun aShortcutWithOnlyADescriptionShowsItOnItsOwnLine() {
        val s = ShortcutCardView(ctx(), card("""{"type": "shortcut", "description": "Lights and blinds"}"""))
        val texts = all(s).filterIsInstance<TextView>()
        assertEquals(View.GONE, texts.first { it.text.isEmpty() }.visibility)
        assertEquals(View.VISIBLE, texts.first { it.text == "Lights and blinds" }.visibility)
        // With a label both lines show.
        val both = ShortcutCardView(ctx(), card("""{"type": "shortcut", "label": "Lights", "description": "and blinds"}"""))
        assertEquals(listOf("Lights", "and blinds"), shownTexts(both))
    }

    // --- toggle feature icons (#1053) ---

    @Test
    fun theToggleFeatureKnobShowsHaToggleIconsNotTheEntitys() {
        val tile = TileCardView(ctx(), card("""{"type": "tile", "entity": "switch.kettle", "features": [{"type": "toggle"}]}"""))
        val icons = all(tile).filterIsInstance<MdiIconView>().map { it.icon }
        assertTrue(icons.toString(), "mdi:power" in icons)
        assertEquals("mdi:power-off", TileCardView.toggleFeatureIcon("switch", on = false))
        assertEquals("mdi:lightbulb-on", TileCardView.toggleFeatureIcon("light", on = true))
        assertEquals("mdi:volume-off", TileCardView.toggleFeatureIcon("siren", on = false))
        assertEquals("mdi:fan", TileCardView.toggleFeatureIcon("fan", on = true))
        assertEquals("mdi:power", TileCardView.toggleFeatureIcon("input_boolean", on = true))
    }

    // --- picture-glance (#1055) ---

    @Test
    fun aBlankCameraKeepsTheStaticGlanceImageInColor() {
        // hui-image.ts:259: with no entity there is no off-state filter (#2611).
        val glance = PictureCardView(ctx(), card("""{"type":"picture-glance","image":"/static/x.png",
            "camera_image":null,"entities":["light.kitchen"]}"""))
        assertNull(all(glance).filterIsInstance<ImageView>().first().colorFilter)
        assertEquals(0, store.listenerCount("null"))
    }

    @Test
    fun aBlankCameraStillUsesThePictureEntityCamera() {
        val picture = PictureCardView(ctx(), card("""{"type":"picture-entity","entity":"camera.porch","camera_image":null}"""))
        assertTrue(picture.feedForTests != null)
    }

    @Test
    fun pictureElementsDoesNotObserveABlankCameraOrIconEntity() {
        PictureElementsCardView(ctx(), card("""{"type":"picture-elements","camera_image":null,
            "entity":"light.kitchen","state_image":{"on":"/static/x.png"},
            "elements":[{"type":"icon","icon":"mdi:home","entity":null}]}"""))
        assertEquals(0, store.listenerCount("null"))
    }

    @Test
    fun pictureElementsUsesTheCameraWhenTheImageKeyIsBlank() {
        PictureElementsCardView(ctx(), card("""{"type":"picture-elements","image":null,"camera_image":"camera.porch","elements":[]}"""))
        assertEquals(1, store.listenerCount("camera.porch"))
    }

    @Test
    fun pictureGlanceShowsItsTitleAloneNeverItsEntitysName() {
        val bare = PictureCardView(ctx(), card("""{"type": "picture-glance", "image": "/static/x.png", "entity": "switch.kettle",
            "entities": ["light.kitchen"]}"""))
        assertFalse(shownTexts(bare).toString(), shownTexts(bare).any { "Kettle" in it || it == "On" })
        // No title: TalkBack reads the card by the entity it opens.
        assertEquals("Kettle", bare.contentDescription)
        val titled = PictureCardView(ctx(), card("""{"type": "picture-glance", "image": "/static/x.png", "entity": "switch.kettle",
            "title": "Kitchen", "entities": ["light.kitchen"]}"""))
        assertTrue(shownTexts(titled).toString(), "Kitchen" in shownTexts(titled))
        assertFalse(shownTexts(titled).toString(), shownTexts(titled).any { "Kettle" in it })
    }

    @Test
    fun aPictureEntityWithNoFooterIsNamedAsHuiImagesAltNamesIt() {
        // hui-picture-entity-card sets no label of its own: with show_name and show_state off, the only name is
        // hui-image's `<img>`, whose `alt` is the entity id (x-census-picture-entity-camera-bare).
        fun picture(extra: String) = PictureCardView(ctx(), card("""{"type": "picture-entity", "entity": "switch.kettle",
            "image": "/static/x.png"$extra}"""))
        val bare = picture(""", "show_name": false, "show_state": false""")
        assertEquals("switch.kettle", bare.contentDescription)
        assertTrue(shownTexts(bare).toString(), shownTexts(bare).isEmpty())
        // With a footer, its text names the card, as in HA.
        assertNull(picture(""", "show_name": false""").contentDescription)
        assertNull(picture("").contentDescription)
        // HA's warning replaces the picture of an entity it doesn't have, and names itself.
        store.markSnapshot(emptySet())
        val gone = PictureCardView(ctx(), card("""{"type": "picture-entity", "entity": "switch.gone", "image": "/static/x.png",
            "show_name": false, "show_state": false}"""))
        assertNull(gone.contentDescription)
    }

    @Test
    fun anEmptyNameHidesTheDrawnNameButTalkBackStillReadsTheEntity() {
        // HeyDeer on #1101: name "" empties what's drawn, never what TalkBack reads.
        val glance = PictureCardView(ctx(), card("""{"type": "picture-glance", "image": "/static/x.png",
            "entities": [{"entity": "light.kitchen", "name": ""}]}"""))
        assertTrue(all(glance).map { it.contentDescription?.toString() }.toString(),
            all(glance).any { it.contentDescription?.toString() == "Kitchen Pendant : On" })
        assertFalse("Kitchen Pendant" in shownTexts(glance))
        // The full row layout (secondary_info), with a toggle: "Toggle Kettle", not "Toggle ".
        val row = EntitiesCardView(ctx(), card("""{"type": "entities", "entities": [{"entity": "switch.kettle", "name": "",
            "secondary_info": "last-changed"}]}"""))
        val labels = all(row).mapNotNull { it.contentDescription?.toString() }
        assertTrue(labels.toString(), "Toggle Kettle" in labels)
        assertFalse(labels.toString(), "Toggle " in labels)
        assertFalse(shownTexts(row).toString(), shownTexts(row).any { it == "Kettle" })
    }

    @Test
    fun miniGraphCardFallsBackOnAnEmptyNameAsItsRenderNameDoes() {
        // mini-graph-card 0.13.0: `config.name || computeName(0)`, so an empty name is the entity's.
        val graph = MiniGraphCardView(ctx(), card("""{"type": "custom:mini-graph-card", "name": "",
            "entities": [{"entity": "sensor.humidity", "name": ""}]}"""))
        assertTrue(shownTexts(graph).toString(), "Humidity" in shownTexts(graph))
    }

    // --- empty heading and Mushroom's empty card (#1049) ---

    @Test
    fun anEmptyHeadingStillTakesHaMinimumHeight() {
        for (json in listOf("""{"type": "heading", "heading": ""}""", """{"type": "heading"}""")) {
            val h = HeadingCardView(ctx(), card(json)).measureAt(400)
            assertEquals(json, px(h, 24f), h.measuredHeight)
        }
    }

    @Test
    fun mushroomsEmptyCardHoldsItsGridSlotAsACardNotAPlaceholder() {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(
            accessToken = { FakeHaServer.TOKEN },
        )
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "sections",
            "sections": [{"type": "grid", "cards": [{"type": "custom:mushroom-empty-card"}]}]}]}""")), null)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        vv.measureAt(1440, 720)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        vv.measureAt(1440, 720)
        val empty = all(vv).filterIsInstance<EmptyCardView>().single()
        // Its own class (not the bare View a pinned card leaves), as tall as a grid row.
        assertTrue(empty.javaClass != View::class.java)
        assertTrue(empty.height > 0 && empty.width > 0)
    }

    // --- alert vertical and pulse (#1050) ---

    @Test
    fun aVerticalAlertsCardIsAsTallAsItsContentAtTheTopOfItsCellWhichItsHostFills() {
        val a = AlertCardView(ctx(), card("""{"type": "alert", "entity": "binary_sensor.back_door", "vertical": true}"""))
        a.measureAt(px(a, 246f), px(a, 120f))
        // hui-alert-card's `display: block` host fills its 120 px cell (the slot HA's page reports), and the `ha-card` in it is
        // as tall as its content: 10 + 36 + 10 + 22.4 + 14.4 + 10 px.
        assertEquals(px(a, 120f), a.measuredHeight)
        assertTrue("${a.cardBoxHeight}", a.cardBoxHeight < px(a, 120f))
        assertEquals(px(a, 102.8f).toFloat(), a.cardBoxHeight.toFloat(), 2f)
        a.layout(0, 0, a.measuredWidth, a.measuredHeight)
        a.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(a.measuredWidth, a.measuredHeight, android.graphics.Bitmap.Config.ARGB_8888)))
        // Its surface, border and shadow are the card's, not the host's.
        assertEquals(a.cardBoxHeight, a.background.bounds.height())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anAlertsUnevenClipEndsAtTheCardEvenInATallerCell() {
        val a = AlertCardView(ctx(), card("""{"type":"alert","entity":"binary_sensor.back_door","vertical":true}"""))
        a.applyStyleCss("ha-card { border-radius: 0 0 0 25% / 0 0 0 50%; }")
        a.measureAt(px(a, 246f), px(a, 170f))
        a.layout(0, 0, a.measuredWidth, a.measuredHeight)
        val pixels = android.graphics.Bitmap.createBitmap(a.width, a.height, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(pixels)
        a.surfaceCorners!!.clip(canvas, a)
        canvas.drawColor(android.graphics.Color.RED)
        assertTrue(a.cardBoxHeight < a.height)
        assertEquals(0, pixels.getPixel(2, a.cardBoxHeight - 2))
        assertEquals(android.graphics.Color.RED, pixels.getPixel(a.width - 2, a.cardBoxHeight - 2))
        assertEquals(0, pixels.getPixel(a.width / 2, a.cardBoxHeight + 1))
    }

    @Test @Config(qualifiers = "hdpi")
    fun anAlertsInfoIsAPixelWiderThanTheCardsContentLeavesIt() {
        // 150 px at 1.5x is 225 px; the 1 px border GeckoView draws (1.5 floored) leaves ha-tile-container's `margin:
        // calc(-1 * var(--ha-card-border-width, 1px))` of 1.5 px running half a px past each edge, snapped to a px past the far
        // one: the container is 226 px wide, so the info is 226 - 30 (padding) - 54 (icon) - 15 (gap) = 127 px where the card's
        // content alone would leave 126. HA's page shows "Locked · 3 hr.…" there, and "Locked · 3 hr…" at 126.
        val a = AlertCardView(ctx(), card("""{"type": "alert", "entity": "binary_sensor.back_door"}"""))
        a.measureAt(225, px(a, 56f))
        val secondary = all(a).filterIsInstance<TextView>().last()
        assertEquals(127, secondary.width)
    }

    @Test
    fun aPulsingAlertHoldsItsWashUnderReducedMotion() {
        val resolver = activity.contentResolver
        android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            val a = AlertCardView(ctx(), card("""{"type": "alert", "entity": "binary_sensor.back_door", "pulse": true}"""))
            activity.setContentView(a)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            // `@media (prefers-reduced-motion: reduce)`: no animation, the wash at --ha-alert-pulse-opacity.
            val wash = a.getChildAt(0)
            assertEquals(0.3f, wash.alpha, 0.001f)
        } finally {
            android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }
}
