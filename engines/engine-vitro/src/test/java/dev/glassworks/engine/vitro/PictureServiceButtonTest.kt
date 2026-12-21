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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.util.concurrent.TimeUnit

/**
 * HA's picture-elements `service-button` (`hui-service-button-element` → `ha-call-service-button` →
 * `ha-progress-button`, frontend 20261125.5), drawn natively (#3332).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PictureServiceButtonTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val pending = mutableListOf<(Boolean) -> Unit>()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(elements: String): PictureElementsCardView {
        val ctx = testContext(activity, store, session = testSession(store,
            callServiceThen = { domain, service, data, target, done -> calls += "$domain.$service $data $target"; pending += done }))
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "/x.png", "elements": [$elements]}""")))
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
        assertFalse("no taps while it works", button.isEnabled)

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
}
