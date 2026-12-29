/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.HaColorTempBarView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MushroomCoverCardView
import dev.glassworks.engine.vitro.cards.MushroomFanCardView
import dev.glassworks.engine.vitro.cards.MushroomHumidifierCardView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MushroomNumberCardView
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.isSheetSwipeLocked
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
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

/**
 * A finger that scrolls the page from a slider changes nothing (#3644): `mushroom-slider` (Mushroom 5.3.0) and
 * `ha-control-slider` (Home Assistant 2026.10 to 2026.12) are `touch-action: pan-y`, and follow a finger from 10 px on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-mdpi")
class SliderScrollTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private var version = "2026.12.0"

    @After fun forget() = HaDisplay.reset()

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            haConfig = { JSONObject().put("version", version) },
            callService = { d, s, data, _ -> calls += "$d.$s ${JSONObject(data.toString()).apply { remove("entity_id") }}" },
            navigate = {}, openMoreInfo = { calls += "more-info" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun card(json: String) = JSONObject(json).let { CardConfig(it.getString("type"), it) }

    private class Case(val name: String, val mushroom: Boolean, val sends: String, val view: View)

    /** Every slider `HaSlider.kt` and `TileLightColor.kt` draw, and the call a drop halfway across makes. */
    private fun sliders(): List<Case> {
        val states = listOf(
            EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("color_temp", "hs"), "color_mode" to "hs", "brightness" to 255,
                "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6000, "color_temp_kelvin" to 6000, "hs_color" to listOf(30, 100), "rgb_color" to listOf(255, 128, 0))),
            EntityState("fan.attic", "on", mapOf("supported_features" to 1, "percentage" to 100)),
            EntityState("cover.blind", "open", mapOf("supported_features" to 255, "current_position" to 100, "current_tilt_position" to 100)),
            EntityState("humidifier.den", "on", mapOf("min_humidity" to 0, "max_humidity" to 100, "humidity" to 90)),
            EntityState("media_player.den", "playing", mapOf("supported_features" to 4, "volume_level" to 0.9)),
            EntityState("input_number.level", "90", mapOf("min" to 0, "max" to 100, "step" to 1)),
            EntityState("climate.den", "heat", mapOf("supported_features" to 1, "min_temp" to 10, "max_temp" to 30, "temperature" to 28, "target_temp_step" to 0.5)),
        )
        states.forEach { store.putLocal(it) }
        fun mushroom(kind: String, id: String, options: String, build: (CardConfig) -> View) =
            build(card("""{"type": "custom:mushroom-$kind-card", "entity": "$id", $options}"""))
        fun tile(id: String, feature: String) = TileCardView(ctx, card("""{"type": "tile", "entity": "$id", "features": [$feature]}"""))
        fun slider(v: View) = all(v).filterIsInstance<HaHorizontalSliderView>().first { it.visibility == View.VISIBLE }
        val color = tile("light.desk", """{"type": "light-color", "controls": "saturation"}""")
        return listOf(
            Case("Mushroom light", true, """light.turn_on {"brightness_pct":51}""",
                slider(mushroom("light", "light.desk", """"show_brightness_control": true""") { MushroomLightCardView(ctx, it) })),
            Case("Mushroom fan", true, """fan.set_percentage {"percentage":50}""",
                slider(mushroom("fan", "fan.attic", """"show_percentage_control": true""") { MushroomFanCardView(ctx, it) })),
            Case("Mushroom cover position", true, """cover.set_cover_position {"position":50}""",
                slider(mushroom("cover", "cover.blind", """"show_position_control": true""") { MushroomCoverCardView(ctx, it) })),
            Case("Mushroom cover tilt", true, """cover.set_cover_tilt_position {"tilt_position":50}""",
                slider(mushroom("cover", "cover.blind", """"show_tilt_position_control": true""") { MushroomCoverCardView(ctx, it) })),
            Case("Mushroom humidifier", true, """humidifier.set_humidity {"humidity":50}""",
                slider(mushroom("humidifier", "humidifier.den", """"show_target_humidity_control": true""") { MushroomHumidifierCardView(ctx, it) })),
            Case("Mushroom media player", true, """media_player.volume_set {"volume_level":0.5}""",
                slider(mushroom("media-player", "media_player.den", """"volume_controls": ["volume_set"]""") { MushroomMediaPlayerCardView(ctx, it) })),
            Case("Mushroom number", true, """input_number.set_value {"value":50}""",
                slider(mushroom("number", "input_number.level", """"display_mode": "slider"""") { MushroomNumberCardView(ctx, it) })),
            Case("tile brightness", false, """light.turn_on {"brightness_pct":51}""", slider(tile("light.desk", """{"type": "light-brightness"}"""))),
            Case("tile color temperature", false, """light.turn_on {"color_temp_kelvin":4000}""",
                all(tile("light.desk", """{"type": "light-color-temp"}""")).filterIsInstance<HaColorTempBarView>().single()),
            Case("tile saturation", false, """light.turn_on {"hs_color":[30,50]}""",
                (color.findViewWithTag<ViewGroup>("tile-feature:light-color")).getChildAt(0)),
            Case("tile cover position", false, """cover.set_cover_position {"position":50}""", slider(tile("cover.blind", """{"type": "cover-position"}"""))),
            Case("tile volume", false, """media_player.volume_set {"volume_level":0.5}""", slider(tile("media_player.den", """{"type": "media-player-volume-slider"}"""))),
            Case("tile fan speed", false, """fan.set_percentage {"percentage":50}""", slider(tile("fan.attic", """{"type": "fan-speed", "style": "slider"}"""))),
            Case("tile number", false, """input_number.set_value {"value":50}""", slider(tile("input_number.level", """{"type": "numeric-input", "style": "slider"}"""))),
            Case("tile target temperature", false, """climate.set_temperature {"temperature":20}""",
                slider(tile("climate.den", """{"type": "target-temperature", "style": "slider"}"""))),
            Case("tile target humidity", false, """humidifier.set_humidity {"humidity":50}""",
                slider(tile("humidifier.den", """{"type": "target-humidity", "style": "slider"}"""))),
        )
    }

    /** A touch on [v] through these points at these times (ms from the press), the last one lifting unless [end] says. */
    private fun touch(v: View, vararg points: Triple<Float, Float, Long>, end: Int = MotionEvent.ACTION_UP) {
        points.forEachIndexed { i, (x, y, at) ->
            val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; points.size - 1 -> end; else -> MotionEvent.ACTION_MOVE }
            MotionEvent.obtain(1_000, 1_000 + at, action, x, y, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        }
        // The target temperature feature sends a second after the last change.
        idle(1_500)
    }

    private fun shown(v: View): Float = AccessibilityNodeInfo.obtain().also { v.onInitializeAccessibilityNodeInfo(it) }.rangeInfo.current

    /** [v] on its own, 1000 px wide, so halfway is a whole pixel. */
    private fun alone(v: View): View {
        (v.parent as? ViewGroup)?.removeView(v)
        v.layout(0, 0, 1000, 42)
        return v
    }

    @Test fun aFingerThatGoesUpOrDownSendsNothingAndShowsNothing() {
        for (c in sliders()) {
            val v = alone(c.view)
            idle(1_000)
            val before = shown(v)
            calls.clear()
            for (dy in listOf(-60f, 60f)) {
                touch(v, Triple(300f, 20f, 0), Triple(301f, 20f + dy / 4, 20), Triple(303f, 20f + dy, 40), Triple(303f, 20f + dy, 60))
                // One fast move, and one that goes across once it's a scroll.
                touch(v, Triple(300f, 20f, 0), Triple(320f, 20f + dy, 8), Triple(320f, 20f + dy, 10))
                touch(v, Triple(300f, 20f, 0), Triple(300f, 20f + dy, 20), Triple(700f, 20f + dy, 60), Triple(700f, 20f + dy, 80))
                // A wobble to the side first.
                touch(v, Triple(300f, 20f, 0), Triple(306f, 21f, 20), Triple(308f, 20f + dy, 40), Triple(308f, 20f + dy, 60))
            }
            assertEquals(c.name, emptyList<String>(), calls)
            assertEquals(c.name, before, shown(v), 0f)
        }
    }

    @Test fun aSlideAndATapSendTheSameValue() {
        for (c in sliders()) {
            val v = alone(c.view)
            idle(1_000)
            calls.clear()
            touch(v, Triple(300f, 20f, 0), Triple(320f, 22f, 20), Triple(480f, 90f, 60), Triple(500f, 90f, 80))
            assertEquals("${c.name}, a slide", listOf(c.sends), calls)
            calls.clear()
            touch(v, Triple(500f, 20f, 0), Triple(500f, 20f, 80))
            assertEquals("${c.name}, a tap", listOf(c.sends), calls)
        }
    }

    @Test fun nothingMovesBeforeTenPixels() {
        for (c in sliders()) {
            val v = alone(c.view)
            idle(1_000)
            val before = shown(v)
            calls.clear()
            fun send(action: Int, x: Float) = MotionEvent.obtain(1_000, 1_020, action, x, 20f, 0).let { v.dispatchTouchEvent(it); it.recycle() }
            send(MotionEvent.ACTION_DOWN, 300f)
            assertEquals("${c.name}, pressed", before, shown(v), 0f)
            send(MotionEvent.ACTION_MOVE, 310f)
            assertEquals("${c.name}, 10 px", before, shown(v), 0f)
            send(MotionEvent.ACTION_MOVE, 311f)
            assertTrue("${c.name}, 11 px: $before still", shown(v) != before)
            // Taken away (a dialog, the page): back to what it was, nothing sent.
            send(MotionEvent.ACTION_CANCEL, 311f)
            idle(1_000)
            assertEquals("${c.name}, cancelled", before, shown(v), 0f)
            assertEquals(c.name, emptyList<String>(), calls)
        }
    }

    /** Hammer's tap ends at 250 ms and Mushroom listens for nothing longer; ha-control-slider takes its `pressup` too. */
    @Test fun aRestingFingerSendsNothingInMushroomAndAValueInHomeAssistant() {
        for (c in sliders()) {
            val v = alone(c.view)
            idle(1_000)
            calls.clear()
            touch(v, Triple(500f, 20f, 0), Triple(502f, 20f, 300), Triple(500f, 20f, 600))
            assertEquals(c.name, if (c.mushroom) emptyList() else listOf(c.sends), calls)
            // Rested first, then slid: a slide in both.
            calls.clear()
            touch(v, Triple(300f, 20f, 0), Triple(480f, 20f, 700), Triple(500f, 20f, 800))
            assertEquals("${c.name}, slid", listOf(c.sends), calls)
        }
    }

    /** Both listen for one pointer: a second on the slider ends the slide, one beside it doesn't. */
    @Test fun aSecondFingerOnTheSliderEndsIt() {
        fun pair(action: Int, x: Float, x2: Float, y2: Float): MotionEvent {
            val props = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i } }
            val coords = arrayOf(x to 20f, x2 to y2).map { (px, py) -> MotionEvent.PointerCoords().apply { this.x = px; y = py; pressure = 1f; size = 1f } }.toTypedArray()
            return MotionEvent.obtain(1_000, 1_050, action, 2, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        }
        val second = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        for (c in sliders()) {
            val v = alone(c.view)
            for ((y2, sends) in listOf(30f to false, 400f to true)) {
                idle(1_000)
                calls.clear()
                fun one(action: Int, x: Float) = MotionEvent.obtain(1_000, 1_020, action, x, 20f, 0)
                for (e in listOf(one(MotionEvent.ACTION_DOWN, 300f), one(MotionEvent.ACTION_MOVE, 400f), pair(second, 400f, 800f, y2),
                    pair(MotionEvent.ACTION_MOVE, 500f, 800f, y2), pair(MotionEvent.ACTION_POINTER_UP, 500f, 800f, y2))) {
                    v.dispatchTouchEvent(e)
                    e.recycle()
                }
                // The other one lifts last.
                MotionEvent.obtain(1_000, 1_100, MotionEvent.ACTION_CANCEL, 800f, y2, 0).let { v.dispatchTouchEvent(it); it.recycle() }
                idle(1_500)
                assertEquals("${c.name}, second finger at $y2", if (sends) listOf(c.sends) else emptyList(), calls)
            }
        }
    }

    // ---- In what holds them

    private fun tileBrightness(brightness: Int?): HaHorizontalSliderView {
        store.putLocal(EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to brightness)))
        val tile = TileCardView(ctx, card("""{"type":"tile","entity":"light.desk","features":[{"type":"light-brightness"}]}"""))
        // Android populates the view's name in the accessibility node once the tile is attached.
        activity.setContentView(tile)
        idle()
        return all(tile).filterIsInstance<HaHorizontalSliderView>().single()
    }

    @Test fun talkBackGetsBrightnessInPercentAndCanSetAnExactValue() {
        val slider = tileBrightness(64)
        val node = slider.createAccessibilityNodeInfo()
        assertEquals("Brightness", node.contentDescription?.toString())
        assertEquals("25%", node.stateDescription.toString())
        assertEquals(1f, node.rangeInfo.min, 0f)
        assertEquals(100f, node.rangeInfo.max, 0f)
        assertEquals(25f, node.rangeInfo.current, 0f)
        val args = android.os.Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 50f) }
        assertTrue(slider.performAccessibilityAction(android.R.id.accessibilityActionSetProgress, args))
        assertEquals(listOf("""light.turn_on {"brightness_pct":50}"""), calls)
    }

    @Test fun leftFromFiftyOnePercentSetsFiftyPercent() {
        val slider = tileBrightness(130)
        slider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        assertTrue(calls.isEmpty())
        slider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(listOf("""light.turn_on {"brightness_pct":50}"""), calls)
    }

    @Test fun theLowestBrightnessIsOneAndMissingBrightnessIsUnknown() {
        assertEquals("1%", tileBrightness(0).createAccessibilityNodeInfo().stateDescription.toString())
        assertEquals("Unknown", tileBrightness(null).createAccessibilityNodeInfo().stateDescription.toString())
        version = "2026.11.3"
        assertEquals("1%", tileBrightness(null).createAccessibilityNodeInfo().stateDescription.toString())
    }

    @Test @Config(sdk = [28]) fun olderAndroidReadsTheBrightnessAfterTheName() {
        assertEquals("Brightness, 25%", tileBrightness(64).createAccessibilityNodeInfo().contentDescription.toString())
    }

    private fun mushroomLight(): MushroomLightCardView {
        store.putLocal(EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 255)))
        return MushroomLightCardView(ctx, card("""{"type": "custom:mushroom-light-card", "entity": "light.desk", "show_brightness_control": true}"""))
    }

    private fun measured(v: View, w: Int, h: Int) = v.apply {
        idle()
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    /** [root]'s point [fraction] across [v]. */
    private fun at(root: View, v: View, fraction: Float): Pair<Float, Float> {
        var x = v.width * fraction
        var y = v.height / 2f
        var p: View = v
        while (p !== root) { x += p.left + p.translationX; y += p.top + p.translationY; p = p.parent as View; x -= p.scrollX; y -= p.scrollY }
        return x to y
    }

    @Test fun thePageScrollsUnderAFingerThatStartsOnASlider() {
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val scroll = ScrollView(activity)
            val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val light = mushroomLight()
            column.addView(light, LinearLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
            column.addView(View(activity), LinearLayout.LayoutParams(400, 2000))
            scroll.addView(column)
            activity.setContentView(FrameLayout(activity).apply { layoutDirection = direction; addView(scroll, 400, 500) })
            measured(scroll.parent as View, 960, 600)
            val slider = all(light).filterIsInstance<HaHorizontalSliderView>().single()
            calls.clear()
            val (x, y) = at(scroll, slider, 0.4f)
            touch(scroll, Triple(x, y, 0), Triple(x + 2, y - 12, 16), Triple(x + 3, y - 30, 32), Triple(x + 4, y - 60, 48), Triple(x + 4, y - 60, 64))
            assertTrue("$direction: the page scrolled (${scroll.scrollY})", scroll.scrollY > 0)
            assertEquals("$direction", emptyList<String>(), calls)
            // Sloping, but more across than down: the slider's, and the page stays.
            scroll.scrollTo(0, 0)
            touch(scroll, Triple(x, y, 0), Triple(x + 40, y + 15, 16), Triple(x + 60, y + 40, 32), Triple(x + 60, y + 40, 48))
            assertEquals("$direction", 0, scroll.scrollY)
            assertEquals("$direction: $calls", 1, calls.size)
        }
    }

    @Test fun aSlideInASwipeCardKeepsItsPageAndASwipeBesideItTurnsIt() {
        val config = card("""{"type": "custom:swipe-card", "cards": [{"type": "custom:mushroom-light-card"}, {"type": "custom:mushroom-light-card"}]}""")
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val swipe = SwipeCardView(ctx, dev.glassworks.engine.vitro.model.LovelaceParser.parseCard(config.raw)) { mushroomLight() }
            activity.setContentView(FrameLayout(activity).apply { layoutDirection = direction; addView(swipe, 400, 150) })
            measured(swipe.parent as View, 960, 600)
            val slider = all(swipe).filterIsInstance<HaHorizontalSliderView>().first()
            val from = at(swipe, slider, 0f)
            calls.clear()
            // Fast: 90 px in its first move.
            val (x, y) = at(swipe, slider, 0.9f)
            touch(swipe, Triple(x, y, 0), Triple(x - 90, y, 16), Triple(x - 180, y, 32), Triple(x - 180, y, 48))
            measured(swipe.parent as View, 960, 600)
            assertEquals("$direction: the page it was on", from, at(swipe, slider, 0f))
            assertEquals("$direction: $calls", 1, calls.size)
            // Beside the slider, on the card's name.
            calls.clear()
            // To the next page: from the right, or from the left where the page runs the other way.
            fun x(ltr: Float) = if (pageRtl(swipe)) 400f - ltr else ltr
            touch(swipe, Triple(x(300f), 12f, 0), Triple(x(210f), 12f, 16), Triple(x(120f), 12f, 32), Triple(x(120f), 12f, 48))
            idle(1_000)
            measured(swipe.parent as View, 960, 600)
            assertTrue("$direction: another page", at(swipe, slider, 0f) != from)
            assertEquals("$direction", emptyList<String>(), calls)
        }
    }

    /** `isSwipeLocked` (HA's sheet) and `SWIPE_LOCKED_TAGS` (Bubble's pop-up) name ha-control-slider, not mushroom-slider or ha-control-scrubber. */
    @Test fun aSheetStaysPutUnderHomeAssistantsSlidersOnly() {
        for (c in sliders()) {
            val v = c.view
            (v.parent as? ViewGroup)?.removeView(v)
            val root = FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams(200, 42)) }
            measured(root, 200, 200)
            assertEquals(c.name, !c.mushroom, isSheetSwipeLocked(root, 50f, 20f))
        }
        val hue = TileCardView(ctx, card("""{"type": "tile", "entity": "light.desk", "features": [{"type": "light-color"}]}"""))
            .findViewWithTag<ViewGroup>("tile-feature:light-color")
        (hue.parent as ViewGroup).removeView(hue)
        val root = FrameLayout(activity).apply { addView(hue, FrameLayout.LayoutParams(200, 42)) }
        measured(root, 200, 200)
        assertFalse(isSheetSwipeLocked(root, 50f, 20f))
    }

    /** Mushroom's `:host` takes `--slider-threshold` from `--mush-slider-threshold`: the bare name counts on the card itself only. */
    @Test fun aThemeSetsHowFarMushroomWaits() {
        val json = """{"type": "custom:mushroom-light-card", "entity": "light.desk", "show_brightness_control": true%s}"""
        fun waits(vars: Map<String, String>, own: String = ""): Boolean {
            mushroomLight()
            ctx.cardVars = vars
            try {
                val v = alone(all(MushroomLightCardView(ctx, card(json.format(own)))).filterIsInstance<HaHorizontalSliderView>().single())
                calls.clear()
                touch(v, Triple(300f, 20f, 0), Triple(330f, 20f, 20), Triple(330f, 20f, 40))
                val waited = calls.isEmpty()
                calls.clear()
                touch(v, Triple(300f, 20f, 0), Triple(345f, 20f, 20), Triple(500f, 20f, 40))
                assertEquals("past it", listOf("""light.turn_on {"brightness_pct":51}"""), calls)
                return waited
            } finally {
                ctx.cardVars = emptyMap()
            }
        }
        val own = """, "card_mod": {"style": "ha-card { --slider-threshold: %s; }"}"""
        assertFalse("10 px without one", waits(emptyMap()))
        assertTrue("the theme's", waits(mapOf("mush-slider-threshold" to "40")))
        assertFalse("not a number: 10 px", waits(mapOf("mush-slider-threshold" to "far")))
        assertFalse("the bare name from outside", waits(mapOf("slider-threshold" to "40")))
        assertTrue("the bare name on the card", waits(emptyMap(), own.format("40px")))
        assertFalse("the card's over the theme's", waits(mapOf("mush-slider-threshold" to "40"), own.format("10")))
    }

    /** A second hand's finger was down before: the tap's time is its own (Hammer's `deltaTime`), not the gesture's. */
    @Test fun aTapIsTimedFromItsOwnFinger() {
        val v = alone(all(mushroomLight()).filterIsInstance<HaHorizontalSliderView>().single())
        calls.clear()
        for ((action, at) in listOf(MotionEvent.ACTION_DOWN to 2_000L, MotionEvent.ACTION_UP to 2_080L)) {
            MotionEvent.obtain(1_000, at, action, 500f, 20f, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        }
        idle()
        assertEquals(listOf("""light.turn_on {"brightness_pct":51}"""), calls)
    }

    /** `ha-control-scrubber` counts from the value it has as the pan starts, or as the tap ends. */
    @Test fun theHueCountsFromTheColorTheLightHasNow() {
        fun hue(at: Int) = store.putLocal(EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("hs"), "color_mode" to "hs",
            "hs_color" to listOf(at, 100), "rgb_color" to listOf(255, 128, 0)))).also { idle() }
        fun sent(from: Int, to: Int, points: List<Float>): List<String> {
            hue(from)
            val tile = TileCardView(ctx, card("""{"type": "tile", "entity": "light.desk", "features": [{"type": "light-color"}]}"""))
            activity.setContentView(tile)
            idle()
            val v = tile.findViewWithTag<ViewGroup>("tile-feature:light-color").getChildAt(0)
            v.layout(0, 0, 1000, 42)
            calls.clear()
            points.forEachIndexed { i, x ->
                val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; points.size - 1 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                MotionEvent.obtain(1_000, 1_000L + i * 20, action, x, 20f, 0).let { v.dispatchTouchEvent(it); it.recycle() }
                if (i == 0) hue(to)
            }
            idle()
            return calls.toList()
        }
        for (points in listOf(listOf(600f, 600f), listOf(600f, 560f, 500f, 500f))) {
            assertEquals("$points", sent(200, 200, points), sent(20, 200, points))
        }
    }

    /** The hue's `ha-control-scrubber` scrolls the page too. */
    @Test fun theHueYieldsToAScroll() {
        sliders()
        val hue = TileCardView(ctx, card("""{"type": "tile", "entity": "light.desk", "features": [{"type": "light-color"}]}"""))
            .findViewWithTag<ViewGroup>("tile-feature:light-color").getChildAt(0)
        alone(hue)
        calls.clear()
        touch(hue, Triple(300f, 20f, 0), Triple(303f, 60f, 20), Triple(303f, 90f, 40))
        assertEquals(emptyList<String>(), calls)
    }

    // ---- Mushroom's fan (#3647)

    @Test fun mushroomsFanMovesInItsOwnSpeeds() {
        fun fan(step: Any?): View {
            store.putLocal(EntityState("fan.attic", "on", mapOf("supported_features" to 1, "percentage" to 100) + (step?.let { mapOf("percentage_step" to it) } ?: emptyMap())))
            return alone(all(MushroomFanCardView(ctx, card("""{"type": "custom:mushroom-fan-card", "entity": "fan.attic", "show_percentage_control": true}""")))
                .filterIsInstance<HaHorizontalSliderView>().single())
        }
        fun drop(step: Any?, percent: Int): Double {
            val v = fan(step)
            calls.clear()
            touch(v, Triple(percent * 10f, 20f, 0), Triple(percent * 10f, 20f, 20))
            assertTrue("$calls", calls.single().startsWith("fan.set_percentage "))
            return JSONObject(calls.single().substringAfter(' ')).getDouble("percentage")
        }
        val third = 100.0 / 3
        assertEquals(third, drop(third, 40), 1e-9)
        assertEquals(third * 2, drop(third, 60), 1e-9)
        assertEquals(100.0, drop(third, 90), 0.0)
        assertEquals(0.0, drop(third, 10), 0.0)
        assertEquals(50.0, drop(25, 60), 0.0)
        assertEquals("no step: 1", 61.0, drop(null, 61), 0.0)
        assertEquals("a 0 step: 1", 61.0, drop(0, 61), 0.0)
        // Home Assistant takes 0 to 100; Mushroom would send 120 here.
        assertEquals(100.0, drop(40, 100), 0.0)
        // `getPercentage` rounds what it shows.
        store.putLocal(EntityState("fan.attic", "on", mapOf("percentage" to 66.6666, "percentage_step" to third)))
        val card = MushroomFanCardView(ctx, card("""{"type": "custom:mushroom-fan-card", "entity": "fan.attic", "show_percentage_control": true}"""))
        idle(1_000)
        assertEquals(0.67f, all(card).filterIsInstance<HaHorizontalSliderView>().single().value, 1e-6f)
    }

    /** One speed at a time, both ways, with TalkBack and with the arrow keys: Mushroom's (#3647) and the tile's (#3684). */
    @Test fun aFanWithFewSpeedsMovesBySpeedsWithoutAFinger() {
        val third = 100.0 / 3
        fun fan(percentage: Int, step: Double) = store.putLocal(EntityState("fan.attic", if (percentage == 0) "off" else "on",
            mapOf("supported_features" to 1, "percentage" to percentage, "percentage_step" to step))).also { idle(1_000) }
        val builds = listOf<Pair<String, () -> View>>(
            "Mushroom" to { MushroomFanCardView(ctx, card("""{"type": "custom:mushroom-fan-card", "entity": "fan.attic", "show_percentage_control": true}""")) },
            "tile" to { TileCardView(ctx, card("""{"type": "tile", "entity": "fan.attic", "features": [{"type": "fan-speed", "style": "slider"}]}""")) },
        )
        fun moves(what: String, build: () -> View, from: Int, step: Double, forward: Boolean): Double {
            val sent = listOf(true, false).map { talkBack ->
                fan(from, step)
                val v = alone(all(build()).filterIsInstance<HaHorizontalSliderView>().first { it.visibility == View.VISIBLE })
                idle(1_000)
                calls.clear()
                if (talkBack) {
                    v.performAccessibilityAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
                } else {
                    val key = if (forward) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                    for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) v.dispatchKeyEvent(KeyEvent(a, key))
                }
                idle()
                assertTrue("$what from $from: $calls", calls.single().startsWith("fan.set_percentage "))
                JSONObject(calls.single().substringAfter(' ')).getDouble("percentage")
            }
            assertEquals("$what from $from: TalkBack and keys agree", sent[0], sent[1], 0.0)
            return sent[0]
        }
        for ((what, build) in builds) {
            // Mushroom's slider is there for any fan; the tile draws one for three speeds up when asked (`style: slider`).
            assertEquals(what, third, moves(what, build, 0, third, true), 1e-6)
            assertEquals(what, third * 2, moves(what, build, 33, third, true), 1e-6)
            assertEquals(what, 100.0, moves(what, build, 67, third, true), 1e-6)
            assertEquals(what, third * 2, moves(what, build, 100, third, false), 1e-6)
            assertEquals(what, third, moves(what, build, 67, third, false), 1e-6)
            assertEquals(what, 0.0, moves(what, build, 33, third, false), 0.0)
            assertEquals(what, 60.0, moves(what, build, 50, 10.0, true), 0.0)
            // `round-value`: read as a whole number.
            fan(33, third)
            val v = all(build()).filterIsInstance<HaHorizontalSliderView>().first { it.visibility == View.VISIBLE }
            val info = AccessibilityNodeInfo.obtain().also { v.onInitializeAccessibilityNodeInfo(it) }
            assertEquals(what, "33%", info.stateDescription?.toString())
        }
    }
}
