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
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.cards.PictureStateBadge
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
import org.junit.Rule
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
    @get:Rule val pictures = PictureLoads()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp get() = activity.resources.displayMetrics.density

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    // A camera with no picture gives the elements a floor plan without fetching a file.
    private fun card(elements: String): PictureElementsCardView {
        val ctx = testContext(activity, store)
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "camera_image": "camera.floor_plan", "elements": [$elements]}""")))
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
        // Styles Vitro doesn't draw yet, and a non-CSS color name on a label: HA theme names like `amber` aren't CSS colors.
        for (style in listOf(
            """"color": "amber"""",
            """"color": "hwb(120, 10%, 20%)"""",
            """"font-size": "1.5em"""",
            """"width": "50vw"""",
            """"width": "-10px"""",
            """"height": "calc(100% - 8px)"""",
            """"transform": "skewX(10deg)"""",
            """"transform": "matrix(1, 0, 0, 1, 0, 0)"""",
            """"transform": "translate3d(0px, 0px, 0px)"""",
            """"transform": "translate(10, 20)"""",
            """"transform": "scale(2, 1) rotate(45deg)"""",
            """"transform": "scaleX(2) rotate(15deg)"""",
        )) {
            assertNotNull(style, reason("""{"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%", $style}}"""))
        }
        // #3468: width, height, 2D non-shearing transforms, and state-icon color (which HA ignores) are native.
        for (style in listOf(
            """"width": "80px", "height": "40px"""",
            """"width": "50%", "height": "auto"""",
            """"transform": "none"""",
            """"transform": "translate(0px, 0px)"""",
            """"transform": "translate(-50%, -50%) rotate(-15deg)"""",
            """"transform": "translate(-50%, -50%) scale(1.5)"""",
            """"transform": "translate(-50%, -50%) rotate(45deg) scale(2, 1)"""",
            """"transform": "scale(-1, 1)"""",
            """"transform": "rotate(90deg) translate(10px, 0px)"""",
        )) {
            assertNull(style, reason("""{"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%", $style}}"""))
        }
        assertNull(reason("""{"type": "state-icon", "entity": "light.a", "style": {"left": "50%", "top": "50%", "color": "#ff0000"}}"""))
        assertNull(reason("""{"type": "state-icon", "entity": "light.a", "style": {"left": "50%", "top": "50%", "color": "red"}}"""))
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
        val label = all(card).filterIsInstance<TextView>().single().parent as View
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
        val label = all(card).filterIsInstance<TextView>().single().parent as View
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
        val element = label.parent as View
        val box = element.parent as View
        val line = label.paint.measureText(label.text.toString()) + label.paddingLeft + label.paddingRight
        assertTrue("wider than the card: ${label.width} vs ${box.width}", label.width > box.width)
        assertEquals(line, label.width.toFloat(), 2f)
        assertEquals(box.width / 2f, element.left + element.width / 2f, 1f)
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
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "camera_image": "camera.floor_plan", "elements": [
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

    @Test
    fun stateIconColorStyleIsAcceptedAndIgnoredLikeHa() {
        // #3468: HA's state-badge sets `:host { color: var(--state-icon-color); }` directly, so inline `style.color`
        // on `hui-state-icon-element` has no effect (verified in HA source and s1 capture).
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A", "rgb_color" to listOf(255, 120, 0), "brightness" to 255)))
        store.putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "B")))
        val card = card(
            """
            {"type": "state-icon", "entity": "light.a", "style": {"left": "30%", "top": "50%", "color": "#ff0000"}},
            {"type": "state-icon", "entity": "light.b", "state_color": false, "style": {"left": "60%", "top": "50%", "color": "#ff0000"}}
            """,
        )
        val (active, inactive) = all(card).filterIsInstance<MdiIconView>()
        val ctx = testContext(activity, store)
        assertEquals("active light keeps its RGB state color, not style.color", Color.rgb(255, 120, 0), active.tintColor)
        assertEquals("state_color: false keeps --state-icon-color, not style.color", ctx.theme.stateIconColor, inactive.tintColor)
    }

    @Test
    fun explicitWidthAndHeightSizeElementHostWhileKeepingInnerContentTopLeft() {
        // #3468: explicit width/height size the element host (px or % of floorplan), while state-label/state-icon keep
        // their natural content top-left aligned (not vertically centered inside a taller host), and service-button
        // shrinks-to-fit inside its explicit width (natural width when wider, wraps to min-content when narrower).
        store.putLocal(EntityState("sensor.t", "74", mapOf("unit_of_measurement" to "%")))
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        val card = card(
            """
            {"type": "state-label", "entity": "sensor.t", "style": {"left": "10px", "top": "20px", "width": "90px", "height": "60px", "transform": "none"}},
            {"type": "state-icon", "entity": "light.a", "style": {"left": "120px", "top": "20px", "width": "80px", "height": "60px", "transform": "none"}},
            {"type": "service-button", "title": "Lights off", "action": "light.turn_on", "style": {"left": "220px", "top": "20px", "width": "160px", "height": "60px", "transform": "none"}},
            {"type": "service-button", "title": "Lights off", "action": "light.turn_on", "style": {"left": "220px", "top": "100px", "width": "40px", "height": "60px", "transform": "none"}}
            """,
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val labelHost = floor.getChildAt(1)
        val label = all(labelHost).filterIsInstance<TextView>().single()
        assertEquals((90 * dp).toInt(), labelHost.width)
        assertEquals((60 * dp).toInt(), labelHost.height)
        assertEquals("transform: none anchors top-left at (10px, 20px)", (10 * dp).toInt(), labelHost.left)
        assertEquals((20 * dp).toInt(), labelHost.top)
        assertEquals("state-label stays top-aligned inside tall host", 0, label.top)
        assertTrue("state-label text keeps natural height instead of stretching to 60px", label.height < labelHost.height)

        val iconHost = floor.getChildAt(2)
        val icon = all(iconHost).filterIsInstance<MdiIconView>().single()
        val badge = icon.parent as View
        assertEquals((80 * dp).toInt(), iconHost.width)
        assertEquals((60 * dp).toInt(), iconHost.height)
        assertEquals("40px state-badge sits at top-left of 80x60 host", 0 to 0, badge.left to badge.top)
        assertEquals((40 * dp).toInt(), badge.width)

        val wideBtnHost = floor.getChildAt(3) as ViewGroup
        val wideBtn = wideBtnHost.getChildAt(0)
        assertEquals((160 * dp).toInt(), wideBtnHost.width)
        assertEquals((60 * dp).toInt(), wideBtnHost.height)
        assertTrue("wide service-button pill keeps natural width (${wideBtn.width} < ${wideBtnHost.width})", wideBtn.width < wideBtnHost.width)

        val narrowBtnHost = floor.getChildAt(4) as ViewGroup
        val narrowBtn = narrowBtnHost.getChildAt(0)
        assertEquals((40 * dp).toInt(), narrowBtnHost.width)
        assertTrue("narrow service-button pill wraps to min-content and overflows 40px host (${narrowBtn.width} > ${narrowBtnHost.width})", narrowBtn.width > narrowBtnHost.width)
    }

    @Test
    fun transformReplacesDefaultCenteringAndComposes2dAffineMatrix() {
        // #3468: explicit style.transform replaces HA's default translate(-50%, -50%), supports none / translate* /
        // rotate / scale* chains, and composes them as a 2D affine matrix about the element's center (50% 50%).
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        val card = card(
            """
            {"type": "state-label", "entity": "sensor.t", "style": {"left": "100px", "top": "50px", "transform": "none"}},
            {"type": "state-label", "entity": "sensor.t", "style": {"left": "100px", "top": "50px", "transform": "translate(-50%, -50%) rotate(-15deg)"}},
            {"type": "icon", "icon": "mdi:sofa", "style": {"left": "100px", "top": "50px", "transform": "translate(-50%, -50%) scale(1.5)"}},
            {"type": "icon", "icon": "mdi:sofa", "style": {"left": "100px", "top": "50px", "transform": "scale(-1, 1)"}},
            {"type": "icon", "icon": "mdi:sofa", "style": {"left": "100px", "top": "50px", "transform": "rotate(90deg) translate(10px, 0px)"}},
            {"type": "icon", "icon": "mdi:sofa", "style": {"left": "100px", "top": "50px", "transform": "translate(-50%, -50%) rotate(45deg) scale(2, 1)"}}
            """,
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup

        val none = floor.getChildAt(1)
        assertEquals("transform: none puts left at 100px", 100f * dp, none.left.toFloat(), 1f)
        assertEquals("transform: none puts top at 50px", 50f * dp, none.top.toFloat(), 1f)
        assertEquals(0f, none.rotation, 1e-3f)

        val rot = floor.getChildAt(2)
        assertEquals("centered X", 100f * dp, rot.left + rot.width / 2f, 1f)
        assertEquals("centered Y", 50f * dp, rot.top + rot.height / 2f, 1f)
        assertEquals(-15f, rot.rotation, 1e-2f)
        assertEquals(rot.width / 2f, rot.pivotX, 0.5f)
        assertEquals(rot.height / 2f, rot.pivotY, 0.5f)

        val scaled = floor.getChildAt(3)
        assertEquals(1.5f, scaled.scaleX, 1e-3f)
        assertEquals(1.5f, scaled.scaleY, 1e-3f)
        assertEquals(100f * dp, scaled.left + scaled.width / 2f, 1f)

        val flipped = floor.getChildAt(4)
        assertEquals(0f, flipped.rotation, 1e-3f)
        assertEquals(-1f, flipped.scaleX, 1e-3f)
        assertEquals(1f, flipped.scaleY, 1e-3f)

        // rotate(90deg) translate(10px, 0px): +10px along local X becomes +10px along parent Y!
        val composed = floor.getChildAt(5)
        assertEquals("rotated translation X = 0", 100f * dp, composed.left.toFloat(), 1f)
        assertEquals("rotated translation Y = +10px", 60f * dp, composed.top.toFloat(), 1f)
        assertEquals(90f, composed.rotation, 1e-2f)

        val rotScale = floor.getChildAt(6)
        assertEquals(45f, rotScale.rotation, 1e-2f)
        assertEquals(2f, rotScale.scaleX, 1e-2f)
        assertEquals(1f, rotScale.scaleY, 1e-2f)
    }

    @Test
    fun elementBoxPlacesContentOnRightInRtl() {
        store.putLocal(EntityState("sensor.t", "74", mapOf("unit_of_measurement" to "%")))
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        val prev = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "ar"), notify = false)
        try {
            val card = card(
                """
                {"type": "state-label", "entity": "sensor.t", "style": {"left": "10px", "top": "10px", "width": "140px", "transform": "none"}},
                {"type": "state-icon", "entity": "light.a", "style": {"left": "10px", "top": "50px", "width": "140px", "transform": "none"}},
                {"type": "icon", "icon": "mdi:home", "style": {"left": "10px", "top": "100px", "width": "140px", "transform": "none"}},
                {"type": "state-badge", "entity": "sensor.t", "style": {"left": "10px", "top": "140px", "width": "140px", "transform": "none"}},
                {"type": "service-button", "title": "Go", "action": "light.turn_on", "style": {"left": "10px", "top": "210px", "width": "140px", "transform": "none"}}
                """,
            )
            val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
            for (i in 1..5) {
                val box = floor.getChildAt(i) as ViewGroup
                val content = box.getChildAt(0)
                assertEquals("RTL element #$i aligns content to right edge of ElementBox", box.width, content.right)
                assertTrue("RTL element #$i is not at x=0", content.left > 0)
            }
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(prev, notify = false)
        }
    }

    @Test
    fun sizedStateLabelHitTestsOnlyItsTextIncludingOverflow() {
        store.putLocal(EntityState("sensor.t", "74", mapOf("unit_of_measurement" to "%")))
        val opened = mutableListOf<String>()
        val ctx = testContext(activity, store, session = testSession(store, openMoreInfo = { opened += it }))
        val card = PictureElementsCardView(
            ctx,
            LovelaceParser.parseCard(JSONObject(
                """{"type": "picture-elements", "camera_image": "camera.floor_plan", "elements": [
                    {"type": "state-label", "entity": "sensor.t", "title": "Percent", "style": {"left": "0px", "top": "10px", "width": "100%", "transform": "none"}},
                    {"type": "state-label", "entity": "sensor.t", "prefix": "Long overflow ", "style": {"left": "10px", "top": "70px", "width": "24px", "transform": "none"}},
                    {"type": "image", "image_entity": "image.overlay", "tap_action": {"action": "none"}, "hold_action": {"action": "none"}, "style": {"left": "0px", "top": "60px", "width": "100%", "height": "60px", "transform": "none"}},
                    {"type": "service-button", "title": "Lights off", "action": "light.turn_off", "style": {"left": "10px", "top": "130px", "width": "140px", "transform": "none"}}
                ]}""",
            )),
        )
        activity.setContentView(card)
        idleMainLooper()
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        fun tap(xDp: Float, yDp: Float): Boolean {
            opened.clear()
            val at = IntArray(2).also { floor.getLocationInWindow(it) }
            val x = at[0] + xDp * dp
            val y = at[1] + yDp * dp
            val t = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val e = android.view.MotionEvent.obtain(t, t + 40, action, x, y, 0)
                card.rootView.dispatchTouchEvent(e)
                e.recycle()
            }
            idleMainLooper()
            return opened == listOf("sensor.t")
        }
        assertTrue("width: 100% label takes taps on its text", tap(20f, 25f))
        assertFalse("width: 100% label ignores taps outside its text", tap(250f, 25f))
        assertFalse("an image over the label holds the tap, though it has no action (HA's _resolveGesture)", tap(80f, 85f))
        floor.removeViewAt(3)
        assertTrue("narrow label takes taps on overflowing text", tap(80f, 85f))

        // TalkBack one-stop check: ElementBox around a sized label or service-button has no duplicate contentDescription.
        val labelBox = floor.getChildAt(1) as ViewGroup
        assertNull("sized state-label ElementBox has no duplicate contentDescription", labelBox.contentDescription)
        assertEquals("Percent", labelBox.getChildAt(0).contentDescription)
        val btnBox = floor.getChildAt(3) as ViewGroup
        assertNull("sized service-button ElementBox has no duplicate contentDescription", btnBox.contentDescription)
    }

    private fun checkHalfOpacity(element: View) {
        val floor = element.parent as ViewGroup
        val image = android.graphics.Bitmap.createBitmap(floor.width, floor.height, android.graphics.Bitmap.Config.ARGB_8888)
        val x = element.left + element.width / 2
        val y = element.top + element.height / 2
        fun draw(color: Int): Int {
            element.foreground = android.graphics.drawable.ColorDrawable(color)
            image.eraseColor(Color.BLACK)
            floor.draw(android.graphics.Canvas(image))
            return Color.red(image.getPixel(x, y))
        }
        assertEquals("group opacity is applied once", 128f, (draw(Color.WHITE) - draw(Color.BLACK)).toFloat(), 1f)
        image.recycle()
    }

    @Test
    fun translucentOversizedStateIconRecordsNewTint() {
        store.putLocal(EntityState("light.a", "off", emptyMap()))
        val card = card("""{"type":"state-icon","entity":"light.a","style":{"left":"50%","top":"50%","opacity":0.5,"--mdc-icon-size":"64px"}}""")
        val icon = all(card).filterIsInstance<MdiIconView>().single()
        val halo = icon.parent as View
        assertTrue(icon.width > halo.width)
        checkHalfOpacity(halo)
        var drawn: Int? = null
        icon.foreground = object : android.graphics.drawable.ColorDrawable() {
            override fun draw(canvas: android.graphics.Canvas) {
                if (canvas.isHardwareAccelerated) drawn = icon.tintColor
            }
        }
        hardwareFrame(card)
        val off = icon.tintColor
        assertEquals(off, drawn)
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        hardwareFrame(card)
        assertNotEquals(off, icon.tintColor)
        assertEquals("the icon records its new tint inside the translucent badge", icon.tintColor, drawn)
    }

    @Test
    fun translucentBadgeWithOverflowRecordsNewReading() {
        fun reading(value: String) = store.putLocal(EntityState("sensor.t", value, mapOf("unit_of_measurement" to "%")))
        reading("74")
        val card = card("""{"type":"state-badge","entity":"sensor.t","name":null,"style":{"left":"50%","top":"50%","opacity":0.5}}""")
        val badge = all(card).filterIsInstance<PictureStateBadge>().single()
        assertTrue(badge.visualBottomPx > badge.height)
        checkHalfOpacity(badge)
        var drawn: String? = null
        badge.foreground = object : android.graphics.drawable.ColorDrawable() {
            override fun draw(canvas: android.graphics.Canvas) {
                if (canvas.isHardwareAccelerated) drawn = badge.shown.first()
            }
        }
        hardwareFrame(card)
        assertEquals("74", drawn)
        val node = View::class.java.getDeclaredField("mRenderNode").apply { isAccessible = true }
        val recorded = (node.get(badge) as android.graphics.RenderNode).hasDisplayList()
        // A late entity picture invalidates just the badge, without a layout pass.
        drawn = null
        badge.invalidate()
        hardwareFrame(card, idle = false) {
            assertTrue("a late picture needs a live badge or a freshly recorded floor",
                recorded || (badge.parent as View).isInvalidated())
        }
        assertEquals("the badge drew after an invalidate without layout", "74", drawn)
        reading("75")
        hardwareFrame(card) {
            // A display list created only on the second frame cannot update an inlined first frame.
            assertTrue("the first frame must reference the badge or the floor must record again",
                recorded || (badge.parent as View).isInvalidated())
        }
        assertEquals("75", badge.shown.first())
        assertEquals("the new reading was drawn on the hardware canvas", "75", drawn)
    }

    @Test
    fun translucentNamelessStateBadgeDoesNotClipLabelPillBelowCircle() {
        store.putLocal(EntityState("sensor.t", "74", mapOf("unit_of_measurement" to "%", "friendly_name" to "Temp")))
        val card = card(
            """{"type": "state-badge", "entity": "sensor.t", "name": null, "style": {"left": "100px", "top": "80px", "opacity": 0.5}}""",
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val badge = floor.getChildAt(1)
        val out = android.graphics.Bitmap.createBitmap(floor.width, floor.height, android.graphics.Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.BLACK)
        floor.draw(android.graphics.Canvas(out))
        // Nameless badge height is 56.7*dp; label pill bottom extends to 65.1*dp (8.4*dp below badge.bottom).
        val pillY = badge.bottom + (4 * dp).toInt()
        val px = out.getPixel(badge.left + badge.width / 2, pillY)
        assertTrue("translucent nameless badge label pill below circle is not clipped (red=${Color.red(px)})", Color.red(px) > 60)
    }
}
