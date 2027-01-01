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
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowControls
import dev.glassworks.engine.vitro.cards.HaRowSlider
import dev.glassworks.engine.vitro.cards.entityRowFlexShrink
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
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

/**
 * The entities rows HA draws with a control (W5): the number slider and box, the dropdowns, and the Run, Cancel,
 * Activate, Press, Lock and Unlock buttons, each sending the service call HA's `hui-*-entity-row` sends. Their look is
 * the parity cases' (`entities-controls`, `entities-number`, `entities-select`, `entities-buttons`, `entities-lock`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EntityRowControlsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<Triple<String, String, JSONObject?>>()
    private val moreInfo = ArrayList<String>()
    private val ws = ArrayList<JSONObject>()
    private var services = JSONObject()
    private var scriptEntry: JSONObject? = null
    private var wsAnswers = true
    private var now = NOW
    private var version = "2026.12.4"

    @After fun forget() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ -> calls += Triple(d, s, data) },
        callWs = { msg, done ->
            ws += msg
            when {
                !wsAnswers -> done(false, null, JSONObject().put("code", "disconnected"))
                msg.optString("type") != "config/entity_registry/get" ||
                    !msg.optString("entity_id").startsWith("script.") -> done(true, services, null)
                scriptEntry != null -> done(true, scriptEntry, null)
                else -> done(false, null, JSONObject().put("code", "not_found"))
            }
        },
        navigate = {}, openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        now = { now }, haConfig = { JSONObject().put("version", version) },
    )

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
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it !is EditText && shown(it, v) && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun button(v: View, label: String) = all(v).filterIsInstance<TextView>().first { it.text.toString() == label && shown(it, v) }
    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf(*attrs), lastChanged = (NOW - 5 * 60_000) / 1000.0))
    private fun entities(vararg rows: String) =
        EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [${rows.joinToString(",")}]}""")))
    private fun layout(v: View, wDp: Int) {
        val dp = activity.resources.displayMetrics.density
        v.measure(View.MeasureSpec.makeMeasureSpec((wDp * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }
    private fun touch(v: View, action: Int, x: Float) {
        val t = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(t, t, action, x, v.height / 2f, 0)
        v.dispatchTouchEvent(e)
        e.recycle()
    }
    private fun calls() = calls.map { "${it.first}.${it.second}" }

    // ---- numbers ----

    /**
     * `.state` wraps in the box it shrank to, where GeckoView breaks it: at a space, and after a slash before a letter (Chrome
     * doesn't there; the device run's `entities-slider-long-state` at 498 px had "1,250 m³/" over "h"). TalkBack reads it whole.
     */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aLongStateBesideASliderWrapsAndTheRowGrows() {
        // 360 px: 50 of them are left for the state beside the name's share and the slider's 100.
        fun row(state: String, unit: String, width: Int = 360): Pair<View, TextView> {
            put("input_number.flow", state, "min" to 0, "max" to 100000, "step" to 10, "mode" to "slider", "unit_of_measurement" to unit, "friendly_name" to "Flow")
            val c = entities("\"input_number.flow\"")
            layout(c, width)
            return c to all(c).filterIsInstance<TextView>().single { shown(it, c) && it.text.any(Char::isDigit) }
        }
        val dp = activity.resources.displayMetrics.density
        val (short, one) = row("1250", "W")
        assertEquals(1, one.lineCount)
        val (tall, two) = row("1250", "m³/hour")
        assertEquals(listOf("1,250\u00A0m³/", "hour"), two.text.toString().split('\n'))
        assertEquals("1,250\u00A0m³/hour", two.contentDescription.toString())
        // Two lines of 22.4 px in place of the row's 40.
        assertEquals(4.8f * dp, (tall.height - short.height).toFloat(), 1.01f)
        val (_, cut) = row("81250", "m³")
        assertEquals("no place to break it", 1, cut.lineCount)
        assertTrue("cut at the box's end", cut.width > (cut.parent as View).width)
        assertEquals("from its start", 0, cut.left)
        assertEquals("the row's end cuts it", (cut.parent as View).width, (cut.parent as View).clipBounds.right)
        assertNull("nothing to cut", (row("35", "%").second.parent as View).clipBounds)
        // A line that fits stands at the box's end, and a word too wide under it still starts at the box's start.
        val (_, mixed) = row("5", "W Donaudampfschifffahrt")
        assertEquals("5\u00A0W", mixed.text.toString().substringBefore('\n'))
        assertTrue("at its end", mixed.layout.getPrimaryHorizontal(mixed.layout.getLineStart(0)) > 0f)
        assertEquals("at its start", 0f, mixed.layout.getPrimaryHorizontal(mixed.layout.getLineStart(1)), 0f)
        // Between any two characters of a Japanese word, as Unicode has it.
        val (_, japanese) = row("1250", "利用不可能な")
        assertTrue("wrapped: ${japanese.text}", japanese.lineCount > 1)
        // With room for it a state shows whole, where HA would still cut it (#3768); the slider keeps its 100 px.
        val (_, whole) = row("81250", "m³/hour", width = 474)
        assertEquals(1, whole.lineCount)
        assertNull("not cut", (whole.parent as View).clipBounds)
        assertTrue((whole.parent as View).width >= whole.width)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w480dp-h900dp-160dpi")
    fun narrowNumberRowsAt160dpi() = narrowNumberRows()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w480dp-h900dp-213dpi")
    fun narrowNumberRowsAt213dpi() = narrowNumberRows()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w480dp-h900dp-240dpi")
    fun narrowNumberRowsAt240dpi() = narrowNumberRows()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w480dp-h900dp-320dpi")
    fun narrowNumberRowsAt320dpi() = narrowNumberRows()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w480dp-h900dp-420dpi")
    fun narrowNumberRowsAt420dpi() = narrowNumberRows()

    private fun bothNumberDomainsUseIntegerClientWidthForTheStateThreshold() {
        // At 420 dpi, 788 physical pixels round to 300 CSS pixels, 789 to 301.
        val firstShown = kotlin.math.ceil(300.5 * activity.resources.displayMetrics.density).toInt()
        for (release in listOf("2026.12.4", "2027.1.0")) for (id in listOf("number.flow", "input_number.flow")) {
            version = release
            put(id, "35", "min" to 0, "max" to 100, "mode" to "slider")
            fun stateAt(px: Int): Boolean {
                val row = EntityRowConfig(entity = id)
                val control = checkNotNull(EntityRowControls.build(ctx(), row, { "Flow" }, { px }))
                control.update(store[id])
                layout(control.view, 350)
                return "35" in texts(control.view)
            }
            assertFalse("$release $id at 300", stateAt(firstShown - 1))
            assertTrue("$release $id at 301", stateAt(firstShown))
        }
    }

    private fun narrowNumberRows() {
        bothNumberDomainsUseIntegerClientWidthForTheStateThreshold()
        version = "2026.12.4"
        previewIcons(activity)
        put("number.flow", "81250", "min" to 0, "max" to 100000, "step" to 10, "mode" to "slider",
            "unit_of_measurement" to "m³", "friendly_name" to "Flow")
        put("input_number.boiler", "unavailable", "min" to 0, "max" to 100, "step" to 1, "mode" to "slider", "friendly_name" to "Boiler")
        fun clipped(tag: String): List<Boolean> {
            val card = entities("\"number.flow\"", "\"input_number.boiler\"")
            layout(card, 350)
            previewShot(card, tag)
            val labels = all(card).filterIsInstance<TextView>().filter { shown(it, card) &&
                (it.text.contains("m³") || it.text.toString() == "Unavailable") }
            assertEquals(2, labels.size)
            return labels.map { (it.parent as View).width < it.width }
        }
        assertEquals(listOf(true, true), clipped("number-before"))
        version = "2027.1.0"
        assertEquals(listOf(false, false), clipped("number-after"))
    }

    /** #3768: HA's own page cuts "Unavaila" in an entities card 498 px wide; Vitro shows the word while there's room, and lays it out as HA does when there isn't. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aStateBesideASliderShowsWholeWhileTheRowHasRoom() {
        put("input_number.boiler", "unavailable", "min" to 0, "max" to 100, "step" to 1, "mode" to "slider", "friendly_name" to "Boiler")
        val dp = activity.resources.displayMetrics.density
        for ((width, fits) in listOf(672 to true, 498 to true, 420 to true, 350 to false)) {
            val c = entities("\"input_number.boiler\"")
            layout(c, width)
            val text = all(c).filterIsInstance<TextView>().single { shown(it, c) && it.text.toString() == "Unavailable" }
            val box = text.parent as View
            assertEquals("$width: whole", fits, box.clipBounds == null && box.width >= text.width)
            val slider = all(c).filterIsInstance<HaRowSlider>().single { shown(it, c) }
            assertTrue("$width: the slider's 100 px and its 8 each side", slider.width >= (100 * dp).toInt())
        }
    }

    /** Without a value the slider compares with NaN, so its lowest place is news too (#3768). */
    @Test fun aSliderRowWithoutAValueCanBeSetToItsLowest() {
        put("input_number.volume", "unknown", "min" to 10, "max" to 100, "step" to 5, "mode" to "slider")
        val c = entities("\"input_number.volume\"")
        layout(c, 500)
        val slider = all(c).filterIsInstance<HaRowSlider>().single { shown(it, c) }
        touch(slider, MotionEvent.ACTION_DOWN, 0f)
        touch(slider, MotionEvent.ACTION_UP, 0f)
        idle()
        assertEquals(listOf(10L), calls.map { (it.third!!.get("value") as Number).toLong() })
        put("input_number.volume", "10", "min" to 10, "max" to 100, "step" to 5, "mode" to "slider")
        calls.clear()
        touch(slider, MotionEvent.ACTION_DOWN, 0f)
        touch(slider, MotionEvent.ACTION_UP, 0f)
        idle()
        assertTrue("nothing for the value it has", calls.isEmpty())
    }

    @Test fun aSliderRowSendsTheSteppedValueWhenLetGo() {
        put("input_number.volume", "35.0", "min" to 0, "max" to 100, "step" to 5, "mode" to "slider", "friendly_name" to "Volume")
        val c = entities("\"input_number.volume\"")
        layout(c, 500)
        assertEquals(listOf("Volume", "35"), texts(c))
        val slider = all(c).filterIsInstance<HaRowSlider>().single { shown(it, c) }
        val inset = 8 * activity.resources.displayMetrics.density
        // 62 % of the track: 60 in steps of 5.
        val x = inset + (slider.width - 2 * inset) * 0.62f
        touch(slider, MotionEvent.ACTION_DOWN, x)
        touch(slider, MotionEvent.ACTION_MOVE, x)
        assertTrue("nothing is sent mid-drag", calls.isEmpty())
        touch(slider, MotionEvent.ACTION_UP, x)
        idle()
        assertEquals(listOf("input_number.set_value"), calls())
        assertEquals("input_number.volume", calls[0].third!!.getString("entity_id"))
        assertEquals(60L, calls[0].third!!.get("value"))
        assertTrue("the row didn't open more-info", moreInfo.isEmpty())
    }

    @Test fun draggingLeftRaisesTheValueOnAHebrewPage() {
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(language = "he"), notify = false)
            put("input_number.volume", "35", "min" to 0, "max" to 100, "step" to 5, "mode" to "slider")
            val card = entities("\"input_number.volume\"")
            layout(card, 500)
            val slider = all(card).filterIsInstance<HaRowSlider>().single { shown(it, card) }
            val inset = 8 * activity.resources.displayMetrics.density
            val quarter = (slider.width - 2 * inset) / 4
            touch(slider, MotionEvent.ACTION_DOWN, inset + 3 * quarter)
            assertEquals(25.0, slider.value, 0.0)
            touch(slider, MotionEvent.ACTION_MOVE, inset + quarter)
            assertEquals(75.0, slider.value, 0.0)
            assertTrue(calls.isEmpty())
            touch(slider, MotionEvent.ACTION_UP, inset + quarter)
            idle()
            assertEquals(75.0, calls.single().third!!.getDouble("value"), 0.0)
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test fun aNumberSliderKeepsDecimalStepsAndANumberWithoutAValueShowsADash() {
        put("number.offset", "0.5", "min" to -2, "max" to 2, "step" to 0.5, "mode" to "auto", "friendly_name" to "Offset")
        put("number.gone", "unknown", "min" to 0, "max" to 10, "step" to 1, "mode" to "slider", "friendly_name" to "Gone")
        val c = entities("\"number.offset\"", "\"number.gone\"")
        layout(c, 500)
        assertEquals(listOf("Offset", "0.5", "Gone", "—"), texts(c))
        val slider = all(c).filterIsInstance<HaRowSlider>().first()
        val inset = 8 * activity.resources.displayMetrics.density
        touch(slider, MotionEvent.ACTION_DOWN, inset)
        touch(slider, MotionEvent.ACTION_UP, inset + (slider.width - 2 * inset) * 0.13f)
        idle()
        assertEquals(listOf("number.set_value"), calls())
        assertEquals(-1.5, calls[0].third!!.getDouble("value"), 0.0)
    }

    @Test fun aSliderKeepsTheMinimumsDecimals() {
        put("input_number.half", "1.5", "min" to 0.5, "max" to 3.5, "step" to 1, "mode" to "slider", "friendly_name" to "Half")
        val c = entities("\"input_number.half\"")
        layout(c, 500)
        val slider = all(c).filterIsInstance<HaRowSlider>().single { shown(it, c) }
        val inset = 8 * activity.resources.displayMetrics.density
        touch(slider, MotionEvent.ACTION_DOWN, inset)
        touch(slider, MotionEvent.ACTION_UP, inset)
        idle()
        assertEquals(0.5, calls.single().third!!.getDouble("value"), 0.0)
        touch(slider, MotionEvent.ACTION_DOWN, inset + (slider.width - 2 * inset) * 0.68f)
        touch(slider, MotionEvent.ACTION_UP, inset + (slider.width - 2 * inset) * 0.68f)
        idle()
        assertEquals(2.5, calls.last().third!!.getDouble("value"), 0.0)
    }

    @Test fun aSliderRowHidesItsStateOnARowOf300PxOrLess() {
        put("input_number.volume", "35", "min" to 0, "max" to 100, "step" to 1, "mode" to "slider", "friendly_name" to "Volume")
        val c = entities("\"input_number.volume\"")
        // 300 px of row content: the card's 2 × 16 px padding and its border around it.
        layout(c, 334)
        assertEquals(listOf("Volume"), texts(c))
        layout(c, 360)
        assertEquals(listOf("Volume", "35"), texts(c))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aSliderAndABoxTooWideForANarrowRowKeepTheirFlexMinimumsAndRunPastItsEnd() {
        // x-census-entities-named-rows-cardmod at w150 (#1435). In `hui-generic-entity-row`'s flex row the slider's
        // `.flex` never shrinks under its min-content (`ha-slider`'s 100 px `min-width` and 8 px margins: 116 px) and
        // `.box` under its `min-width: 45px`; `.info` gives up its 30 % first. So the slider starts right after the
        // name's padding and runs past the row's end, and the box is 45 px with its field running on past it, both cut
        // with the row. Vitro squeezed the slider into the row, and started the box 10 px early (at its field's width).
        put("input_number.target", "45.0", "min" to 30.0, "max" to 70.0, "step" to 1.0, "mode" to "slider", "unit_of_measurement" to "%", "friendly_name" to "Target")
        put("input_number.boost", "20.0", "min" to 0.0, "max" to 120.0, "step" to 5.0, "mode" to "box", "unit_of_measurement" to "min", "friendly_name" to "Boost")
        val c = entities("""{"entity": "input_number.target", "name": "Target humidity"}""", """{"entity": "input_number.boost", "name": "Boost for"}""")
        // The case's card_mod border (4 px on the left) leaves the rows 113 px: a 147 px card with the theme's 1 px border.
        layout(c, 147)
        val dp = activity.resources.displayMetrics.density
        val slider = all(c).filterIsInstance<HaRowSlider>().single { shown(it, c) }
        val sliderSlot = slider.parent.parent as ViewGroup
        val sliderRow = sliderSlot.parent as ViewGroup
        val content = sliderRow.width - sliderRow.paddingLeft - sliderRow.paddingRight
        assertEquals("the row is 113 px inside its padding", 113f * dp, content.toFloat(), 1f)
        assertEquals("the slot keeps its 116 px", 116f * dp, sliderSlot.width.toFloat(), 1f)
        assertEquals("the slider view: 100 px of track and 8 px each side", 116f * dp, slider.width.toFloat(), 1f)
        // The badge (40) and `.info`'s padding (16 + 8): the name has no room left.
        assertEquals(64f * dp, (sliderSlot.left - sliderRow.paddingLeft).toFloat(), 1f)
        assertTrue("past the row's end", sliderSlot.right > sliderRow.width - sliderRow.paddingRight)

        val field = all(c).filterIsInstance<EditText>().single { shown(it, c) }
        val box = field.parent as ViewGroup
        val boxSlot = box.parent as ViewGroup
        val boxRow = boxSlot.parent as ViewGroup
        assertEquals("`.box` shrinks to its min-width", 45f * dp, boxSlot.width.toFloat(), 1f)
        assertEquals("from the slot's start", 0, box.left)
        val unit = all(box).filterIsInstance<TextView>().single { it !is EditText }
        assertEquals("the field: its 16 px sides and the unit", 32f * dp + unit.width, box.width.toFloat(), 1f)
        // The name keeps what's left of the row: 113 - 40 - 24 - 45 = 4 px.
        assertEquals(68f * dp, (boxSlot.left - boxRow.paddingLeft).toFloat(), 1f)

        // A wide row has room for both: the slot is the control, inside the row.
        layout(c, 500)
        assertTrue(sliderSlot.right <= sliderRow.width - sliderRow.paddingRight)
        assertEquals(box.width, boxSlot.width)
        assertTrue(boxSlot.right <= boxRow.width - boxRow.paddingRight)
    }

    @Test fun aBoxSendsTheTypedValueOnDone() {
        put("input_number.away", "16.5", "min" to 10, "max" to 25, "step" to 0.5, "mode" to "box", "unit_of_measurement" to "°C", "friendly_name" to "Away")
        val c = entities("\"input_number.away\"")
        layout(c, 500)
        val input = all(c).filterIsInstance<EditText>().single()
        assertEquals("16.5", input.text.toString())
        assertTrue(texts(c).contains("°C"))
        input.requestFocus()
        input.setText("18")
        input.onEditorAction(EditorInfo.IME_ACTION_DONE)
        idle()
        assertEquals(listOf("input_number.set_value"), calls())
        assertEquals(18L, calls[0].third!!.get("value"))
        // The value it shows again sends nothing.
        calls.clear()
        input.requestFocus()
        input.setText("18")
        input.onEditorAction(EditorInfo.IME_ACTION_DONE)
        assertTrue(calls.isEmpty())
    }

    /** Android takes the focus off a field it removes, hides or turns off, and a browser sends no `change` for one. */
    @Test fun aBoxThatLeavesThePageWhileTypingSendsNothing() {
        fun number(state: String) = put("input_number.away", state, "min" to 0, "max" to 100, "step" to 1, "mode" to "box", "friendly_name" to "Away")
        val goes = mapOf<String, (android.widget.FrameLayout, View) -> Unit>(
            "removed" to { root, card -> root.removeView(card) },
            "hidden" to { root, _ -> root.visibility = View.GONE },
            "unavailable" to { _, _ -> number("unavailable") },
        )
        for ((how, go) in goes) {
            number("50")
            val c = entities("\"input_number.away\"")
            val root = android.widget.FrameLayout(activity).apply { addView(c) }
            activity.setContentView(root)
            idle()
            val input = all(c).filterIsInstance<EditText>().single()
            assertTrue(input.requestFocus())
            input.setText("7")
            go(root, c)
            idle()
            input.clearFocus()
            idle()
            assertTrue("$how: ${calls.map { it.third }}", calls.isEmpty())
        }
        // The user leaving it sends it.
        number("50")
        val c = entities("\"input_number.away\"")
        val other = EditText(activity)
        activity.setContentView(android.widget.FrameLayout(activity).apply { addView(c); addView(other) })
        idle()
        all(c).filterIsInstance<EditText>().single().run { requestFocus(); setText("7") }
        other.requestFocus()
        idle()
        assertEquals(listOf(7L), calls.map { it.third!!.get("value") })
    }

    /** The row is drawn again after the focus went, before the field's own turn to send: what was typed still goes out (#3577). */
    @Test fun aRowDrawnAgainAsItsBoxIsLeftKeepsWhatWasTyped() {
        fun state(value: String) = EntityState("input_number.away", value, mapOf("min" to 0, "max" to 100, "step" to 1, "mode" to "box", "friendly_name" to "Away"))
        put("input_number.away", "50", "min" to 0, "max" to 100, "step" to 1, "mode" to "box", "friendly_name" to "Away")
        val c = entities("\"input_number.away\"")
        activity.setContentView(c)
        idle()
        val input = all(c).filterIsInstance<EditText>().single()
        assertTrue(input.requestFocus())
        input.setText("7")
        store.putLocal(state("51")) // its redraw is waiting as the user leaves
        input.clearFocus()
        idle()
        assertEquals(listOf(7L), calls.map { it.third!!.get("value") })
        // Turned off in between, it isn't the user's any more.
        calls.clear()
        assertTrue(input.requestFocus())
        input.setText("8")
        store.putLocal(state("unavailable"))
        input.clearFocus()
        idle()
        assertTrue("${calls.map { it.third }}", calls.isEmpty())
    }

    @Test fun anUntouchedBoxSendsNothingWhenLeftAfterHaChangedTheValue() {
        put("input_number.away", "20", "min" to 10, "max" to 25, "step" to 1, "mode" to "box", "friendly_name" to "Away")
        val c = entities("\"input_number.away\"")
        activity.setContentView(c)
        idle()
        val input = all(c).filterIsInstance<EditText>().single()
        input.requestFocus()
        put("input_number.away", "25", "min" to 10, "max" to 25, "step" to 1, "mode" to "box", "friendly_name" to "Away")
        idle()
        assertEquals("the focused field keeps what it showed", "20", input.text.toString())
        input.clearFocus()
        idle()
        assertTrue("an untouched field writes nothing back", calls.isEmpty())
        assertEquals("25", input.text.toString())
        // A real edit still sends once.
        input.requestFocus()
        input.setText("12")
        input.clearFocus()
        idle()
        assertEquals(listOf("input_number.set_value"), calls())
        assertEquals(12L, calls[0].third!!.get("value"))
    }

    @Test fun numberModesAndBoxWidthsFollowHa() {
        fun n(domain: String, vararg a: Pair<String, Any?>) = EntityState("$domain.x", "1", mapOf(*a))
        assertTrue(EntityRowControls.showsSlider(n("input_number", "mode" to "slider")))
        assertFalse(EntityRowControls.showsSlider(n("input_number", "mode" to "box")))
        assertTrue(EntityRowControls.showsSlider(n("number", "mode" to "auto", "min" to 1, "max" to 5, "step" to 1)))
        assertFalse("more than 256 steps", EntityRowControls.showsSlider(n("number", "mode" to "auto", "min" to 0, "max" to 1000, "step" to 1)))
        assertFalse(EntityRowControls.showsSlider(n("number", "mode" to "box")))
        // A number input's columns: digits of min/max (a sign counts), a point and the decimals.
        assertEquals(4, EntityRowControls.inputChars(n("number", "min" to 10, "max" to 25, "step" to 0.5)))
        assertEquals(3, EntityRowControls.inputChars(n("number", "min" to 0, "max" to 120, "step" to 5)))
        assertEquals(4, EntityRowControls.inputChars(n("number", "min" to 0, "max" to 1000, "step" to 1)))
        assertEquals(6, EntityRowControls.inputChars(n("number", "min" to -10, "max" to 10, "step" to 0.25)))
        assertEquals(20, EntityRowControls.inputChars(n("number", "max" to 10)))
        assertEquals("16.5", EntityRowControls.jsNumberText(16.5))
        assertEquals("15", EntityRowControls.jsNumberText(15.0))
        assertEquals("-1.25", EntityRowControls.jsNumberText(-1.25))
        assertEquals("NaN", EntityRowControls.jsNumberText(Double.NaN))
    }

    @Test fun numberBoxIsAsWideAsGeckoViewMakesIt() {
        // The device run's GeckoView fields (entities-number, Roboto 14 px, 1 px a CSS px here): 16 + input + unit + 16,
        // with no spin-button gap. Roboto's column is its xAvgCharWidth, 1159 of 2048 units (the "0" is 1150).
        val column = 1159f / 2048f * 14f
        fun field(chars: Int, unit: Float) = 16f + EntityRowControls.geckoInputWidthPx(chars, column, 1f) + unit + 16f
        val degC = 14.342f; val min = 23.393f // Roboto's advances of "°C" and "min" at 14 px
        assertEquals(90.67f, field(4, degC), 1f) // 16.5 °C, 10–25 step 0.5
        assertEquals(91.33f, field(3, min), 1f) // 15 min, 0–120 step 5
        assertEquals(76.0f, field(4, 0f), 1f) // 250, 0–1000, no unit
        assertEquals(106.67f, field(6, degC), 1f) // -1.25 °C, -10–10 step 0.25
    }

    // ---- dropdowns ----

    /** ha-combo-box-item centers a 16.1 px label line over a 22.4 px value line in the 56 px field, at 1.5x (#4005). */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "hdpi")
    fun aDropdownsLabelAndValueSitOnTheirLines() {
        put("input_select.mode", "Evening", "options" to listOf("Day", "Evening"), "friendly_name" to "House mode")
        val c = entities("\"input_select.mode\"")
        activity.setContentView(c)
        layout(c, 324)
        /** The top of the text's own box in the field: its ascent over the baseline. */
        fun top(text: String) = (button(c, text)).let { t ->
            t.top + t.baseline - CssLineBoxSpan.geckoAscentDescent(-t.paint.fontMetrics.ascent, t.paint.fontMetrics.descent, t.textSize)[0]
        }
        assertEquals("the label, 13.1 px down on a 24.2 px line", 16, top("House mode"))
        assertEquals("the value, on the 33.6 px line under it", 41, top("Evening"))
    }

    @Test fun aDropdownSelectsAnotherOptionOnTheEntitysDomain() {
        put("input_select.mode", "Evening", "options" to listOf("Day", "Evening", "Night"), "friendly_name" to "House mode")
        put("select.dryer", "Cotton", "options" to listOf("Cotton", "Wool"), "friendly_name" to "Dryer")
        val c = entities("\"input_select.mode\"", "{\"entity\": \"select.dryer\", \"name\": \"Program\"}")
        activity.setContentView(c)
        layout(c, 500)
        // The name is the field's label, over the value: HA's `hide-name`.
        assertEquals(listOf("House mode", "Evening", "Program", "Cotton"), texts(c))
        // The row's name moved into the field: TalkBack still reads the row (which opens More Info) by it.
        assertEquals("House mode", (button(c, "House mode").parent.parent as View).contentDescription)
        (button(c, "House mode").parent as View).performClick()
        val menu = activity.shownDropdown()
        assertEquals(listOf("Day", "Evening", "Night"), menu.dropdownRows().map { it.contentDescription.toString() })
        menu.dropdownRows()[2].performClick()
        assertEquals(listOf("input_select.select_option"), calls())
        assertEquals("Night", calls[0].third!!.getString("option"))
        // The current option sends nothing.
        (button(c, "House mode").parent as View).performClick()
        activity.shownDropdown().dropdownRows()[1].performClick()
        assertEquals(1, calls.size)
        (button(c, "Program").parent as View).performClick()
        val second = activity.shownDropdown()
        second.dropdownRows()[1].performClick()
        assertEquals("select.select_option", calls().last())
        assertEquals("Wool", calls.last().third!!.getString("option"))
        assertTrue(moreInfo.isEmpty())
    }

    @Test fun anUnavailableDropdownShowsTheRawStateAndDoesntOpen() {
        put("input_select.guest", "unavailable", "friendly_name" to "Guest scene")
        val c = entities("\"input_select.guest\"")
        layout(c, 500)
        assertEquals(listOf("Guest scene", "unavailable"), texts(c))
        val field = button(c, "Guest scene").parent as View
        assertFalse(field.isEnabled)
        assertEquals(0.5f, field.alpha, 0f)
    }

    // ---- buttons ----

    @Test fun aScriptRunsOrOpensMoreInfoWhenItHasFields() {
        put("script.goodnight", "off", "mode" to "single", "current" to 0, "friendly_name" to "Goodnight")
        put("script.greet", "off", "mode" to "single", "current" to 0, "friendly_name" to "Greet")
        services = JSONObject("""{"script": {"goodnight": {"fields": {}}, "greet": {"fields": {"who": {"required": true}}}}}""")
        val c = entities("\"script.goodnight\"", "{\"entity\": \"script.greet\", \"action_name\": \"Say hi\"}")
        layout(c, 500)
        assertEquals(listOf("Goodnight", "Run", "Greet", "Say hi"), texts(c))
        button(c, "Run").performClick()
        idle()
        assertEquals("get_services", ws.single().getString("type"))
        assertEquals(listOf("script.turn_on"), calls())
        assertEquals("script.goodnight", calls[0].third!!.getString("entity_id"))
        button(c, "Say hi").performClick()
        idle()
        assertEquals("a script with fields opens More Info, as HA does", listOf("script.greet"), moreInfo)
        assertEquals(1, calls.size)
    }

    @Test fun aScriptReloadedWithFieldsIsNeverRunOnAnOlderNoFieldsAnswer() {
        put("script.greet", "off", "mode" to "single", "current" to 0, "friendly_name" to "Greet")
        services = JSONObject("""{"script": {"greet": {"fields": {}}}}""")
        val c = entities("\"script.greet\"")
        layout(c, 500)
        button(c, "Run").performClick()
        idle()
        assertEquals(listOf("script.turn_on"), calls())
        // HA reloads the script with a field, within the cache's minute: "no fields" is asked again, never reused.
        services = JSONObject("""{"script": {"greet": {"fields": {"who": {"required": true}}}}}""")
        button(c, "Run").performClick()
        idle()
        assertEquals(2, ws.count { it.getString("type") == "get_services" })
        assertEquals("no second turn_on: the form opens", 1, calls.size)
        assertEquals(listOf("script.greet"), moreInfo)
    }

    @Test fun aScriptWhoseFieldsAreUnknownNeverRunsFromItsRow() {
        put("script.greet", "off", "mode" to "single", "current" to 0, "friendly_name" to "Greet")
        wsAnswers = false
        val c = entities("\"script.greet\"")
        layout(c, 500)
        button(c, "Run").performClick()
        idle()
        assertTrue("no turn_on without knowing its fields", calls.isEmpty())
        assertEquals(listOf("script.greet"), moreInfo)
    }

    /** A dashboard on a VitroView with this test's context, and HA's More Info dialog handed off to [inFrontend]. */
    private fun dashboardView(inFrontend: ((String) -> Unit)?): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(ctx().session)
        if (inFrontend != null) vv.onMoreInfoInFrontend = { _, id, _, _ -> inFrontend(id) }
        val card = JSONObject("""{"type": "entities", "entities": ["script.greet", "script.goodnight"]}""")
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", org.json.JSONArray().put(JSONObject().put("title", "Home").put("cards", org.json.JSONArray().put(card))))), null)
        activity.setContentView(vv)
        idle()
        return vv
    }

    @Test fun aScriptLookupAnsweredAfterANewerMoreInfoDoesNothing() {
        put("script.greet", "off", "mode" to "single", "current" to 0, "friendly_name" to "Greet")
        put("script.goodnight", "off", "mode" to "single", "current" to 0, "friendly_name" to "Goodnight")
        services = JSONObject("""{"script": {"goodnight": {}, "greet": {"fields": {"who": {"required": true}}}}}""")
        val handedOff = ArrayList<String>()
        val vv = dashboardView { handedOff += it }
        // The greet lookup is still on its way when the user opens goodnight's More Info instead.
        vv.openMoreInfo("script.greet")
        vv.openMoreInfo("script.goodnight")
        idle()
        assertTrue("greet's late answer doesn't replace the newer choice", handedOff.isEmpty())
        assertNotNull("goodnight's sheet", vv.openSheet)
    }

    @Test fun aScriptLookupAnsweredAfterTheSheetClosedOpensNothing() {
        // VitroEngine's close() closes More Info: a lookup still out then answers into nothing, so no sheet is
        // built on a disposed page.
        put("script.goodnight", "off", "mode" to "single", "current" to 0, "friendly_name" to "Goodnight")
        services = JSONObject("""{"script": {"goodnight": {}}}""")
        val handedOff = ArrayList<String>()
        val vv = dashboardView { handedOff += it }
        vv.openMoreInfo("script.goodnight")
        vv.closeMoreInfo()
        idle()
        assertNull("no sheet after the close", vv.openSheet)
        assertTrue(handedOff.isEmpty())
    }

    @Test fun moreInfoForAScriptWithFieldsIsHasOwnDialog() {
        put("script.greet", "off", "mode" to "single", "current" to 0, "friendly_name" to "Greet")
        put("script.goodnight", "off", "mode" to "single", "current" to 0, "friendly_name" to "Goodnight")
        services = JSONObject("""{"script": {"goodnight": {}, "greet": {"fields": {"who": {"required": true}}}}}""")
        val handedOff = ArrayList<String>()
        val vv = dashboardView { handedOff += it }
        vv.openMoreInfo("script.greet")
        idle()
        assertEquals("HA's dialog has the fields' form", listOf("script.greet"), handedOff)
        assertNull("Vitro's sheet doesn't open", vv.openSheet)
        vv.openMoreInfo("script.goodnight")
        idle()
        assertEquals(1, handedOff.size)
        assertTrue("a script without fields gets Vitro's sheet", vv.openSheet != null)
    }

    @Test fun theSheetsRunNeverStartsAScriptWithFields() {
        put("script.greet", "off", "mode" to "single", "current" to 0, "friendly_name" to "Greet")
        put("script.goodnight", "off", "mode" to "single", "current" to 0, "friendly_name" to "Goodnight")
        services = JSONObject("""{"script": {"goodnight": {}, "greet": {"fields": {"who": {"required": true}}}}}""")
        // No page to hand HA's dialog to: Vitro's sheet opens, and its Run must not start the script without its fields.
        val vv = dashboardView(inFrontend = null)
        vv.openMoreInfo("script.greet")
        idle()
        fun run() = all(vv.openSheet!!).first { it.contentDescription == "Run" && it.isClickable }.performClick()
        run()
        idle()
        assertTrue("script.turn_on without the fields: ${calls()}", calls.isEmpty())
        vv.openMoreInfo("script.goodnight")
        idle()
        run()
        idle()
        // more-info-script.ts calls the script's action directly, unlike the entities row.
        assertEquals(listOf("script.goodnight"), calls())
        assertNull(calls.single().third)
        services = JSONObject("""{"script":{"goodnight":{"fields":{"who":{"required":true}}}}}""")
        run()
        idle()
        assertEquals("a reload added a field", listOf("script.goodnight"), calls())
    }

    @Test @Config(qualifiers = "hdpi")
    fun theScriptSheetTracksTheQueueAndCancelsEveryRun() {
        val id = "script.goodnight"
        services = JSONObject("""{"script":{"goodnight":{"fields":{}}}}""")
        fun update(mode: String, current: Int, unavailable: Boolean = false) {
            put(id, if (unavailable) "unavailable" else if (current > 0) "on" else "off",
                "mode" to mode, "current" to current, "max" to 2, "friendly_name" to "Goodnight")
            idle()
        }
        update("single", 0)
        val vv = dashboardView { error("plain script went to HA") }
        vv.openMoreInfo(id)
        idle()
        val sheet = requireNotNull(vv.openSheet)
        fun action(label: String) = all(sheet).first { it.contentDescription == label && it.isClickable && shown(it, sheet) }
        assertTrue("Idle" in texts(sheet))
        assertTrue("Never still toggles absolute time", button(sheet, "Never").isClickable)
        assertFalse(action("Cancel").isEnabled)
        update("single", 1)
        assertTrue("Running…" in texts(sheet))
        assertTrue(action("Cancel").isEnabled)
        // more-info-script.ts:215: the first branch allows Run without required fields.
        assertTrue(action("Run").isEnabled)
        update("restart", 1)
        assertTrue(action("Run").isEnabled)
        update("queued", 2)
        assertTrue(action("Run").isEnabled)
        assertTrue("1 queued" in texts(sheet))
        for (label in listOf("Run", "Cancel all")) {
            val node = action(label).createAccessibilityNodeInfo()
            assertEquals("android.widget.Button", node.className)
            assertEquals(label, node.contentDescription)
        }
        // GeckoView rounds the 21 CSS px queue row at 1.5x so the controls start at device pixel 339.
        assertEquals(32, button(sheet, "1 queued").layoutParams.height)
        action("Cancel all").performClick()
        assertEquals(listOf("script.turn_off"), calls())
        assertEquals(id, calls.single().third!!.getString("entity_id"))
        update("parallel", 2)
        assertTrue(action("Run").isEnabled)
        assertFalse("1 queued" in texts(sheet))
        assertTrue("2 running…" in texts(sheet))
        assertTrue(action("Cancel all").isEnabled)
        update("single", 0, unavailable = true)
        assertFalse(action("Run").isEnabled)
        action("Run").performClick()
        action("Cancel").performClick()
        idle()
        assertEquals(listOf("script.turn_off"), calls())
    }

    @Test fun aScriptWithMarkdownOrUnknownServiceMetadataOpensTheFrontendDialog() {
        put("script.goodnight", "off", "current" to 0)
        val handed = mutableListOf<String>()
        val vv = dashboardView { handed += it }
        services = JSONObject("""{"script":{"goodnight":{"description":"**Check** the windows."}}}""")
        vv.openMoreInfo("script.goodnight")
        idle()
        assertNull(vv.openSheet)
        services = JSONObject("""{"script":{}}""")
        vv.openMoreInfo("script.goodnight")
        idle()
        wsAnswers = false
        vv.openMoreInfo("script.goodnight")
        idle()
        assertEquals(List(3) { "script.goodnight" }, handed)
        assertTrue(calls.isEmpty())
    }

    @Test fun aRenamedScriptUsesTheRegistryActionEvenIfAnotherScriptHasItsNewName() {
        val id = "script.goodnight"
        put(id, "off", "current" to 0)
        scriptEntry = JSONObject().put("entity_id", id).put("unique_id", "bedtime")
        services = JSONObject("""{"script":{"goodnight":{},"bedtime":{}}}""")
        val handed = mutableListOf<String>()
        val vv = dashboardView { handed += it }
        vv.openMoreInfo(id)
        idle()
        all(vv.openSheet!!).first { it.contentDescription == "Run" && it.isClickable }.performClick()
        idle()
        assertEquals(listOf("script.bedtime"), calls())
        services = JSONObject("""{"script":{"goodnight":{},"bedtime":{"fields":{"who":{}}}}}""")
        vv.openMoreInfo(id)
        idle()
        assertEquals(listOf(id), handed)
    }

    @Test fun cancellingInvalidatesEarlierLookupsButAllowsTheNextRun() {
        val id = "script.goodnight"
        services = JSONObject("""{"script":{"goodnight":{}}}""")
        put(id, "on", "mode" to "queued", "current" to 2)
        val vv = dashboardView { error("unexpected handoff") }
        vv.openMoreInfo(id)
        idle()
        fun tap(label: String) = all(vv.openSheet!!).first { it.contentDescription == label && it.isClickable }.performClick()
        // Both registry replies are posted to main. Cancel all before either lookup completes.
        tap("Run")
        tap("Run")
        assertTrue(calls.isEmpty())
        tap("Cancel all")
        idle()
        assertEquals(listOf("script.turn_off"), calls())
        tap("Run")
        idle()
        assertEquals(listOf("script.turn_off", "script.goodnight"), calls())
    }

    @Test fun detachingOrReplacingTheBodyInvalidatesPendingScriptRuns() {
        val id = "script.goodnight"
        services = JSONObject("""{"script":{"goodnight":{}}}""")
        put(id, "on", "current" to 1)
        put("switch.lamp", "off")
        val vv = dashboardView { error("unexpected handoff") }
        for (replace in listOf(true, false)) {
            vv.openMoreInfo(id)
            idle()
            val sheet = requireNotNull(vv.openSheet)
            all(sheet).first { it.contentDescription == "Run" && it.isClickable }.performClick()
            if (replace) sheet.show("switch.lamp") else activity.setContentView(View(activity))
            idle()
            assertTrue("replace=$replace", calls.isEmpty())
            vv.closeMoreInfo()
        }
    }

    @Test fun aPendingScriptRunCannotOutliveItsSheetOrAnAvailableState() {
        val id = "script.goodnight"
        services = JSONObject("""{"script":{"goodnight":{}}}""")
        put(id, "off", "current" to 0)
        val vv = dashboardView { error("unexpected handoff") }
        vv.openMoreInfo(id)
        idle()
        fun run() = all(vv.openSheet!!).first { it.contentDescription == "Run" && it.isClickable }.performClick()
        run()
        vv.closeMoreInfo()
        idle()
        assertTrue("closed during get_services", calls.isEmpty())
        vv.openMoreInfo(id)
        idle()
        run()
        put(id, "unavailable", "current" to 0)
        idle()
        assertTrue("unavailable during get_services", calls.isEmpty())
    }

    @Test fun aRunningScriptCancelsAndAQueuedOneCanRunAgain() {
        put("script.water", "on", "mode" to "single", "current" to 1, "friendly_name" to "Water")
        put("script.chime", "on", "mode" to "queued", "current" to 2, "max" to 10, "friendly_name" to "Chime")
        val c = entities("\"script.water\"", "\"script.chime\"")
        layout(c, 500)
        assertEquals(listOf("Water", "Cancel", "Chime", "Cancel 2", "Run"), texts(c))
        button(c, "Cancel").performClick()
        button(c, "Cancel 2").performClick()
        button(c, "Run").performClick()
        idle()
        assertEquals(listOf("script.turn_off", "script.turn_off", "script.turn_on"), calls())
        assertEquals(listOf("script.water", "script.chime", "script.chime"), calls.map { it.third!!.getString("entity_id") })
    }

    @Test fun sceneButtonAndInputButtonRowsPressTheirService() {
        put("scene.movie", "unknown", "friendly_name" to "Movie")
        put("button.restart", "unknown", "friendly_name" to "Restart")
        put("input_button.bell", "unknown", "friendly_name" to "Bell")
        put("button.gone", "unavailable", "friendly_name" to "Gone")
        val c = entities("{\"entity\": \"scene.movie\", \"action_name\": \"Start\"}", "\"button.restart\"", "\"input_button.bell\"", "\"button.gone\"")
        layout(c, 500)
        assertEquals(listOf("Movie", "Start", "Restart", "Press", "Bell", "Press", "Gone", "Press"), texts(c))
        button(c, "Start").performClick()
        val presses = all(c).filterIsInstance<TextView>().filter { it.text == "Press" }
        presses.forEach { it.performClick() }
        assertEquals(listOf("scene.turn_on", "button.press", "input_button.press"), calls())
        assertFalse("an unavailable entity's button is disabled", presses.last().isEnabled)
        // Web Awesome's `:host([disabled]) { opacity: 0.5 }`, which HA's `.button.disabled { opacity: 1 }` doesn't undo.
        assertEquals("…and drawn at half opacity", 0.5f, presses.last().alpha, 0f)
        assertEquals("an enabled one is opaque", 1f, presses.first().alpha, 0f)
        assertTrue("a button never opens the row's more-info", moreInfo.isEmpty())
    }

    @Test fun aLockRowUnlocksWhileLockedAndAsksForACode() {
        put("lock.front", "locked", "friendly_name" to "Front")
        put("lock.shed", "jammed", "friendly_name" to "Shed")
        put("lock.safe", "locked", "code_format" to "^\\d{4}$", "friendly_name" to "Safe")
        val c = entities("\"lock.front\"", "\"lock.shed\"", "\"lock.safe\"")
        layout(c, 500)
        assertEquals(listOf("Front", "Unlock", "Shed", "Lock", "Safe", "Unlock"), texts(c))
        all(c).filterIsInstance<TextView>().filter { it.text == "Unlock" }.first().performClick()
        button(c, "Lock").performClick()
        assertEquals(listOf("lock.unlock", "lock.lock"), calls())
        all(c).filterIsInstance<TextView>().filter { it.text == "Unlock" }.last().performClick()
        idle()
        // HA's code dialog for a lock: its text version (a lock's code_format is a pattern), titled and confirmed "Unlock".
        val dialog = HaCodeDialog.lastView!!
        assertFalse(dialog.numeric)
        assertTrue("the prompt reads HA's code label", "Code" in all(dialog).filterIsInstance<TextView>().map { it.text.toString() })
        assertEquals("Unlock", dialog.submitButton!!.contentDescription)
        dialog.codeInput.setText("1234")
        dialog.submitButton!!.performClick()
        idle()
        assertEquals("lock.unlock", calls().last())
        assertEquals("1234", calls.last().third!!.getString("code"))
        assertEquals("lock.safe", calls.last().third!!.getString("entity_id"))
        assertEquals("the registry entry was read first", "config/entity_registry/get", ws.last().getString("type"))
        // A default code in the lock's registry options: no prompt, and no code sent (HA's lock uses its own).
        services = JSONObject("""{"options": {"lock": {"default_code": "9999"}}}""")
        HaCodeDialog.lastView = null
        all(c).filterIsInstance<TextView>().filter { it.text == "Unlock" }.last().performClick()
        idle()
        assertNull("no prompt", HaCodeDialog.lastView)
        assertEquals("lock.unlock", calls().last())
        assertFalse(calls.last().third!!.has("code"))
    }

    @Test fun aRowWithAControlStillOpensMoreInfoFromItsName() {
        put("script.goodnight", "off", "mode" to "single", "friendly_name" to "Goodnight")
        val c = entities("\"script.goodnight\"")
        layout(c, 500)
        (button(c, "Goodnight").parent as View).performClick()
        assertEquals(listOf("script.goodnight"), moreInfo)
        assertTrue(calls.isEmpty())
    }

    // ---- secondary_info ----

    @Test fun secondaryInfoFollowsHasStateDisplay() {
        val now = NOW
        val auto = EntityState("automation.porch", "on", mapOf("last_triggered" to "2026-11-12T13:03:00+00:00"))
        assertEquals("3 hours ago", EntityRowControls.secondaryText(auto, "last-triggered", now))
        val never = EntityState("script.goodnight", "off", mapOf("last_triggered" to null))
        assertEquals("never triggered: the state", "Off", EntityRowControls.secondaryText(never, "last-triggered", now))
        assertEquals("switch.kettle", EntityRowControls.secondaryText(EntityState("switch.kettle", "off", emptyMap()), "entity-id", now))
        assertEquals("65%", EntityRowControls.secondaryText(EntityState("light.desk", "on", mapOf("brightness" to 166)), "brightness", now))
        assertEquals("Off", EntityRowControls.secondaryText(EntityState("light.desk", "off", mapOf("brightness" to null)), "brightness", now))
        assertEquals("40%", EntityRowControls.secondaryText(EntityState("cover.blind", "open", mapOf("current_position" to 40)), "position", now))
        assertEquals("10%", EntityRowControls.secondaryText(EntityState("cover.blind", "open", mapOf("current_tilt_position" to 10)), "tilt-position", now))
        assertEquals("no position: the state", "21\u00A0°C",
            EntityRowControls.secondaryText(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")), "position", now))
        assertNull(EntityRowControls.secondaryText(auto, "none", now))
        assertNull(EntityRowControls.secondaryText(auto, null, now))
    }

    @Test fun secondaryInfoAreaIsTheAreasName() {
        // HA's migrateSecondaryInfoConfig: `area` is state-display's `area_name`, formatEntityName's area part (the
        // entity's own area, else its device's); with none, the state.
        HaDisplay.applyAreas(org.json.JSONArray("""[{"area_id": "porch", "name": "Porch"}]"""))
        HaDisplay.applyDevices(org.json.JSONArray("""[{"id": "d-lamp", "name": "Lantern", "area_id": "porch"}]"""))
        HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray("""[{"ei": "light.porch", "di": "d-lamp"}, {"ei": "switch.kettle"}]""")))
        assertEquals("Porch", EntityRowControls.secondaryText(EntityState("light.porch", "on", emptyMap()), "area", NOW))
        assertEquals("no area: the state", "Off", EntityRowControls.secondaryText(EntityState("switch.kettle", "off", emptyMap()), "area", NOW))
        // An attribute called `area` isn't what it reads.
        assertEquals("Off", EntityRowControls.secondaryText(EntityState("switch.kettle", "off", mapOf("area" to "Attic")), "area", NOW))
        assertTrue("area" in EntityRowControls.SECONDARY_INFO)
    }

    @Test fun aNumberBoxShrinksLikeHaFlexItemDownToItsUnit() {
        // The device run's `entities-number` at 150 px (1.5 px per CSS px): the row is 118 px of content. The "°C" box
        // (16 + a 4-column field + 14.4 + 16) shrinks to its least, the unit and the 32 px of sides: 46.4 px. The "min"
        // one stops at 32 + 23.4 = 55.4 px, wider than the 45 px `min-width`.
        val d = 1.5f
        val row = (118 * d).toInt()
        assertEquals(Math.round(46.4f * d), EntityRowControls.numberBoxWidthPx(d, row, (90 * d).toInt(), Math.round(14.4f * d)))
        assertEquals(Math.round(55.4f * d), EntityRowControls.numberBoxWidthPx(d, row, (100 * d).toInt(), Math.round(23.4f * d)))
        // No unit: 45 px.
        assertEquals(Math.round(45f * d), EntityRowControls.numberBoxWidthPx(d, row, (90 * d).toInt(), 0))
        // A wide row has room: the box is as wide as its field and unit make it.
        assertEquals((90 * d).toInt(), EntityRowControls.numberBoxWidthPx(d, (672 * d).toInt(), (90 * d).toInt(), Math.round(14.4f * d)))
    }

    @Test fun buttonsShrinkLikeHaFlexItemsDownToTheirWidestWord() {
        // The device run's `entities-buttons` at 150 px (1.5 px per CSS px, 118 px of row content): "Cancel 2" is a
        // 79.3 px button (label 54 + 25.33 of sides), its end margin -6.83. It would shrink to 42 px, so it stops at its
        // widest word, "Cancel" (43.3 + 25.33 = 68.6 px), and wraps there.
        val d = 1.5f
        val cancel = entityRowFlexShrink(d, 118f * d, listOf(79.3f * d), listOf(68.6f * d), -6.83f * d)
        assertEquals(68.6f * d, cancel.single(), 0.01f)
        // A one-word button can't wrap: it keeps its width however tight the row is.
        val run = entityRowFlexShrink(d, 118f * d, listOf(50.3f * d), listOf(50.3f * d), -6.83f * d)
        assertEquals(50.3f * d, run.single(), 0.01f)
        // Room for it: no shrink.
        val wide = entityRowFlexShrink(d, 500f * d, listOf(79.3f * d), listOf(68.6f * d), -6.83f * d)
        assertEquals(79.3f * d, wide.single(), 0.01f)
        // Two buttons that share the overflow by their widths while both stay over their least.
        val both = entityRowFlexShrink(d, 300f * d, listOf(120f * d, 80f * d), listOf(10f * d, 10f * d), 0f)
        val over = 40f * d + 24f * d + 0.3f * 300f * d + 200f * d - 300f * d
        val share = over / (0.3f * 300f * d + 200f * d)
        assertEquals(120f * d * (1 - share), both[0], 0.01f)
        assertEquals(80f * d * (1 - share), both[1], 0.01f)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aRunningScriptsLabelCanUnwrapAndWrapAgainAtTheSameWidth() {
        fun count(n: Int) {
            store.putLocal(EntityState("script.chime", "on", mapOf("mode" to "queued", "current" to n, "max" to 10, "friendly_name" to "Chime")))
            idle()
        }
        count(2)
        val c = entities("\"script.chime\"")
        activity.setContentView(c)
        layout(c, 150)
        val cancel = button(c, "Cancel 2")
        val height = cancel.height
        assertEquals(2, cancel.lineCount)
        count(0)
        layout(c, 150)
        assertEquals("Cancel", cancel.text.toString())
        assertEquals(1, cancel.lineCount)
        assertEquals(1, cancel.maxLines)
        count(3)
        layout(c, 150)
        assertEquals("Cancel 3", cancel.text.toString())
        assertEquals(2, cancel.lineCount)
        assertEquals(height, cancel.height)
    }

    /**
     * The device run's `entities-buttons` at 150 px: "Cancel 2" wraps at its widest word. A second measure of the same
     * row leaves every button as the first left it: no property set again, no layout asked for. A row that widens
     * puts the button back on one line.
     */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aWrappedButtonStaysWrappedThroughAnotherMeasureWithoutAskingForLayout() {
        put("script.chime", "on", "mode" to "queued", "current" to 2, "max" to 10, "friendly_name" to "Chime")
        val c = entities("\"script.chime\"")
        layout(c, 150)
        val cancel = button(c, "Cancel 2")
        val run = button(c, "Run")
        assertEquals("Cancel 2 wraps at its widest word", 2, cancel.lineCount)
        val strip = cancel.parent as View
        val props = { b: TextView -> listOf(b.maxLines, b.ellipsize, b.lineSpacingExtra, b.paddingBottom, b.layoutParams.width, b.layoutParams.height, b.lineCount) }
        val before = listOf(props(cancel), props(run))
        val row = strip.parent as View
        assertFalse(row.isLayoutRequested)
        strip.forceLayout()
        strip.measure(View.MeasureSpec.makeMeasureSpec(strip.width, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertEquals("the same row, the same buttons", before, listOf(props(cancel), props(run)))
        assertFalse("no button asks the row for a layout pass", row.isLayoutRequested)
        strip.layout(strip.left, strip.top, strip.right, strip.bottom)
        assertFalse("the wrapped button is laid out", cancel.isLayoutRequested)
        assertFalse("and the one-line one", run.isLayoutRequested)
        assertEquals(2, cancel.lineCount)
        // Room for it: one line again, cut as a one-line button is.
        layout(c, 500)
        assertEquals(1, cancel.lineCount)
        assertEquals(1, cancel.maxLines)
        assertEquals(android.text.TextUtils.TruncateAt.END, cancel.ellipsize)
        assertEquals(0, cancel.paddingBottom)
    }

    @Test fun aNumberBoxWithNoRowWidthYetKeepsItsNaturalWidth() {
        assertEquals(135, EntityRowControls.numberBoxWidthPx(1.5f, 0, 135, 21))
        assertEquals(135, EntityRowControls.numberBoxWidthPx(1.5f, -1, 135, 21))
    }

    @Test fun aRowShowsItsSecondaryLine() {
        store.putLocal(EntityState("switch.kettle", "off", mapOf("friendly_name" to "Kettle"), lastChanged = (NOW - 300_000) / 1000.0))
        val c = entities("{\"entity\": \"switch.kettle\", \"secondary_info\": \"entity-id\"}")
        layout(c, 500)
        assertEquals(listOf("Kettle", "switch.kettle"), texts(c))
    }

    @Test fun aRelativeSecondaryLineKeepsCountingWhileShown() {
        store.putLocal(EntityState("automation.porch", "on", mapOf("friendly_name" to "Porch", "last_triggered" to "2026-11-12T16:07:00+00:00")))
        val c = entities("{\"entity\": \"automation.porch\", \"secondary_info\": \"last-triggered\"}")
        activity.setContentView(c)
        layout(c, 500)
        assertTrue(texts(c).toString(), texts(c).contains("1 minute ago"))
        // No state change: only the clock moves, as on an idle automation.
        now = NOW + 2 * 3_600_000L
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertTrue(texts(c).toString(), texts(c).contains("2 hours ago"))
    }

    private companion object {
        /** 2026-11-12 16:08 UTC, the parity harness's instant. */
        const val NOW = 1_794_499_680_000L
    }
}
