/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HaColorTempBarView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MushroomCoverCardView
import dev.glassworks.engine.vitro.cards.MushroomFanCardView
import dev.glassworks.engine.vitro.cards.MushroomHumidifierCardView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MushroomNumberCardView
import dev.glassworks.engine.vitro.cards.MushroomSelectCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.cards.rgbList
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
import java.time.Duration
import kotlin.math.abs

/**
 * The dashboard's inline controls that Home Assistant's frontend (or Mushroom) lets keep the value they were set to
 * until the entity's state brings another: a slider dropped on a value, a mode or an option picked. Each shows the
 * value at once, keeps it once HA accepts the call, takes HA's state when it differs, goes back when HA turns the
 * call down, and settles on the last of two overlapping writes ([VitroCardContext.callOptimistic]). Controls HA
 * makes wait (buttons that hold no value, a lock) are not here: they still wait for the state.
 */
/** The width the sliders are laid out at, so a drop at a percent is a whole pixel. */
private const val W = 1000

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class InlineOptimisticControlsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** A service call, and how to answer it (a raw call has nothing to answer). */
    private class Call(val service: String, val data: JSONObject, val done: (Boolean) -> Unit)

    private val store = EntityStore()
    private val calls = ArrayList<Call>()

    @After fun forget() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ -> calls += Call("$d.$s", data ?: JSONObject()) {} },
        callServiceThen = { d, s, data, _, done -> calls += Call("$d.$s", data ?: JSONObject(), done) },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun card(json: String) = JSONObject(json).let { CardConfig(it.getString("type"), it) }
    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>): EntityState =
        EntityState(id, state, mapOf(*attrs)).also { store.putLocal(it) }

    /** HA's state for [id]: the one in the store with [state] and [attrs] over it. */
    private fun ha(id: String, state: String? = null, vararg attrs: Pair<String, Any?>): EntityState =
        store[id]!!.let { it.copy(state = state ?: it.state, attributes = it.attributes + attrs) }

    // ---- Driving and reading the controls ----

    /** A drag let go at [percent] of [v]'s width (a slider or the color temperature bar). */
    private fun drop(v: View, percent: Double) {
        if (v.width != W) v.layout(0, 0, W, 40)
        val x = (percent / 100.0 * W).toFloat()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val t = SystemClock.uptimeMillis()
            val e = MotionEvent.obtain(t, t, action, x, 20f, 0)
            v.dispatchTouchEvent(e)
            e.recycle()
        }
    }

    /** What a slider shows, as TalkBack reads it: a percent of its track, or the bar's Kelvin. */
    private fun shown(v: View): Int {
        val info = AccessibilityNodeInfo.obtain()
        v.onInitializeAccessibilityNodeInfo(info)
        return info.rangeInfo.current.toInt()
    }

    private fun slider(root: View) = all(root).filterIsInstance<HaHorizontalSliderView>().single()

    private fun pickFromMenu(option: String) {
        activity.shownDropdown().dropdownRows().single { it.contentDescription == option }.performClick()
    }

    /**
     * The contract every control here keeps, with three values [a], [b] and [c] (none what it shows at first). [act]
     * sets the control to a value as a person would; [show] reads what it shows; [haState] is HA's state reporting a
     * value. Each write is one [service] call.
     */
    private fun <T> contract(
        what: String, service: String, a: T, b: T, c: T,
        act: (T) -> Unit, show: () -> T, haState: (T) -> EntityState,
        near: (T, T) -> Boolean = { x, y -> x == y },
    ) {
        assertTrue("$what starts elsewhere", listOf(a, b, c).none { near(it, show()) })
        calls.clear()
        fun check(expected: T, step: String) {
            val s = show()
            assertTrue("$what, $step: shows $s, not $expected", near(expected, s))
        }
        fun answer(ok: Boolean) {
            calls.removeAt(0).done(ok)
            idle()
        }
        // At once, before HA answers.
        act(a); idle()
        assertEquals(what, listOf(service), calls.map { it.service })
        check(a, "at once")
        // HA accepts the call; its state isn't in yet.
        answer(true)
        check(a, "accepted, before the state")
        // HA's state brings another value: that one shows.
        store.putLocal(haState(b)); idle()
        check(b, "HA's state")
        // Turned down: back to what HA reported.
        act(a); idle()
        check(a, "at once again")
        answer(false)
        check(b, "refused")
        // Two writes overlap: the older refused, the newer accepted, then HA's state for it. The last one stays.
        act(a); act(c); idle()
        check(c, "two writes")
        answer(false)
        check(c, "the older refused")
        answer(true)
        check(c, "the newer accepted")
        store.putLocal(haState(c)); idle()
        check(c, "HA's state for the newer")
        // The newer one refused after HA accepted the older: back to what HA delivered, never a write HA hasn't
        // confirmed (its state for the older one, if the device took it, follows).
        act(a); act(b); idle()
        check(b, "two writes again")
        answer(true)
        answer(false)
        check(c, "the newer refused")
        // Accepted, but HA never reports the entity (the device didn't take it): back to HA's state after the settle time.
        act(a); idle()
        answer(true)
        settle(VitroCardContext.OPTIMISTIC_SETTLE_MS - 1)
        check(a, "accepted, just before the settle time")
        settle(1)
        check(c, "accepted, never reported")
        assertTrue(calls.isEmpty())
    }

    /** Lets [ms] pass on the main thread's clock. */
    private fun settle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private val percent = { x: Int, y: Int -> abs(x - y) <= 1 }

    /** brightness_pct as HA's light turns it into `brightness` (round half to even), for a slider at [p] %. */
    private fun brightnessAt(p: Int): Int = Math.rint(Math.round(1 + p / 100.0 * 99).toDouble() * 255.0 / 100.0).toInt()

    // ---- Tile features ----

    private fun tile(entity: String, vararg features: String) =
        TileCardView(ctx(), card("""{"type": "tile", "entity": "$entity", "features": [${features.joinToString(",")}]}"""))

    @Test fun tileBrightness() {
        put("light.desk", "on", "supported_color_modes" to listOf("brightness"), "brightness" to 255)
        val s = slider(tile("light.desk", """{"type": "light-brightness"}"""))
        contract("tile brightness", "light.turn_on", 50, 25, 80, { drop(s, it.toDouble()) }, { shown(s) },
            { ha("light.desk", "on", "brightness" to brightnessAt(it)) }, percent)
    }

    @Test fun tileBrightnessTurnsAnOffLightOnAtOnce() {
        put("light.desk", "off", "supported_color_modes" to listOf("brightness"))
        val s = slider(tile("light.desk", """{"type": "light-brightness"}"""))
        drop(s, 50.0); idle()
        assertEquals(51, calls.single().data.getInt("brightness_pct"))
        assertEquals("on", store["light.desk"]!!.state)
        assertEquals(130, store["light.desk"]!!.attributes["brightness"]) // round(51 * 255 / 100)
        calls.single().done(false); idle()
        assertEquals("off", store["light.desk"]!!.state)
    }

    @Test fun tileBrightnessFollowsMissingZeroAndRetainedLevels() {
        fun report(state: String, brightness: Int?) {
            val attributes = JSONObject("""{"supported_color_modes":["brightness"]}""").put("brightness", brightness)
            val lamp = JSONObject().put("s", state).put("a", attributes)
            store.applyCompressedEvent(JSONObject().put("a", JSONObject().put("light.desk", lamp)))
            idle()
        }
        report("on", 204)
        val tile = tile("light.desk", """{"type":"light-brightness"}""")
        activity.setContentView(tile)
        val slider = slider(tile)
        assertEquals(79f / 99, slider.value, 0.0001f)
        report("on", null)
        assertEquals(0f, slider.value, 0f)
        assertFalse(slider.showHandle)
        report("on", 0)
        assertEquals(0f, slider.value, 0f)
        assertTrue(slider.showHandle)
        report("off", 128)
        assertEquals(49f / 99, slider.value, 0.0001f)
        assertFalse(slider.showHandle)
        assertTrue(calls.isEmpty())
        report("on", 204)
        report("off", null)
        ctx().toggleEntity("light.desk")
        idle()
        assertEquals(79f / 99, slider.value, 0.0001f)
        report("on", null)
        assertEquals(0f, slider.value, 0f)
        assertFalse(slider.showHandle)
    }

    @Test fun tileCoverPosition() {
        put("cover.blind", "open", "supported_features" to 15, "current_position" to 100)
        val s = slider(tile("cover.blind", """{"type": "cover-position"}"""))
        // HA's slider is inverted: a position of p sits (100 - p) % from the left.
        contract("tile cover position", "cover.set_cover_position", 50, 25, 80, { drop(s, 100.0 - it) }, { shown(s) },
            { ha("cover.blind", null, "current_position" to it) }, percent)
        // The state of a cover that's already open (opening, closing) is the cover's to say.
        assertEquals("open", store["cover.blind"]!!.state)
    }

    @Test fun tileCoverPositionOnAClosedCoverHoldsTheDrop() {
        // HA's feature shows current_position only while the cover is active, 0 otherwise. A drop on a closed cover
        // proposes it opening, so the dropped position stays instead of snapping back to 0; HA's state wins after.
        put("cover.blind", "closed", "supported_features" to 15, "current_position" to 0)
        val s = slider(tile("cover.blind", """{"type": "cover-position"}"""))
        drop(s, 50.0); idle()
        assertEquals(50, calls.single().data.getInt("position"))
        assertEquals(50, shown(s))
        assertEquals("opening", store["cover.blind"]!!.state)
        calls.removeAt(0).done(true); idle()
        assertEquals(50, shown(s))
        store.putLocal(ha("cover.blind", "open", "current_position" to 30)); idle()
        assertEquals(30, shown(s))
        // The whole contract, starting closed, with HA reporting the cover open at each position.
        store.putLocal(ha("cover.blind", "closed", "current_position" to 0)); idle()
        contract("tile cover position, closed", "cover.set_cover_position", 50, 25, 80, { drop(s, 100.0 - it) }, { shown(s) },
            { ha("cover.blind", "open", "current_position" to it) }, percent)
    }

    @Test fun tileFanSpeedSlider() {
        put("fan.ceiling", "on", "supported_features" to 1, "percentage" to 100, "percentage_step" to 1)
        val s = slider(tile("fan.ceiling", """{"type": "fan-speed"}"""))
        contract("tile fan speed", "fan.set_percentage", 50, 25, 80, { drop(s, it.toDouble()) }, { shown(s) },
            { ha("fan.ceiling", "on", "percentage" to it) }, percent)
    }

    @Test fun tileVolumeSlider() {
        put("media_player.tv", "playing", "volume_level" to 1.0, "is_volume_muted" to false, "supported_features" to 4)
        val s = slider(tile("media_player.tv", """{"type": "media-player-volume-slider"}"""))
        contract("tile volume", "media_player.volume_set", 50, 25, 80, { drop(s, it.toDouble()) }, { shown(s) },
            { ha("media_player.tv", null, "volume_level" to it / 100.0) }, percent)
    }

    @Test fun tileColorTemperature() {
        put("light.desk", "on", "supported_color_modes" to listOf("color_temp"), "color_mode" to "color_temp",
            "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6500, "color_temp_kelvin" to 6500)
        val bar = all(tile("light.desk", """{"type": "light-color-temp"}""")).filterIsInstance<HaColorTempBarView>().single()
        contract("tile color temperature", "light.turn_on", 4250, 3125, 5375, { drop(bar, (it - 2000) / 45.0) }, { shown(bar) },
            { ha("light.desk", "on", "color_temp_kelvin" to it) }, { x, y -> abs(x - y) <= 2 })
    }

    @Test fun tileNumberSlider() {
        put("input_number.level", "100", "min" to 0, "max" to 100, "step" to 1)
        val s = slider(tile("input_number.level", """{"type": "numeric-input", "style": "slider"}"""))
        contract("tile number slider", "input_number.set_value", 50, 25, 80, { drop(s, it.toDouble()) }, { shown(s) },
            { ha("input_number.level", "$it") }, percent)
    }

    @Test fun tileNumberButtons() {
        // ha-control-number-buttons keeps the value a press set; each press steps from what it shows.
        put("number.target", "5", "min" to 0, "max" to 10, "step" to 1)
        val t = tile("number.target", """{"type": "numeric-input", "style": "buttons"}""")
        fun button(name: String) = all(t).single { it.contentDescription?.toString() == dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.$name") }
        val stepper = button("increment").parent as ViewGroup
        fun value() = all(stepper).filterIsInstance<TextView>().single().text.toString()
        fun answer(ok: Boolean) { calls.removeAt(0).done(ok); idle() }
        button("increment").performClick(); idle()
        assertEquals("6", value())
        assertEquals(6, calls.single().data.getInt("value"))
        answer(true)
        assertEquals("6", value())
        store.putLocal(ha("number.target", "7")); idle()
        assertEquals("7", value())
        button("decrement").performClick(); idle()
        assertEquals("6", value())
        answer(false)
        assertEquals("7", value())
        // Two presses before HA answers: the second steps from the first, and stays when the first is turned down.
        button("increment").performClick(); button("increment").performClick(); idle()
        assertEquals("9", value())
        assertEquals(listOf(8, 9), calls.map { it.data.getInt("value") })
        answer(false)
        assertEquals("9", value())
        answer(true)
        assertEquals("9", value())
    }

    @Test fun tileHvacModes() {
        put("climate.hall", "off", "hvac_modes" to listOf("off", "heat", "cool", "auto"))
        val t = tile("climate.hall", """{"type": "climate-hvac-modes"}""")
        // Each option is named by the mode's state name (formatEntityState), the mode itself before HA's are in.
        val label = listOf("heat", "cool", "auto", "off").associateWith { m ->
            HaDisplay.stateLabel(EntityState("climate.hall", m, emptyMap())) ?: m
        }
        fun button(mode: String) = all(t).single { it.contentDescription?.toString() == label[mode] }
        contract("tile HVAC modes", "climate.set_hvac_mode", "heat", "cool", "auto", { button(it).performClick() },
            { label.keys.single { button(it).background != null } }, { ha("climate.hall", it) })
        // The mode it has sends nothing (hui-mode-select-card-feature-base's `value === oldValue`).
        button(store["climate.hall"]!!.state).performClick(); idle()
        assertTrue(calls.isEmpty())
    }

    @Test fun tileSelectOptions() {
        put("select.mode", "Day", "options" to listOf("Day", "Evening", "Night", "Away"))
        val t = tile("select.mode", """{"type": "select-options"}""")
        activity.setContentView(t)
        val box = all(t).single { it.contentDescription?.toString() == "Option" } as ViewGroup
        contract("tile select", "select.select_option", "Evening", "Night", "Away",
            { box.performClick(); pickFromMenu(it) }, { (box.getChildAt(0) as TextView).text.toString() }, { ha("select.mode", it) })
        // The option it has, or one HA no longer offers, sends nothing.
        box.performClick()
        pickFromMenu(store["select.mode"]!!.state); idle()
        assertTrue(calls.isEmpty())
    }

    // ---- Entities rows ----

    @Test fun entitiesRowSelect() {
        // hui-select-entity-row.ts shows the pick at once (`_selectedEntityRow`).
        put("select.mode", "Day", "options" to listOf("Day", "Evening", "Night", "Away"), "friendly_name" to "House mode")
        val c = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["select.mode"]}""")))
        activity.setContentView(c)
        val options = setOf("Day", "Evening", "Night", "Away")
        fun field() = all(c).filterIsInstance<TextView>().single { it.text.toString() in options }
        contract("entities row select", "select.select_option", "Evening", "Night", "Away",
            { (field().parent as View).performClick(); pickFromMenu(it) }, { field().text.toString() }, { ha("select.mode", it) })
    }

    @Test fun selectsWhoseFieldShowsTheStateWait() {
        // hui-input-select-entity-row.ts binds `ha-select` to the state, and Mushroom's select (from HA 2026.3) binds
        // `ha-control-select-menu` to it; neither keeps a pick of its own in HA 2026.12.
        put("input_select.mode", "Day", "options" to listOf("Day", "Evening"), "friendly_name" to "House mode")
        val c = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["input_select.mode"]}""")))
        activity.setContentView(c)
        val field = all(c).filterIsInstance<TextView>().single { it.text.toString() == "Day" }
        (field.parent as View).performClick()
        pickFromMenu("Evening"); idle()
        assertEquals("input_select.select_option", calls.single().service)
        assertEquals("Day", field.text.toString())
        assertEquals("Day", store["input_select.mode"]!!.state)
        calls.clear()

        put("select.dryer", "Cotton", "options" to listOf("Cotton", "Wool"))
        val v = MushroomSelectCardView(ctx(), card("""{"type": "custom:mushroom-select-card", "entity": "select.dryer"}"""))
        v.choose("Wool"); idle()
        assertEquals("select.select_option", calls.single().service)
        assertEquals("Cotton", store["select.dryer"]!!.state)
        // The option it has sends nothing (select-option-control.ts `value !== currentValue`).
        v.choose("Cotton"); idle()
        assertEquals(1, calls.size)
    }

    // ---- Mushroom ----

    @Test fun mushroomLightBrightness() {
        put("light.desk", "on", "supported_color_modes" to listOf("brightness"), "brightness" to 255)
        val s = slider(MushroomLightCardView(ctx(), card("""{"type": "custom:mushroom-light-card", "entity": "light.desk", "show_brightness_control": true}""")))
        contract("Mushroom brightness", "light.turn_on", 50, 25, 80, { drop(s, it.toDouble()) }, { shown(s) },
            { ha("light.desk", "on", "brightness" to brightnessAt(it)) }, percent)
    }

    @Test fun mushroomLightColorTemperature() {
        put("light.desk", "on", "supported_color_modes" to listOf("color_temp"), "min_color_temp_kelvin" to 2000,
            "max_color_temp_kelvin" to 6500, "color_temp_kelvin" to 6500)
        val s = slider(MushroomLightCardView(ctx(), card("""{"type": "custom:mushroom-light-card", "entity": "light.desk", "show_color_temp_control": true}""")))
        fun kelvin(): Int {
            val info = AccessibilityNodeInfo.obtain()
            s.onInitializeAccessibilityNodeInfo(info)
            val fromIndex = 2000 + info.rangeInfo.current.toInt()
            val spoken = info.stateDescription.toString().filter(Char::isDigit).toInt()
            assertEquals("TalkBack Kelvin matches slider step", fromIndex, spoken)
            return spoken
        }
        contract("Mushroom color temperature", "light.turn_on", 4250, 3125, 5375, { drop(s, (it - 2000) / 45.0) }, ::kelvin,
            { ha("light.desk", "on", "color_temp_kelvin" to it) }, { x, y -> abs(x - y) <= 2 })
    }

    @Test fun mushroomLightColor() {
        // light-color-control.ts draws the hue of `rgb_color` and sends `rgb_color`.
        fun rgbAt(p: Int) = rgbList(LightColor.hsvToArgb(p * 3.6f, 1f, 1f))
        put("light.desk", "on", "supported_color_modes" to listOf("hs"), "rgb_color" to rgbAt(97), "hs_color" to listOf(349.2, 100.0))
        val s = slider(MushroomLightCardView(ctx(), card("""{"type": "custom:mushroom-light-card", "entity": "light.desk", "show_color_control": true}""")))
        contract("Mushroom color", "light.turn_on", 50, 25, 80, { drop(s, it.toDouble()) }, { shown(s) },
            { ha("light.desk", "on", "rgb_color" to rgbAt(it), "hs_color" to listOf(it * 3.6, 100.0)) }, percent)
        drop(s, 50.0); idle()
        assertEquals("[0,255,255]", calls.last().data.getJSONArray("rgb_color").toString())
        // The proposal's color is the one sent, in both forms, so the light's tint follows it.
        assertEquals(listOf(0, 255, 255), store["light.desk"]!!.attributes["rgb_color"])
        assertEquals(listOf(180.0, 100.0), store["light.desk"]!!.attributes["hs_color"])
    }

    @Test fun aColorTemperatureProposalTintsLikeTheTemperature() {
        put("light.desk", "on", "supported_color_modes" to listOf("color_temp"), "color_mode" to "color_temp",
            "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6500, "color_temp_kelvin" to 6500,
            "rgb_color" to listOf(1, 2, 3))
        val bar = all(tile("light.desk", """{"type": "light-color-temp"}""")).filterIsInstance<HaColorTempBarView>().single()
        drop(bar, 50.0); idle()
        val k = calls.single().data.getInt("color_temp_kelvin")
        assertEquals(LightColor.kelvinToArgb(k), store["light.desk"]!!.lightTintColor())
    }

    @Test fun mushroomFan() {
        put("fan.ceiling", "on", "supported_features" to 1, "percentage" to 100)
        val s = slider(MushroomFanCardView(ctx(), card("""{"type": "custom:mushroom-fan-card", "entity": "fan.ceiling", "show_percentage_control": true}""")))
        contract("Mushroom fan", "fan.set_percentage", 50, 25, 80, { drop(s, it.toDouble()) }, { shown(s) },
            { ha("fan.ceiling", "on", "percentage" to it) }, percent)
    }

    @Test fun mushroomCoverPositionAndTilt() {
        put("cover.blind", "open", "supported_features" to 255, "current_position" to 100, "current_tilt_position" to 100)
        val pos = slider(MushroomCoverCardView(ctx(), card("""{"type": "custom:mushroom-cover-card", "entity": "cover.blind", "show_position_control": true}""")))
        contract("Mushroom cover position", "cover.set_cover_position", 50, 25, 80, { drop(pos, it.toDouble()) }, { shown(pos) },
            { ha("cover.blind", null, "current_position" to it) }, percent)
        val tilt = slider(MushroomCoverCardView(ctx(), card("""{"type": "custom:mushroom-cover-card", "entity": "cover.blind", "show_tilt_position_control": true}""")))
        contract("Mushroom cover tilt", "cover.set_cover_tilt_position", 40, 15, 70, { drop(tilt, it.toDouble()) }, { shown(tilt) },
            { ha("cover.blind", null, "current_tilt_position" to it) }, percent)
    }

    @Test fun mushroomVolume() {
        put("media_player.tv", "playing", "volume_level" to 1.0, "supported_features" to 4)
        val s = slider(MushroomMediaPlayerCardView(ctx(), card("""{"type": "custom:mushroom-media-player-card", "entity": "media_player.tv", "volume_controls": ["volume_set"]}""")))
        contract("Mushroom volume", "media_player.volume_set", 50, 25, 80, { drop(s, it.toDouble()) }, { shown(s) },
            { ha("media_player.tv", null, "volume_level" to it / 100.0) }, percent)
    }

    @Test fun mushroomHumidity() {
        put("humidifier.bed", "on", "humidity" to 100, "min_humidity" to 0, "max_humidity" to 100)
        val s = slider(MushroomHumidifierCardView(ctx(), card("""{"type": "custom:mushroom-humidifier-card", "entity": "humidifier.bed", "show_target_humidity_control": true}""")))
        contract("Mushroom humidity", "humidifier.set_humidity", 50, 25, 80, { drop(s, it.toDouble()) }, { shown(s) },
            { ha("humidifier.bed", null, "humidity" to it) }, percent)
    }

    @Test fun mushroomNumber() {
        fun dragAndRelease(v: View, fromPct: Double, toPct: Double) {
            if (v.width != W) v.layout(0, 0, W, 40)
            val t0 = SystemClock.uptimeMillis()
            for ((dt, action, pct) in listOf(
                Triple(0L, MotionEvent.ACTION_DOWN, fromPct),
                Triple(50L, MotionEvent.ACTION_MOVE, toPct),
                Triple(100L, MotionEvent.ACTION_UP, toPct),
            )) {
                val e = MotionEvent.obtain(t0, t0 + dt, action, (pct / 100.0 * W).toFloat(), 20f, 0)
                v.dispatchTouchEvent(e)
                e.recycle()
            }
        }
        fun secondary(root: View) = all(root).filterIsInstance<TextView>().last().text.toString()

        // Both `number` and `input_number`: slider bar AND card secondary text hold the released value until HA answers.
        put("number.brightness_limit", "100", "min" to 0, "max" to 100, "step" to 1, "unit_of_measurement" to "%")
        val numCard = MushroomNumberCardView(ctx(), card("""{"type": "custom:mushroom-number-card", "entity": "number.brightness_limit"}"""))
        val numSlider = slider(numCard)
        contract(
            "Mushroom number", "number.set_value", 50, 25, 80,
            { dragAndRelease(numSlider, 10.0, it.toDouble()) },
            {
                val pct = shown(numSlider)
                assertEquals("card secondary matches slider", "$pct%", secondary(numCard))
                pct
            },
            { ha("number.brightness_limit", it.toString()) },
            percent,
        )

        // Becoming unavailable while an optimistic value is pending clears the preview and disables the slider.
        dragAndRelease(numSlider, 80.0, 40.0); idle()
        assertEquals("40%", secondary(numCard))
        store.putLocal(ha("number.brightness_limit", "unavailable")); idle()
        assertFalse("disabled when unavailable", numSlider.isEnabled)
        assertTrue("preview cleared on unavailable: ${secondary(numCard)}", secondary(numCard) != "40%")
        calls.clear()

        // `input_number`: unknown state is available; drag previews & sends, refusal reverts to unknown.
        put("input_number.volume", "unknown", "min" to 0, "max" to 100, "step" to 5)
        val inCard = MushroomNumberCardView(ctx(), card("""{"type": "custom:mushroom-number-card", "entity": "input_number.volume"}"""))
        val inSlider = slider(inCard)
        assertTrue("unknown entity keeps slider enabled", inSlider.isEnabled)
        dragAndRelease(inSlider, 0.0, 60.0); idle()
        assertEquals(listOf("input_number.set_value"), calls.map { it.service })
        assertEquals(60, calls.single().data.getInt("value"))
        assertEquals("60", secondary(inCard))
        assertEquals(60, shown(inSlider))
        calls.removeAt(0).done(false); idle()
        assertEquals("unknown", store["input_number.volume"]!!.state)
        assertTrue("refusal reverts unknown preview", secondary(inCard) != "60")

        // Dropping at the entity's current numeric value still sends set_value without altering its state string.
        put("input_number.volume", "40.0", "min" to 0, "max" to 100, "step" to 1)
        idle()
        val beforeText = secondary(inCard)
        dragAndRelease(inSlider, 10.0, 40.0); idle()
        assertEquals(listOf("input_number.set_value"), calls.map { it.service })
        assertEquals(40, calls.single().data.getInt("value"))
        assertEquals(beforeText, secondary(inCard))
        calls.removeAt(0).done(true); idle()
    }

    // ---- Unavailable: HA's controls are disabled ----

    @Test fun anUnavailableEntitysSlidersSendNothing() {
        fun dropsNothing(what: String, root: View, view: View = slider(root)) {
            drop(view, 50.0); idle()
            assertTrue("$what: ${calls.map { it.service }}", calls.isEmpty())
            assertTrue("$what is disabled", !view.isEnabled)
        }
        put("light.desk", "unavailable", "supported_color_modes" to listOf("brightness", "color_temp"),
            "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6500)
        dropsNothing("tile brightness", tile("light.desk", """{"type": "light-brightness"}"""))
        val temp = tile("light.desk", """{"type": "light-color-temp"}""")
        dropsNothing("tile color temperature", temp, all(temp).filterIsInstance<HaColorTempBarView>().single())
        dropsNothing("Mushroom brightness", MushroomLightCardView(ctx(), card("""{"type": "custom:mushroom-light-card", "entity": "light.desk", "show_brightness_control": true}""")))
        put("cover.blind", "unavailable", "supported_features" to 15)
        dropsNothing("tile cover position", tile("cover.blind", """{"type": "cover-position"}"""))
        put("media_player.tv", "unavailable", "supported_features" to 4)
        dropsNothing("tile volume", tile("media_player.tv", """{"type": "media-player-volume-slider"}"""))
        put("input_number.level", "unavailable", "min" to 0, "max" to 100, "step" to 1)
        dropsNothing("tile number slider", tile("input_number.level", """{"type": "numeric-input", "style": "slider"}"""))
        dropsNothing("Mushroom number slider", MushroomNumberCardView(ctx(), card("""{"type": "custom:mushroom-number-card", "entity": "input_number.level"}""")))
        put("fan.ceiling", "unavailable", "supported_features" to 1, "percentage_step" to 1)
        dropsNothing("tile fan speed", tile("fan.ceiling", """{"type": "fan-speed"}"""))
        dropsNothing("Mushroom fan", MushroomFanCardView(ctx(), card("""{"type": "custom:mushroom-fan-card", "entity": "fan.ceiling", "show_percentage_control": true}""")))
        put("humidifier.bed", "unavailable", "humidity" to 50)
        dropsNothing("Mushroom humidity", MushroomHumidifierCardView(ctx(), card("""{"type": "custom:mushroom-humidifier-card", "entity": "humidifier.bed", "show_target_humidity_control": true}""")))
        // Mushroom's volume slider is disabled while the player is unavailable or off.
        put("media_player.tv", "off", "volume_level" to 0.5, "supported_features" to 4)
        dropsNothing("Mushroom volume", MushroomMediaPlayerCardView(ctx(), card("""{"type": "custom:mushroom-media-player-card", "entity": "media_player.tv", "volume_controls": ["volume_set"]}""")))
    }

    @Test fun anUnavailableEntitysPickersSendNothing() {
        put("climate.hall", "unavailable", "hvac_modes" to listOf("off", "heat"))
        val t = tile("climate.hall", """{"type": "climate-hvac-modes"}""")
        val heat = HaDisplay.stateLabel(EntityState("climate.hall", "heat", emptyMap())) ?: "heat"
        all(t).single { it.contentDescription?.toString() == heat }.performClick(); idle()
        put("number.target", "unavailable", "min" to 0, "max" to 10, "step" to 1)
        val n = tile("number.target", """{"type": "numeric-input", "style": "buttons"}""")
        all(n).single { it.contentDescription?.toString() == dev.glassworks.engine.vitro.data.HaText.ui("ui.components.number-buttons.increment") }.performClick(); idle()
        put("select.mode", "unavailable", "options" to listOf("Day", "Night"))
        val sel = tile("select.mode", """{"type": "select-options"}""")
        all(sel).single { it.contentDescription?.toString() == "Option" }.performClick(); idle()
        assertTrue(calls.map { it.service }.toString(), calls.isEmpty())
    }

    // ---- What keeps waiting ----

    @Test fun buttonsThatHoldNoValueWaitForTheState() {
        put("media_player.tv", "playing", "volume_level" to 0.5, "is_volume_muted" to false, "supported_features" to 12)
        val t = tile("media_player.tv", """{"type": "media-player-volume-slider"}""")
        all(t).single { it.contentDescription?.toString() == "Mute" || it.contentDescription?.toString()?.contains("mute", true) == true }
            .performClick(); idle()
        assertEquals("media_player.volume_mute", calls.single().service)
        assertEquals(false, store["media_player.tv"]!!.attributes["is_volume_muted"])
    }
}
