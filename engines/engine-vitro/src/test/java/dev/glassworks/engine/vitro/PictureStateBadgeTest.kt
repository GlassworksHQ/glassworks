package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.cards.PictureStateBadge
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import kotlin.math.ceil

/**
 * HA's picture-elements `state-badge` (`hui-state-badge-element` → `ha-state-label-badge show-name` →
 * `ha-label-badge`, frontend 20261125.5), drawn natively (#3331).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PictureStateBadgeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun badges(elements: String): List<PictureStateBadge> {
        val ctx = testContext(activity, store)
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "/x.png", "elements": [$elements]}""")))
        activity.setContentView(card)
        idleMainLooper()
        return all(card).filterIsInstance<PictureStateBadge>()
    }

    private fun reason(element: String) = WebFallback.cardReason(LovelaceParser.parseCard(JSONObject(
        """{"type": "picture-elements", "image": "/x.png", "elements": [$element]}""")))

    @Test
    fun aStateBadgeWithAnEntityIsDrawnNatively() {
        assertNull(reason("""{"type": "state-badge", "entity": "sensor.t", "name": "Hall", "style": {"left": "50%", "top": "50%"}}"""))
        // HA's setConfig throws without an entity: its error, not a badge.
        assertNotNull(reason("""{"type": "state-badge", "style": {"left": "50%", "top": "50%"}}"""))
    }

    @Test
    fun aSensorShowsItsValueInTheBadgeItsUnitOnTheLabelAndItsNameUnder() {
        store.putLocal(EntityState("sensor.t", "21.5", mapOf("friendly_name" to "Hall temperature", "unit_of_measurement" to "°C")))
        val badge = badges("""{"type": "state-badge", "entity": "sensor.t"}""").single()
        // The unit keeps its case (`has-unit_of_measurement`).
        assertEquals(listOf("21.5", null, "°C", "Hall temperature"), badge.shown)
        // 5em of the name's 12.6 px wide; the badge 56.7 px tall, then the name 12.6 px under it.
        val dp = activity.resources.displayMetrics.density
        assertEquals(ceil(63 * dp).toInt(), badge.measuredWidth)
        assertEquals(true, badge.measuredHeight > ceil((56.7f + 12.6f) * dp).toInt())
    }

    @Test
    fun iconDomainsShowTheirIconAndUnavailableShowsItsShortWord() {
        store.putLocal(EntityState("binary_sensor.door", "on", mapOf("friendly_name" to "Door", "device_class" to "door")))
        store.putLocal(EntityState("person.sam", "home", mapOf("friendly_name" to "Sam")))
        store.putLocal(EntityState("switch.fan", "unavailable", mapOf("friendly_name" to "Fan")))
        val (door, sam, fan) = badges("""
            {"type": "state-badge", "entity": "binary_sensor.door", "name": null},
            {"type": "state-badge", "entity": "person.sam", "name": "Sam"},
            {"type": "state-badge", "entity": "switch.fan"}""")
        assertEquals(null, door.shown[0])
        assertNotNull(door.shown[1])
        assertEquals(null, door.shown[2])
        assertEquals("a null name draws none", "", door.shown[3])
        assertEquals(listOf(null, "HOME"), listOf(sam.shown[0], sam.shown[2]))
        assertEquals(listOf("—", null, "UNAVAI"), fan.shown.take(3))
    }

    @Test
    fun aBadgeWhoseEntityIsGoneIsHasWarningIcon() {
        store.markSnapshot(emptySet())
        val badge = badges("""{"type": "state-badge", "entity": "sensor.gone"}""").single()
        val dp = activity.resources.displayMetrics.density
        assertEquals((24 * dp).toInt(), badge.measuredWidth)
    }
}
