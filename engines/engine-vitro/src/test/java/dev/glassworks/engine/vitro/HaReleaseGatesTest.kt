/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.HaStateDisplay
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.LineEntity
import dev.glassworks.engine.vitro.cards.LineState
import dev.glassworks.engine.vitro.cards.LineUnit
import dev.glassworks.engine.vitro.cards.MediaControlCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.stateHistoryLineSpec
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.holds
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import org.robolectric.shadows.ShadowLooper

/**
 * Every HA 2026.12 gate at its own call site: the same card or chart built for HA 2026.11 and for 2026.12 (the version
 * the context's `get_config` reports) draws each release's look. A gate turned backwards anywhere fails here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HaReleaseGatesTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @After
    fun forgetDisplay() = HaDisplay.reset()

    private fun ctx(version: String, store: EntityStore, themeJson: JSONObject? = null) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(themeJson?.let { ThemeCatalog.parse(it, version) } ?: ThemeCatalog(haVersion = version), true),
        resources = emptyList(), haConfig = { JSONObject().put("version", version) },
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    @Test
    fun januaryNotRequiresEveryChildToBeFalse() {
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", emptyMap())) }
        val january = ctx("2027.1.0b1", store)
        val yes = VisibilityCondition.parse(JSONObject("""{"condition":"state","entity":"light.a","state":"on"}"""))
        val no = VisibilityCondition.parse(JSONObject("""{"condition":"state","entity":"light.a","state":"off"}"""))
        val pending = VisibilityCondition.Unknown("pending")
        fun not(vararg children: VisibilityCondition) = VisibilityCondition.Not(children.toList())
        // Rows and columns are true, false, pending. Null stays pending even after another negation.
        val table = listOf(
            listOf(false, false, false),
            listOf(false, true, null),
            listOf(false, null, null),
        )
        val inputs = listOf(yes, no, pending)
        for (by in listOf(VisibilityCondition.By.CORE, VisibilityCondition.By.PAGE)) {
            fun shows(condition: VisibilityCondition) = january.holds(listOf(condition), by)
            for ((i, a) in inputs.withIndex()) for ((j, b) in inputs.withIndex()) {
                val expected = table[i][j]
                assertEquals("$by [$i,$j]", expected == true, shows(not(a, b)))
                assertEquals("$by nested [$i,$j]", expected == false, shows(not(not(a, b))))
            }
            assertEquals(true, shows(not()))
            // split.ts groups both state conditions into one Core request beside a local screen check.
            assertEquals(false, shows(not(yes, no, VisibilityCondition.Screen("(min-width: 99999px)"))))
        }
        for (version in listOf("2026.10.4", "2026.11.3", "2026.12.2")) {
            val older = ctx(version, store)
            assertEquals(true, older.holds(listOf(not(yes, no))))
            assertEquals(false, older.holds(listOf(not())))
            assertEquals(false, older.holds(listOf(not(yes, no)), VisibilityCondition.By.BUBBLE))
        }
    }

    @Test
    fun januaryNumericConditionsDistinguishBlankReadingsFromZero() {
        val store = EntityStore()
        val before = ctx("2026.12.3", store)
        val after = ctx("2027.1.0", store)
        for (value in listOf(null, "", "  ", "\t", "0", 0)) {
            store.putLocal(EntityState("sensor.a", value.toString(), mapOf("reading" to value)))
            for (attribute in listOf(null, "reading")) {
                if (attribute == null && value == null) continue
                val conditions = listOf(VisibilityCondition.NumericState("sensor.a", -1.0, 1.0, attribute = attribute, pages = true))
                assertEquals(true, before.holds(conditions))
                assertEquals("$attribute [$value]", value == 0 || value == "0", after.holds(conditions))
                assertEquals(true, after.holds(conditions, VisibilityCondition.By.BUBBLE))
            }
        }
    }

    /** `condition-evaluator-controller.ts`: an error hid the card before 2026.12, even beside a condition that holds. */
    @Test
    fun aConditionCoreAnswersWithAnErrorLeavesTheOthersToDecideFrom202612() {
        val or = VisibilityCondition.parseList(JSONArray("""[{"condition": "or", "conditions": [
            {"condition": "view_columns", "min": 1}, {"condition": "state", "entity": "light.gone", "state": "on"}]}]"""))
        assertEquals(listOf(false, false, true), listOf("2026.10.4", "2026.11.3", "2026.12.2").map { ctx(it, EntityStore()).holds(or) })
    }

    /** `sanitize.ts`: 2026.11 leaves out what isn't a condition; before, the page broke on it, and the card never showed. */
    @Test
    fun anEmptyEntryAmongTheConditionsIsLeftOutFrom202611() {
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", emptyMap())) }
        for (entry in listOf("[null, {on}]", """[{"condition": "not", "conditions": [null, {"entity": "light.a", "state": "off"}]}]""")) {
            val conditions = VisibilityCondition.parseList(JSONArray(entry.replace("{on}", """{"entity": "light.a", "state": "on"}""")))
            assertEquals(entry, listOf(false, true, true), listOf("2026.10.4", "2026.11.3", "2026.12.2").map { ctx(it, store).holds(conditions) })
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun shown(root: View, v: View): Boolean {
        var c: View? = v
        while (c != null && c !== root) { if (c.visibility != View.VISIBLE) return false; c = c.parent as? View }
        return true
    }

    @Test
    fun theMediaCardShowsStopForAPausedPlayerThatCantPlayOnlyFrom202612() {
        // Paused, Stop and nothing to play or pause with (STOP 4096).
        fun buttons(version: String): List<String> {
            val store = EntityStore()
            store.putLocal(EntityState("media_player.lounge", "paused", mapOf("supported_features" to 4096, "friendly_name" to "Lounge")))
            val card = MediaControlCardView(ctx(version, store), LovelaceParser.parseCard(JSONObject("""{"type": "media-control", "entity": "media_player.lounge"}""")))
            ShadowLooper.idleMainLooper()
            return all(card).filter { shown(card, it) && it.isClickable && it.contentDescription != null }.map { it.contentDescription.toString() }
        }
        assertFalse(buttons("2026.11.3").toString(), "Stop" in buttons("2026.11.3"))
        assertTrue(buttons("2026.12.0").toString(), "Stop" in buttons("2026.12.0"))
    }

    @Test
    fun aFanTilesSpeedButtonsBecomeTheSliderWhenTheyDontFitOnlyFrom202612() {
        // Five speeds (a 25 % step, off included) need 120 px; the tile is narrower.
        fun drawn(version: String): Pair<Boolean, Boolean> {
            val store = EntityStore()
            store.putLocal(EntityState("fan.ceiling", "on", mapOf("percentage" to 50, "percentage_step" to 25.0, "supported_features" to 1, "friendly_name" to "Ceiling")))
            val card = TileCardView(ctx(version, store), LovelaceParser.parseCard(JSONObject(
                """{"type": "tile", "entity": "fan.ceiling", "features": [{"type": "fan-speed"}]}""")))
            val w = (110 * activity.resources.displayMetrics.density).toInt()
            card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            card.layout(0, 0, w, card.measuredHeight)
            ShadowLooper.idleMainLooper()
            val buttons = all(card).filterIsInstance<HaControlSelect>().any { shown(card, it) }
            val slider = all(card).filterIsInstance<HaHorizontalSliderView>().any { shown(card, it) }
            return buttons to slider
        }
        assertEquals("2026.11: the buttons", true to false, drawn("2026.11.3"))
        assertEquals("2026.12: the slider", false to true, drawn("2026.12.0"))
    }

    @Test
    fun aGaugesOneLevelStartsAtMinOnlyFrom202612() {
        fun levels(version: String): List<Double> {
            val store = EntityStore()
            store.putLocal(EntityState("sensor.temp", "3", mapOf("friendly_name" to "Temp")))
            val card = GaugeCardView(ctx(version, store), LovelaceParser.parseCard(JSONObject(
                """{"type": "gauge", "entity": "sensor.temp", "needle": true, "min": -10, "max": 10}""")))
            return card.levels().map { it.level }
        }
        // 2026.11: the one level at 0, so ha-gauge adds an info level at min before it.
        assertEquals(listOf(-10.0, 0.0), levels("2026.11.3"))
        assertEquals(listOf(-10.0), levels("2026.12.0"))
    }

    @Test
    fun aGroupsAttributeValueTakesAMembersWordsAndIconOnlyFrom202612() {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
            .put(JSONObject().put("ei", "light.living").put("pl", "group"))
            .put(JSONObject().put("ei", "light.bulb").put("pl", "hue").put("tk", "bulb"))))
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
            .put("component.hue.entity.light.bulb.state_attributes.effect.state.colorloop", "Color loop")), false, listOf("hue"))
        HaDisplay.applyIcons(JSONObject().put("resources", JSONObject().put("hue", JSONObject().put("light", JSONObject().put("bulb",
            JSONObject().put("state_attributes", JSONObject().put("effect", JSONObject().put("state", JSONObject().put("colorloop", "mdi:looks")))))))),
            false, listOf("hue"))
        val group = EntityState("light.living", "on", mapOf("entity_id" to listOf("light.bulb"), "effect" to "colorloop"))
        fun label(version: String) = HaStateDisplay.of(group, listOf("effect"), 0L, JSONObject().put("version", version)).text
        assertEquals("colorloop", label("2026.11.3"))
        assertEquals("Color loop", label("2026.12.0"))
        assertEquals(null, HaDisplay.attributeIcon(group, "effect", "colorloop", since202612 = false))
        assertEquals("mdi:looks", HaDisplay.attributeIcon(group, "effect", "colorloop", since202612 = true))
    }

    @Test
    fun aTimelineStateTakesTheThemesStateVariableOnlyFrom202612() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.mode", "eco", mapOf("friendly_name" to "Mode")))
        val theme = JSONObject().put("default_theme", "t").put("themes", JSONObject().put("t", JSONObject().put("state-sensor-eco-color", "#123456")))
        val custom = 0xFF123456.toInt()
        assertNotEquals(custom, HaTimelineChart.stateColor(ctx("2026.11.3", store, theme), "sensor.mode", "eco"))
        assertEquals(custom, HaTimelineChart.stateColor(ctx("2026.12.0", store, theme), "sensor.mode", "eco"))
    }

    @Test
    fun aHistoryLineKeepsAFramesHeldValueOnlyFrom202612() {
        // Ten readings in the first 2 s frame (min 1, max 9, last 5), then one at 5 s: three frames for the chart.
        val states = (0..9).map { LineState(if (it == 9) "5" else if (it % 2 == 0) "1" else "9", it.toDouble()) } + LineState("4", 5000.0)
        fun points(version: String): Int {
            val c = ctx(version, EntityStore())
            val unit = LineUnit("W", mutableListOf(LineEntity("sensor.power", "Power", states)))
            val spec = stateHistoryLineSpec(c, unit, 0L, 6000L, 3.0 / c.dp, emptyMap(), emptyMap(), true, null, null, null, false).first
            return spec.lines.sumOf { it.xs.size }
        }
        assertEquals(points("2026.11.3") + 1, points("2026.12.0"))
    }

    private fun mediaSheet(version: String): MoreInfoSheet {
        val store = EntityStore()
        // Playing, with Pause, Stop and Play (1 | 4096 | 16384): 2026.12's dialog moves Stop to its secondary row.
        store.putLocal(EntityState("media_player.lounge", "playing", mapOf(
            "supported_features" to (1 or 4096 or 16384), "friendly_name" to "Lounge", "media_title" to "Evening Set",
            "media_artist" to "The Parity Band", "volume_level" to 0.4)))
        // Attached to a window, as on a panel: the sheet binds the entity's state once it is.
        return MoreInfoSheet(ctx(version, store)) {}.also {
            activity.setContentView(it)
            it.show("media_player.lounge")
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun theMediaSheetDrawsTheSecondaryStopOnlyFrom202612() {
        fun stopShown(version: String): Boolean {
            val sheet = mediaSheet(version)
            return all(sheet).any { shown(sheet, it) && it.contentDescription?.toString() == "Stop" }
        }
        assertFalse(stopShown("2026.11.3"))
        assertTrue(stopShown("2026.12.0"))
    }

    /**
     * The media sheet as drawn for each release, at the S1's size and density in the dark theme, written to
     * build/vitro-mockups/ for the PR (not compared: the Stop's gate is checked above).
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun theMediaSheetMockups() {
        val out = File("build/vitro-mockups").apply { mkdirs() }
        for (version in listOf("2026.11.3", "2026.12.0")) {
            val sheet = mediaSheet(version)
            val w = activity.resources.displayMetrics.widthPixels
            val h = activity.resources.displayMetrics.heightPixels
            sheet.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            sheet.layout(0, 0, w, h)
            ShadowLooper.idleMainLooper()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            sheet.draw(Canvas(bmp))
            File(out, "more-info-media-$version.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
