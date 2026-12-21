package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * HA's picture-elements element styles Vitro draws (#3335): a left/top in px or any %, `opacity`, `--mdc-icon-size`
 * on icons, `color` on icons and state labels, a state label's `font-size`, and a state icon's `state_color: false`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureElementsStyleTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp get() = activity.resources.displayMetrics.density

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(elements: String): PictureElementsCardView {
        val ctx = testContext(activity, store)
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "/x.png", "elements": [$elements]}""")))
        activity.setContentView(card)
        idleMainLooper()
        return card
    }

    private fun reason(element: String) = WebFallback.cardReason(LovelaceParser.parseCard(JSONObject(
        """{"type": "picture-elements", "image": "/x.png", "elements": [$element]}""")))

    @Test
    fun theStylesVitroDrawsAreNativeAndTheRestFallBack() {
        assertNull(reason("""{"type": "state-icon", "entity": "light.a", "state_color": false, "style": {"left": "120px", "top": "-5%", "opacity": 0.5, "--mdc-icon-size": "32px"}}"""))
        assertNull(reason("""{"type": "icon", "icon": "mdi:home", "style": {"left": "50%", "top": "150%", "color": "#ff0000", "--mdc-icon-size": "18px"}}"""))
        assertNull(reason("""{"type": "state-label", "entity": "sensor.t", "style": {"left": "10px", "top": "20px", "font-size": "20px", "color": "rgb(0, 128, 0)"}}"""))
        // CSS numbers may start at the point: `.5px`, `-.5%`.
        assertNull(reason("""{"type": "icon", "icon": "mdi:home", "style": {"left": ".5px", "top": "-.5%", "--mdc-icon-size": ".5px"}}"""))
        // Styles Vitro doesn't draw yet, and a color name: HA applies `color: red`, but Vitro claims only the literal
        // forms, so a name falls back.
        for (style in listOf(""""transform": "scale(2)"""", """"width": "50%"""", """"color": "red"""", """"font-size": "1.5em"""")) {
            assertNotNull(style, reason("""{"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%", $style}}"""))
        }
        // A state icon's own color comes from its state badge: its `color` style changes nothing, and isn't claimed.
        assertNotNull(reason("""{"type": "state-icon", "entity": "light.a", "style": {"left": "50%", "top": "50%", "color": "#ff0000"}}"""))
    }

    @Test
    fun onlyFiniteNumbersAndWellFormedColorsAreClaimed() {
        // CodeRabbit's #3417 review. A number Vitro can't hold (a huge position comes out centred, a huge size takes the
        // default), a lone "." (CSS drops `rgba(255,0,0,.)`, Vitro read it as opaque red), a hue that overflows to NaN (an
        // error card), commas mixed with a slash alpha (invalid CSS, so HA's browser drops it) and a no-break space (not
        // CSS whitespace) all fall back.
        val huge = "1" + "0".repeat(400)
        fun icon(style: String) = reason("""{"type": "icon", "icon": "mdi:home", "style": {$style}}""")
        for (style in listOf(
            """"left": "${huge}px", "top": "50%"""", """"left": "50%", "top": "-$huge%"""",
            """"left": "50%", "top": "50%", "--mdc-icon-size": "${huge}px"""",
            """"left": "50%", "top": "50%", "color": "rgba(255,0,0,.)"""",
            """"left": "50%", "top": "50%", "color": "rgb(., 0, 0)"""",
            """"left": "50%", "top": "50%", "color": "hsl($huge, 100%, 50%)"""",
            """"left": "50%", "top": "50%", "color": "hsla(0, 100%, 50% / 50%)"""",
            """"left": "50%", "top": "50%", "color": "rgb(255, 0, 0 / 50%)"""",
            """"left": "\u00a050%", "top": "50%"""",
        )) assertNotNull(style, icon(style))
        // What CSS reads stays native: a point-led alpha, a percentage alpha, a hue in degrees, digits past the point.
        for (style in listOf(
            """"left": "33.33333333%", "top": "999999px", "color": "rgba(255, 0, 0, .5)"""",
            """"left": "50%", "top": "50%", "color": "rgba(255,0,0,50%)"""",
            """"left": "50%", "top": "50%", "color": "hsla(120deg, 50%, 50%, 0.25)", "--mdc-icon-size": "24.5px"""",
        )) assertNull(style, icon(style))
    }

    @Test
    fun anElementCentredPastTheCardSitsThere() {
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        val card = card("""{"type": "state-label", "entity": "sensor.t", "style": {"left": "-10px", "top": "110%"}}""")
        val label = all(card).filterIsInstance<TextView>().single()
        val floor = label.parent as View
        assertEquals(-10f * dp, label.left + label.width / 2f, 1f)
        assertEquals(1.1f * floor.height, label.top + label.height / 2f, 1f)
    }

    @Test
    fun hslAndAlphaColorsAndASpacedOpacityAreDrawn() {
        assertNull(reason("""{"type": "icon", "icon": "mdi:home", "style": {"left": "50%", "top": "50%", "color": "hsl(120, 100%, 25%)", "opacity": " 0.25 "}}"""))
        assertNull(reason("""{"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%", "color": "rgba(255, 0, 0, 0.5)"}}"""))
        // Commas with a slash alpha are invalid CSS, which HA's browser drops: not claimed (CodeRabbit's #3417 review).
        assertNotNull(reason("""{"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%", "color": "hsla(0, 100%, 50% / 50%)"}}"""))
        assertNull(reason("""{"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%", "color": "hsla(0, 100%, 50%, 50%)"}}"""))
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        val card = card("""
            {"type": "icon", "icon": "mdi:home", "style": {"left": "30%", "top": "30%", "color": "hsl(120, 100%, 25%)", "opacity": " 0.25 "}},
            {"type": "state-label", "entity": "sensor.t", "style": {"left": "60%", "top": "60%", "color": "rgba(255, 0, 0, 0.5)"}}""")
        val icon = all(card).filterIsInstance<MdiIconView>().single()
        // hsl(120, 100%, 25%) is rgb(0, 127.5, 0).
        assertEquals(listOf(0, 0), listOf(Color.red(icon.tintColor), Color.blue(icon.tintColor)))
        assertEquals(127.5f, Color.green(icon.tintColor).toFloat(), 1f)
        assertEquals("CSS reads the opacity with its spaces", 0.25f, (icon.parent as View).alpha, 1e-3f)
        val label = all(card).filterIsInstance<TextView>().single()
        assertEquals(Color.rgb(255, 0, 0), label.currentTextColor or 0xFF000000.toInt())
        assertEquals("half its alpha", 128f, Color.alpha(label.currentTextColor).toFloat(), 1f)
    }

    @Test
    fun anUnavailableStateIconIsTheUnavailableColorWhateverStateColorSays() {
        // Grok's #3417 review: state-badge stamps `data-state` on its icon, and iconColorCSS colors an unavailable one
        // `--state-unavailable-color`, with `state_color: false` too.
        store.putLocal(EntityState("light.a", "unavailable", mapOf("friendly_name" to "A")))
        val card = card("""
            {"type": "state-icon", "entity": "light.a", "state_color": false, "style": {"left": "30%", "top": "30%"}},
            {"type": "state-icon", "entity": "light.a", "style": {"left": "60%", "top": "60%"}}""")
        val (off, plain) = all(card).filterIsInstance<MdiIconView>()
        val ctx = testContext(activity, store)
        val unavailable = dev.glassworks.engine.vitro.cards.HaStateColor.of(ctx, store["light.a"]!!)!!
        assertNotEquals(ctx.theme.stateIconColor, unavailable)
        assertEquals("state_color: false", unavailable, off.tintColor)
        assertEquals("the default", unavailable, plain.tintColor)
    }

    @Test
    fun anElementSitsOnItsPxPositionAndTakesItsOpacity() {
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        val card = card("""{"type": "state-label", "entity": "sensor.t", "style": {"left": "120px", "top": "40px", "opacity": 0.5}}""")
        val label = all(card).filterIsInstance<TextView>().single()
        assertEquals(120f * dp, label.left + label.width / 2f, 1f)
        assertEquals(40f * dp, label.top + label.height / 2f, 1f)
        assertEquals(0.5f, label.alpha, 1e-3f)
    }

    @Test
    fun aStateLabelWiderThanTheCardKeepsItsWholeLineCentredOnItsPosition() {
        // hui-state-label-element's div is `white-space: nowrap`: placed absolutely, it's as wide as its one line, past
        // the card's edges if it must, and translate(-50%) centres that.
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        val prefix = "A label much wider than the card it sits on, ".repeat(4)
        val card = card("""{"type": "state-label", "entity": "sensor.t", "prefix": "$prefix", "style": {"left": "50%", "top": "50%"}}""")
        val label = all(card).filterIsInstance<TextView>().single()
        val box = label.parent as View
        val line = label.paint.measureText(label.text.toString()) + label.paddingLeft + label.paddingRight
        assertTrue("wider than the card: ${label.width} vs ${box.width}", label.width > box.width)
        assertEquals(line, label.width.toFloat(), 2f)
        assertEquals(box.width / 2f, label.left + label.width / 2f, 1f)
    }

    @Test
    fun aStateLabelTakesItsFontSizeAndColor() {
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        val card = card("""{"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%", "font-size": "20px", "color": "#00ff00"}}""")
        val label = all(card).filterIsInstance<TextView>().single()
        assertEquals(0xFF00FF00.toInt(), label.currentTextColor)
        assertEquals(20f * dp, label.textSize, 0.5f)
    }

    @Test
    fun iconsTakeTheirSizeAndAStateIconWithoutStateColorKeepsTheBadgeColor() {
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A", "rgb_color" to listOf(255, 0, 0), "brightness" to 255)))
        val card = card("""
            {"type": "state-icon", "entity": "light.a", "state_color": false, "style": {"left": "30%", "top": "30%", "--mdc-icon-size": "32px"}},
            {"type": "state-icon", "entity": "light.a", "style": {"left": "50%", "top": "50%"}},
            {"type": "icon", "icon": "mdi:home", "style": {"left": "70%", "top": "70%", "color": "#0000ff", "--mdc-icon-size": "18px"}}""")
        val (plain, colored, home) = all(card).filterIsInstance<MdiIconView>()
        assertEquals((32 * dp).toInt(), plain.width)
        val ctx = testContext(activity, store)
        assertEquals("state_color: false keeps --state-icon-color", ctx.theme.stateIconColor, plain.tintColor)
        assertEquals("the default colors it by its state", Color.rgb(255, 0, 0), colored.tintColor)
        assertEquals((18 * dp).toInt(), home.width)
        assertEquals(0xFF0000FF.toInt(), home.tintColor)
    }

    @Test
    fun aSubPixelIconSizeStillPaintsAPixel() {
        // Grok's #3417 review: `--mdc-icon-size: .5px` is a positive size GeckoView paints (its svg's box snaps to a
        // device px), where truncating it to whole px lost the glyph.
        val card = card("""{"type": "icon", "icon": "mdi:home", "style": {"left": "50%", "top": "50%", "--mdc-icon-size": ".5px"}}""")
        val icon = all(card).filterIsInstance<MdiIconView>().single()
        assertEquals(maxOf(1, Math.round(0.5f * dp)), icon.width)
        // Rounded half up, 0 stays 0, and a negative size isn't claimed (Grok's #3417 delta review).
        fun side(size: String) = all(card("""{"type": "icon", "icon": "mdi:home", "style": {"left": "50%", "top": "50%", "--mdc-icon-size": "$size"}}"""))
            .filterIsInstance<MdiIconView>().single().width
        assertEquals(Math.round(24.5f * dp), side("24.5px"))
        assertEquals(0, side("0px"))
        assertNotNull(reason("""{"type": "icon", "icon": "mdi:home", "style": {"left": "50%", "top": "50%", "--mdc-icon-size": "-5px"}}"""))
        // What admission rejects, the parser doesn't read either: an exponent, a sign, a bare point, a space before px.
        for (t in listOf("1e2px", "+24px", "24.px", "24 px")) assertNull(t, dev.glassworks.engine.vitro.cards.PictureElementsCardView.cssPx(t))
        assertEquals(24.5f, dev.glassworks.engine.vitro.cards.PictureElementsCardView.cssPx(" 24.5px "))
        // A size has no sign; a position may be negative, as `elementPosition` claims it.
        assertNull(dev.glassworks.engine.vitro.cards.PictureElementsCardView.cssPx("-10px"))
        assertEquals(-10f, dev.glassworks.engine.vitro.cards.PictureElementsCardView.cssPx("-10px", signed = true))
    }

    @Test
    fun anOversizedStateIconIsTappedOnItsBadgeAsHaHitTestsTheHost() {
        // Codacy's #3417 thread: hui-state-icon-element's getHitInfo is the host's rect (`this.getBoundingClientRect()`),
        // the 40 px state-badge, not the 60 px icon drawn past it. The card's nearest-icon fallback reaches 24 px from
        // the middle (`v = 24`), so 28 px out misses in HA too.
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        val opened = mutableListOf<String>()
        val ctx = testContext(activity, store, session = testSession(store, openMoreInfo = { opened += it }))
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "/x.png", "elements": [
            {"type": "state-icon", "entity": "light.a", "style": {"left": "100px", "top": "100px", "--mdc-icon-size": "60px"}}]}""")))
        activity.setContentView(card)
        idleMainLooper()
        val icon = all(card).filterIsInstance<MdiIconView>().single()
        assertEquals((60 * dp).toInt(), icon.width)
        val floor = (icon.parent as View).parent as View
        fun tap(dx: Float): Boolean {
            opened.clear()
            val at = IntArray(2).also { floor.getLocationInWindow(it) }
            val x = at[0] + (100f + dx) * dp
            val y = at[1] + 100f * dp
            val t = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val e = android.view.MotionEvent.obtain(t, t + 50, action, x, y, 0)
                card.rootView.dispatchTouchEvent(e)
                e.recycle()
            }
            idleMainLooper()
            return opened == listOf("light.a")
        }
        assertTrue("the badge's middle", tap(0f))
        assertTrue("inside the 40 px badge", tap(18f))
        assertFalse("the icon past the badge, 28 px out", tap(28f))
    }

    /** Where the icon's middle sits above its element's `top`, in CSS px (px, centred on 100 px of the floorplan). */
    private fun iconRaise(card: View): Float {
        val icon = all(card).filterIsInstance<MdiIconView>().single()
        val box = icon.parent as View
        return (100f * dp - (box.top + icon.top + icon.height / 2f)) / dp
    }

    @Test
    fun anIconElementIsCentredWithTheLineItSitsOn() {
        // hui-icon-element's host is the line its inline-flex ha-icon sits on: the card's 14 px strut on HA's 1.6 line
        // reaches about 6.5 CSS px under the icon, and translate(-50%, -50%) centres that box, so the icon sits about
        // 3.3 px above its `top`. The capture's sofa icon was 5 device px (1.5x) low without it.
        val big = card("""{"type": "icon", "icon": "mdi:sofa", "style": {"left": "100px", "top": "100px", "--mdc-icon-size": "40px"}}""")
        assertEquals(3.3f, iconRaise(big), 1f)
        val plain = card("""{"type": "icon", "icon": "mdi:sofa", "style": {"left": "100px", "top": "100px"}}""")
        assertEquals("a 24 px icon is still taller than the strut's top", 3.3f, iconRaise(plain), 1f)
        // A 10 px icon is shorter than the strut above the baseline (about 16 px): the box is the whole 22.4 px line,
        // the icon on its baseline, its middle about half a px above the box's.
        val small = card("""{"type": "icon", "icon": "mdi:sofa", "style": {"left": "100px", "top": "100px", "--mdc-icon-size": "10px"}}""")
        assertEquals(0.5f, iconRaise(small), 1f)
        val box = all(small).filterIsInstance<MdiIconView>().single().parent as View
        assertEquals("the line's height", 22.4f, box.height / dp, 1.5f)
        // The tap target is that whole box, as HA's hit test takes the host's rect.
        assertTrue(box.isClickable)
    }
}
