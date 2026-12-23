/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BrightnessDialView
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The state rules and service calls of HA's state-control cards (light, thermostat, humidifier, gauge), as HA's
 * frontend 20261028.5 has them (`hui-*-card`, `ha-state-control-*`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StateControlCardsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private data class Call(val service: String, val data: JSONObject?)

    private val calls = ArrayList<Call>()
    private val moreInfo = ArrayList<String>()
    private val theme by lazy { ThemeResolver.resolve(ThemeCatalog(), true) }

    private fun context(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { d, sv, data, _ -> calls += Call("$d.$sv", data) }, navigate = {},
        openMoreInfo = { moreInfo += it }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haUser = { JSONObject().put("is_admin", true) },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The texts shown: each one and every view above it up to [root] visible. */
    private fun visibleTexts(root: View) = all(root).filterIsInstance<TextView>().filter { tv ->
        tv.text.isNotEmpty() && generateSequence<View>(tv) { if (it === root) null else it.parent as? View }.all { it.visibility == View.VISIBLE }
    }.map { it.text.toString() }

    private fun light(state: String, attrs: Map<String, Any?>, card: String = """{"type": "light", "entity": "light.desk"}"""): Pair<LightCardView, BrightnessDialView> {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", state, attrs + ("friendly_name" to "Desk")))
        val view = LightCardView(context(store), LovelaceParser.parseCard(JSONObject(card)))
        return view to all(view).filterIsInstance<BrightnessDialView>().single()
    }

    private fun BrightnessDialView.color(): Int? = BrightnessDialView::class.java.getDeclaredField("tint").apply { isAccessible = true }.get(this) as Int?

    private val dimmable = mapOf("supported_color_modes" to listOf("color_temp", "hs"))

    @Test
    fun theLightSliderSendsBrightnessPctAndNeverTurnsTheLightOff() {
        val (_, dial) = light("on", dimmable + ("brightness" to 128))
        dial.onBrightness!!.invoke(65)
        // HA's _setBrightness: light.turn_on with brightness_pct, the slider's own 1–100 value.
        assertEquals("light.turn_on", calls.last().service)
        assertEquals(65, calls.last().data!!.getInt("brightness_pct"))
        assertFalse(calls.last().data!!.has("brightness"))
        // The slider's min is 1: its start dims the light to 1 %, it doesn't turn it off.
        dial.onBrightness!!.invoke(0)
        assertEquals("light.turn_on", calls.last().service)
        assertEquals(1, calls.last().data!!.getInt("brightness_pct"))
    }

    @Test
    fun theLightSliderIsAsWideAsTheCardLeavesItBetweenAHundredAndTwoHundredPx() {
        // hui-light-card's #slider: `width: 100%` of #controls (16 px padding), `min-width: 100px`, `max-width: 200px`,
        // and the slider in it is square. In HA's narrowest column (150 px) the card is 82 px shorter than at 324.
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "on", dimmable + mapOf("brightness" to 128, "friendly_name" to "Desk")))
        val ctx = context(store)
        val card = LightCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "light", "entity": "light.desk"}""")))
        val dial = all(card).filterIsInstance<BrightnessDialView>().single()
        fun at(css: Float): Pair<Int, Int> {
            card.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(css), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            assertEquals("the slider is square", dial.measuredWidth, dial.measuredHeight)
            return dial.measuredWidth to card.measuredHeight
        }
        val (wide, wideHeight) = at(324f)
        assertEquals(ctx.px(200f), wide)
        assertEquals(ctx.px(200f), at(672f).first)
        val (narrow, narrowHeight) = at(150f)
        // The width the card leaves inside its border and #controls' padding.
        assertEquals(ctx.px(150f) - card.paddingLeft - card.paddingRight - 2 * ctx.px(16f), narrow)
        assertEquals("the card loses what the slider does", wideHeight - narrowHeight, wide - narrow)
        assertEquals(ctx.px(100f), at(110f).first)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) // real text widths
    fun aLightCardInANarrowSlotOverflowsItsDialAndKeepsItsNamesWordsWhole() {
        // x-census-horizontal-stack-lights-icon-name at w150: two light cards in a horizontal stack, each 71 px wide. HA
        // keeps #slider at its `min-width: 100px` and centers it in #controls' flex row, so the dial runs past both
        // sides over the padding and `ha-card { overflow: hidden }` cuts it; Vitro cut it at the padding, so only its
        // middle 37 px showed. #info's text keeps its words whole: "Dining" overflows the 37 px box from its start,
        // where Android broke it into "Din" / "ing" and the card grew a line.
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "on", dimmable + mapOf("brightness" to 128, "friendly_name" to "Desk")))
        val ctx = context(store)
        fun card(name: String, css: Float): Pair<LightCardView, TextView> {
            val card = LightCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "light", "entity": "light.desk", "name": "$name"}""")))
            card.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(css), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            return card to all(card).filterIsInstance<TextView>().single { it.text.toString().replace('\n', ' ') == name }
        }
        fun TextView.lines() = (0 until layout.lineCount).map { text.substring(layout.getLineStart(it), layout.getLineEnd(it)).trim() }

        val (narrow, name) = card("Dining table", 71f)
        val dial = all(narrow).filterIsInstance<BrightnessDialView>().single()
        val controls = dial.parent as ViewGroup
        assertEquals(ctx.px(100f), dial.width)
        assertEquals("centered on the card, past both sides", controls.width / 2f, dial.left + dial.width / 2f, 1f)
        assertTrue(dial.left < 0)
        assertFalse("the padding doesn't cut the dial", controls.clipToPadding)

        val info = name.parent as ViewGroup
        val box = narrow.width - narrow.paddingLeft - narrow.paddingRight - info.paddingLeft - info.paddingRight
        assertEquals(listOf("Dining", "table"), name.lines())
        // "Dining" is wider than the box: its line starts at the box's start and runs on over the padding.
        assertEquals(info.paddingLeft, name.left)
        assertTrue(name.width > box)
        assertEquals(0, name.layout.getParagraphLeft(0))
        assertFalse(info.clipToPadding)
        assertEquals("Dining table", name.contentDescription)

        // A line that fits is still centered in the box, beside one that doesn't.
        val (_, mixed) = card("Dining a", 71f)
        assertEquals(listOf("Dining", "a"), mixed.lines())
        assertEquals(box / 2f, mixed.left - info.paddingLeft + mixed.layout.getParagraphLeft(1) + mixed.paint.measureText("a") / 2f, 1f)

        // Each line keeps its own start margin: a centered line's doesn't run on over the lines after it, and theirs
        // don't add up. A fitting line first, an overflowing one, then a fitting one again.
        fun assertOwnMargins(name: String, card: TextView) {
            val lines = card.lines()
            assertTrue("$name: ${lines.size} lines", lines.size >= 3)
            for ((i, line) in lines.withIndex()) {
                val w = card.paint.measureText(line)
                val centered = if (w <= box) Math.round((box - w) / 2f) else 0
                assertEquals("$name, line $i ($line)", centered.toFloat(), card.layout.getParagraphLeft(i).toFloat(), 1f)
            }
        }
        val (_, around) = card("a Dining a", 71f)
        assertEquals(listOf("a", "Dining", "a"), around.lines())
        assertEquals(0, around.layout.getParagraphLeft(1))
        assertEquals(around.layout.getParagraphLeft(0), around.layout.getParagraphLeft(2))
        assertOwnMargins("a Dining a", around)
        assertOwnMargins("Living Room Ceiling", card("Living Room Ceiling", 71f).second)

        // Where every word fits, the name is the centered block it was: one line at 150 px.
        val (_, wide) = card("Dining table", 150f)
        assertEquals(listOf("Dining table"), wide.lines())
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, wide.layoutParams.width)
        assertNull(wide.contentDescription)
    }

    @Test
    fun aLightCardTallerThanItsContentCentersTheDialAndName() {
        // x-census-horizontal-stack-lights-icon-name at w150 (#1438): a horizontal stack makes "Sofa" as tall as the
        // two-line "Dining table" beside it. hui-light-card's `.content` is a column with `justify-content: center` in a
        // card of `height: 100%`, so the dial and the name sit half the difference lower; Vitro had them at the top.
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "on", dimmable + mapOf("brightness" to 128, "friendly_name" to "Desk")))
        val ctx = context(store)
        val card = LightCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "light", "entity": "light.desk", "name": "Sofa"}""")))
        val width = View.MeasureSpec.makeMeasureSpec(ctx.px(71f), View.MeasureSpec.EXACTLY)
        card.measure(width, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val natural = card.measuredHeight
        val dial = all(card).filterIsInstance<BrightnessDialView>().single()
        fun topInCard(v: View): Int {
            var y = 0
            var at: View = v
            while (at !== card) { y += at.top; at = at.parent as View }
            return y
        }
        card.layout(0, 0, card.measuredWidth, natural)
        val dialTop = topInCard(dial)
        val extra = ctx.px(40f)
        card.measure(width, View.MeasureSpec.makeMeasureSpec(natural + extra, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, card.measuredWidth, natural + extra)
        assertEquals(natural + extra, card.height)
        assertEquals("the content moves down half the extra height", dialTop + extra / 2, topInCard(dial))
    }

    @Test
    fun theLightDialRunsOneToAHundredOnEveryPath() {
        // HA's ha-control-circular-slider for the light: min 1, max 100. A quarter sweep is 26 %, the start 1 %.
        assertEquals(26, BrightnessDialView.percentAt(0.25f))
        assertEquals(1, BrightnessDialView.percentAt(0f))
        assertEquals(100, BrightnessDialView.percentAt(1f))
        for (p in 1..100) assertEquals(p, BrightnessDialView.percentAt(BrightnessDialView.fractionOf(p)))
        assertEquals(0f, BrightnessDialView.fractionOf(1), 0f)
        // TalkBack and keys never preview 0 %.
        val (_, dial) = light("on", dimmable + ("brightness" to 128))
        val info = android.view.accessibility.AccessibilityNodeInfo.obtain()
        dial.onInitializeAccessibilityNodeInfo(info)
        assertEquals(1f, info.rangeInfo.min, 0f)
        assertEquals(100f, info.rangeInfo.max, 0f)
    }

    @Test
    fun anUnavailableLightTakesNoBrightnessWriteAndItsGestureEnds() {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "on", dimmable + mapOf("brightness" to 128, "friendly_name" to "Desk")))
        val card = LightCardView(context(store), LovelaceParser.parseCard(JSONObject("""{"type": "light", "entity": "light.desk"}""")))
        activity.setContentView(card)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val dial = all(card).filterIsInstance<BrightnessDialView>().single()
        dial.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        dial.layout(0, 0, 400, 400)
        fun touchMode() = BrightnessDialView::class.java.getDeclaredField("touchMode").apply { isAccessible = true }.getInt(dial)
        // A drag on the ring starts, then the light goes unavailable.
        val t = android.os.SystemClock.uptimeMillis()
        // The thumb at 50 % is at the top.
        dial.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 200f, 200f - 400f * 145f / 320f, 0))
        org.robolectric.shadows.ShadowLooper.idleMainLooper(60, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue("a drag is under way", touchMode() != 0)
        store.putLocal(EntityState("light.desk", "unavailable", dimmable + ("friendly_name" to "Desk")))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("the whole gesture ended", 0, touchMode())
        // Its later MOVE and UP send nothing.
        dial.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 50, android.view.MotionEvent.ACTION_MOVE, 200f, 380f, 0))
        dial.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 60, android.view.MotionEvent.ACTION_UP, 200f, 380f, 0))
        assertTrue(calls.toString(), calls.isEmpty())
        // A release that lands first (the reader wrote the store, the render isn't in yet) writes nothing either.
        dial.onBrightness!!.invoke(40)
        assertTrue(calls.toString(), calls.isEmpty())
    }

    @Test
    fun theDragsPercentageStaysThroughHasUpdates() {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "on", dimmable + mapOf("brightness" to 128, "friendly_name" to "Desk")))
        val card = LightCardView(context(store), LovelaceParser.parseCard(JSONObject("""{"type": "light", "entity": "light.desk"}""")))
        activity.setContentView(card)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val dial = all(card).filterIsInstance<BrightnessDialView>().single()
        dial.onDragging!!.invoke(70)
        assertTrue(visibleTexts(card).toString(), "70 %" in visibleTexts(card))
        // HA's update while the finger holds still: the percentage stays.
        store.putLocal(EntityState("light.desk", "on", dimmable + mapOf("brightness" to 130, "friendly_name" to "Desk")))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue(visibleTexts(card).toString(), "70 %" in visibleTexts(card))
        // Unavailable: the state replaces it.
        store.putLocal(EntityState("light.desk", "unavailable", dimmable + ("friendly_name" to "Desk")))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(listOf("Unavailable", "Desk"), visibleTexts(card))
    }

    @Test
    fun aKeyEditShowsItsPercentageAndTalkBackReadsIt() {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "on", dimmable + mapOf("brightness" to 128, "friendly_name" to "Desk")))
        val card = LightCardView(context(store), LovelaceParser.parseCard(JSONObject("""{"type": "light", "entity": "light.desk"}""")))
        activity.setContentView(card)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val dial = all(card).filterIsInstance<BrightnessDialView>().single()
        // 128 is 50 %: a press moves it to 51, shown as HA's value-changing shows it, and described for TalkBack.
        assertTrue(dial.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertTrue(visibleTexts(card).toString(), "51 %" in visibleTexts(card))
        assertTrue(dial.contentDescription.toString(), "51" in dial.contentDescription.toString())
        // HA's update while the key is held doesn't put the old value back in the description.
        store.putLocal(EntityState("light.desk", "on", dimmable + mapOf("brightness" to 130, "friendly_name" to "Desk")))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue(dial.contentDescription.toString(), "51" in dial.contentDescription.toString())
        dial.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(51, calls.last().data!!.getInt("brightness_pct"))
        // The percentage goes half a second after the last key event, as HA's does.
        org.robolectric.shadows.ShadowLooper.idleMainLooper(600, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertFalse(visibleTexts(card).toString(), "51 %" in visibleTexts(card))
    }

    @Test
    fun aCancelledDragIsDescribedAsHasBrightnessAgain() {
        val store = EntityStore()
        store.putLocal(EntityState("light.desk", "on", dimmable + mapOf("brightness" to 128, "friendly_name" to "Desk")))
        val card = LightCardView(context(store), LovelaceParser.parseCard(JSONObject("""{"type": "light", "entity": "light.desk"}""")))
        activity.setContentView(card)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val dial = all(card).filterIsInstance<BrightnessDialView>().single()
        dial.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        dial.layout(0, 0, 400, 400)
        val t = android.os.SystemClock.uptimeMillis()
        // The thumb dragged from the top to the ring's right, then the system takes the gesture.
        dial.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 200f, 200f - 400f * 145f / 320f, 0))
        dial.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 60, android.view.MotionEvent.ACTION_MOVE, 200f + 400f * 145f / 320f, 200f, 0))
        assertFalse(dial.contentDescription.toString(), "50" in dial.contentDescription.toString())
        dial.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 80, android.view.MotionEvent.ACTION_CANCEL, 200f, 200f, 0))
        assertTrue(dial.contentDescription.toString(), "50" in dial.contentDescription.toString())
        val info = android.view.accessibility.AccessibilityNodeInfo.obtain()
        dial.onInitializeAccessibilityNodeInfo(info)
        assertEquals(50f, info.rangeInfo.current, 0f)
        assertTrue(calls.toString(), calls.isEmpty())
    }

    @Test
    fun theLightButtonRunsTheTapActionAndTheNameNone() {
        // Default: tap toggles.
        val (card, dial) = light("on", dimmable + ("brightness" to 128))
        dial.performClick()
        assertEquals("light.turn_off", calls.single().service)
        // HA's #info has no action: tapping the name does nothing.
        all(card).filterIsInstance<TextView>().filter { it.text == "Desk" }.forEach { assertFalse(it.isClickable); assertFalse((it.parent as View).isClickable) }
        // A configured tap_action replaces the toggle.
        calls.clear()
        val (_, dial2) = light("on", dimmable, """{"type": "light", "entity": "light.desk", "tap_action": {"action": "more-info"}}""")
        dial2.performClick()
        assertTrue(calls.isEmpty())
        assertEquals(listOf("light.desk"), moreInfo)
    }

    @Test
    fun theLightButtonTakesTheLightsColorDimmedByItsBrightness() {
        // rgb_color, through stateColorBrightness: (204 + 245) / 5 = 89.8 %.
        val (_, dial) = light("on", dimmable + mapOf("brightness" to 204, "rgb_color" to listOf(255, 129, 40)))
        assertEquals(android.graphics.Color.rgb(229, 116, 36), dial.color())
        // No rgb_color: the light's active color, dimmed the same way.
        val (_, plain) = light("on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 255))
        assertEquals(theme.activeColor("light"), plain.color())
        // Off: the state icon color, whatever the attributes say.
        val (_, off) = light("off", dimmable + ("rgb_color" to listOf(255, 0, 0)))
        assertEquals(theme.stateIconColor, off.color())
    }

    @Test
    fun noPercentUnderTheDialButTheStateWhileUnavailable() {
        val (on, _) = light("on", dimmable + ("brightness" to 166))
        assertEquals(listOf("Desk"), visibleTexts(on))
        // Unavailable: the state above the name, a disabled button in HA's disabled color, no slider to drag.
        val (card, dial) = light("unavailable", mapOf("supported_color_modes" to listOf("brightness")))
        assertEquals(listOf("Unavailable", "Desk"), visibleTexts(card))
        assertFalse(dial.isEnabled)
        assertEquals(LightCardView.disabledButtonColor(theme), dial.color())
        dial.performClick()
        assertTrue(calls.isEmpty())
        // Unknown: the state too, but the light button still works.
        val (unknown, unknownDial) = light("unknown", mapOf("supported_color_modes" to listOf("brightness")))
        assertEquals(listOf("Unknown", "Desk"), visibleTexts(unknown))
        unknownDial.performClick()
        assertEquals("light.turn_off", calls.single().service)
    }

    @Test
    fun aLightWithoutBrightnessModesHasNoSlider() {
        // HA's lightSupportsBrightness: no supported_color_modes, or only onoff, hides the slider.
        assertFalse(LightCardView.lightSupportsBrightness(EntityState("light.a", "on", emptyMap())))
        assertFalse(LightCardView.lightSupportsBrightness(EntityState("light.a", "on", mapOf("supported_color_modes" to listOf("onoff")))))
        assertTrue(LightCardView.lightSupportsBrightness(EntityState("light.a", "on", mapOf("supported_color_modes" to listOf("white")))))
        assertNull(LightCardView.rgbColor(EntityState("light.a", "on", mapOf("rgb_color" to listOf(1, 2)))))
    }

    private fun gauge(state: String, attrs: Map<String, Any?> = emptyMap(), card: String = """{"type": "gauge", "entity": "sensor.ink"}"""): GaugeCardView {
        val store = EntityStore()
        if (state != "-") store.putLocal(EntityState("sensor.ink", state, attrs))
        return GaugeCardView(context(store), LovelaceParser.parseCard(JSONObject(card)))
    }

    @Test
    fun theGaugeShowsHasWarningWhereItsValueIsntANumber() {
        // HA's isNaN(value): unknown, a word, a missing attribute; unavailable and a missing entity have their own.
        assertEquals(listOf("Entity is non-numeric: sensor.ink"), visibleTexts(gauge("unknown")))
        assertEquals(listOf("Entity is non-numeric: sensor.ink"), visibleTexts(gauge("low")))
        assertEquals(listOf("Entity is currently unavailable: sensor.ink"), visibleTexts(gauge("unavailable")))
        assertEquals(listOf("Entity not found"), visibleTexts(gauge("-")))
        assertEquals(listOf("Attribute level is non-numeric"),
            visibleTexts(gauge("on", card = """{"type": "gauge", "entity": "sensor.ink", "attribute": "level"}""")))
        // The warning takes no action.
        val warned = gauge("unknown")
        assertFalse(warned.isClickable)
        // A number draws the gauge, and the name under it; the card acts again.
        val ok = gauge("42", mapOf("unit_of_measurement" to "%", "friendly_name" to "Ink"))
        assertEquals(listOf("Ink"), visibleTexts(ok))
        assertTrue(ok.isClickable)
        // JavaScript's Number(): an attribute that is a number, or a numeric string, is a value.
        assertEquals(listOf("Ink"), visibleTexts(gauge("on", mapOf("level" to 3, "friendly_name" to "Ink"),
            """{"type": "gauge", "entity": "sensor.ink", "attribute": "level"}""")))
    }

    private fun thermostat(id: String, state: String, attrs: Map<String, Any?>, width: Int = 500): ThermostatCardView {
        val store = EntityStore()
        store.putLocal(EntityState(id, state, attrs))
        val card = ThermostatCardView(context(store), LovelaceParser.parseCard(JSONObject("""{"type": "thermostat", "entity": "$id"}""")))
        val px = (width * activity.resources.displayMetrics.density).toInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, px, card.measuredHeight)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        return card
    }

    private fun steppersShown(card: View) =
        all(card).filter { it.contentDescription?.toString()?.endsWith("temperature") == true && it !is ThermostatDialView }
            .count { v -> generateSequence(v) { if (it === card) null else it.parent as? View }.all { it.visibility == View.VISIBLE } }

    private val heat = mapOf(
        "hvac_modes" to listOf("off", "heat"), "min_temp" to 7, "max_temp" to 30, "target_temp_step" to 0.5,
        "current_temperature" to 19.5, "temperature" to 21, "hvac_action" to "heating", "supported_features" to 385,
    )

    @Test
    fun theThermostatsButtonsShowAtHasLargeSizeWithATarget() {
        // HA's 262 px dial is its large size: − and + in its opening.
        assertEquals(2, steppersShown(thermostat("climate.hall", "heat", heat)))
        // Below 250 px (.container.md) HA hides them.
        assertEquals(0, steppersShown(thermostat("climate.hall", "heat", heat, width = 250)))
        // Unavailable: no target, no buttons; the dial says the state.
        val gone = thermostat("climate.hall", "unavailable", emptyMap())
        assertEquals(0, steppersShown(gone))
        assertEquals("Unavailable", all(gone).filterIsInstance<ThermostatDialView>().single().contentDescription.toString())
        // …and draws it as HA's formatEntityState writes it, capitalized.
        val drawn = ThermostatDialView::class.java.getDeclaredField("stateLabel").apply { isAccessible = true }
        assertEquals("Unavailable", drawn.get(all(gone).filterIsInstance<ThermostatDialView>().single()))
    }

    @Test
    fun aSmallDialSitsAsHasDoesInAFixedCell() {
        // A 150 px card in a five-row sections cell (312 px): HA's sm dial, as wide as the card less the control's
        // 8 px padding, 8 px below the container's middle (the slider's `margin-bottom: -16px`), and drawn past the
        // card column's 12 px padding.
        val store = EntityStore()
        store.putLocal(EntityState("climate.hall", "heat", heat + ("friendly_name" to "Hallway Thermostat")))
        val card = ThermostatCardView(context(store), LovelaceParser.parseCard(JSONObject("""{"type": "thermostat", "entity": "climate.hall"}""")))
        val d = activity.resources.displayMetrics.density
        card.measure(View.MeasureSpec.makeMeasureSpec((150 * d).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((312 * d).toInt(), View.MeasureSpec.EXACTLY))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val dial = all(card).filterIsInstance<ThermostatDialView>().single()
        val frame = dial.parent as View
        assertEquals(8f, ((dial.top + dial.bottom) / 2f - frame.height / 2f) / d, 1f)
        assertFalse((frame.parent as ViewGroup).clipToPadding)
        assertEquals(0, steppersShown(card))
        // `.title`: 30 px of padding each side, so "Hallway T…" fits where 52 px insets cut it to "Hall…".
        val title = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Hallway Thermostat" }
        val left = generateSequence<View>(title) { (it.parent as? View)?.takeIf { p -> p !== card } }.sumOf { it.left }
        assertEquals(30f, (left - card.paddingLeft) / d, 1.5f)

        // A large dial stays in the middle.
        val big = thermostat("climate.hall", "heat", heat)
        val bigDial = all(big).filterIsInstance<ThermostatDialView>().single()
        assertEquals(0f, ((bigDial.top + bigDial.bottom) / 2f - (bigDial.parent as View).height / 2f) / d, 1f)
    }

    @Test
    fun aWaterHeatersDialSaysTargetAndCurrently() {
        val card = thermostat("water_heater.boiler", "eco", mapOf(
            "min_temp" to 43.3, "max_temp" to 60, "current_temperature" to 48, "temperature" to 50, "supported_features" to 15,
        ))
        val dial = all(card).filterIsInstance<ThermostatDialView>().single()
        assertEquals("Target, 50.0 °C, Currently 48\u00A0°C", dial.contentDescription.toString())
        // The − and + set the tank through water_heater.set_temperature.
        all(card).single { it.contentDescription == "Increase temperature" }.performClick()
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("water_heater.set_temperature", calls.single().service)
        assertEquals(50.5, calls.single().data!!.getDouble("temperature"), 0.0)
    }

    private val humidifierOn = mapOf(
        "min_humidity" to 30, "max_humidity" to 80, "available_modes" to listOf("normal", "eco"), "current_humidity" to 41,
        "humidity" to 45, "mode" to "normal", "action" to "humidifying", "device_class" to "humidifier", "supported_features" to 1,
        "friendly_name" to "Nursery Humidifier",
    )

    private fun humidifierCard(state: String, attrs: Map<String, Any?>): View {
        val store = EntityStore()
        store.putLocal(EntityState("humidifier.nursery", state, attrs))
        val card = dev.glassworks.engine.vitro.cards.HumidifierCardView(context(store),
            LovelaceParser.parseCard(JSONObject("""{"type": "humidifier", "entity": "humidifier.nursery"}""")))
        val px = (500 * activity.resources.displayMetrics.density).toInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, px, card.measuredHeight)
        return card
    }

    private fun shown(card: View, v: View) = generateSequence(v) { if (it === card) null else it.parent as? View }.all { it.visibility == View.VISIBLE }

    @Test
    fun theHumidifierCardIsHasHumidityControlWithoutABar() {
        val card = humidifierCard("on", humidifierOn)
        val dial = all(card).filterIsInstance<ThermostatDialView>().single()
        // The action, the target in whole percents, the current humidity: no "Currently".
        assertEquals("Humidifying, 45%, 41%", dial.contentDescription.toString())
        // No power button or mode picker without `features` (HumidifierFeaturesTest has those).
        assertTrue(all(card).none { it.contentDescription?.toString() == "Power" || (it as? TextView)?.text?.toString() == "Normal" })
        // The + adds one step and sends humidifier.set_humidity with a whole number.
        all(card).single { it.contentDescription == "Raise target humidity" }.performClick()
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("humidifier.set_humidity", calls.single().service)
        assertEquals(46, calls.single().data!!.get("humidity"))
        // Unavailable: no target, no buttons, the state as the label.
        val gone = humidifierCard("unavailable", emptyMap())
        assertEquals(0, all(gone).count { it.contentDescription?.toString()?.endsWith("humidity") == true && shown(gone, it) })
        assertEquals("Unavailable", all(gone).filterIsInstance<ThermostatDialView>().single().contentDescription.toString())
    }

    @Test
    fun theThermostatSizesItsDialAsHaDoes() {
        // getGridOptions: 12 columns by 5 rows (a sections grid fixes its height), two thirds of a row per feature.
        val grid = dev.glassworks.engine.vitro.ui.HaGridSize.of(LovelaceParser.parseCard(JSONObject("""{"type": "thermostat", "entity": "climate.hall"}""")))
        assertEquals(12, grid.columns)
        assertEquals(5, grid.rows)
        assertEquals(6, dev.glassworks.engine.vitro.ui.HaGridSize.of(LovelaceParser.parseCard(JSONObject(
            """{"type": "humidifier", "entity": "humidifier.h", "features": [{"type": "humidifier-toggle"}]}"""))).rows)
        // No fixed height (a masonry column): the title, then a square container around the control, as wide as the
        // card up to the control's 336 px.
        val dp = activity.resources.displayMetrics.density
        for ((width, container) in listOf(310 to 310 - 2, 400 to 336)) {
            val card = thermostat("climate.hall", "heat", heat, width = width)
            val dial = all(card).filterIsInstance<ThermostatDialView>().single()
            val inner = card.measuredHeight - card.paddingTop - card.paddingBottom
            assertEquals("width $width", 48f + container, inner / dp, 1.5f)
            assertEquals("width $width", container - 16f, dial.height / dp, 1.5f)
        }
    }
}
