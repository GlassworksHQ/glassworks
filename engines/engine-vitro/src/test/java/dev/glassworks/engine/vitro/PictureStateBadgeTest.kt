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
    private var now = NOW

    @org.junit.After fun forget() {
        dev.glassworks.engine.vitro.data.HaDisplay.reset()
        VitroClock.reset()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun badges(elements: String): List<PictureStateBadge> {
        val ctx = testContext(activity, store, session = testSession(store, now = { now }))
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
        // Lines break only between words: "Hall", then "temperature", wider than the 63 px, cut with an ellipsis.
        assertEquals("Hall", badge.nameLines.first())
        assertEquals(true, badge.nameLines[1].startsWith("temp") && badge.nameLines[1].endsWith("…"))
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

    @Test
    fun theDefaultNameFollowsTheRegistrysLinksAndTalkBackReadsTheSame() {
        // #3414 review: a sensor named "Temperature" on the Kitchen device, not linked to it (next_name_part unset):
        // HA's formatEntityName draws "Temperature", not "Kitchen Temperature".
        dev.glassworks.engine.vitro.data.HaDisplay.applyDevices(org.json.JSONArray("""[{"id": "d-kitchen", "name": "Kitchen"}]"""))
        dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "sensor.kitchen", "di": "d-kitchen", "en": "Temperature"}]}"""))
        store.putLocal(EntityState("sensor.kitchen", "21", mapOf("friendly_name" to "Kitchen Temperature", "unit_of_measurement" to "°C")))
        val badge = badges("""{"type": "state-badge", "entity": "sensor.kitchen"}""").single()
        assertEquals("Temperature", badge.shown[3])
        assertEquals(true, badge.contentDescription.toString().startsWith("Temperature: "))
        // A word wider than the name's 63 px stays whole on one line, cut with an ellipsis as CSS does, never broken.
        assertEquals(1, badge.nameLines.size)
        assertEquals(true, badge.nameLines.single().endsWith("…"))
    }

    @Test
    fun aUnitSplitsEvenANonNumericStateAndMoneyIsItsAmountAndSymbol() {
        // #3414 review: HA's parts path runs whenever there's a unit; money is formatted as a currency.
        store.putLocal(EntityState("sensor.plug", "standby", mapOf("friendly_name" to "Plug", "unit_of_measurement" to "W")))
        store.putLocal(EntityState("sensor.cost", "12.5", mapOf("friendly_name" to "Cost", "unit_of_measurement" to "USD", "device_class" to "monetary")))
        val (plug, cost) = badges("""{"type": "state-badge", "entity": "sensor.plug"}, {"type": "state-badge", "entity": "sensor.cost"}""")
        assertEquals(listOf("standby", "W"), listOf(plug.shown[0], plug.shown[2]))
        assertEquals(listOf("12.50", "$"), listOf(cost.shown[0], cost.shown[2]))
    }

    @Test
    fun theMoonAZoneAndAPictureShowWhatHasDoes() {
        dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "sensor.moon_phase", "pl": "moon"}]}"""))
        store.putLocal(EntityState("sensor.moon_phase", "full_moon", mapOf("friendly_name" to "Moon")))
        store.putLocal(EntityState("person.sam", "Work", mapOf("friendly_name" to "Sam")))
        store.putLocal(EntityState("person.ana", "home", mapOf("friendly_name" to "Ana", "entity_picture" to "/api/image/ana.png")))
        val (moon, sam, ana) = badges("""
            {"type": "state-badge", "entity": "sensor.moon_phase"},
            {"type": "state-badge", "entity": "person.sam"},
            {"type": "state-badge", "entity": "person.ana"}""")
        assertEquals("the moon is an icon, never a value", null, moon.shown[0])
        assertNotNull(moon.shown[1])
        assertEquals("a zone's name is its label", "WORK", sam.shown[2])
        assertEquals("a picture: no icon and no value", listOf(null, null), ana.shown.take(2))
    }

    @Test
    fun aTimersTimeLeftCountsDownAndStopsWhenTheCardGoes() {
        VitroClock.freeze(now)
        val finishes = java.time.Instant.ofEpochMilli(NOW + 30_000L).toString()
        store.putLocal(EntityState("timer.tea", "active", mapOf("friendly_name" to "Tea", "remaining" to "0:00:30", "finishes_at" to finishes)))
        val badge = badges("""{"type": "state-badge", "entity": "timer.tea"}""").single()
        assertEquals("30", badge.shown[2])
        now = NOW + 5_000L
        VitroClock.freeze(now)
        idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("25", badge.shown[2])
        activity.setContentView(View(activity))
        now = NOW + 10_000L
        VitroClock.freeze(now)
        idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("no tick once detached", "25", badge.shown[2])
    }

    @Test
    fun aUnitBadgeReadsLeftToRightOnARightToLeftPage() {
        val previous = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(previous.copy(language = "he"), notify = false)
        try {
            store.putLocal(EntityState("sensor.t", "21", mapOf("friendly_name" to "T", "unit_of_measurement" to "°C")))
            store.putLocal(EntityState("person.sam", "home", mapOf("friendly_name" to "Sam")))
            val (unit, person) = badges("""{"type": "state-badge", "entity": "sensor.t"}, {"type": "state-badge", "entity": "person.sam"}""")
            assertEquals("has-unit_of_measurement: direction ltr", false, unit.rtl)
            assertEquals("else the page's", true, person.rtl)
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun aNewStateRedrawsTheBadge() {
        store.putLocal(EntityState("sensor.t", "21", mapOf("friendly_name" to "T", "unit_of_measurement" to "°C")))
        val badge = badges("""{"type": "state-badge", "entity": "sensor.t"}""").single()
        store.putLocal(EntityState("sensor.t", "unavailable", mapOf("friendly_name" to "T", "unit_of_measurement" to "°C")))
        idleMainLooper()
        assertEquals(listOf("—", null, "UNAVAI"), badge.shown.take(3).let { listOf(it[0], it[1], it[2]?.uppercase()) })
    }

    private companion object {
        /** 2026-11-12 10:08 UTC, on a whole minute. */
        const val NOW = 1_794_391_680_000L
    }
}
