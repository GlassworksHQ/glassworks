/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * One place for what differs between Home Assistant releases: every version gate in the engine asks for a row of
 * [HaChange] (`HaRelease.has`), and the engine README's "Home Assistant releases" table lists the rows. A version check
 * written anywhere else, or a new place that reads HA's version, fails here.
 */
class HaReleaseTableTest {
    private val engine = RepoFiles.modules.single { RepoFiles.rel(it) == "engines/engine-vitro" }
    private val code: List<File> by lazy { RepoFiles.code(atLeast = 150, inModules = listOf(engine)) }

    /** [f]'s code with its comments taken out: a release named in a comment is documentation, not a gate. */
    private fun codeOf(f: File): List<Pair<Int, String>> {
        val noBlocks = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL).replace(f.readText()) { m -> "\n".repeat(m.value.count { it == '\n' }) }
        return noBlocks.lines().mapIndexed { i, line -> i + 1 to line.substringBefore("//") }
    }

    /** Lines of [pattern] in each file, but for the files [allowed] (by package path) and up to its count of them. */
    private fun hits(pattern: Regex, allowed: Map<String, Int>): List<String> = code.flatMap { f ->
        val found = codeOf(f).filter { (_, line) -> pattern.containsMatchIn(line) }.map { (n, line) -> "${RepoFiles.rel(f)}:$n: ${line.trim()}" }
        if (found.size <= (allowed[RepoFiles.packagePath(f)] ?: 0)) emptyList() else found
    }

    // A gate names its row: `HaRelease.has(HaChange.X, …)`. Not a year and month of its own, nor the old helpers.
    @Test
    fun everyVersionGateIsARowOfTheTable() {
        val pattern = Regex("""\b(atLeast|haAtLeast|is20\d{4})\s*\(|\b20\d\d\s*,\s*\d{1,2}\s*\)""")
        // The scan sees a gate where there is one: the table's own rows.
        assertTrue("the scan finds the table's rows", hits(pattern, emptyMap()).count { "/$TABLE:" in it } >= HaChange.values().size)
        val gates = hits(pattern, mapOf(TABLE to Int.MAX_VALUE) + GATES_ELSEWHERE)
        assertTrue(
            "version checks outside HaRelease's table: give each a HaChange row (data/HaRelease.kt) and a line in the engine README's " +
                "\"Home Assistant releases\" table, and gate with HaRelease.has:\n${gates.joinToString("\n")}",
            gates.isEmpty(),
        )
    }

    // A new place that reads which release HA runs is a new gate in the making: read it through HaRelease.has.
    @Test
    fun onlyKnownPlacesReadTheVersion() {
        val reads = hits(Regex("""optString\(\s*"(ha_)?version"|\.haVersion\b"""), VERSION_READERS.keys.associateWith { Int.MAX_VALUE })
        assertTrue("HA's version read outside the known places (VERSION_READERS):\n${reads.joinToString("\n")}", reads.isEmpty())
        val gone = (VERSION_READERS.keys + GATES_ELSEWHERE.keys).filter { p -> code.none { RepoFiles.packagePath(it) == p } }
        assertTrue("allowlisted files that no longer exist: $gone", gone.isEmpty())
    }

    // The table itself, pinned: moving a row to another release changes what a panel on an older HA draws.
    @Test
    fun eachChangeKeepsItsRelease() {
        val table = HaChange.values().associate { it.name to "${it.year}.${it.month}" }
        val expected = mapOf("TILE_FIXED_INFO_HEIGHT" to "2026.8") +
            HaChange.values().filter { it != HaChange.TILE_FIXED_INFO_HEIGHT }.associate { it.name to "2026.12" }
        assertEquals(expected, table)
        assertEquals(17, table.size)
    }

    @Test
    fun aRowFollowsTheConnectedRelease() {
        fun cfg(v: String) = JSONObject().put("version", v)
        assertTrue(HaRelease.has(HaChange.TILE_FIXED_INFO_HEIGHT, cfg("2026.8.0")))
        assertFalse(HaRelease.has(HaChange.TILE_FIXED_INFO_HEIGHT, cfg("2026.7.3")))
        assertTrue(HaRelease.has(HaChange.COVER_BUTTONS, cfg("2026.12.0b2")))
        assertFalse(HaRelease.has(HaChange.COVER_BUTTONS, cfg("2026.11.3")))
        // Unknown: the newest.
        assertTrue(HaRelease.has(HaChange.COVER_BUTTONS, JSONObject()))
        assertTrue(HaRelease.has(HaChange.COVER_MORE_INFO, null as String?))
        assertFalse(HaRelease.has(HaChange.COVER_MORE_INFO, "2026.11.0"))
    }

    private companion object {
        const val TABLE = "dev/glassworks/engine/vitro/data/HaRelease.kt"

        /**
         * Gates in files other work owns today, still on the old helpers, with how many each may keep. Each moves to its
         * row when the file is free: MoreInfoSheet's media Stop row is `is202612` today, MEDIA_MORE_INFO_STOP's row.
         */
        val GATES_ELSEWHERE = mapOf("dev/glassworks/engine/vitro/cards/MoreInfoSheet.kt" to 1)

        /** Where HA's version is read, and why. Each hands it to [HaRelease.has] or keeps it for that. */
        val VERSION_READERS = mapOf(
            TABLE to "the table",
            "dev/glassworks/engine/vitro/data/HaDashboardClient.kt" to "auth_ok's ha_version, kept for the theme catalog",
            "dev/glassworks/engine/vitro/theme/ThemeResolver.kt" to "the catalog's version: COVER_ACTIVE_COLOR, THEME_PRIMARY_PALETTE",
            "dev/glassworks/engine/vitro/ui/VitroViewRouting.kt" to "the view cache's theme key (no gate: a new release resolves the theme again)",
            "dev/glassworks/engine/vitro/cards/MoreInfoUpdate.kt" to "RELEASE_NOTES_LANGUAGE, sent only to an HA known to have it",
            "dev/glassworks/engine/vitro/ui/VitroView.kt" to "a cover's More Info route: the version goes to MoreInfoRoute (COVER_MORE_INFO)",
        )
    }
}
