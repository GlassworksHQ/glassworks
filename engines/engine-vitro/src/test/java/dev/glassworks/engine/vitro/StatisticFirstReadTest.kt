/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.StatisticCardView
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** January's statistic card has room for its number while it's read, so its unit doesn't jump there (#5498). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatisticFirstReadTest {
    private var open: FirstReadPage? = null

    private fun page(version: String? = "2027.1.0", density: Float = 1f, more: String = "", sections: Boolean = false): FirstReadPage {
        open?.close()
        val power = EntityState("sensor.power", "340", mapOf("friendly_name" to "Power", "unit_of_measurement" to "W"))
        return FirstReadPage(version, """{"type":"statistic","entity":"sensor.power","stat_type":"mean","period":{"calendar":{"period":"day"}}$more}""", density, states = listOf(power), sections = sections)
            .also { open = it }
    }

    @After fun close() { open?.close() }

    private val FirstReadPage.card get() = all().filterIsInstance<StatisticCardView>().single()
    private val FirstReadPage.value get() = card.standIn as TextView
    private val FirstReadPage.unit get() = all(card).filterIsInstance<TextView>().single { it.text.toString() == "W" }
    private val FirstReadPage.reads get() = subscriptions("recorder/statistic_during_period")
    private val FirstReadPage.waits get() = value.visibility == View.INVISIBLE
    private fun FirstReadPage.answer(mean: Any?) { reads.last().event(JSONObject().put("mean", mean ?: JSONObject.NULL)); idle() }

    @Test fun theUnitStaysPutForAThreeDigitNumberAtEveryDensity() {
        for (density in FirstReadPage.DENSITIES) for (sections in listOf(false, true)) {
            val p = page(density = density, sections = sections)
            assertTrue(p.waits)
            assertEquals("000", p.value.text.toString())
            assertTrue("the unit shows meanwhile", p.unit.isShown)
            val at = p.unit.left
            p.answer(888)
            assertFalse(p.waits)
            assertEquals("888", p.value.text.toString())
            assertEquals("at $density, sections $sections", at.toFloat(), p.unit.left.toFloat(), 1f)
            assertEquals("the card below: ${p.places}", 1, p.places.size)
        }
    }

    @Test fun theValueTakesTapsOnlyOnceShownAndTheUnitWorksThroughout() {
        val p = page()
        p.idle(600)
        p.touch(p.value)
        assertTrue(p.opened.isEmpty())
        p.touch(p.unit)
        assertEquals(listOf("sensor.power"), p.opened)
        p.answer(888)
        p.touch(p.value)
        assertEquals(listOf("sensor.power", "sensor.power"), p.opened)
    }

    @Test fun grayShapesComeAfterHalfASecondAndGoWithTheAnswer() {
        val p = page()
        p.idle(400)
        assertFalse(p.card.room.shows)
        p.idle(200)
        assertTrue(p.card.room.shows)
        p.answer(42)
        assertFalse(p.card.room.shows)
        p.idle(1_000)
        assertFalse(p.card.room.shows)
        assertEquals("one question", 1, p.reads.size)
    }

    @Test fun talkBackNeverReadsThePlaceholder() {
        val p = page()
        fun reached(v: View): List<View> = listOf(v) + ArrayList<View>().also(v::addChildrenForAccessibility).flatMap(::reached)
        fun said() = reached(p.card).flatMap { listOf(it.contentDescription, (it as? TextView)?.text) }.map { it.toString() }
        assertEquals("Power", p.card.contentDescription.toString())
        assertTrue("${said()}", said().none { "000" in it })
        p.answer(42)
        assertEquals("Power", p.card.contentDescription.toString())
        assertTrue("the number is reached once it's there: ${said()}", "42" in said())
    }

    @Test fun noValueIsAnAnswerToo() {
        val p = page()
        p.answer(null)
        assertFalse(p.waits)
        assertEquals("?", p.value.text.toString())
    }

    @Test fun anErrorEndsTheWait() {
        val p = page()
        p.idle(600)
        p.reads.single().failed(JSONObject().put("code", "home_assistant_error").put("message", "Busy"))
        p.idle()
        assertFalse(p.waits)
        assertFalse(p.card.room.shows)
        assertTrue(p.all(p.card).filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "Busy" })
    }

    @Test fun aLostConnectionKeepsWaiting() {
        val p = page()
        p.reads.single().failed(null)
        p.idle(600)
        assertTrue(p.waits)
        assertTrue(p.card.room.shows)
    }

    @Test fun theNextReadsLeaveTheNumberWhereItIs() {
        val p = page()
        p.answer(42)
        p.idle(5 * 60_000L + 100)
        assertEquals(2, p.reads.size)
        assertFalse(p.waits)
        assertEquals("42", p.value.text.toString())
        p.idle(600)
        assertFalse(p.card.room.shows)
    }

    @Test fun onTheEnergyPeriodItWaitsForThatToo() {
        val p = page(more = ""","energy_date_selection":true""")
        assertTrue(p.waits)
        p.idle(600)
        assertTrue(p.card.room.shows)
        assertEquals("nothing to read before the period is known", 0, p.reads.size)
    }

    @Test fun earlierReleasesLeaveThePlaceEmpty() {
        for (version in listOf("2026.12.4", null)) {
            val p = page(version)
            assertFalse("$version", p.waits)
            assertEquals("", p.value.text.toString())
            p.idle(600)
            assertFalse(p.card.room.shows)
            p.answer(42)
            assertEquals("42", p.value.text.toString())
        }
    }
}
