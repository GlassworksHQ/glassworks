/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.text.Layout
import android.text.Spanned
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * HA 2026's area card: the area's icon from the area registry over a tile row, the `sensor_classes` line and the
 * `alert_classes` boxes from the area's entities (own, device or parent device area), and HA's grid size.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AreaCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After
    fun forgetRegistries() = HaDisplay.reset()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun shownTexts(card: View) = all(card).filterIsInstance<TextView>().filter { it.isShownIn(card) }.map { it.text.toString() }
    private fun shownIcons(card: View) = all(card).filterIsInstance<MdiIconView>().filter { it.isShownIn(card) }

    /** Visible, with every ancestor up to [root] and [root] itself visible too. */
    private fun View.isShownIn(root: View): Boolean {
        var v: View? = this
        while (v != null) {
            if (v.visibility != View.VISIBLE) return false
            if (v === root) return true
            v = v.parent as? View
        }
        return true
    }

    private fun card(
        config: String,
        cardLayout: String? = null,
        haVersion: String? = null,
        fontScale: Float = 1f,
        dark: Boolean = true,
        vars: Map<String, String> = emptyMap(),
        actions: MutableList<String> = mutableListOf(),
    ): AreaCardView {
        val base = ThemeResolver.resolve(ThemeCatalog(), dark)
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = base.copy(fontScale = fontScale, vars = base.vars + vars), resources = emptyList(),
            // The warnings' words are for an administrator.
            haUser = { JSONObject().put("is_admin", true) },
            haConfig = { haVersion?.let { JSONObject().put("version", it) } ?: JSONObject() },
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = { actions += it }, openMoreInfo = { actions += it },
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        ).apply { this.cardLayout = cardLayout }
        return AreaCardView(ctx, LovelaceParser.parseCard(JSONObject(config)))
    }

    private fun kitchen(icon: String? = "mdi:stove") = HaDisplay.applyAreas(JSONArray().put(
        JSONObject().put("area_id", "kitchen").put("name", "Kitchen").put("icon", icon ?: JSONObject.NULL).put("picture", JSONObject.NULL),
    ))

    private fun layout(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    /** #4654: like every other card, it waits off screen, and a burst of changes renders once. */
    @Test
    fun itRendersOnceForABurstAndWaitsOffScreen() {
        kitchen()
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
            .put(JSONObject().put("ei", "sensor.power").put("ai", "kitchen")).put(JSONObject().put("ei", "binary_sensor.leak").put("ai", "kitchen"))))
        fun power(w: Int) = store.putLocal(EntityState("sensor.power", "$w", mapOf("device_class" to "power", "unit_of_measurement" to "W")))
        fun shown(card: AreaCardView) = shownTexts(card).last().replace('\u00A0', ' ')
        fun idle() = shadowOf(Looper.getMainLooper()).idle()
        power(1)
        val card = card("""{"type": "area", "area": "kitchen", "sensor_classes": ["power"], "alert_classes": ["moisture"]}""")
        assertEquals("built", 1, card.renders)
        activity.setContentView(card)
        idle()
        val built = card.renders
        for (w in 2..9) power(w)
        store.putLocal(EntityState("binary_sensor.leak", "on", mapOf("device_class" to "moisture")))
        idle()
        assertEquals("a burst", 1, card.renders - built)
        assertEquals("9 W", shown(card))
        store.putLocal(EntityState("sensor.elsewhere", "1", emptyMap()))
        idle()
        assertEquals("not of this area", 1, card.renders - built)
        for ((what, hide) in listOf<Pair<String, (Boolean) -> Unit>>("another view shows" to card::setViewHidden, "scrolled away" to card::setCulled)) {
            val before = card.renders
            hide(true)
            for (w in 10..19) { power(w); idle() }
            assertEquals(what, before, card.renders)
            power(before + 100)
            hide(false)
            idle()
            assertEquals("$what: once as it's back", before + 1, card.renders)
            assertEquals("${before + 100} W", shown(card))
        }
    }

    private fun pictureGrid(width: Int, track: Float): AreaCardView {
        kitchen()
        return card("""{"type":"area","area":"kitchen","color":"red"}""", cardLayout = "grid").apply {
            layoutParams = HaGridLayout.LayoutParams(span = 12).apply { exactWidthCss = track }
            this@AreaCardTest.layout(this, width, 276)
        }
    }

    private fun bounds(card: AreaCardView, child: View) = android.graphics.Rect().also {
        child.getDrawingRect(it)
        card.offsetDescendantRectToMyCoords(child, it)
    }

    @Test
    fun aDeletedAreaIsAWarningOnceTheAreaListIsIn() {
        // #3740: hui-area-card's `if (!area)`.
        HaDisplay.reset()
        val said = dev.glassworks.engine.vitro.data.HaText.ui("ui.card.area.area_not_found")
        val card = card("""{"type": "area", "area": "kitchen", "display_type": "compact"}""")
        activity.setContentView(card)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the list is on its way: no warning", listOf("Kitchen"), shownTexts(card).filter { it.isNotEmpty() })
        kitchen()
        store.renotifyAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("Kitchen"), shownTexts(card).filter { it.isNotEmpty() })
        HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", "hall").put("name", "Hall")))
        store.renotifyAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("deleted while the card is on screen", listOf(said), shownTexts(card).filter { it.isNotEmpty() })
        kitchen()
        store.renotifyAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("and back", listOf("Kitchen"), shownTexts(card).filter { it.isNotEmpty() })
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun pictureGridKeepsTheFractionalTileMarginsAboveAndBelowTheRow() {
        // GeckoView at 184 CSS px: the picture ends at y194. The smaller tile icon stays put.
        val card = pictureGrid(225, 150f)
        assertEquals(194, bounds(card, header(card)).bottom)
        assertEquals(217, bounds(card, shownIcons(card).last()).top)
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun pictureGridCentersTheArtworkBeforeSnappingTheTrack() {
        // The 498 track is 497.8 CSS px across. Rounding its width first moves the icon right.
        for ((width, css, x) in listOf(Triple(225, 150f, 77), Triple(486, 324f, 207),
            Triple(747, 497.8f, 337), Triple(1008, 672f, 468))) {
            val card = pictureGrid(width, css)
            val icon = bounds(card, shownIcons(card).first())
            assertEquals("x at $css", x, icon.left)
            assertEquals("y at $css", 62, icon.top)
        }
    }

    @Test
    fun theDefaultCardIsTheAreaIconOverItsNameWithNoTapAction() {
        kitchen()
        val card = card("""{"type": "area", "area": "kitchen"}""")
        val dp = activity.resources.displayMetrics.density
        layout(card, (246 * dp).toInt(), (184 * dp).toInt())
        assertEquals(listOf("Kitchen"), shownTexts(card))
        val icons = shownIcons(card)
        assertEquals(listOf("mdi:stove", "mdi:stove"), icons.map { it.icon })
        // The header's 48 px icon, then the tile's 24 px one.
        assertEquals(listOf(48, 24), icons.map { Math.round(it.width / dp) })
        // HA's tap_action defaults to none.
        assertFalse(card.isClickable)
        // 6 columns by 3 rows (the tile and two for the picture); compact is the tile's one row.
        assertEquals(HaGridSize(6, 3), HaGridSize.of(LovelaceParser.parseCard(JSONObject("""{"type": "area", "area": "kitchen"}"""))))
        assertEquals(HaGridSize(6, 1), HaGridSize.of(LovelaceParser.parseCard(JSONObject("""{"type": "area", "area": "k", "display_type": "compact"}"""))))
        assertEquals(HaGridSize(6, 2), HaGridSize.of(LovelaceParser.parseCard(JSONObject("""{"type": "area", "area": "k", "display_type": "compact", "vertical": true}"""))))
    }

    @Test @Config(qualifiers = "hdpi")
    fun theTileRowRunsOverTheCardsSideBordersAsHasTileContainerDoes() {
        // ha-tile-container's `.container { margin: calc(-1 * var(--ha-card-border-width, 1px)) }`: the row lays out from
        // the card's outer edge, so at 1.5x the 24 px icon starts 10 + 6 px in (24 device px), as the alert card's does,
        // not a border's device px further right.
        kitchen()
        val dp = activity.resources.displayMetrics.density
        for (config in listOf(
            """{"type": "area", "area": "kitchen", "display_type": "compact"}""",
            """{"type": "area", "area": "kitchen"}""",
        )) {
            val card = card(config)
            layout(card, (324 * dp).toInt(), ((if ("compact" in config) 56 else 184) * dp).toInt())
            val icon = shownIcons(card).last()
            var x = 0
            var v: View = icon
            while (v !== card) { x += v.left; v = v.parent as View }
            assertEquals(config, Math.round(16 * dp), x)
        }
    }

    @Test
    fun anAreaWithoutAnIconHasAnEmptyHeaderAndTheTextureBoxInItsTile() {
        kitchen(icon = null)
        val card = card("""{"type": "area", "area": "kitchen"}""")
        assertEquals(listOf("mdi:texture-box"), shownIcons(card).map { it.icon })
    }

    @Test
    fun theAreaArrivingAfterTheCardRendersItsNameAndIcon() {
        val card = card("""{"type": "area", "area": "kitchen"}""")
        assertEquals(listOf("Kitchen"), shownTexts(card)) // the id in words until then
        HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", "kitchen").put("name", "Cocina").put("icon", "mdi:stove")))
        store.renotifyAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("Cocina"), shownTexts(card))
        assertEquals(listOf("mdi:stove", "mdi:stove"), shownIcons(card).map { it.icon })
    }

    @Test
    fun powerTotalRequiresAUnitOrStateClassEvenWhenTheStateParses() {
        kitchen()
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
            .put(JSONObject().put("ei", "sensor.raw").put("ai", "kitchen"))
            .put(JSONObject().put("ei", "sensor.meter").put("ai", "kitchen"))))
        store.putLocal(EntityState("sensor.raw", "20", mapOf("device_class" to "power")))
        store.putLocal(EntityState("sensor.meter", "80", mapOf("device_class" to "power", "unit_of_measurement" to "W")))
        val card = card("""{"type":"area","area":"kitchen","sensor_classes":["power"]}""")
        assertEquals("80 W", shownTexts(card).last().replace('\u00A0', ' '))
    }

    @Test
    fun sensorClassesShowTheMedianOfTheAreasSensorsByTheirOwnOrTheirDevicesArea() {
        kitchen()
        HaDisplay.applyDevices(JSONArray().put(JSONObject().put("id", "dev1").put("name", "Hygrometer").put("area_id", "kitchen")))
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
            .put(JSONObject().put("ei", "sensor.counter_t").put("ai", "kitchen"))
            .put(JSONObject().put("ei", "sensor.window_t").put("ai", "kitchen"))
            .put(JSONObject().put("ei", "sensor.fridge_t").put("ai", "kitchen"))
            .put(JSONObject().put("ei", "sensor.chip_t").put("ai", "kitchen").put("ec", 1)) // diagnostic: left out
            .put(JSONObject().put("ei", "sensor.office_t").put("ai", "office"))
            .put(JSONObject().put("ei", "sensor.hygro_h").put("di", "dev1")))) // the device's area
        fun t(id: String, v: String) = store.putLocal(EntityState(id, v, mapOf("device_class" to "temperature", "unit_of_measurement" to "°C")))
        t("sensor.counter_t", "21.0"); t("sensor.window_t", "19.0"); t("sensor.fridge_t", "22.5"); t("sensor.chip_t", "60"); t("sensor.office_t", "30")
        store.putLocal(EntityState("sensor.hygro_h", "48", mapOf("device_class" to "humidity", "unit_of_measurement" to "%")))
        val card = card("""{"type": "area", "area": "kitchen", "sensor_classes": ["temperature", "humidity"]}""")
        assertEquals(listOf("Kitchen", "21\u00A0°C · 48%"), shownTexts(card))
    }

    @Test
    fun aSensorOnAChildDeviceAppearsInItsParentsAreaSummary() {
        kitchen()
        HaDisplay.applyDevices(JSONArray("""[
            {"id":"hub","area_id":"kitchen"},{"id":"probe","parent_device_id":"hub"}
        ]"""))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"sensor.probe","di":"probe"}]}"""))
        store.putLocal(EntityState("sensor.probe", "21", mapOf("device_class" to "temperature", "unit_of_measurement" to "°C")))
        val card = card("""{"type":"area","area":"kitchen","sensor_classes":["temperature"]}""")
        assertEquals(listOf("Kitchen", "21\u00A0°C"), shownTexts(card))
    }

    @Test
    fun anActiveAlertIsABoxOverTheHeaderOrABadgeWhenCompact() {
        kitchen()
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
            .put(JSONObject().put("ei", "binary_sensor.sink_leak").put("ai", "kitchen"))
            .put(JSONObject().put("ei", "binary_sensor.door").put("ai", "kitchen"))))
        store.putLocal(EntityState("binary_sensor.sink_leak", "on", mapOf("device_class" to "moisture")))
        store.putLocal(EntityState("binary_sensor.door", "on", mapOf("device_class" to "door")))
        val picture = card("""{"type": "area", "area": "kitchen", "alert_classes": ["moisture"]}""")
        // The header icon, the alert's icon, the tile icon: only the moisture class shows.
        assertEquals(3, shownIcons(picture).size)
        val compact = card("""{"type": "area", "area": "kitchen", "display_type": "compact", "alert_classes": ["moisture"]}""")
        // No header: the tile icon and the badge's.
        assertEquals(2, shownIcons(compact).size)
        store.putLocal(EntityState("binary_sensor.sink_leak", "off", mapOf("device_class" to "moisture")))
        val dry = card("""{"type": "area", "area": "kitchen", "display_type": "compact", "alert_classes": ["moisture"]}""")
        assertEquals(1, shownIcons(dry).size)
        assertTrue(shownTexts(dry).contains("Kitchen"))
    }

    /** The header's own button (`.picture`, role="button"). */
    private fun header(card: AreaCardView): View =
        AreaCardView::class.java.getDeclaredField("header").also { it.isAccessible = true }.get(card) as View

    @Test
    fun januaryImageTapsUseTheCardActionUnlessTheImageHasAnActionAndATarget() {
        kitchen()
        fun tap(image: String = "", version: String = "2027.1.0"): List<String> {
            val actions = mutableListOf<String>()
            val config = JSONObject().put("type", "area").put("area", "kitchen").put("display_type", "camera")
                .put("tap_action", JSONObject().put("action", "more-info").put("entity", "light.kitchen"))
            if (image.isNotEmpty()) config.put("image_tap_action", JSONObject(image))
            header(card(config.toString(), haVersion = version, actions = actions)).performClick()
            return actions
        }
        assertEquals(emptyList<String>(), tap(version = "2026.12.0"))
        assertEquals(listOf("light.kitchen"), tap())
        assertEquals(listOf("/kitchen"), tap("""{"action":"navigate","navigation_path":"/kitchen"}"""))
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject().put("ei", "camera.stove").put("ai", "kitchen"))))
        store.putLocal(EntityState("camera.stove", "idle", emptyMap()))
        assertEquals(listOf("camera.stove"), tap())
        assertEquals(listOf("camera.porch"), tap("""{"action":"more-info","entity":"camera.porch"}"""))
        assertEquals(listOf("light.kitchen"), tap("""{"action":"none"}"""))
    }

    @Test
    fun theHeadersButtonIsReadByTheCameraItOpensElseTheArea() {
        kitchen()
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject().put("ei", "camera.stove").put("ai", "kitchen"))))
        store.putLocal(EntityState("camera.stove", "idle", mapOf("friendly_name" to "Stove camera")))
        assertEquals("Stove camera", header(card("""{"type": "area", "area": "kitchen", "display_type": "camera"}""")).contentDescription?.toString())
        assertEquals("Kitchen", header(card("""{"type": "area", "area": "kitchen", "navigation_path": "/kitchen"}""")).contentDescription?.toString())
    }

    @Test
    fun aHeaderOpeningACameraNotYetKnownIsReadByTheAreaUntilItArrives() {
        kitchen()
        val card = card("""{"type": "area", "area": "kitchen", "image_tap_action": {"action": "more-info", "entity": "camera.porch"}}""")
        assertEquals("the area's name, never the camera's id", "Kitchen", header(card).contentDescription?.toString())
        store.putLocal(EntityState("camera.porch", "idle", mapOf("friendly_name" to "Porch camera")))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Porch camera", header(card).contentDescription?.toString())
    }

    @Test
    fun compactVerticalInGridReservesFixedInfoHeightSoSiblingsAlign() {
        // hui-area-card.ts: compact + vertical + layout === "grid" + grid_options.rows !== "auto" sets fixedInfoHeight
        // on ha-tile-container (48 px info block, 2 px icon gap, 32 px two-line primary) so sibling area tiles with
        // and without sensor lines align their icons to the same Y.
        HaDisplay.applyAreas(JSONArray()
            .put(JSONObject().put("area_id", "kitchen").put("name", "Kitchen").put("icon", JSONObject.NULL).put("picture", JSONObject.NULL))
            .put(JSONObject().put("area_id", "lounge").put("name", "Lounge").put("icon", JSONObject.NULL).put("picture", JSONObject.NULL)))
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject().put("ei", "sensor.kitchen_temp").put("ai", "kitchen"))))
        store.putLocal(EntityState("sensor.kitchen_temp", "21.5", mapOf("device_class" to "temperature", "unit_of_measurement" to "°C")))
        val dp = activity.resources.displayMetrics.density
        val withSensors = card("""{"type": "area", "area": "kitchen", "display_type": "compact", "vertical": true, "sensor_classes": ["temperature"], "grid_options": {"rows": 2, "columns": 4}}""", cardLayout = "grid")
        val withoutSensors = card("""{"type": "area", "area": "lounge", "display_type": "compact", "vertical": true, "sensor_classes": [], "grid_options": {"rows": 2, "columns": 4}}""", cardLayout = "grid")
        val autoRows = card("""{"type": "area", "area": "lounge", "display_type": "compact", "vertical": true, "sensor_classes": [], "grid_options": {"rows": "auto", "columns": 4}}""", cardLayout = "grid")
        layout(withSensors, (159 * dp).toInt(), (120 * dp).toInt())
        layout(withoutSensors, (159 * dp).toInt(), (120 * dp).toInt())
        layout(autoRows, (159 * dp).toInt(), (120 * dp).toInt())

        fun topInCard(card: AreaCardView, child: View): Int {
            val r = android.graphics.Rect(0, 0, child.width, child.height)
            card.offsetDescendantRectToMyCoords(child, r)
            return r.top
        }
        val iconWith = shownIcons(withSensors).single()
        val iconWithout = shownIcons(withoutSensors).single()
        val iconAuto = shownIcons(autoRows).single()
        // Both fixed-info-height cards place their icon at the exact same Y (~23 dp: 17 dp frame + 6 dp pad).
        assertEquals("sibling compact vertical area cards must align their icons", topInCard(withSensors, iconWith), topInCard(withoutSensors, iconWithout))
        assertEquals(23, Math.round(topInCard(withoutSensors, iconWithout) / dp))
        // `rows: auto` does not reserve the 48 px info block, so a card without sensors centers lower.
        assertTrue("rows: auto without sensors should center lower than fixedInfoHeight", topInCard(autoRows, iconAuto) > topInCard(withoutSensors, iconWithout) + (4 * dp).toInt())
        // Primary label sits in a 32 px box with maxLines = 2 (ha-tile-info.twoline).
        val loungeLabel = all(withoutSensors).filterIsInstance<TextView>().first { it.text.toString() == "Lounge" }
        assertEquals(32, Math.round(loungeLabel.height / dp))
        assertEquals(2, loungeLabel.maxLines)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun compactVerticalTwoLineNameUses16PxLineHeightAndBreaksLongWords() {
        // HA hui-area-card.ts (.twoline): --_tile-info-fixed-primary-line-height: var(--ha-space-4) (16 px)
        // and overflow-wrap: anywhere, so two wrapped lines fit inside the 32 px box without clipping line 2.
        // Run at hdpi (1.5x, S1 density) where Inter's natural 14 px line height is ~26 px (~17.3 CSS px) vs 24 px.
        HaDisplay.applyAreas(JSONArray()
            .put(JSONObject().put("area_id", "utility").put("name", "Downstairs Utility Room").put("icon", JSONObject.NULL).put("picture", JSONObject.NULL))
            .put(JSONObject().put("area_id", "longword").put("name", "Superlongunbreakableareaname").put("icon", JSONObject.NULL).put("picture", JSONObject.NULL)))
        val dp = activity.resources.displayMetrics.density
        assertEquals(1.5f, dp, 0.001f)
        val wrapped = card("""{"type": "area", "area": "utility", "display_type": "compact", "vertical": true, "grid_options": {"rows": 2, "columns": 4}}""", cardLayout = "grid", haVersion = "2026.12.0")
        val longWord = card("""{"type": "area", "area": "longword", "display_type": "compact", "vertical": true, "grid_options": {"rows": 2, "columns": 4}}""", cardLayout = "grid", haVersion = "2026.12.0")
        layout(wrapped, (110 * dp).toInt(), (120 * dp).toInt())
        layout(longWord, (110 * dp).toInt(), (120 * dp).toInt())

        val wrappedLabel = all(wrapped).filterIsInstance<TextView>().first { it.text.toString() == "Downstairs Utility Room" }
        assertEquals("expected wrapped area name to use 2 lines", 2, wrappedLabel.lineCount)
        assertEquals("expected CSS greedy wrap without hyphenation", Layout.BREAK_STRATEGY_SIMPLE, wrappedLabel.breakStrategy)
        assertEquals("expected no hyphenation", Layout.HYPHENATION_FREQUENCY_NONE, wrappedLabel.hyphenationFrequency)
        val spans = (wrappedLabel.text as? Spanned)?.getSpans(0, wrappedLabel.text.length, CssLineBoxSpan::class.java).orEmpty()
        assertTrue("expected CssLineBoxSpan pinning 16 px CSS line height", spans.isNotEmpty())
        val linePx = Math.round(16f * dp)
        assertEquals("line 0 must be 16 CSS px (24 px at 1.5x)", linePx, wrappedLabel.layout.getLineBottom(0) - wrappedLabel.layout.getLineTop(0))
        assertEquals("line 1 must be 16 CSS px (24 px at 1.5x)", linePx, wrappedLabel.layout.getLineBottom(1) - wrappedLabel.layout.getLineTop(1))
        assertTrue("two 16 px lines (${wrappedLabel.layout.height} px) must fit inside the ${wrappedLabel.height} px box without clipping",
            wrappedLabel.layout.height <= wrappedLabel.height)

        val longWordLabel = all(longWord).filterIsInstance<TextView>().first { it.text.toString() == "Superlongunbreakableareaname" }
        assertEquals("single overlong word must wrap onto 2 lines (overflow-wrap: anywhere)", 2, longWordLabel.lineCount)
        assertTrue("wrapped long word (${longWordLabel.layout.height} px) must fit inside ${longWordLabel.height} px box",
            longWordLabel.layout.height <= longWordLabel.height)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun compactVerticalTwoLineNameLineHeightIgnoresFontScale() {
        // HA's --_tile-info-fixed-primary-line-height is var(--ha-space-4) (fixed 16 px), not scaled by theme.fontScale.
        HaDisplay.applyAreas(JSONArray()
            .put(JSONObject().put("area_id", "utility").put("name", "Downstairs Utility Room").put("icon", JSONObject.NULL).put("picture", JSONObject.NULL)))
        val dp = activity.resources.displayMetrics.density
        val scaled = card(
            """{"type": "area", "area": "utility", "display_type": "compact", "vertical": true, "grid_options": {"rows": 2, "columns": 4}}""",
            cardLayout = "grid", haVersion = "2026.12.0", fontScale = 1.25f,
        )
        layout(scaled, (110 * dp).toInt(), (120 * dp).toInt())
        val label = all(scaled).filterIsInstance<TextView>().first { it.text.toString() == "Downstairs Utility Room" }
        assertEquals(2, label.lineCount)
        val linePx = Math.round(16f * dp)
        assertEquals("line 0 must stay 16 CSS px even at fontScale 1.25", linePx, label.layout.getLineBottom(0) - label.layout.getLineTop(0))
        assertEquals("line 1 must stay 16 CSS px even at fontScale 1.25", linePx, label.layout.getLineBottom(1) - label.layout.getLineTop(1))
        assertTrue("two lines (${label.layout.height} px) must still fit inside ${label.height} px box at fontScale 1.25",
            label.layout.height <= label.height)
    }

    @Test
    fun twoLineWrapAnd16PxLineBoxStayOutOfMasonryAutoRowsAndPre20268() {
        kitchen()
        val cases = listOf(
            "masonry" to card("""{"type": "area", "area": "kitchen", "display_type": "compact", "vertical": true}""", cardLayout = null, haVersion = "2026.12.0"),
            "rows: auto" to card("""{"type": "area", "area": "kitchen", "display_type": "compact", "vertical": true, "grid_options": {"rows": "auto"}}""", cardLayout = "grid", haVersion = "2026.12.0"),
            "HA 2026.7" to card("""{"type": "area", "area": "kitchen", "display_type": "compact", "vertical": true, "grid_options": {"rows": 2}}""", cardLayout = "grid", haVersion = "2026.7.3"),
        )
        for ((name, c) in cases) {
            val label = all(c).filterIsInstance<TextView>().first { it.text.toString() == "Kitchen" }
            assertEquals("$name must keep single-line primary", 1, label.maxLines)
            val spans = (label.text as? Spanned)?.getSpans(0, label.text.length, CssLineBoxSpan::class.java).orEmpty()
            assertTrue("$name must not attach 16 px CssLineBoxSpan", spans.isEmpty())
            assertTrue("$name must not turn on cssWrap()", label.breakStrategy != Layout.BREAK_STRATEGY_SIMPLE)
        }
    }

    @Test
    fun compactVerticalSidePaddingFollowsHaReleaseHistoryAndHorizontalStays10() {
        // HA ha-tile-container.ts .vertical side padding:
        //   <= 2026.5: 10 px
        //   2026.6–2026.7 (a147fc4fe): 0 px (`10px 0`)
        //   2026.8+ (799109031): 8 px (`10px var(--ha-space-2)`)
        kitchen()
        val dp = activity.resources.displayMetrics.density
        val tileRowField = AreaCardView::class.java.getDeclaredField("tileRowView").also { it.isAccessible = true }
        val p10 = Math.round(10f * dp)
        val p8 = Math.round(8f * dp)

        val expectedVerticalSide = listOf("2026.5.4" to p10, "2026.6.0" to 0, "2026.7.3" to 0, "2026.8.0" to p8)
        for ((version, side) in expectedVerticalSide) {
            val row = tileRowField.get(card("""{"type": "area", "area": "kitchen", "display_type": "compact", "vertical": true}""", haVersion = version)) as View
            assertEquals("$version vertical compact left padding", side, row.paddingLeft)
            assertEquals("$version vertical compact right padding", side, row.paddingRight)
            assertEquals("$version vertical compact top padding", p10, row.paddingTop)
            assertEquals("$version vertical compact bottom padding", p10, row.paddingBottom)
        }

        for (version in listOf("2026.5.4", "2026.7.3", "2026.8.0")) {
            val row = tileRowField.get(card("""{"type": "area", "area": "kitchen", "display_type": "compact", "vertical": false}""", haVersion = version)) as View
            assertEquals("$version horizontal compact left padding", p10, row.paddingLeft)
            assertEquals("$version horizontal compact right padding", p10, row.paddingRight)
            assertEquals("$version horizontal compact top padding", 0, row.paddingTop)
            assertEquals("$version horizontal compact bottom padding", 0, row.paddingBottom)
        }
    }

    @Test
    fun areaColorResolvesNewHaNamesAndThemeOverrides() {
        // #3387 review: @cssColor is shared with the area card, so light-grey, dark-grey, primary-text and
        // secondary-text (plus disabled in light/dark and theme overrides like red-color) resolve via HaStateColor.cssColor.
        kitchen()
        for (dark in listOf(false, true)) {
            val theme = ThemeResolver.resolve(ThemeCatalog(), dark)
            val cases = listOf(
                "light-grey" to 0xFFBDBDBD.toInt(),
                "dark-grey" to 0xFF606060.toInt(),
                "primary-text" to theme.primaryTextColor,
                "secondary-text" to theme.secondaryTextColor,
                "disabled" to if (dark) 0xFF464646.toInt() else 0xFFBDBDBD.toInt(),
            )
            for ((name, want) in cases) {
                val c = card("""{"type": "area", "area": "kitchen", "color": "$name"}""", dark = dark)
                val icons = shownIcons(c)
                assertEquals("$name header icon (dark=$dark)", want, icons.first().tintColor)
                assertEquals("$name tile icon (dark=$dark)", want, icons.last().tintColor)
                val hdrBg = (header(c).background as android.graphics.drawable.ColorDrawable).color
                assertEquals("$name header tint (dark=$dark)", dev.glassworks.engine.vitro.ui.CardSurface.withAlpha(want, 0.12f), hdrBg)
            }
            val overridden = card("""{"type": "area", "area": "kitchen", "color": "red"}""", dark = dark, vars = mapOf("red-color" to "#123456"))
            assertEquals("theme red-color override (dark=$dark)", 0xFF123456.toInt(), shownIcons(overridden).last().tintColor)
            val fallback = card("""{"type": "area", "area": "kitchen", "color": "not-a-color"}""", dark = dark)
            assertEquals("unknown color falls back to stateIconColor (dark=$dark)", theme.stateIconColor, shownIcons(fallback).last().tintColor)
        }
    }
}
