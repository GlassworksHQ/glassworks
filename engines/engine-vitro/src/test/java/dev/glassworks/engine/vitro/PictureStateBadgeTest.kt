/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.cards.PictureStateBadge
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CSS_TEXT_FLAGS
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.ui.Inter
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
import kotlin.math.ceil

/**
 * HA's picture-elements `state-badge` (`hui-state-badge-element` → `ha-state-label-badge show-name` →
 * `ha-label-badge`, frontend 20261125.5), drawn natively (#3331).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PictureStateBadgeTest {
    @get:Rule val pictures = PictureLoads(awaitPictures = true)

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
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "camera_image": "camera.floor_plan", "elements": [$elements]}""")))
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

    /** HA's badge is 1.5em of `--ha-font-size-m`, and its ring, label and name em of that. Only a long value has a variable of its own (#4804). */
    @Test
    fun theWholeBadgeFollowsThePagesTextSize() {
        store.putLocal(EntityState("sensor.t", "21.5", mapOf("friendly_name" to "Hall", "unit_of_measurement" to "°C")))
        store.putLocal(EntityState("sensor.long", "1234.5", mapOf("friendly_name" to "Hall north wall", "unit_of_measurement" to "kilowatt")))
        val settings = listOf(
            Triple(emptyMap(), 1f, 10f), Triple(mapOf("ha-font-size-scale" to "1.25"), 1.25f, 12.5f),
            Triple(mapOf("ha-font-size-m" to "20px"), 20f / 14f, 10f), Triple(mapOf("ha-font-size-xs" to "14px"), 1f, 14f),
        )
        for (dpi in listOf(160, 213, 240, 320, 420)) for ((vars, em, xs) in settings) {
            org.robolectric.RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val ctx = testContext(controller.get(), store, theme = testTheme().copy(vars = vars), session = testSession(store, now = { now }))
                for ((id, value) in listOf("sensor.t" to 18.9f * em, "sensor.long" to xs)) {
                    val at = "$id, $dpi dpi, $vars"
                    val badge = PictureStateBadge(ctx, JSONObject("""{"type": "state-badge", "entity": "$id"}""")).also { it.bind(store[id], gone = false) }
                    badge.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    badge.layout(0, 0, badge.measuredWidth, badge.measuredHeight)
                    badge.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(badge.width, badge.height, android.graphics.Bitmap.Config.ARGB_8888)))
                    assertEquals(at, 63f * em * ctx.dp, badge.width.toFloat(), 1f)
                    val label = if (id == "sensor.long") 10.5f * 0.9f else 10.5f
                    assertEquals(at, listOf(12.6f * em, value, label * em).map { Math.round(it * ctx.dp * 100) }, badge.textPaints.map { Math.round(it.textSize * 100) })
                    val lines = badge.nameLines.size
                    assertEquals(at, if (id == "sensor.long") 2 else 1, lines)
                    val name = badge.nameLayout!!
                    assertEquals("$at: the name's text", 12.6f * em * ctx.dp, name.paint.textSize, 0.05f)
                    // The browser's `line-height: normal`, which is taller than Android's line.
                    val line = name.paint.let { p -> p.fontMetrics.let { CssLineBoxSpan.normalLine(-it.ascent, it.descent, p.textSize, p.typeface) } }[0]
                    assertEquals("$at: the ring, 1em and the name's lines", (56.7f + 12.6f) * em * ctx.dp + lines * line, badge.height.toFloat(), 1.01f)
                }
            }
        }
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
    fun moneyFollowsTheNumberFormatAndAStateThatIsNoNumberHasNoCurrency() {
        // #3414 review: HA's formatNumberToParts formats with numberFormatToLocale, not the language: decimal_comma is
        // "de"'s 12,50. A state that isn't a number is one literal part, so it's the value and there's no unit.
        val previous = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(previous.copy(language = "en", numberFormat = "decimal_comma"), notify = false)
        try {
            store.putLocal(EntityState("sensor.cost", "12.5", mapOf("friendly_name" to "Cost", "unit_of_measurement" to "USD", "device_class" to "monetary")))
            store.putLocal(EntityState("sensor.na", "n/a", mapOf("friendly_name" to "Bill", "unit_of_measurement" to "USD", "device_class" to "monetary")))
            val (cost, na) = badges("""{"type": "state-badge", "entity": "sensor.cost"}, {"type": "state-badge", "entity": "sensor.na"}""")
            assertEquals(listOf("12,50", "$"), listOf(cost.shown[0], cost.shown[2]))
            assertEquals(listOf("n/a", null), listOf(na.shown[0], na.shown[2]))
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun moneyRoundsToTwoDecimalsTakesALowerCaseCodeAndDropsInfinity() {
        // #3414 review: HA's getDefaultFormatOptions caps the fraction at 2 whatever the locale's own currency has (en-KW
        // formats its dinar with 3), Intl takes "usd" as USD, and MONETARY_TYPE_MAP has no "infinity" part, so Infinity
        // shows only its currency.
        val previous = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(previous.copy(language = "en-KW", numberFormat = "language"), notify = false)
        try {
            store.putLocal(EntityState("sensor.cost", "12.345", mapOf("friendly_name" to "Cost", "unit_of_measurement" to "USD", "device_class" to "monetary")))
            store.putLocal(EntityState("sensor.low", "12.5", mapOf("friendly_name" to "Low", "unit_of_measurement" to "usd", "device_class" to "monetary")))
            store.putLocal(EntityState("sensor.inf", "Infinity", mapOf("friendly_name" to "Inf", "unit_of_measurement" to "USD", "device_class" to "monetary")))
            val (cost, low, inf) = badges(
                """{"type": "state-badge", "entity": "sensor.cost"}, {"type": "state-badge", "entity": "sensor.low"}, """ +
                    """{"type": "state-badge", "entity": "sensor.inf"}""",
            )
            assertEquals(listOf("12.35", "$"), listOf(cost.shown[0], cost.shown[2]))
            assertEquals(listOf("12.50", "$"), listOf(low.shown[0], low.shown[2]))
            assertEquals(listOf("", "$"), listOf(inf.shown[0], inf.shown[2]))
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun anUnavailableBinarySensorIsAnEmptyCircleWithItsShortWord() {
        // Codacy's #3414 thread: _computeShowIcon is false while unavailable (ha-state-label-badge.ts:209-210), and
        // _computeValue is null for an icon domain (183-184) before its unavailable check (193).
        store.putLocal(EntityState("binary_sensor.door", "unavailable", mapOf("friendly_name" to "Door", "device_class" to "door")))
        val door = badges("""{"type": "state-badge", "entity": "binary_sensor.door"}""").single()
        assertEquals(listOf(null, null, "UNAVAI"), door.shown.take(3))
    }

    @Test
    fun aNameLinkedToItsDevicePutsTheDeviceFirst() {
        // `np: device`: the registry links the entity's name to its device's, so formatEntityName joins them.
        dev.glassworks.engine.vitro.data.HaDisplay.applyDevices(org.json.JSONArray("""[{"id": "d-kitchen", "name": "Kitchen"}]"""))
        dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "sensor.kitchen_t", "di": "d-kitchen", "en": "Temp", "np": "device"}]}"""))
        store.putLocal(EntityState("sensor.kitchen_t", "21", mapOf("friendly_name" to "Kitchen Temp", "unit_of_measurement" to "°C")))
        val badge = badges("""{"type": "state-badge", "entity": "sensor.kitchen_t"}""").single()
        assertEquals("Kitchen Temp", badge.shown[3])
        assertEquals(true, badge.contentDescription.toString().startsWith("Kitchen Temp: "))
    }

    @Test
    fun theMoonAZoneAndAPictureShowWhatHasDoes() {
        dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "sensor.moon_phase", "pl": "moon"}]}"""))
        store.putLocal(EntityState("sensor.moon_phase", "full_moon", mapOf("friendly_name" to "Moon")))
        store.putLocal(EntityState("person.sam", "Work", mapOf("friendly_name" to "Sam")))
        store.putLocal(EntityState("person.ana", "home", mapOf("friendly_name" to "Ana", "entity_picture" to "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg==")))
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
        val parent = badge.parent as View
        parent.visibility = View.GONE
        now = NOW + 8_000L
        VitroClock.freeze(now)
        idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("no tick in a hidden view", "25", badge.shown[2])
        parent.visibility = View.VISIBLE
        assertEquals("catch up before the next draw", "22", badge.shown[2])
        activity.setContentView(View(activity))
        now = NOW + 10_000L
        VitroClock.freeze(now)
        idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("no tick once detached", "22", badge.shown[2])
    }

    /** The badge stays visible to Android under the screensaver and far down the page: its card says when it waits. */
    private fun timerRestsWhile(wait: (PictureElementsCardView, Boolean) -> Unit) {
        VitroClock.freeze(now)
        val finishes = java.time.Instant.ofEpochMilli(NOW + 30_000L).toString()
        store.putLocal(EntityState("timer.tea", "active", mapOf("friendly_name" to "Tea", "remaining" to "0:00:30", "finishes_at" to finishes)))
        val badge = badges("""{"type": "state-badge", "entity": "timer.tea"}""").single()
        val card = generateSequence(badge.parent) { it.parent }.filterIsInstance<PictureElementsCardView>().first()
        assertEquals("30", badge.shown[2])
        wait(card, true)
        now = NOW + 8_000L
        VitroClock.freeze(now)
        idleMainLooper(8, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("no tick while it waits", "30", badge.shown[2])
        assertTrue(org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).nextScheduledTaskTime.isZero)
        wait(card, false)
        assertEquals("right before the next draw", "22", badge.shown[2])
        now = NOW + 9_000L
        VitroClock.freeze(now)
        idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("and it goes on", "21", badge.shown[2])
    }

    @Test
    fun aTimerRestsUnderTheScreensaver() = timerRestsWhile { card, waits -> dev.glassworks.engine.vitro.ui.setWaiting(card, waits) }

    @Test
    fun aTimerRestsWhileItsCardIsScrolledFarAway() = timerRestsWhile { card, waits -> card.setCulled(waits) }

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
    fun aMixedNameIsOrderedInTheBadgesDirection() {
        // #3414 review: the name is one paragraph in the badge's direction. "אב Hi" starts with Hebrew: on a right-to-left
        // badge the Hebrew word sits right of "Hi"; on a unit badge (left to right) it sits left of it.
        val previous = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(previous.copy(language = "he"), notify = false)
        try {
            store.putLocal(EntityState("sensor.t", "21", mapOf("friendly_name" to "T", "unit_of_measurement" to "°C")))
            store.putLocal(EntityState("person.sam", "home", mapOf("friendly_name" to "Sam")))
            val (unit, person) = badges("""
                {"type": "state-badge", "entity": "sensor.t", "name": "אב Hi"},
                {"type": "state-badge", "entity": "person.sam", "name": "אב Hi"}""")
            fun hebrewRightOfLatin(b: PictureStateBadge): Boolean {
                val layout = b.nameLayout!!
                val text = layout.text.toString()
                assertEquals(1, layout.lineCount)
                return layout.getPrimaryHorizontal(text.indexOf('א')) > layout.getPrimaryHorizontal(text.indexOf('H'))
            }
            assertEquals("right to left: Hebrew first, on the right", true, hebrewRightOfLatin(person))
            assertEquals("left to right: Hebrew first, on the left", false, hebrewRightOfLatin(unit))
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
        assertEquals("with a unit the label keeps HA's case", listOf("—", null, "Unavai"), badge.shown.take(3))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun theBadgeDrawsItsNameUnhintedAtFractionalS1Density() {
        // #3414 device shard 3: at S1's 1.5x density, the 12.6 px name is 18.9 px. Hinted, Skia drew the badge's
        // names 6-8% narrower and 7-9% heavier than GeckoView's unhinted Roboto.
        store.putLocal(EntityState("sensor.ink", "74", mapOf("friendly_name" to "Office Printer Black ink", "unit_of_measurement" to "%")))
        val badge = badges("""{"type": "state-badge", "entity": "sensor.ink"}""").single()
        val layout = requireNotNull(badge.nameLayout)
        val paint = layout.paint
        for (p in badge.textPaints) {
            assertEquals("badge paint uses CSS linear + subpixel flags", CSS_TEXT_FLAGS, p.flags and CSS_TEXT_FLAGS)
            assertEquals("badge paint disables hinting", Paint.HINTING_OFF, p.hinting)
        }
        val unhinted = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12.6f * 1.5f
            cssTypeface = VitroFonts.typeface(activity, Inter.REGULAR, 12.6f)
            isElegantTextHeight = false
        }
        val expected = android.text.StaticLayout.Builder.obtain("Black ink", 0, 9, unhinted, 200).build().getLineWidth(0)
        assertEquals("Black ink width matches unhinted Roboto", expected, layout.getLineWidth(2), 0.1f)
        assertEquals("name paint keeps primary metrics for StaticLayout", false, paint.isElegantTextHeight)
        // Line spacing uses fontMetricsInt (matching StaticLayout's own integer ascent/descent), so each line matches
        // GeckoView's normalLine (25 px at 1.5x, not 26 px) and a 3-line name doesn't grow 2 px into neighbours.
        assertEquals("line step matches GeckoView normalLine at 1.5x", 25, layout.getLineBaseline(1) - layout.getLineBaseline(0))
        // Layout width uses ceil(63 * 1.5) = 95 px (matching measuredWidth), not toInt() = 94 px.
        assertEquals("name layout width is ceil(63 * 1.5)", 95, layout.width)
    }

    private companion object {
        /** 2026-11-12 10:08 UTC, on a whole minute. */
        const val NOW = 1_794_391_680_000L
    }
}
