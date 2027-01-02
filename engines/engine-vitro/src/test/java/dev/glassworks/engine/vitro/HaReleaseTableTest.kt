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
 *
 * It is a source scan of the engine's Kotlin and Java, with comments taken out ([KotlinComments]), so it catches the
 * ways a gate has been written: `atLeast(…)`, `haAtLeast(…)`, `is202612(…)` and their `::` references, a
 * `(year, month)` or `(year, month, …)` pair, and a read of `get_config`'s `version` or the theme catalog's
 * `haVersion`. It is not airtight. These still get past it: a version string compared by hand in a file that already
 * reads the version (VERSION_READERS); the version reached another way (a `JSONObject.get("version")`, a field copied
 * under another name, the frontend's own build number); a year and month held in named constants; and gates outside
 * the engine's main code, such as the island's JavaScript or another module. Review catches those; this catches the
 * usual ones.
 */
class HaReleaseTableTest {
    private val engine = RepoFiles.modules.single { RepoFiles.rel(it) == "engines/engine-vitro" }
    private val code: List<File> by lazy { RepoFiles.code(atLeast = 150, inModules = listOf(engine)) }

    /** [f]'s code with its comments taken out, line by line: a release named in a comment is documentation, not a gate. */
    private fun codeOf(f: File): List<Pair<Int, String>> = KotlinComments.strip(f.readText()).lines().mapIndexed { i, line -> i + 1 to line }

    /** Each file's lines that match [pattern], by package path, files without one left out. */
    private fun found(pattern: Regex): Map<String, List<String>> = code.associate { f ->
        RepoFiles.packagePath(f) to codeOf(f).filter { (_, line) -> pattern.containsMatchIn(line) }.map { (n, line) -> "${RepoFiles.rel(f)}:$n: ${line.trim()}" }
    }.filterValues { it.isNotEmpty() }

    // A gate names its row: `HaRelease.has(HaChange.X, …)`. Not a year and month of its own, nor the old helpers.
    @Test
    fun everyVersionGateIsARowOfTheTable() {
        val gates = found(GATE)
        // The scan sees a gate where there is one: the table's own rows.
        assertTrue("the scan finds the table's rows", gates[TABLE].orEmpty().size >= HaChange.values().size)
        val outside = gates.filterKeys { it != TABLE }.values.flatten()
        assertTrue(
            "version checks outside HaRelease's table: give each a HaChange row (data/HaRelease.kt) and a line in the engine README's " +
                "\"Home Assistant releases\" table, and gate with HaRelease.has:\n${outside.joinToString("\n")}",
            outside.isEmpty(),
        )
    }

    // A new place that reads which release HA runs is a new gate in the making: read it through HaRelease.has.
    @Test
    fun onlyKnownPlacesReadTheVersion() {
        val reads = found(VERSION_READ)
        val unknown = reads.filterKeys { it !in VERSION_READERS }.values.flatten()
        assertTrue("HA's version read outside the known places (VERSION_READERS):\n${unknown.joinToString("\n")}", unknown.isEmpty())
        // A reader that no longer reads it leaves the list.
        val stale = VERSION_READERS.keys.filter { it !in reads }
        assertTrue("VERSION_READERS entries that no longer read HA's version, to remove: $stale", stale.isEmpty())
    }

    // The stripper keeps code that only looks like a comment: a "/*" or "//" in a string (ThemeResolver's CSS comment
    // stripper, a URL), and takes out every real comment, nested ones included.
    @Test
    fun commentsAreTakenOutAndStringsKept() {
        fun gates(src: String) = KotlinComments.strip(src).lines().count { GATE.containsMatchIn(it) }
        assertEquals(1, gates("val a = \"/*\"\nif (HaRelease.atLeast(v, 2026, 12)) go()\nval b = \"*/\""))
        assertEquals(1, gates("""val u = "https://example.invalid/x"; val g = HaRelease.is202612(cfg)"""))
        assertEquals(1, gates("""val c = '"'; val g = atLeast(v, 2026, 12)"""))
        assertEquals(1, gates("val s = \"a ${'$'}{if (b) \"/*\" else \"//\"} c\"; val g = haAtLeast(2026, 8)"))
        assertEquals(1, gates("val r = \"\"\"raw // /* text\"\"\"; val f = HaRelease::atLeast"))
        assertEquals(1, gates("call(2026, 12, cfg)"))
        assertEquals(0, gates("// HaRelease.atLeast(v, 2026, 12)\n/** is202612(c) */\n/* outer /* inner */ atLeast(v, 2026, 12) */"))
        assertEquals("a nested comment ends at its own close", "xy", KotlinComments.strip("x /* a /* b */ c */y").filterNot { it == ' ' })
        assertEquals("lines keep their numbers", 3, KotlinComments.strip("a /* 1\n2\n */ b").lines().size)
        // The real case: the CSS comment stripper's "/*" literal opened a comment for a plain regex and hid what followed.
        val theme = code.single { RepoFiles.packagePath(it) == "dev/glassworks/engine/vitro/theme/ThemeResolver.kt" }
        assertTrue("ThemeResolver's code after its \"/*\" literal is scanned", "val end = css.indexOf(\"*/\", i + 2)" in KotlinComments.strip(theme.readText()))
    }

    // The table itself, pinned: moving a row to another release changes what a panel on an older HA draws.
    @Test
    fun eachChangeKeepsItsRelease() {
        val table = HaChange.values().associate { it.name to "${it.year}.${it.month}" }
        val exceptions = mapOf(
            "TILE_VERTICAL_ZERO_SIDE_PADDING" to "2026.6",
            "TILE_FIXED_INFO_HEIGHT" to "2026.8",
            "LIGHT_GROUP_MEMBER_COLOR" to "2026.11",
            "LIGHT_COLOR_TEMP_INACTIVE_DIM" to "2026.11",
            "OUTLINED_ICON_BUTTON_COLOR" to "2026.11",
            "COMBO_BOX_HEADLINE_COLOR" to "2026.11",
            "MORE_INFO_DIAL_SYNC" to "2026.11",
            "ASSIST_CHIP_LABEL_COLOR" to "2026.11",
            "HIDE_FIRST_SECTION_DIVIDER" to "2026.11",
            "MEDIA_PAGE_FILTER" to "2026.11",
            "STATE_BADGE_PICTURE_CORNERS" to "2026.11",
            "SIDEBAR_COMPACT_AVATAR" to "2026.11",
            "ELEMENT_PICTURE_RADII" to "2026.11",
            "HISTORY_ZOOM_BAR" to "2026.11",
            "TIMELINE_TAP_LINE" to "2026.11",
            "CHART_DRAG_BOX" to "2026.11",
            "DEFAULT_NAME_FROM_REGISTRY" to "2026.11",
            "CALENDAR_MONTH_ORDER" to "2026.11",
            "CALENDAR_HEADER_DATES" to "2026.11",
            "HOME_AREA_NAMES" to "2026.11",
            "CONDITION_LIST_LEFTOVERS" to "2026.11",
            "MORE_INFO_CAMERA_SNAPSHOT" to "2026.11",
            "SECTION_SIDEBAR_BACKGROUND" to "2026.11",
            "DISTRIBUTION_LEGEND_ROWS" to "2026.11",
            "KEEP_SELECTED_TAB_SCROLL" to "2026.11",
            "SANKEY_ZOOM_LABELS" to "2026.11",
            "TARGET_TEMPERATURE_SLIDER" to "2026.11",
            "LIGHT_COLOR_FEATURE" to "2026.11",
            "TILE_ICON_GESTURE_ACTIONS" to "2026.11",
            "TILE_CONTENT" to "2027.1",
            "MASONRY_SIZE_ESTIMATES" to "2027.1",
            "EMPTY_STATE_PLACEHOLDER" to "2027.1",
            "ALERT_GRID_AND_WARNING" to "2027.1",
            "ALERT_MESSAGE_DIRECTION" to "2027.1",
            "ROOM_LIGHT_TARGETS" to "2027.1",
            "HOME_SUMMARY_FILTERS" to "2027.1",
            "TILE_TIMER_PROGRESS" to "2027.1",
            "TILE_TIME_SET" to "2027.1",
            "SIDEBAR_NESTED_PATHS" to "2027.1",
            "CONDITION_NONE_AND_BLANKS" to "2027.1",
            "CORE_TOGGLE" to "2027.1",
            "LIGHT_RGB_WHEEL" to "2027.1",
            "WEATHER_FORECAST_HEADER" to "2027.1",
            "AREA_IMAGE_ACTION" to "2027.1",
            "PICTURE_IMAGE_FALLBACK" to "2027.1",
            "CLIMATE_RANGE_PUSH" to "2027.1",
            "ENERGY_RESOURCES" to "2027.1",
            "COVER_OPEN_NO_STOP" to "2027.1",
            "CHART_BAR_ZOOM" to "2027.1",
            "CALENDAR_WHITE_TEXT" to "2027.1",
            "LOGBOOK_LOGGED_NAME" to "2027.1",
            "HISTORY_EXACT_HOURS" to "2027.1",
            "CHART_NOISE_FLAT" to "2027.1",
            "DURATION_SPLIT" to "2027.1",
            "DATE_LARGE_SIZE" to "2027.1",
            "ENTITY_LOADING" to "2027.1",
            "CALENDAR_LANGUAGES" to "2027.1",
            "COVER_TILT_ZERO" to "2027.1",
            "COVER_SWIPE_PREVIEW" to "2027.1",
            "CARD_PLACEHOLDERS" to "2027.1",
            "CARD_READ_SPACE" to "2027.1",
            "MEDIA_GRID_HEIGHT" to "2027.1",
            "MEDIA_JOIN_ERROR" to "2027.1",
            "REGISTRY_STREAMS" to "2027.1",
            "MEDIA_PAGE_ROOT_SEARCH" to "2027.1",
            "SUMMARY_PANEL_EDITORS" to "2027.1",
            "MORE_INFO_DIRECTIONS" to "2027.1",
            "MORE_INFO_CAMERA_EDGES" to "2027.1",
            "MORE_INFO_WEATHER_UNIT" to "2027.1",
            "MORE_INFO_UPDATE_ICON" to "2027.1",
            "MORE_INFO_UNAVAILABLE" to "2027.1",
            "TODO_ADD_FINDS_LIST" to "2027.1",
            "DATETIME_PROFILE_ZONE" to "2027.1",
            "MEDIA_WRAP_CONTROLS" to "2027.1",
            "SOLAR_FORECAST_TIMES" to "2027.1",
            "NUMBER_ROW_VALUE" to "2027.1",
            "HISTORY_STATISTICS_ERROR" to "2027.1",
            "LIGHT_PENDING_COLOR" to "2027.1",
            "LIGHT_COLOR_RTL_GRADIENT" to "2027.1",
        )
        val expected = HaChange.values().associate { it.name to (exceptions[it.name] ?: "2026.12") }
        assertEquals(expected, table)
        // No count of the rows: two branches that each add one merge without a conflict, and the sum is wrong.
        assertEquals("listed here, but no longer in the table", emptySet<String>(), exceptions.keys - table.keys)
    }

    @Test
    fun aRowFollowsTheConnectedRelease() {
        fun cfg(v: String) = JSONObject().put("version", v)
        assertTrue(HaRelease.has(HaChange.TILE_VERTICAL_ZERO_SIDE_PADDING, cfg("2026.6.0")))
        assertFalse(HaRelease.has(HaChange.TILE_VERTICAL_ZERO_SIDE_PADDING, cfg("2026.5.4")))
        assertTrue(HaRelease.has(HaChange.TILE_FIXED_INFO_HEIGHT, cfg("2026.8.0")))
        assertFalse(HaRelease.has(HaChange.TILE_FIXED_INFO_HEIGHT, cfg("2026.7.3")))
        assertTrue(HaRelease.has(HaChange.SECTION_SIDEBAR_BACKGROUND, cfg("2026.11.0")))
        assertFalse(HaRelease.has(HaChange.SECTION_SIDEBAR_BACKGROUND, cfg("2026.10.5")))
        assertTrue(HaRelease.has(HaChange.COVER_BUTTONS, cfg("2026.12.0b2")))
        assertFalse(HaRelease.has(HaChange.COVER_BUTTONS, cfg("2026.11.3")))
        // Unknown: the newest.
        assertTrue(HaRelease.has(HaChange.COVER_BUTTONS, JSONObject()))
        assertTrue(HaRelease.has(HaChange.ENTITY_LOADING, JSONObject()))
        assertTrue(HaRelease.has(HaChange.ENTITY_LOADING, "2027.1.0b1"))
        for (version in listOf("2026.10.0", "2026.11.0", "2026.12.0")) {
            assertFalse(HaRelease.has(HaChange.ENTITY_LOADING, version))
        }
        assertTrue(HaRelease.has(HaChange.COVER_MORE_INFO, null as String?))
        assertFalse(HaRelease.has(HaChange.COVER_MORE_INFO, "2026.11.0"))
    }

    private companion object {
        const val TABLE = "dev/glassworks/engine/vitro/data/HaRelease.kt"

        /** A version check: the release helpers, called or referenced, or a year and month pair. */
        val GATE = Regex("""\b(atLeast|haAtLeast|is20\d{4})\s*\(|::\s*(atLeast|haAtLeast|is20\d{4})\b|\b20\d\d\s*,\s*\d{1,2}\s*[,)]""")

        /** A read of HA's version: `get_config`'s `version`, auth_ok's `ha_version`, the theme catalog's. */
        val VERSION_READ = Regex("""optString\(\s*"(ha_)?version"|\.haVersion\b""")

        /** Where HA's version is read, and why. Each hands it to [HaRelease.has] or keeps it for that. */
        val VERSION_READERS = mapOf(
            TABLE to "the table",
            "dev/glassworks/engine/vitro/data/HaBootstrapMetadata.kt" to "auth_ok's ha_version, used for the theme catalog and Home and Lights targets",
            "dev/glassworks/engine/vitro/data/HaDashboardClient.kt" to "the facade's haVersion and onConnected, handed through from HaBootstrapMetadata",
            "dev/glassworks/engine/vitro/theme/ThemeResolver.kt" to "the catalog's version: COVER_ACTIVE_COLOR, THEME_PRIMARY_PALETTE",
            "dev/glassworks/engine/vitro/ui/VitroViewRouting.kt" to "the view cache's theme key (no gate: a new release resolves the theme again)",
            "dev/glassworks/engine/vitro/data/HaFrontend.kt" to "the release the cached words are of, kept on disk with them (no gate)",
            "dev/glassworks/engine/vitro/data/WarmDashboardCache.kt" to "the theme catalog's version, kept on disk with the themes for the warm start (no gate)",
        )
    }
}
