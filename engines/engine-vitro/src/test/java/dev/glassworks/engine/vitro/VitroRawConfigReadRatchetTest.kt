/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Keeps raw `optString(` reads of card, row and element config from growing (#1817, the rest of #1659). A YAML key left
 * empty arrives as JSON null, and Android's org.json reads it with `optString` as the text "null": a section header
 * that reads "null", a tap that navigates to "null". New code reads a config key with `JSONObject.text`
 * (`model/ConfigText.kt`), which reads null and "" as none.
 *
 * Every Kotlin file in the engine's config code ([SCOPE]: cards/, model/, compat/ and ui/) has at most [ALLOWED]'s
 * count of `optString(` calls (on a receiver or an implicit one, `with(raw) { optString(…) }`; a declaration isn't one),
 * comments and string literals aside: today's, when this was written. Some read HA's own
 * data, not config; they count all the same, and moving them to `text` (or a typed read) lowers the count. The count
 * only goes down: a file under its allowance fails until its entry comes down to match, and a file at none, or gone,
 * until its entry goes.
 */
class VitroRawConfigReadRatchetTest {
    private val engine = RepoFiles.modules.single { RepoFiles.rel(it) == "engines/engine-vitro" }

    /** Each in-scope main Kotlin source by its path below the engine's package, with its raw `optString(` count. */
    private val counts: Map<String, Int> by lazy {
        RepoFiles.sources(atLeast = 200, inModules = listOf(engine)) { it.extension == "kt" }
            .map { f -> RepoFiles.packagePath(f).removePrefix(PKG_PATH) to f }
            .filter { (path, _) -> SCOPE.any { path.startsWith(it) } && path !in EXEMPT }
            .associate { (path, f) -> path to RawReads.count(f.readText()) }
    }

    @Test
    fun noConfigFileReadsWithRawOptStringPastItsAllowance() {
        val problems = RawReads.check(counts, ALLOWED)
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
        assertTrue("the scan sees the engine's config code", counts.size > 150 && "cards/EntitiesCard.kt" in counts)
    }

    @Test
    fun theRatchetFailsGrowthAnUnlistedFileALoweredCountAndAnEntryLeftBehind() {
        assertEquals("comments and strings aside", 2, RawReads.count(
            "val a = o.optString(\"x\") // o.optString(\"y\")\n/* b.optString(\"z\") */ val s = \".optString(\"; val c = o.optString(\"w\", \"\")",
        ))
        // A call on an implicit receiver counts as a dotted one does; a declaration of an optString isn't a read.
        assertEquals("implicit receivers count", 2, RawReads.count(
            "val t = config.run { optString(\"title\") }\nval n = with(raw) { optString(\"name\", \"\") }",
        ))
        assertEquals("declarations don't", 0, RawReads.count(
            "fun optString(k: String) = k\noverride fun optString(key: String): String = \"\"\n" +
                "private fun JSONObject.optString(k: String, d: String) = d\nval myoptString = 1; val x = notoptString(\"y\")",
        ))
        val allowed = mapOf("cards/A.kt" to 2, "cards/B.kt" to 3, "cards/C.kt" to 1, "cards/Gone.kt" to 4)
        val problems = RawReads.check(mapOf("cards/A.kt" to 3, "cards/B.kt" to 1, "cards/C.kt" to 0, "cards/D.kt" to 1, "cards/E.kt" to 0), allowed)
        assertEquals(
            listOf(
                "cards/A.kt reads config with raw optString 3 times, over its allowance of 2: read a config key with JSONObject.text " +
                    "(model/ConfigText.kt), which reads a key left empty (JSON null) as none, not \"null\" (#1659)",
                "cards/B.kt is down to 1 raw optString read(s) from 3: lowered: update the allowlist, ALLOWED[\"cards/B.kt\"] = 1",
                "cards/C.kt has no raw optString read now: remove its entry from ALLOWED",
                "cards/D.kt reads config with raw optString 1 time(s) and has no allowance: read a config key with JSONObject.text " +
                    "(model/ConfigText.kt), which reads a key left empty (JSON null) as none, not \"null\" (#1659)",
                "cards/Gone.kt is gone: remove its entry from ALLOWED",
            ),
            problems,
        )
        assertEquals("at its allowance: nothing to say", emptyList<String>(), RawReads.check(mapOf("cards/A.kt" to 2), mapOf("cards/A.kt" to 2)))
    }

    internal object RawReads {
        /** [src]'s `.optString(` calls, comments and string literals aside ([KotlinComments.code]). */
        fun count(src: String): Int {
            val code = KotlinComments.code(src)
            return CALL.findAll(code).count { m ->
                val lineStart = code.lastIndexOf('\n', m.range.first) + 1
                !DECLARED.containsMatchIn(code.substring(lineStart, m.range.first))
            }
        }

        /** An `optString(` call: on a receiver (`o.optString(`) or an implicit one (`with(raw) { optString(` }). */
        private val CALL = Regex("""\boptString\(""")

        /** What comes before a declaration's name on its line: `fun `, or an extension's `fun JSONObject.`. */
        private val DECLARED = Regex("""\bfun\s+(?:[\w.<>?, ]+\.)?$""")

        fun check(counts: Map<String, Int>, allowed: Map<String, Int>): List<String> {
            val problems = ArrayList<String>()
            val use = "read a config key with JSONObject.text (model/ConfigText.kt), which reads a key left empty (JSON null) as none, not \"null\" (#1659)"
            for ((path, n) in counts.toSortedMap()) {
                val a = allowed[path]
                when {
                    a == null && n > 0 -> problems += "$path reads config with raw optString $n time(s) and has no allowance: $use"
                    a == null -> Unit
                    n > a -> problems += "$path reads config with raw optString $n times, over its allowance of $a: $use"
                    n == 0 -> problems += "$path has no raw optString read now: remove its entry from ALLOWED"
                    n < a -> problems += "$path is down to $n raw optString read(s) from $a: lowered: update the allowlist, ALLOWED[\"$path\"] = $n"
                }
            }
            for (path in allowed.keys - counts.keys) problems += "$path is gone: remove its entry from ALLOWED"
            return problems.sortedBy { it.substringBefore(' ') }
        }
    }

    companion object {
        const val PKG_PATH = "dev/glassworks/engine/vitro/"

        /** The engine's config code: cards, rows and elements, the model that parses them, the compat checks and the UI. */
        val SCOPE = listOf("cards/", "model/", "compat/", "ui/")

        /** The null-aware accessors themselves: `text` and `truthyText`/`nullishText`, each guarded by `isNull`. */
        val EXEMPT = setOf("model/ConfigText.kt", "cards/ConfigText.kt")

        /** Each file's raw `optString(` reads today (#1817): only ever lowered, never raised. */
        val ALLOWED: Map<String, Int> = mapOf(
            "cards/AlarmPanelCard.kt" to 1,
            "cards/AlertCard.kt" to 2,
            "cards/AreaCard.kt" to 5,
            "cards/AutoEntitiesCard.kt" to 4,
            "cards/BubbleCard.kt" to 4,
            "cards/ButtonCard.kt" to 1,
            "cards/ButtonCardModel.kt" to 1,
            "cards/CalendarCard.kt" to 4,
            "cards/ClockCard.kt" to 10,
            "cards/ClockWeatherCardModel.kt" to 3,
            "cards/CustomButtonCard.kt" to 15,
            "cards/DateCard.kt" to 6,
            "cards/EntitiesCard.kt" to 2,
            "cards/EntitiesHeaderFooter.kt" to 5,
            "cards/EntityCard.kt" to 2,
            "cards/EntityRowControls.kt" to 1,
            "cards/EntityRowSupport.kt" to 8,
            "cards/FullCalendarLocale.kt" to 3,
            "cards/GaugeCard.kt" to 2,
            "cards/GraphFooterView.kt" to 5,
            "cards/HaConfirmDialog.kt" to 2,
            "cards/HaHistory.kt" to 1,
            "cards/HaLogbook.kt" to 3,
            "cards/HaStateDisplay.kt" to 4,
            "cards/HeadingCard.kt" to 6,
            "cards/HistoryGraphCard.kt" to 5,
            "cards/HomeAdminCards.kt" to 4,
            "cards/HomeSummaryCard.kt" to 1,
            "cards/IframeCard.kt" to 8,
            "cards/LayoutCard.kt" to 14,
            "cards/LegacyWeatherCard.kt" to 5,
            "cards/LogbookCard.kt" to 1,
            "cards/MarkdownCard.kt" to 3,
            "cards/MiniGraphCard.kt" to 1,
            "cards/MiniGraphCompat.kt" to 3,
            "cards/MiniGraphConfig.kt" to 11,
            "cards/MoreInfoControls.kt" to 1,
            "cards/MoreInfoHistory.kt" to 7,
            "cards/MoreInfoSheet.kt" to 3,
            "cards/MoreInfoStateCards.kt" to 1,
            "cards/MoreInfoUpdate.kt" to 5,
            "cards/MoreInfoVacuum.kt" to 1,
            "cards/MoreInfoWeather.kt" to 1,
            "cards/MushroomChipsCard.kt" to 13,
            "cards/MushroomNumberCard.kt" to 2,
            "cards/MushroomParts.kt" to 1,
            "cards/MushroomSelectCard.kt" to 1,
            "cards/MushroomTileLayout.kt" to 3,
            "cards/MushroomTitleCard.kt" to 3,
            "cards/PictureCard.kt" to 6,
            "cards/PictureElementsCard.kt" to 14,
            "cards/PictureHeaderFooterView.kt" to 4,
            "cards/ShortcutCard.kt" to 4,
            "cards/SpecialRows.kt" to 8,
            "cards/StackInCard.kt" to 2,
            "cards/StatisticCard.kt" to 6,
            "cards/StatisticsGraphCard.kt" to 7,
            "cards/SwipeCard.kt" to 2,
            "cards/TemplateVariables.kt" to 4,
            "cards/ThermostatCard.kt" to 2,
            "cards/TileCard.kt" to 4,
            "cards/TileCardFeatures.kt" to 4,
            "cards/TileCardModeFeatures.kt" to 5,
            "cards/TileCardNumericFeatures.kt" to 2,
            "cards/TileFeatureControls.kt" to 1,
            "cards/TodoListCard.kt" to 5,
            "cards/ToggleGroupCard.kt" to 3,
            "cards/WeatherCard.kt" to 4,
            "cards/WeatherForecastHelpers.kt" to 3,
            "cards/WebIslandBridge.kt" to 13,
            "cards/WebIslandCardView.kt" to 2,
            "cards/WebIslandPage.kt" to 3,
            "compat/ButtonCardCompat.kt" to 3,
            "compat/DataImages.kt" to 2,
            "compat/IslandCardSizes.kt" to 3,
            "compat/NativeOptions.kt" to 5,
            "compat/WebFallback.kt" to 12,
            "model/EntityFilterConfig.kt" to 2,
            "model/EntityRowConfig.kt" to 7,
            "model/HaConfigErrors.kt" to 1,
            "model/HomeDashboardStrategy.kt" to 4,
            "model/HomeEntityFilters.kt" to 2,
            "model/HomeSummaries.kt" to 1,
            "model/LovelaceModel.kt" to 28,
            "model/OriginalStatesStrategy.kt" to 7,
            "model/ViewChrome.kt" to 3,
            "ui/ActionGestures.kt" to 1,
            "ui/HaGridLayout.kt" to 4,
            "ui/VitroCardBuilder.kt" to 2,
            "ui/VitroCardContext.kt" to 2,
            "ui/VitroSession.kt" to 2,
            "ui/VitroView.kt" to 1,
            "ui/VitroViewBuilders.kt" to 1,
        )
    }
}
