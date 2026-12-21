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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * HA's picture-elements element styles Vitro draws (#3335): a left/top in px or any %, `opacity`, `--mdc-icon-size`
 * on icons, `color` on icons and state labels, a state label's `font-size`, and a state icon's `state_color: false`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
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
        // Styles Vitro doesn't draw yet, and a color name: CSS's red isn't HA's.
        for (style in listOf(""""transform": "scale(2)"""", """"width": "50%"""", """"color": "red"""", """"font-size": "1.5em"""")) {
            assertNotNull(style, reason("""{"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%", $style}}"""))
        }
        // A state icon's own color comes from its state badge: its `color` style changes nothing, and isn't claimed.
        assertNotNull(reason("""{"type": "state-icon", "entity": "light.a", "style": {"left": "50%", "top": "50%", "color": "#ff0000"}}"""))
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
}
