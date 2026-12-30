/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The panel's copy of Home Assistant's `localStorage` (#881): kept across app starts, one origin, no credentials. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HaPageStorageTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val ha = "http://homeassistant.local:8123"

    @Test
    fun theCopyOutlivesTheAppAndIsOnlyForItsOrigin() {
        assertTrue(HaPageStorage.of(app).put("$ha/lovelace/0?external_auth=1", """{"thc_snooze":"{\"h_1\":99}","dockedSidebar":"\"always_hidden\""}"""))
        // The next app start: a new instance over the same preferences.
        val again = HaPageStorage(app.getSharedPreferences("ha_page_storage", Context.MODE_PRIVATE))
        val items = again.items("$ha/")!!
        assertEquals("""{"h_1":99}""", items.getString("thc_snooze"))
        assertEquals("\"always_hidden\"", items.getString("dockedSidebar"))
        assertNull("another Home Assistant has no copy", again.items("http://192.0.2.10:8123"))
        assertNull(again.items(null))
    }

    @Test
    fun reportsAreKeptInTheOrderTheyCame() {
        repeat(50) { HaPageStorage.putLater(app, ha, """{"n":"$it"}""") }
        HaPageStorage.putLater(app, ha, """{"n":"last"}""")
        finishPageWrites()
        assertEquals("last", HaPageStorage.of(app).items(ha)!!.getString("n"))
    }

    @After
    fun reopen() {
        HaPageStorage.closed = false // a reset's clear() closes it until the process ends: each test starts open
    }

    /** A factory reset clears the copy, and the page still open behind it can't write it back before the restart. */
    @Test
    fun afterTheResetClearsTheCopyLateReportsAreDropped() {
        val s = HaPageStorage.of(app)
        assertTrue(s.put(ha, """{"a":"1"}"""))
        // Reports queued before the reset run first, and the clear still wins.
        repeat(20) { HaPageStorage.putLater(app, ha, """{"n":"$it"}""") }
        assertTrue(s.clear())
        assertNull(s.items(ha))
        // A report after the reset, as the page goes away or on its 5 s check, keeps nothing.
        HaPageStorage.putLater(app, ha, """{"late":"1"}""")
        finishPageWrites()
        assertNull(s.items(ha))
        assertTrue(app.getSharedPreferences("ha_page_storage", Context.MODE_PRIVATE).all.isEmpty())
    }

    /** What a card outside the page kept outlives the page's next report, per origin, and goes with a reset. */
    @Test
    fun whatAnEarlierVersionKeptForACardIsHandedOverOnce() {
        val s = HaPageStorage.of(app)
        s.put(ha, """{"period":"this_month"}""")
        app.getSharedPreferences("ha_page_storage", Context.MODE_PRIVATE).edit().putString("kept:$ha/period", "yesterday").commit()
        val got = ArrayList<String>()
        s.moveKept("http://192.0.2.10:8123", "period") { got += it; true }
        assertEquals("another Home Assistant's", emptyList<String>(), got)
        s.moveKept(ha, "period") { got += it; false }
        runCatching { s.moveKept(ha, "period") { got += it; error("the app went in the middle") } }
        assertEquals("not saved: it stays for the next time", listOf("yesterday", "yesterday"), got)
        repeat(2) { s.moveKept("$ha/lovelace/0", "period") { got += it; true } }
        assertEquals("saved: handed over once", 3, got.size)
        assertEquals("the page's own item is as the page has it", "this_month", s.items(ha)!!.getString("period"))
    }

    /** #4057: a pick on the page and one on the panel are told apart by their times. */
    @Test
    fun anItemThatChangedHasTheTimeItWasSeen() {
        val s = HaPageStorage.of(app)
        s.put(ha, """{"period":"today","shape":"bar"}""", at = 100)
        assertNull("it may have been so for a year", s.changedAt(ha, "period"))
        s.put(ha, """{"period":"this_week","shape":"bar"}""", at = 200)
        s.put(ha, """{"period":"this_week","shape":"bar","new":"1"}""", at = 300)
        assertEquals(listOf<Long?>(200, null, 300), listOf("period", "shape", "new").map { s.changedAt(ha, it) })
        s.put(ha, """{"shape":"bar"}""", at = 400)
        assertNull(s.changedAt(ha, "period"))
        s.put(ha, """{"period":"this_week","shape":"bar"}""", at = 500)
        assertEquals("gone and back", 500L, s.changedAt(ha, "period"))
        s.put("http://192.0.2.10:8123", """{"period":"today"}""", at = 600)
        assertNull("another Home Assistant's", s.changedAt(ha, "period"))
        assertNull(s.changedAt("http://192.0.2.10:8123", "period"))
    }

    /** #4057: folding the sidebar wrote back the whole copy it had read, over a report that came in between. */
    @Test
    fun oneChangedItemLeavesTheRestAsTheLastReportHadIt() {
        val s = HaPageStorage.of(app)
        s.put(ha, """{"period":"today","dockedSidebar":"\"docked\""}""", at = 100)
        HaPageStorage.putLater(app, ha, """{"period":"this_year","dockedSidebar":"\"docked\""}""")
        HaPageStorage.changeLater(app, ha, "dockedSidebar", "\"auto\"")
        finishPageWrites()
        assertEquals(listOf("this_year", "\"auto\""), listOf("period", "dockedSidebar").map { s.items(ha)!!.getString(it) })
        // Without a report nobody knows how old its first one's items are.
        s.clear(); HaPageStorage.closed = false
        assertTrue(s.change(ha, "dockedSidebar", "\"auto\"", at = 700))
        s.put(ha, """{"period":"this_year","dockedSidebar":"\"auto\""}""", at = 800)
        assertEquals(listOf<Long?>(null, 700), listOf("period", "dockedSidebar").map { s.changedAt(ha, it) })
    }

    /** #5411: the page writes nothing of a choice made on the panel, so its reports still have the older one. */
    @Test
    fun aChoiceMadeOnThePanelOutlivesThePagesOlderOne() {
        val s = HaPageStorage.of(app)
        fun kept() = s.items(ha)!!.optString("deSelectedCalendars", "none")
        s.put(ha, """{"deSelectedCalendars":"[]","tab":"1"}""", at = 100)
        s.change(ha, "deSelectedCalendars", "[\"calendar.work\"]", at = 200)
        s.put(ha, """{"deSelectedCalendars":"[]","tab":"2"}""", at = 300)
        s.put(ha, """{"deSelectedCalendars":"[]","tab":"3"}""", at = 400)
        assertEquals("[\"calendar.work\"]", kept())
        assertEquals("the rest is the page's", "3", s.items(ha)!!.getString("tab"))
        assertEquals(200L, s.changedAt(ha, "deSelectedCalendars"))
        // A second choice on the panel is still over the same older one.
        s.change(ha, "deSelectedCalendars", "[\"calendar.home\"]", at = 450)
        s.put(ha, """{"deSelectedCalendars":"[]"}""", at = 460)
        assertEquals("[\"calendar.home\"]", kept())
        // Changed on the page: the newer one counts, and from then on the page's.
        s.put(ha, """{"deSelectedCalendars":"[\"calendar.family\"]"}""", at = 500)
        assertEquals("[\"calendar.family\"]", kept())
        s.put(ha, """{"deSelectedCalendars":"[]"}""", at = 600)
        assertEquals("[]", kept())
    }

    @Test
    fun aChoiceMadeBeforeThePageEverRanOutlivesItsFirstReport() {
        val s = HaPageStorage.of(app)
        s.change(ha, "selectedTodoEntity", "\"todo.garden\"", at = 100)
        s.put(ha, """{"selectedTodoEntity":"\"todo.shopping\""}""", at = 200)
        assertEquals("\"todo.garden\"", s.items(ha)!!.getString("selectedTodoEntity"))
        s.put(ha, "{}", at = 300)
        assertFalse("removed on the page", s.items(ha)!!.has("selectedTodoEntity"))
        // A page without the item isn't one that removed it.
        s.change(ha, "selectedTodoEntity", "\"todo.garden\"", at = 400)
        s.put(ha, "{}", at = 500)
        assertEquals("\"todo.garden\"", s.items(ha)!!.getString("selectedTodoEntity"))
    }

    @Test
    fun anotherOriginReplacesTheCopy() {
        val s = HaPageStorage.of(app)
        s.put(ha, """{"a":"1"}""")
        s.put("http://192.0.2.10:8123/lovelace", """{"b":"2"}""")
        assertNull(s.items(ha))
        assertEquals("2", s.items("http://192.0.2.10:8123")!!.getString("b"))
    }

    @Test
    fun credentialsAreNeverKept() {
        val items = HaPageStorage.clean(
            JSONObject()
                .put("hassTokens", """{"access_token":"made-up"}""")
                .put("my_card_password", "x").put("apiSecret", "x").put("oauth_state", "x").put("SessionId", "x")
                .put("thc_kiosk", "1")
                .toString(),
        )!!
        assertEquals(setOf("thc_kiosk"), items.keys().asSequence().toSet())
    }

    @Test
    fun onlyStringsWithinTheLimitsAreKept() {
        val raw = JSONObject().put("n", 5).put("big", "x".repeat(HaPageStorage.MAX_VALUE + 1)).put("ok", "y")
        assertEquals(setOf("ok"), HaPageStorage.clean(raw.toString())!!.keys().asSequence().toSet())
        val many = JSONObject().apply { repeat(HaPageStorage.MAX_KEYS + 10) { put("k%04d".format(it), "v") } }
        assertEquals(HaPageStorage.MAX_KEYS, HaPageStorage.clean(many.toString())!!.length())
        val heavy = JSONObject().apply { repeat(20) { put("k$it", "x".repeat(HaPageStorage.MAX_VALUE - 10)) } }
        val kept = HaPageStorage.clean(heavy.toString())!!
        assertTrue(kept.keys().asSequence().sumOf { it.length + kept.getString(it).length } <= HaPageStorage.MAX_TOTAL)
        assertNull(HaPageStorage.clean("[1,2]"))
        assertTrue(HaPageStorage.secret("hassTokens"))
        assertFalse(HaPageStorage.of(app).put(ha, "not json"))
    }

    @Test
    fun aWatcherHearsOfAnotherCopyUntilItEnds() {
        val s = HaPageStorage.of(app)
        var heard = 0
        val end = s.watch { heard++ }
        fun put(json: String) { s.put(ha, json); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        put("""{"w":"1"}"""); put("""{"w":"1"}""")
        assertEquals("the same copy is no news", 1, heard)
        end()
        put("""{"w":"2"}""")
        assertEquals(1, heard)
    }

    @Test
    fun theCopyIsParsedOnceUntilItChanges() {
        val s = HaPageStorage.of(app)
        s.put(ha, """{"n":"1"}""")
        val first = s.items(ha)!!
        assertTrue("the same object", first === HaPageStorage.of(app).items(ha))
        s.put(ha, """{"n":"2"}""")
        assertEquals("2", s.items(ha)!!.getString("n"))
        assertEquals("1", first.getString("n"))
    }
}
