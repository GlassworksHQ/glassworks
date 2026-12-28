/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.util.concurrent.TimeUnit

/**
 * HA's picture-elements `service-button` (`hui-service-button-element` → `ha-call-service-button` →
 * `ha-progress-button`, frontend 20261125.5), drawn natively (#3332).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PictureServiceButtonTest {
    @get:Rule val pictures = PictureLoads()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val pending = mutableListOf<(Boolean) -> Unit>()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(elements: String): PictureElementsCardView {
        val ctx = testContext(activity, store, session = testSession(store,
            callServiceThen = { domain, service, data, target, done -> calls += "$domain.$service $data $target"; pending += done }))
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "camera_image": "camera.floor_plan", "elements": [$elements]}""")))
        activity.setContentView(card)
        idleMainLooper()
        return card
    }

    private fun reason(element: String) = WebFallback.cardReason(LovelaceParser.parseCard(JSONObject(
        """{"type": "picture-elements", "image": "/x.png", "elements": [$element]}""")))

    @Test
    fun aServiceButtonWithAnActionIsDrawnNatively() {
        assertNull(reason("""{"type": "service-button", "title": "Party", "action": "scene.turn_on", "target": {"entity_id": "scene.party"}, "style": {"left": "50%", "top": "90%"}}"""))
        assertNull(reason("""{"type": "service-button", "service": "light.turn_off", "service_data": {"entity_id": "all"}}"""))
        // HA's setConfig throws without an action, or with one that has no domain or action name: an error, not a button.
        assertNotNull(reason("""{"type": "service-button", "title": "Party"}"""))
        assertNotNull(reason("""{"type": "service-button", "action": "scene"}"""))
        assertNotNull(reason("""{"type": "service-button", "action": "scene."}"""))
        // createHuiElement turns `action-button` into `service-button`.
        assertNull(reason("""{"type": "action-button", "title": "Party", "action": "scene.turn_on"}"""))
    }

    @Test
    fun itIsAPlainFortyPixelButtonWithTheTitleAndNoWordOfItsOwn() {
        val card = card("""{"type": "service-button", "title": "Party", "action": "scene.turn_on"},
            {"type": "service-button", "action": "light.turn_off", "style": {"left": "20%", "top": "20%"}}""")
        val buttons = all(card).filterIsInstance<HaButton>()
        assertEquals(2, buttons.size)
        val dp = activity.resources.displayMetrics.density
        assertEquals((40 * dp).toInt(), buttons[0].height)
        assertEquals(listOf("Party", ""), buttons.map { b -> all(b).filterIsInstance<TextView>().single().text.toString() })
        assertTrue(all(card).filterIsInstance<TextView>().none { it.text.toString() == "Run" })
        // No title: HA draws no text and gives no name; TalkBack reads HA's words for the action (#3404 CI).
        assertEquals("Party", buttons[0].contentDescription.toString())
        assertEquals("Perform action light.turn_off", buttons[1].contentDescription.toString())
    }

    @Test
    fun aTapCallsTheActionShowsItsProgressThenItsResultForTwoSeconds() {
        val card = card("""{"type": "service-button", "title": "Lights off", "action": "light.turn_off",
            "data": {"entity_id": "light.a", "transition": 2}}""")
        val button = all(card).filterIsInstance<HaButton>().single()
        val label = all(button).filterIsInstance<TextView>().single()
        val spinner = all(button).filterIsInstance<HaSpinner>().first()
        val result = all(card).filterIsInstance<MdiIconView>().single { it.parent !== button }

        button.performClick()
        idleMainLooper()
        // The target is data's entity_id, as HA builds it when the element has no `target`.
        assertEquals(listOf("""light.turn_off {"entity_id":"light.a","transition":2} {"entity_id":"light.a"}"""), calls)
        assertEquals(View.INVISIBLE, label.visibility)
        assertEquals(View.VISIBLE, spinner.visibility)
        // Stays enabled so keyboard/D-pad focus stays on it; press() ignores repeat clicks.
        assertTrue(button.isEnabled)
        button.performClick()
        idleMainLooper()
        assertEquals("no repeat call while it works", 1, calls.size)

        pending.single()(true)
        idleMainLooper()
        assertEquals(View.VISIBLE, result.visibility)
        assertEquals("mdi:check-bold", result.icon)
        assertEquals(fill("ha-color-fill-success-loud-resting"), fillOf(button))
        assertEquals(Color.WHITE, result.tintColor)
        assertEquals(View.GONE, spinner.visibility)
        assertEquals(View.INVISIBLE, label.visibility)

        idleMainLooper(2, TimeUnit.SECONDS)
        assertEquals(View.GONE, result.visibility)
        assertEquals(View.VISIBLE, label.visibility)
        assertTrue(button.isEnabled)

        button.performClick()
        idleMainLooper()
        pending.last()(false)
        idleMainLooper()
        assertEquals("mdi:alert-octagram", result.icon)
        assertEquals(View.VISIBLE, result.visibility)
        assertEquals(fill("ha-color-fill-danger-loud-resting"), fillOf(button))
    }

    @Test
    fun dataComesBeforeServiceDataForTheCallAndItsTarget() {
        // HA sends `data ?? service_data` but reads the target from `service_data ?? data`: with both, they disagree.
        // Vitro keeps to `data` for both.
        val card = card("""{"type": "service-button", "title": "Off", "action": "light.turn_off",
            "data": {"entity_id": "light.a"}, "service_data": {"entity_id": "light.b"}}""")
        all(card).filterIsInstance<HaButton>().single().performClick()
        idleMainLooper()
        assertEquals(listOf("""light.turn_off {"entity_id":"light.a"} {"entity_id":"light.a"}"""), calls)
    }

    @Test
    fun aSecondResultLastsItsWholeTwoSeconds() {
        val card = card("""{"type": "service-button", "title": "Off", "action": "light.turn_off"}""")
        val button = all(card).filterIsInstance<HaButton>().single()
        val result = all(card).filterIsInstance<MdiIconView>().single { it.parent !== button }
        button.performClick()
        idleMainLooper()
        pending.last()(true)
        idleMainLooper(1, TimeUnit.SECONDS)
        button.performClick()
        idleMainLooper()
        pending.last()(false)
        idleMainLooper(1500, TimeUnit.MILLISECONDS)
        assertEquals("the first result's timer no longer cuts the second short", View.VISIBLE, result.visibility)
        assertEquals("mdi:alert-octagram", result.icon)
        idleMainLooper(600, TimeUnit.MILLISECONDS)
        assertEquals(View.GONE, result.visibility)
    }

    private fun fill(name: String) = testTheme().color(name)

    private fun fillOf(button: View) = (button.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor

    /** A picture-elements card of [elements] laid out [widthDp] wide; its service buttons' hosts and their floorplan. */
    private fun laid(elements: String, widthDp: Int): Pair<ViewGroup, List<View>> {
        val c = card(elements)
        val w = (widthDp * activity.resources.displayMetrics.density).toInt()
        c.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        val hosts = all(c).filterIsInstance<HaButton>().map { it.parent as View }
        return (hosts[0].parent as ViewGroup) to hosts
    }

    private fun button(host: View) = all(host).filterIsInstance<HaButton>().single()

    private fun lines(host: View) = all(host).filterIsInstance<TextView>().single().lineCount

    /**
     * CSS 2.1 §10.3.7's used width of an element placed at [left] of a [floor] px card: its max-content, unless that's
     * more than the room right of its `left`, then that room, but never under its widest word (min-content).
     * ha-progress-button's `ha-button { width: 100% }` makes the pill that wide.
     */
    private fun usedWidth(host: View, floor: Int, left: Float): Int {
        val b = button(host)
        b.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val room = floor - floor * left
        return if (b.measuredWidth <= room) b.measuredWidth else Math.round(maxOf(room, b.minContentWidth().toFloat()))
    }

    private val wrapping = """{"type": "service-button", "title": "Lights off", "action": "light.turn_off", "style": {"left": "50%", "top": "55%"}},
        {"type": "service-button", "title": "Run the evening scene now", "action": "scene.turn_on", "style": {"left": "35%", "top": "80%"}}"""

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // the font's real widths: where the lines break comes from them
    fun aServiceButtonWrapsItsLabelInTheRoomRightOfItsPosition() {
        // #3404's device run, w150/picture-elements-service-button: an element is absolutely placed, so CSS sizes it to
        // fit, min(max-content, max(min-content, the card's width less its `left`)), and the button's `.button` wraps its
        // text (`text-wrap: wrap` over the element's inherited `white-space: nowrap`). On a narrow card "Lights off" at
        // 50 % is two lines and "Run the evening scene now" at 35 % four, the 40 px pill as wide as that room and centred
        // on its lines; a wide card keeps each on one line.
        val dp = activity.resources.displayMetrics.density
        val (floor, narrow) = laid(wrapping, 150)
        assertEquals(listOf(2, 4), narrow.map(::lines))
        for ((host, left) in narrow.zip(listOf(0.5f, 0.35f))) {
            val used = usedWidth(host, floor.width, left)
            assertEquals("the element at its used width", used, host.width)
            assertEquals("the pill fills it (`ha-button { width: 100% }`)", used, button(host).width)
            assertEquals((40 * dp).toInt(), button(host).height)
        }
        val (_, wide) = laid(wrapping, 600)
        assertEquals(listOf(1, 1), wide.map(::lines))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun wrappedLinesArePaintedAboveAndBelowThePill() {
        // Grok's #3404 review: the button's lines spill out of its 40 px pill (`overflow: visible`), and nothing between
        // it and the card clips them; HA's card clips at its own edge only. Four lines of 14 px are 56 px over a 40 px pill.
        // At 40 % of the card's height its lines stay inside the card, where the card's own edge doesn't clip them.
        val (floor, hosts) = laid("""{"type": "service-button", "title": "Run the evening scene now", "action": "scene.turn_on",
            "style": {"left": "35%", "top": "40%"}}""", 150)
        val host = hosts.single()
        // The host is as tall as its lines (a tap on them reaches the action), so its box holds them.
        assertTrue("inside the card: ${host.top} to ${host.bottom} of ${floor.height}", host.top >= 0 && host.bottom <= floor.height)
        assertEquals(4, lines(host))
        val bmp = android.graphics.Bitmap.createBitmap(floor.width, floor.height, android.graphics.Bitmap.Config.ARGB_8888)
        floor.draw(android.graphics.Canvas(bmp))
        // No picture loaded and a plain pill: outside the pill, only the label's lines paint.
        fun inked(top: Int, bottom: Int) = (maxOf(0, top) until minOf(floor.height, bottom)).sumOf { y ->
            (maxOf(0, host.left) until minOf(floor.width, host.right)).count { x -> Color.alpha(bmp.getPixel(x, y)) > 0 }
        }
        val pillTop = host.top + button(host).top
        val pillBottom = pillTop + button(host).height
        assertTrue("the first line, above the pill", inked(pillTop - 12, pillTop) > 0)
        assertTrue("the last line, below the pill", inked(pillBottom, pillBottom + 12) > 0)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun noRoomOrAWordWiderThanTheCardTakesTheWidestWord() {
        // `left: 100%` leaves no room, and a word wider than the card can't break: both take their min-content, the widest
        // word, past the card's edge, one word a line.
        val (floor, hosts) = laid("""{"type": "service-button", "title": "Lights off", "action": "light.turn_off", "style": {"left": "100%", "top": "50%"}},
            {"type": "service-button", "title": "Pneumonoultramicroscopic", "action": "light.turn_off", "style": {"left": "50%", "top": "20%"}}""", 150)
        val (edge, long) = hosts
        assertEquals(button(edge).minContentWidth(), edge.width)
        assertEquals(2, lines(edge))
        // The long word: its min-content, more than the room right of its `left` (50 %), so it runs past the card.
        val room = floor.width - Math.round(floor.width * 0.5f)
        assertEquals(button(long).minContentWidth(), long.width)
        assertTrue("past the room right of its left: ${long.width} > $room", long.width > room)
        assertEquals(1, lines(long))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aRightToLeftDashboardPlacesAndWrapsItTheSame() {
        // `left` is a physical side: in Hebrew the element sits and wraps as in English, the room still right of `left`.
        val (floor, ltr) = laid(wrapping, 150)
        val ltrBoxes = ltr.map { listOf(it.left, it.width, lines(it)) }
        val previous = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(previous.copy(language = "he"), notify = false)
        try {
            val (rtlFloor, rtl) = laid(wrapping, 150)
            assertEquals(floor.width, rtlFloor.width)
            assertEquals(ltrBoxes, rtl.map { listOf(it.left, it.width, lines(it)) })
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(previous, notify = false)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aServiceButtonInAConditionalElementWrapsTheSame() {
        // A conditional element's children are placed on the card by their own styles: the same room, the same lines.
        val (floor, hosts) = laid("""{"type": "conditional", "conditions": [], "elements": [$wrapping]}""", 150)
        assertEquals(listOf(2, 4), hosts.map(::lines))
        for ((host, left) in hosts.zip(listOf(0.5f, 0.35f))) assertEquals(usedWidth(host, floor.width, left), host.width)
    }

    /** Taps [floor] at ([x], [y]) in its own px, down and up, as a finger does. */
    private fun tap(floor: View, x: Float, y: Float) {
        val t = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val e = android.view.MotionEvent.obtain(t, t + 50, action, x, y, 0)
            floor.dispatchTouchEvent(e)
            e.recycle()
        }
        idleMainLooper()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aTapOnASpilledLineRunsTheAction() {
        // Grok's #3404 review: HA's label spills out of the button's box but is still in ha-button, so a tap on a line drawn
        // past the 40 px pill bubbles to the element's action. A tap just outside the label's box hits nothing.
        val (floor, hosts) = laid("""{"type": "service-button", "title": "Run the evening scene now", "action": "scene.turn_on",
            "target": {"entity_id": "scene.evening"}, "style": {"left": "35%", "top": "40%"}}""", 150)
        val host = hosts.single()
        val pill = button(host)
        val label = all(pill).filterIsInstance<TextView>().single()
        assertEquals(4, lines(host))
        val x = host.left + host.width / 2f
        val labelTop = host.top + pill.top + label.top
        assertTrue("the first line spills above the pill: $labelTop < ${host.top + pill.top}", labelTop < host.top + pill.top)
        tap(floor, x, labelTop - 3f)
        assertTrue("above the label: nothing, $calls", calls.isEmpty())
        tap(floor, x, labelTop + 3f)
        assertEquals(listOf("scene.turn_on"), calls.map { it.substringBefore(' ') })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theCardsEdgeCutsTheSpilledLines() {
        // HA's ha-card is `overflow: hidden`: a four-line button at the card's top has its first lines cut at the card's
        // edge. Drawn with room above the card, nothing of them shows there.
        val card = card("""{"type": "service-button", "title": "Run the evening scene now", "action": "scene.turn_on",
            "style": {"left": "35%", "top": "0%"}}""")
        val dp = activity.resources.displayMetrics.density
        val above = (30 * dp).toInt()
        val frame = android.widget.FrameLayout(activity)
        (card.parent as? ViewGroup)?.removeView(card)
        frame.addView(card, android.widget.FrameLayout.LayoutParams((150 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = above })
        frame.measure(View.MeasureSpec.makeMeasureSpec((150 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
        val host = all(card).filterIsInstance<HaButton>().single().parent as View
        val label = all(button(host)).filterIsInstance<TextView>().single()
        // The label's top in the card: its own and each ancestor's offset, up to the card's child.
        var top = label.top
        var v: View = label
        while (v.parent !== card) { v = v.parent as View; top += v.top }
        assertTrue("the first line would reach above the card: $top", top < 0)
        val bmp = android.graphics.Bitmap.createBitmap(frame.width, frame.height, android.graphics.Bitmap.Config.ARGB_8888)
        frame.draw(android.graphics.Canvas(bmp))
        val inked = (0 until above).sumOf { y -> (0 until frame.width).count { x -> Color.alpha(bmp.getPixel(x, y)) > 0 } }
        assertEquals("nothing above the card's edge", 0, inked)
    }

    @Test
    fun aFocusedButtonKeepsFocusThroughProgressAndResult() {
        val card = card("""{"type": "service-button", "title": "Lights off", "action": "light.turn_off", "style": {"left": "50%", "top": "50%"}},
            {"type": "service-button", "title": "Other", "action": "light.turn_on", "style": {"left": "50%", "top": "80%"}}""")
        val (first, _) = all(card).filterIsInstance<HaButton>()
        first.isFocusableInTouchMode = true
        assertTrue("takes focus before press", first.requestFocus())
        assertTrue(first.isFocused)

        first.performClick()
        idleMainLooper()
        assertTrue("keeps focus while the call runs", first.isFocused)
        // A second press during the call sends nothing.
        first.performClick()
        idleMainLooper()
        assertEquals(1, calls.size)

        pending.single()(true)
        idleMainLooper()
        assertTrue("keeps focus while showing the result", first.isFocused)
        idleMainLooper(2, TimeUnit.SECONDS)
        assertTrue("keeps focus after the result clears", first.isFocused)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aServiceButtonAtPxPositionWrapsInTheRoomRightOfItsPxLeft() {
        // Combined #3404 + #3417 + #3414: a service button placed in px wraps in the room right of that px position
        // (not 50 % of the card) and centres with `(cx - w / 2f).roundToInt()`.
        val dp = activity.resources.displayMetrics.density
        val (floor, hosts) = laid(
            """{"type": "service-button", "title": "Lights off", "action": "light.turn_off", "style": {"left": "75px", "top": "40px"}}""",
            150,
        )
        val host = hosts.single()
        assertEquals(2, lines(host))
        val room = floor.width - 75f * dp
        val expectedW = Math.round(maxOf(room, button(host).minContentWidth().toFloat()))
        assertEquals(expectedW, host.width)
        assertEquals(Math.round(75f * dp - host.width / 2f), host.left)
        assertEquals(Math.round(40f * dp - host.height / 2f), host.top)
    }
}
