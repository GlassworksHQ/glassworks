/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.LogbookWindow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rows a logbook card keeps: [LogbookWindow] with an hour and room for four, at whole seconds. */
class LogbookWindowTest {
    private val window = LogbookWindow(1.0, limit = 4)

    private fun events(at: List<Int>) = JSONArray(at.map { JSONObject().put("when", it).put("message", "$it") })
    private fun take(vararg at: Int, now: Int) = window.take(window.read(events(at.toList())), now.toDouble())
    private val shown get() = window.rows?.map { it.whenSec.toInt() }

    @Test fun theNewestStayAndTheRestAreCut() {
        assertNull(shown)
        take(1, 2, 3, 4, now = 10)
        assertEquals(listOf(4, 3, 2, 1), shown)
        assertFalse(window.cut)
        take(5, now = 10)
        assertEquals(listOf(5, 4, 3, 2), shown)
        assertTrue(window.cut)
    }

    @Test fun aMessageWithMoreThanFitIsReadFromItsNewestRow() {
        val chunk = window.read(events(listOf(1, 2, 3, 4, 5, 6)))
        assertEquals(listOf(3, 4, 5, 6), chunk.rows.map { it.whenSec.toInt() })
        window.take(chunk, 10.0)
        assertTrue(window.cut)
    }

    @Test fun nothingIsLeftOutOnceTheOldestKeptHasExpired() {
        take(1, 2, 3, 4, 5, now = 10)
        assertTrue(window.cut)
        take(3700, now = 3700)
        assertEquals(listOf(3700), shown)
        assertFalse("the ones cut were older still", window.cut)
    }

    @Test fun anEmptyMessageChangesNothing() {
        assertTrue("the first says there's nothing", take(now = 10))
        take(1, now = 10)
        assertFalse("nothing to draw again", take(now = 9_000))
        assertEquals(listOf(1), shown)
    }

    @Test fun olderHistoryGoesUnderTheRowsThere() {
        take(5, 6, now = 10)
        take(1, 2, now = 10)
        assertEquals(listOf(6, 5, 2, 1), shown)
    }

    @Test fun emptyMessagesDoNotPileUpWhileTheListIsScrolled() {
        window.live(false, 100.0)
        repeat(1_000) { take(now = 100) }
        assertEquals("one says that the card has loaded", 1, window.held)
        assertTrue(window.live(true, 100.0))
        assertEquals(emptyList<Int>(), shown)
        window.live(false, 100.0)
        repeat(1_000) { take(now = 100) }
        assertEquals(0, window.held)
        take(1, now = 100)
        take(now = 100)
        assertEquals(1, window.held)
        assertTrue(window.live(true, 100.0))
        assertEquals(listOf(1), shown)
    }

    @Test fun rowsWaitWhileTheListIsScrolledButNoMoreThanFit() {
        take(1, 2, now = 100)
        window.live(false, 100.0)
        for (i in 3..50) assertFalse(take(i, now = 100))
        assertEquals(listOf(2, 1), shown)
        assertTrue(window.live(true, 100.0))
        assertEquals(listOf(50, 49, 48, 47), shown)
        assertTrue(window.cut)
        window.live(false, 100.0)
        take(48, 52, now = 100)
        take(51, now = 100)
        window.live(true, 100.0)
        assertEquals("by their time, whichever message they came in", listOf(52, 51, 50, 49), shown)
        assertFalse("nothing waited", window.live(true, 100.0))
    }

    @Test fun aStateFilterCountsOnlyItsRowsTowardTheLimit() {
        val some = LogbookWindow(1.0, limit = 2, states = setOf("on"))
        fun row(at: Int, state: String?) = JSONObject().put("when", at).put("state", state ?: JSONObject.NULL)
        val chunk = some.read(JSONArray(listOf(row(1, "on"), row(2, "on"), row(3, "off"), row(4, null), row(5, "On"))))
        assertEquals("a row without a state has none of them", listOf(1, 2), chunk.rows.map { it.whenSec.toInt() })
        assertFalse(chunk.cut)
        assertTrue(some.read(JSONArray(listOf(row(1, "on"), row(2, "on"), row(3, "on")))).cut)
    }
}
