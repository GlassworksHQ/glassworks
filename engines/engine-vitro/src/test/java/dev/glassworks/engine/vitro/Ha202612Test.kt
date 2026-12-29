/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.CoverLogic
import dev.glassworks.engine.vitro.cards.CoverState
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HaStateDisplay
import dev.glassworks.engine.vitro.cards.MoreInfoUpdateView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.theme.HaPalette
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

    /** `isFullyOpen` from frontend 20261229.0.dev0: without a position, "open" is all the way only if it can't stop. */
    @Test
    fun anOpenCoverThatCantStopIsFullyOpenFrom202701() {
        fun cover(state: String, vararg attrs: Pair<String, Any?>) = EntityState("cover.garage", state, mapOf(*attrs))
        for ((s, can) in listOf(
            cover("open", "supported_features" to 3) to false,
            cover("open") to false,
            cover("open", "supported_features" to 11) to true,
            cover("open", "supported_features" to 3, "assumed_state" to true) to true,
            cover("closed", "supported_features" to 3) to true,
            cover("closing", "supported_features" to 3) to true,
            cover("unknown", "supported_features" to 3) to true,
            // `current_position !== undefined`: a position that is null or not at the top isn't fully open.
            cover("open", "supported_features" to 3, "current_position" to null) to true,
            cover("open", "supported_features" to 3, "current_position" to 40) to true,
            cover("open", "supported_features" to 11, "current_position" to 100) to false,
        )) {
            assertEquals("$s", can, CoverState.canOpen(s, modern = true, noStop = true))
            assertEquals("$s", can, CoverLogic.canOpen(s, noStop = true))
        }
        val garage = cover("open", "supported_features" to 3)
        assertTrue(CoverState.canOpen(garage, modern = true) && CoverLogic.canOpen(garage))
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

    @Test
    fun aTimersFinishTimeFollowsTheCardsTimeFormat() {
        // state-display: `this.timeFormat || domainContent.format`, so a tile's `time_format` wins over `datetime`.
        val iso = "2026-11-12T17:00:00+00:00"
        val timer = EntityState("timer.tea", "active", mapOf("finishes_at" to iso, "remaining" to "0:10:00"))
        val now = 1_794_500_880_000L
        val ms = java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        val relative = HaStateDisplay.of(timer, listOf("finishes_at"), now, cfg("2026.12.0"), timeFormat = "relative")
        assertEquals(dev.glassworks.engine.vitro.data.HaTimestamp.text(ms, "relative", now), relative.text)
        assertEquals(HaFormat.formatTime(ms), HaStateDisplay.of(timer, listOf("finishes_at"), now, cfg("2026.12.0"), timeFormat = "time").text)
    }

    @Test
    fun aCustomThemesPrimaryPaletteMatchesHas() {
        // Expected values from HA 20261125.1's palette code run with culori 4.0.2 (its normalizeLuminance,
        // generateColorPalette and convert-color.ts Lab shades), for colors in and out of the luminance range.
        fun check(rgb: Int, normalized: String, palette: Map<String, String>, light: String, dark: String, darker: String) {
            val n = HaPalette.normalizeLuminance(rgb)
            assertEquals("normalized #%06x".format(rgb), normalized, "#%06x".format(n))
            val rules = HaPalette.primaryRules(n)
            assertEquals(palette, rules.filterKeys { it.startsWith("ha-color-primary-") })
            assertEquals(Triple(light, dark, darker), Triple(rules["light-primary-color"], rules["dark-primary-color"], rules["darker-primary-color"]))
        }
        check(0xff5722, "#ff5a26", mapOf("ha-color-primary-05" to "#200000", "ha-color-primary-10" to "#390000", "ha-color-primary-20" to "#690000", "ha-color-primary-30" to "#9a0000", "ha-color-primary-40" to "#cc2900", "ha-color-primary-50" to "#ff5a26", "ha-color-primary-60" to "#ff8058", "ha-color-primary-70" to "#ffa281", "ha-color-primary-80" to "#ffc2a8", "ha-color-primary-90" to "#ffe2ce", "ha-color-primary-95" to "#fff1e2"), "#ff8d54", "#c42200", "#8c0000")
        check(0x111111, "#969696", mapOf("ha-color-primary-05" to "#010101", "ha-color-primary-10" to "#080808", "ha-color-primary-20" to "#262626", "ha-color-primary-30" to "#494949", "ha-color-primary-40" to "#6e6e6e", "ha-color-primary-50" to "#969696", "ha-color-primary-60" to "#acacac", "ha-color-primary-70" to "#c3c3c3", "ha-color-primary-80" to "#dbdbdb", "ha-color-primary-90" to "#f3f3f3", "ha-color-primary-95" to "#ffffff"), "#c7c7c7", "#686868", "#3e3e3e")
        check(0x3f51b5, "#738df7", mapOf("ha-color-primary-05" to "#08002e", "ha-color-primary-10" to "#090043", "ha-color-primary-20" to "#13116d", "ha-color-primary-30" to "#2d3c99", "ha-color-primary-40" to "#4e64c7", "ha-color-primary-50" to "#738df7", "ha-color-primary-60" to "#8ea6ff", "ha-color-primary-70" to "#a9c0ff", "ha-color-primary-80" to "#c6d9ff", "ha-color-primary-90" to "#e4f2ff", "ha-color-primary-95" to "#f3feff"), "#a8bdff", "#3a60c4", "#003792")
        check(0xffeb3b, "#e3cf00", mapOf("ha-color-primary-05" to "#090100", "ha-color-primary-10" to "#1f0900", "ha-color-primary-20" to "#4a3500", "ha-color-primary-30" to "#7a6500", "ha-color-primary-40" to "#ad9900", "ha-color-primary-50" to "#e3cf00", "ha-color-primary-60" to "#eadb58", "ha-color-primary-70" to "#f2e682", "ha-color-primary-80" to "#faf1a6", "ha-color-primary-90" to "#fffcc8", "ha-color-primary-95" to "#ffffd8"), "#ffff50", "#ad9e00", "#797000")
        check(0x9e9e9e, "#9e9e9e", mapOf("ha-color-primary-05" to "#010101", "ha-color-primary-10" to "#090909", "ha-color-primary-20" to "#292929", "ha-color-primary-30" to "#4d4d4d", "ha-color-primary-40" to "#747474", "ha-color-primary-50" to "#9e9e9e", "ha-color-primary-60" to "#b3b3b3", "ha-color-primary-70" to "#c8c8c8", "ha-color-primary-80" to "#dedede", "ha-color-primary-90" to "#f4f4f4", "ha-color-primary-95" to "#ffffff"), "#cfcfcf", "#707070", "#454545")
    }

    @Test
    fun aThemeSettingOnlyPrimaryColorGetsItsPaletteFrom202612() {
        val raw = JSONObject().put("default_theme", "t").put("themes", JSONObject()
            .put("t", JSONObject().put("primary-color", "#ff5722"))
            .put("palette", JSONObject().put("primary-color", "#ff5722").put("ha-color-primary-90", "#123456"))
            .put("viaVar", JSONObject().put("primary-color", "var(--red-color)")))
        fun resolve(theme: String, version: String?, dark: Boolean = false) =
            ThemeResolver.resolve(ThemeCatalog.parse(raw, version), dark, theme)
        // 2026.12, light: the filled button and the switch follow the theme (primary-90 and primary-40).
        val light = resolve("t", "2026.12.0")
        assertEquals(0xFFFFE2CE.toInt(), ThemeResolver.parseColor(light.vars["ha-color-fill-primary-normal-resting"]))
        assertEquals(0xFFCC2900.toInt(), ThemeResolver.parseColor(light.vars["ha-color-on-primary-normal"]))
        assertEquals("#ff5722", light.vars["primary-color"])
        // Dark mode reads the dark steps (primary-10 and primary-60).
        val dark = resolve("t", "2026.12.0", dark = true)
        assertEquals(0xFF390000.toInt(), ThemeResolver.parseColor(dark.vars["ha-color-fill-primary-normal-resting"]))
        assertEquals(0xFFFF8058.toInt(), ThemeResolver.parseColor(dark.vars["ha-color-on-primary-normal"]))
        // Before 2026.12, and for a theme that sets a palette key or a var() primary: nothing generated.
        assertNull(resolve("t", "2026.11.3").vars["ha-color-primary-40"])
        assertNull(resolve("palette", "2026.12.0").vars["ha-color-primary-40"])
        assertEquals("#123456", resolve("palette", "2026.12.0").vars["ha-color-primary-90"])
        assertNull(resolve("viaVar", "2026.12.0").vars["ha-color-primary-40"])
    }
}
