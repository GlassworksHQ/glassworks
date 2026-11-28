/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.CoverState
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HaStateDisplay
import dev.glassworks.engine.vitro.cards.MoreInfoUpdateView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What HA 2026.12's frontend (20261125.1) draws differently from 2026.11's (20261028.5), and Vitro follows for the HA
 * release the panel talks to (the engine README's "HA 2026.12" section).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Ha202612Test {
    private fun cfg(version: String) = JSONObject().put("version", version)

    @Test
    fun theReleaseComesFromTheConfigAndUnknownIsTheNewest() {
        assertTrue(HaRelease.atLeast("2026.12.0", 2026, 12))
        assertTrue(HaRelease.atLeast("2026.12.0b2", 2026, 12))
        assertTrue(HaRelease.atLeast("2027.1.0", 2026, 12))
        assertFalse(HaRelease.atLeast("2026.11.3", 2026, 12))
        assertFalse(HaRelease.atLeast("2025.12.0", 2026, 12))
        assertTrue(HaRelease.atLeast("", 2026, 12))
        assertTrue(HaRelease.atLeast(null as String?, 2026, 12))
        assertTrue(HaRelease.is202612(JSONObject()))
        assertFalse(HaRelease.is202612(cfg("2026.11.0")))
    }

    @Test
    fun aStepLineKeepsTheFramesLastValueFrom202612() {
        // 500 ms frames: the first holds 1, 5 and 3 (min, max, last), the next point is two frames on.
        val data = listOf(doubleArrayOf(0.0, 1.0), doubleArrayOf(10.0, 5.0), doubleArrayOf(20.0, 3.0), doubleArrayOf(1000.0, 4.0))
        fun run(holdLast: Boolean) = HaGraph.downSample(data, 2.0, null, null, false, holdLast).map { it[0] to it[1] }
        assertEquals(listOf(0.0 to 1.0, 10.0 to 5.0, 1000.0 to 4.0), run(holdLast = false))
        assertEquals(listOf(0.0 to 1.0, 10.0 to 5.0, 20.0 to 3.0, 1000.0 to 4.0), run(holdLast = true))
    }

    @Test
    fun aQuietSensorHoldsItsValueFlatFrom202612() {
        // Readings at 0, 1 and 2, then nothing until 10, in a 0..12 window: the stretch after 2 is quiet.
        val history = listOf(doubleArrayOf(0.0, 1.0), doubleArrayOf(1.0, 2.0), doubleArrayOf(2.0, 3.0), doubleArrayOf(10.0, 4.0))
        val out = HaGraph.holdQuiet(history, List(4) { false }, history, 10.0, false, 0.0, 12.0)
        val step = 4.0 / 3.0
        val want = listOf(0.0 to 1.0, 1.0 to 2.0, 2.0 to 3.0, 2.0 + step to 3.0, 10.0 - 2 * step to 3.0, 10.0 - step to 3.0, 10.0 to 4.0)
        assertEquals(want.size, out.size)
        want.zip(out).forEach { (w, o) ->
            assertEquals(w.first, o[0], 1e-9)
            assertEquals(w.second, o[1], 1e-9)
        }
        // A reading followed by unavailable starts no quiet stretch: the value is unknown there, not held.
        assertEquals(history, HaGraph.holdQuiet(history, listOf(false, false, true, false), history, 10.0, false, 0.0, 12.0))
    }

    @Test
    fun coverButtonsFollowTheRelease() {
        val open = EntityState("cover.garage", "open", mapOf("device_class" to "door"))
        // HA 2026.11 (and Mushroom's copy): an open cover without a position can't open further; sideways arrows.
        assertFalse(CoverState.canOpen(open, modern = false))
        assertEquals("mdi:arrow-expand-horizontal", CoverState.openIcon(open, modern = false))
        // HA 2026.12: without a position it's never fully open; a door's own icons, an awning opens down.
        assertTrue(CoverState.canOpen(open, modern = true))
        assertEquals("mdi:door-open", CoverState.openIcon(open, modern = true))
        assertEquals("mdi:door-closed", CoverState.closeIcon(open, modern = true))
        val gate = EntityState("cover.gate", "closed", mapOf("device_class" to "gate"))
        assertEquals("mdi:gate-open" to "mdi:gate", CoverState.openIcon(gate, true) to CoverState.closeIcon(gate, true))
        val awning = EntityState("cover.awning", "closed", mapOf("device_class" to "awning"))
        assertEquals("mdi:arrow-down" to "mdi:arrow-up", CoverState.openIcon(awning, true) to CoverState.closeIcon(awning, true))
        // With a position both agree: 100 is fully open.
        val atTop = EntityState("cover.blind", "open", mapOf("current_position" to 100))
        assertFalse(CoverState.canOpen(atTop, modern = true))
        assertFalse(CoverState.canOpen(atTop, modern = false))
    }

    @Test
    fun aCoversActiveColorFollowsTheRelease() {
        val purple = 0xFF926BC7.toInt()
        val blue = 0xFF2196F3.toInt()
        assertEquals(purple, ThemeResolver.resolve(ThemeCatalog(haVersion = "2026.11.3"), true).activeColor("cover"))
        assertEquals(blue, ThemeResolver.resolve(ThemeCatalog(haVersion = "2026.12.0"), true).activeColor("cover"))
        assertEquals(blue, ThemeResolver.resolve(ThemeCatalog(), false).activeColor("cover"))
        // A theme's own color wins in both.
        val themed = ThemeCatalog.parse(JSONObject().put("default_theme", "t")
            .put("themes", JSONObject().put("t", JSONObject().put("state-cover-active-color", "#00ff00"))), "2026.11.0")
        assertEquals(0xFF00FF00.toInt(), ThemeResolver.resolve(themed, true).activeColor("cover"))
    }

    @Test
    fun releaseNotesReadBothAnswers() {
        assertNull(MoreInfoUpdateView.ReleaseNotes.parse(null))
        assertEquals(MoreInfoUpdateView.ReleaseNotes("## Notes", emptyList()), MoreInfoUpdateView.ReleaseNotes.parse("## Notes"))
        val modern = JSONObject().put("release_notes", "## Notes").put("messages", JSONArray()
            .put(JSONObject().put("severity", "warning").put("message", "Back up first"))
            .put(JSONObject().put("severity", "nonsense").put("message", "Read me")))
        assertEquals(
            MoreInfoUpdateView.ReleaseNotes("## Notes", listOf(
                MoreInfoUpdateView.ReleaseNotes.Message("warning", "Back up first"),
                MoreInfoUpdateView.ReleaseNotes.Message("info", "Read me"),
            )),
            MoreInfoUpdateView.ReleaseNotes.parse(modern),
        )
        // No notes, only messages.
        assertEquals(MoreInfoUpdateView.ReleaseNotes(null, emptyList()),
            MoreInfoUpdateView.ReleaseNotes.parse(JSONObject().put("release_notes", JSONObject.NULL).put("messages", JSONArray())))
    }

    @Test
    fun aTimersFinishTimeIsADateTimeFrom202612() {
        val iso = "2026-11-12T17:00:00+00:00"
        val timer = EntityState("timer.tea", "active", mapOf("finishes_at" to iso, "remaining" to "0:10:00"))
        val now = 1_794_500_880_000L
        val modern = HaStateDisplay.of(timer, listOf("finishes_at"), now, cfg("2026.12.0")).text
        val ms = java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        assertEquals(HaFormat.capitalize(HaFormat.formatDateTime(ms)), modern)
        assertNotEquals(modern, HaStateDisplay.of(timer, listOf("finishes_at"), now, cfg("2026.11.0")).text)
    }
}
