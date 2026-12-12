/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.panels.FrontendHistoryTargets
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.NativePanels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

/**
 * HA's History panel's URL state (#1736): its targets and dates as `decodeHistoryLogbookQueryParams` reads them and
 * `createHistoryLogbookUrl` writes them, its default range, and `shiftDateRange` (frontend 20261125.1).
 */
class HistoryQueryTest {
    private val chicago = TimeZone.getTimeZone("America/Chicago")
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test
    fun theUrlsTargetsAndDatesAreTheQuery() {
        val q = HistoryQuery.of(
            "http://192.0.2.10:8123/history?entity_id=binary_sensor.door%2Csensor.temp&start_date=2026-11-11T16%3A00%3A00.000Z&end_date=2026-11-12T16%3A00%3A00.000Z&back=1",
            ms("2026-11-12T16:08:00Z"), chicago,
        )
        assertEquals(listOf("binary_sensor.door", "sensor.temp"), q.entityIds)
        assertEquals(2, q.targetCount)
        assertEquals(ms("2026-11-11T16:00:00Z"), q.startMs)
        assertEquals(ms("2026-11-12T16:00:00Z"), q.endMs)
        assertTrue(q.back)
        // Written back as HA writes it: the targets, then the dates, without `back`.
        assertEquals(
            "/history?entity_id=binary_sensor.door%2Csensor.temp&start_date=2026-11-11T16%3A00%3A00.000Z&end_date=2026-11-12T16%3A00%3A00.000Z",
            q.path(),
        )
        assertEquals(q.copy(back = false), HistoryQuery.of(q.path(), 0L, chicago))
    }

    @Test
    fun withoutDatesThePanelShowsTheHourBeforeToTwoAfter() {
        // The panel's constructor: setHours(h - 1, 0, 0, 0) and setHours(h + 2, 0, 0, 0), on the device's clock.
        val q = HistoryQuery.of("/history", ms("2026-11-12T16:08:00Z"), chicago)
        assertEquals(ms("2026-11-12T15:00:00Z"), q.startMs)
        assertEquals(ms("2026-11-12T18:00:00Z"), q.endMs)
        assertEquals(0, q.targetCount)
        assertFalse(q.back)
        // An empty date is Invalid Date, which HA leaves out.
        val empty = HistoryQuery.of("/history?start_date=", ms("2026-11-12T16:08:00Z"), chicago)
        assertEquals(ms("2026-11-12T15:00:00Z"), empty.startMs)
        assertFalse(empty.foreignDate)
    }

    @Test
    fun datesAreReadAsTheBrowsersNewDateReadsThem() {
        fun at(v: String) = HistoryQuery.parseDate(v, chicago)
        // A date alone is UTC's midnight (`new Date("2026-12-10")`), not the device's.
        assertEquals(ms("2026-12-10T00:00:00Z"), at("2026-12-10").ms)
        assertEquals(ms("2026-12-01T00:00:00Z"), at("2026-12").ms)
        assertEquals(ms("2026-01-01T00:00:00Z"), at("2026").ms)
        // A date and time without an offset is local time; with one, that instant.
        assertEquals(ms("2026-12-10T16:00:00Z"), at("2026-12-10T10:00").ms)
        assertEquals(ms("2026-12-10T16:00:30.120Z"), at("2026-12-10T10:00:30.12").ms)
        assertEquals(ms("2026-12-10T10:00:00.123Z"), at("2026-12-10T10:00:00.123456Z").ms)
        assertEquals(ms("2026-12-10T08:00:00Z"), at("2026-12-10T10:00+02:00").ms)
        // 24:00 is the next day's midnight.
        assertEquals(ms("2026-12-11T06:00:00Z"), at("2026-12-10T24:00").ms)
        // Empty is Invalid Date; another format, or a field out of range, is the browser's own to read.
        assertNull(at("").ms)
        assertFalse(at("").foreign)
        for (v in listOf("soon", "Dec 10 2026", "2026-12-10 10:00", "2026-02-30", "2026-13", "2026-12-10T25:00", "+002026-12-10")) {
            assertTrue(v, at(v).foreign)
        }
        // So a URL with one goes to HA's frontend, and a date alone stays native.
        val url = "http://192.0.2.10:8123/history?entity_id=sensor.temp"
        assertNotNull(NativePanels.frontendReason("$url&start_date=Dec%2010%202026", 720f, never()))
        val dateOnly = HistoryQuery.of("$url&start_date=2026-12-10&end_date=2026-12-11", 0L, chicago)
        assertEquals(ms("2026-12-10T00:00:00Z") to ms("2026-12-11T00:00:00Z"), dateOnly.startMs to dateOnly.endMs)
        assertNull(NativePanels.frontendReason("$url&start_date=2026-12-10&end_date=2026-12-11", 720f, never()))
    }

    /** A record of the frontend's History targets that starts empty: it has shown none. */
    private fun never() = FrontendHistoryTargets.fresh()

    @Test
    fun targetsHasFrontendShowedAreItsAsItsStoredFiltersMayNarrowThem() {
        val url = "http://192.0.2.10:8123/history?entity_id=sensor.temp%2Csensor.hum"
        val record = never()
        assertNull("never shown: no stored filter applies", NativePanels.frontendReason(url, 720f, record))
        assertNull("nothing picked, nothing stored", NativePanels.frontendReason("http://192.0.2.10:8123/history", 720f, record))
        // HA's frontend showed them (its URL after the user picked them): its stored filters may narrow them now.
        record.saw("http://192.0.2.10:8123/history?entity_id=sensor.temp%2Csensor.hum&start_date=2026-12-10T10%3A00%3A00.000Z")
        assertNotNull(NativePanels.frontendReason(url, 720f, record))
        assertNotNull("HA opens /history on its stored targets", NativePanels.frontendReason("http://192.0.2.10:8123/history", 720f, record))
        // Other targets, or the same ones in another order (historyLogbookTargetsEqual compares lists), are never stored ones.
        assertNull(NativePanels.frontendReason("http://192.0.2.10:8123/history?entity_id=sensor.temp", 720f, record))
        assertNull(NativePanels.frontendReason("http://192.0.2.10:8123/history?entity_id=sensor.hum%2Csensor.temp", 720f, record))
        // Unknown (no record): HA's frontend's.
        assertNotNull(NativePanels.frontendReason(url, 720f, null))
        // Another page of the frontend's isn't recorded; the oldest of more than MAX goes first.
        record.saw("http://192.0.2.10:8123/logbook?entity_id=sensor.x")
        assertNull(NativePanels.frontendReason("http://192.0.2.10:8123/history?entity_id=sensor.x", 720f, record))
        // Another Home Assistant's record is its own (its own page storage): this one's sets are native there.
        assertNull(NativePanels.frontendReason("http://192.0.2.20:8123/history?entity_id=sensor.temp%2Csensor.hum", 720f, record))
        assertNull("nothing shown there yet", NativePanels.frontendReason("http://192.0.2.20:8123/history", 720f, record))
        record.saw("http://192.0.2.20:8123/history?entity_id=sensor.b")
        assertNotNull(NativePanels.frontendReason("http://192.0.2.20:8123/history?entity_id=sensor.b", 720f, record))
        assertNull(NativePanels.frontendReason("http://192.0.2.10:8123/history?entity_id=sensor.b", 720f, record))
        // Past MAX sets the oldest go, and one gone may be HA's stored one: from then on every set is HA's frontend's
        // on that Home Assistant, a set never shown too. The other keeps its own record.
        for (i in 0 until FrontendHistoryTargets.MAX) record.saw("http://192.0.2.10:8123/history?entity_id=sensor.n$i")
        assertNotNull("pushed out, still HA's", NativePanels.frontendReason(url, 720f, record))
        assertNotNull("never shown, but the record overflowed", NativePanels.frontendReason("http://192.0.2.10:8123/history?entity_id=sensor.new", 720f, record))
        assertNull(NativePanels.frontendReason("http://192.0.2.20:8123/history?entity_id=sensor.new", 720f, record))
    }

    @Test
    fun anOffsetOutOfRangeIsTheBrowsersToRead() {
        assertTrue(HistoryQuery.parseDate("2026-11-01T01:30+01:60", chicago).foreign)
        assertTrue(HistoryQuery.parseDate("2026-11-01T01:30+24:00", chicago).foreign)
        assertEquals(ms("2026-10-31T23:30:00Z"), HistoryQuery.parseDate("2026-11-01T01:30+02:00", chicago).ms)
        assertEquals(ms("2026-10-31T01:31:00Z"), HistoryQuery.parseDate("2026-11-01T01:30+23:59", chicago).ms)
    }

    @Test
    fun aLocalTimeTheClocksGoBackOverIsItsFirstInstant() {
        // Chicago, Nov 1 2026: 01:30 happens in CDT (06:30Z), then again in CST (07:30Z). The browser takes the first.
        assertEquals(ms("2026-11-01T06:30:00Z"), HistoryQuery.parseDate("2026-11-01T01:30", chicago).ms)
        assertEquals(ms("2026-11-01T06:59:00Z"), HistoryQuery.parseDate("2026-11-01T01:59", chicago).ms)
        assertEquals(ms("2026-11-01T08:00:00Z"), HistoryQuery.parseDate("2026-11-01T02:00", chicago).ms)
        // Mar 8 2026: 02:30 never happens (the clocks jump to 03:00); it reads with the offset before (CST), 08:30Z.
        assertEquals(ms("2026-03-08T08:30:00Z"), HistoryQuery.parseDate("2026-03-08T02:30", chicago).ms)
    }

    @Test
    fun aRangeOfMillenniaMovesByItsDaysWithoutWalkingThem() {
        // Day ranges: the start a midnight's millisecond (0), the end 999. Thousands of years, as fast as a day.
        val utc = TimeZone.getTimeZone("UTC")
        val start = ms("1000-01-02T00:00:00Z")
        val end = ms("9998-01-02T23:59:59.999Z")
        val t0 = System.nanoTime()
        val (s, e) = HistoryQuery.shift(start, end, forward = true, utc)
        val took = (System.nanoTime() - t0) / 1_000_000
        val days = java.time.temporal.ChronoUnit.DAYS.between(Instant.ofEpochMilli(start), Instant.ofEpochMilli(end + 1))
        assertEquals(start + days * 86_400_000L, s)
        assertEquals(end + days * 86_400_000L, e)
        assertTrue("took $took ms", took < 250)
        // A partial last day isn't counted (`differenceInDays(end, start) + 1`): Dec 1 to Dec 3, 22:59 is 2 + 1 days.
        val (s2, _) = HistoryQuery.shift(ms("2026-12-01T00:00:00Z"), ms("2026-12-03T22:59:59.999Z"), forward = true, utc)
        assertEquals(ms("2026-12-04T00:00:00Z"), s2)
    }

    @Test
    fun everyTargetTypeIsReadAndCounted() {
        val q = HistoryQuery.of("/history?device_id=d1%2Cd2&area_id=kitchen&label_id=l", 0L, chicago)
        assertEquals(mapOf("label_id" to listOf("l"), "area_id" to listOf("kitchen"), "device_id" to listOf("d1", "d2")), q.targets)
        assertEquals(4, q.targetCount)
        assertTrue(q.entityIds.isEmpty())
    }

    @Test
    fun targetsAreWrittenInHasKeyOrder() {
        // createQueryString writes historyLogbookTargetParamKeys' order: entities, labels, floors, areas, devices.
        val q = HistoryQuery(linkedMapOf("device_id" to listOf("d1"), "area_id" to listOf("kitchen"), "entity_id" to listOf("sensor.a")), 0L, 0L)
        assertTrue(q.path(), q.path().startsWith("/history?entity_id=sensor.a&area_id=kitchen&device_id=d1&start_date="))
    }

    @Test
    fun aRangeMovesByItsLength() {
        val (s, e) = HistoryQuery.shift(ms("2026-11-11T16:00:00Z"), ms("2026-11-12T16:00:00Z"), forward = true, chicago)
        assertEquals(ms("2026-11-12T16:00:00Z"), s)
        assertEquals(ms("2026-11-13T16:00:00Z"), e)
        val (bs, be) = HistoryQuery.shift(ms("2026-11-12T15:00:00Z"), ms("2026-11-12T18:00:00Z"), forward = false, chicago)
        assertEquals(ms("2026-11-12T12:00:00Z"), bs)
        assertEquals(ms("2026-11-12T15:00:00Z"), be)
    }

    @Test
    fun wholeDaysMoveByTheirDaysAcrossAClockChange() {
        // Nov 1 to Nov 2, 2026 in Chicago (the clocks go back on Nov 1): a two-day range moves by two days of the
        // calendar, not by 48 hours.
        val start = ms("2026-11-01T05:00:00Z") // Nov 1, 00:00 CDT
        val end = ms("2026-11-03T05:59:59.999Z") // Nov 2, 23:59:59.999 CST
        val (s, e) = HistoryQuery.shift(start, end, forward = true, chicago)
        assertEquals(ms("2026-11-03T06:00:00Z"), s) // Nov 3, 00:00 CST
        assertEquals(ms("2026-11-05T05:59:59.999Z"), e) // Nov 4, 23:59:59.999 CST
    }

    @Test
    fun wholeMonthsMoveByTheirMonthsToTheMonthsEnd() {
        val start = ms("2026-02-01T06:00:00Z") // Feb 1, 00:00 CST
        val end = ms("2026-03-01T05:59:59.999Z") // Feb 28, 23:59:59.999 CST
        val (s, e) = HistoryQuery.shift(start, end, forward = true, chicago)
        assertEquals(ms("2026-03-01T06:00:00Z"), s) // Mar 1, 00:00 CST
        assertEquals(ms("2026-04-01T04:59:59.999Z"), e) // Mar 31, 23:59:59.999 CDT
    }

    @Test
    fun onlyTheHistoryPanelWithEntitiesIsNative() {
        val url = "http://192.0.2.10:8123/history?entity_id=sensor.temp"
        assertNull(NativePanels.frontendReason(url, 720f, never()))
        assertNull("HA's own breakpoint", NativePanels.frontendReason(url, 870f, never()))
        assertNull("its wide layout, beside the sources pane", NativePanels.frontendReason(url, 1280f, never()))
        // Until HA's words for the pane are in (its config fragment's), the wide layout is HA's; the narrow needs none.
        assertNotNull(NativePanels.frontendReason(url, 1280f, never()) { k -> if (k.startsWith("ui.panel.config.")) "" else "x" })
        assertNull(NativePanels.frontendReason(url, 720f, never()) { k -> if (k.startsWith("ui.panel.config.")) "" else "x" })
        assertNotNull("a device target", NativePanels.frontendReason("$url&device_id=d1", 720f, never()))
        assertNull("nothing picked: its start state", NativePanels.frontendReason("http://192.0.2.10:8123/history", 720f, never()))
        assertNotNull("another panel", NativePanels.frontendReason("http://192.0.2.10:8123/energy", 720f, never()))
        assertTrue(HistoryQuery.isHistory("http://192.0.2.10:8123/history/"))
        assertFalse(HistoryQuery.isHistory("http://192.0.2.10:8123/historyx"))
    }

    @Test
    fun theLogbookIsItsOwnPanelOnTheSameUrl() {
        val q = HistoryQuery.of("http://192.0.2.10:8123/logbook?entity_id=light.a&start_date=2026-12-10T10%3A00%3A00.000Z", 0L, chicago)
        assertTrue(q.isLogbook)
        assertTrue(HistoryQuery.isLogbook("http://192.0.2.10:8123/logbook/"))
        assertFalse(HistoryQuery.isLogbook("http://192.0.2.10:8123/history"))
        // createHistoryLogbookUrl("/logbook", …): its own path, the same query.
        assertTrue(q.path(), q.path().startsWith("/logbook?entity_id=light.a&start_date=2026-12-10T10%3A00%3A00.000Z&end_date="))
        // Without dates, `_defaultState`: the hour before now to two hours after, as History's.
        val d = HistoryQuery.of("/logbook", ms("2026-11-12T15:20:00Z"), chicago)
        assertEquals(ms("2026-11-12T14:00:00Z"), d.startMs)
        assertEquals(ms("2026-11-12T17:00:00Z"), d.endMs)
    }

    @Test
    fun theLogbookWithEntitiesIsNativeAndTheWholeHomeOverADayIsHas() {
        val base = "http://192.0.2.10:8123/logbook"
        assertNull("the whole home, HA's default three hours", NativePanels.frontendReason(base, 720f, never()))
        assertNull(NativePanels.frontendReason("$base?entity_id=light.a", 1280f, never()))
        assertNotNull("a device target", NativePanels.frontendReason("$base?device_id=d1", 720f, never()))
        val day = "start_date=2026-12-10T00%3A00%3A00.000Z&end_date=2026-12-11T00%3A00%3A00.000Z"
        val dayAndAMinute = "start_date=2026-12-10T00%3A00%3A00.000Z&end_date=2026-12-11T00%3A01%3A00.000Z"
        assertNull("the whole home for a day", NativePanels.frontendReason("$base?$day", 720f, never()))
        assertNotNull("the whole home for more than a day", NativePanels.frontendReason("$base?$dayAndAMinute", 720f, never()))
        // A missing end defaults to the current hour plus two, including during admission.
        assertNotNull(NativePanels.frontendReason("$base?start_date=2026-12-07", 720f, never(), nowMs = ms("2026-12-10T12:00:00Z")))
        assertNull(NativePanels.frontendReason("$base?end_date=2026-12-10T15:00:00Z", 720f, never(), nowMs = ms("2026-12-10T12:00:00Z")))
        val week = "start_date=2026-12-03T00%3A00%3A00.000Z&end_date=2026-12-10T00%3A00%3A00.000Z"
        assertNull("picked entities at any length", NativePanels.frontendReason("$base?entity_id=light.a&$week", 720f, never()))
        // History has no such guard: its charts read a range, not every row of it.
        assertNull(NativePanels.frontendReason("http://192.0.2.10:8123/history?entity_id=light.a&$week", 720f, never()))
    }

    @Test
    fun eachPanelKeepsItsOwnRecordOfWhatHasFrontendShowed() {
        val record = never()
        record.saw("http://192.0.2.10:8123/logbook?entity_id=light.a")
        assertNotNull(NativePanels.frontendReason("http://192.0.2.10:8123/logbook?entity_id=light.a", 720f, record))
        assertNotNull("HA opens /logbook on its stored targets", NativePanels.frontendReason("http://192.0.2.10:8123/logbook", 720f, record))
        // The Logbook's storage is its own: History's same targets were never shown, nor any.
        assertNull(NativePanels.frontendReason("http://192.0.2.10:8123/history?entity_id=light.a", 720f, record))
        assertNull(NativePanels.frontendReason("http://192.0.2.10:8123/history", 720f, record))
        record.saw("http://192.0.2.10:8123/history?entity_id=sensor.t")
        assertNull("and History's don't count for the Logbook", NativePanels.frontendReason("http://192.0.2.10:8123/logbook?entity_id=sensor.t", 720f, record))
    }

    @Test
    fun aFilterAloneCanNarrowWholeHomeActivity() {
        val base = "http://192.0.2.10:8123"
        val record = never()
        record.saw("$base/logbook?back=1")
        assertNotNull(NativePanels.frontendReason("$base/logbook", 720f, record))
        assertNull(NativePanels.frontendReason("$base/logbook?entity_id=light.a", 720f, record))
        assertNull(NativePanels.frontendReason("$base/history", 720f, record))
        assertNull(NativePanels.frontendReason("http://192.0.2.20:8123/logbook", 720f, record))
    }

    @Test
    fun aRecordFromBeforeTheLogbookStillReadsAsHistorys() {
        // What the app kept before the Logbook was native: History's sets and overflow mark, keyed by origin alone.
        var kept = listOf("http://192.0.2.10:8123|entity_id=sensor.t", "!http://192.0.2.20:8123")
        val record = FrontendHistoryTargets(object : FrontendHistoryTargets.Memory {
            override fun load(): List<String> = kept
            override fun save(keys: List<String>) { kept = keys }
        })
        assertNotNull(NativePanels.frontendReason("http://192.0.2.10:8123/history?entity_id=sensor.t", 720f, record))
        assertNotNull("History's overflow there", NativePanels.frontendReason("http://192.0.2.20:8123/history?entity_id=sensor.x", 720f, record))
        assertNull("not the Logbook's", NativePanels.frontendReason("http://192.0.2.10:8123/logbook?entity_id=sensor.t", 720f, record))
        assertNull("not the Logbook's overflow", NativePanels.frontendReason("http://192.0.2.20:8123/logbook?entity_id=sensor.x", 720f, record))
        // Recording a Logbook set leaves History's entries as they were.
        record.saw("http://192.0.2.10:8123/logbook?entity_id=light.a")
        assertTrue(kept.toString(), "http://192.0.2.10:8123|entity_id=sensor.t" in kept && "!http://192.0.2.20:8123" in kept)
        assertTrue(kept.toString(), "logbook:http://192.0.2.10:8123|entity_id=light.a" in kept)
    }
}
