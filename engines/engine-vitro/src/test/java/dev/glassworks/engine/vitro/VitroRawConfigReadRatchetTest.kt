/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Keeps raw `optString` reads of card, row and element config from growing back (#1817, the rest of #1659).
 *
 * A YAML key left empty (`name:`) reaches a card as JSON `null`, and Android's org.json reads that with `optString` as
 * the text "null". Config is read with the null-aware helpers instead: `text()` (`model/ConfigText.kt`), or
 * `truthyText()`/`nullishText()` (`cards/ConfigText.kt`) where HA's own check isn't a plain truthy one.
 *
 * [ALLOWED] lists, per file, how many raw config reads it has today. A file counted per file, not per line, so moving
 * code around in it changes nothing. The test fails when a file reads more than its allowance (a new raw read: use a
 * helper), and when it reads fewer (one went away: lower the entry, or remove it at zero), so the list only shrinks.
 *
 * What counts as a config read ([RawReads.count]):
 * - **Where:** only files under [SCOPE], the folders that read card, row and element config (`cards/`, `model/`,
 *   `compat/`, `ui/`). The rest of the engine reads HA's own data: WebSocket replies and registries (`data/`), camera
 *   streams, energy prefs, theme files, the island bridge and Clarity's commands.
 * - **What:** every `optString(` there, on a `JSONObject` or a `JSONArray`, unless its receiver is plainly HA's data
 *   rather than config: a chain with a name from [PAYLOAD] in it (`stateObj.attributes`, `msg`,
 *   `ctx.haConfig()`, `ctx.haUser()`, `unitSystem`). A receiver the scan can't place (`o`, `c`, `it`), or one with a
 *   generic name (`result`, `user`, `error`, `meta`), counts as config: in a card that is what it often is, and config
 *   can hold an object by any of those names.
 * - **Not:** a read its line has already null-checked, the same receiver and the same key
 *   (`if (c.isNull("x")) … else c.optString("x")`, and the helpers themselves): `c.isNull("a") && c.optString("b")`
 *   still counts. Nor a declaration (`fun JSONObject.optString(…)`, an override), or anything in a comment or a string.
 */
class VitroRawConfigReadRatchetTest {
    private val engine = RepoFiles.modules.single { RepoFiles.rel(it) == "engines/engine-vitro" }

    /** Each in-scope main Kotlin source with raw config reads, by its path below the engine's package. */
    private val counts: Map<String, Int> by lazy {
        RepoFiles.sources(atLeast = 200, inModules = listOf(engine)) { it.extension == "kt" }
            .map { f -> RepoFiles.packagePath(f).removePrefix(PKG_PATH) to f }
            .filter { (path, _) -> SCOPE.any { path.startsWith(it) } }
            .associate { (path, f) -> path to RawReads.count(f.readText()) }
            .filterValues { it > 0 }
    }

    @Test
    fun noFileReadsConfigWithRawOptStringBeyondItsAllowance() {
        val problems = Ratchet.check(counts, ALLOWED)
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
        assertTrue("the scan sees the card files", counts.size > 50 && "model/LovelaceModel.kt" in counts)
    }

    // ---- Each check catches what it is for ----

    @Test
    fun theRatchetCatchesNewReadsAndAsksToShrink() {
        val counts = mapOf("cards/A.kt" to 3, "cards/B.kt" to 5, "cards/C.kt" to 1, "cards/D.kt" to 2)
        val allowed = mapOf("cards/B.kt" to 4, "cards/C.kt" to 2, "cards/D.kt" to 2, "cards/Gone.kt" to 1)
        val problems = Ratchet.check(counts, allowed)
        assertEquals(listOf("cards/A.kt", "cards/B.kt", "cards/C.kt", "cards/Gone.kt"), problems.map { it.substringBefore(' ') })
        assertTrue(problems[0], problems[0].contains("not in ALLOWED"))
        assertTrue(problems[1], problems[1].contains("over its allowance of 4"))
        assertTrue(problems[2], problems[2].contains("lower its entry in ALLOWED to 1"))
        assertTrue(problems[3], problems[3].contains("remove its entry"))
    }

    @Test
    fun theCountTellsConfigReadsFromHaData() {
        val config = listOf(
            """val a = config.raw.optString("name", "")""",
            """val b = raw.optJSONObject("tap_action")?.optString("navigation_path")""",
            "val c = row.raw\n    .optString(\"icon\")",
            """val d = (0 until arr.length()).map { arr.optString(it) }""",
            """fun JSONObject.k() = optString("bare")""",
            """val e = o.optString("entity", "").ifEmpty { null }""",
            // A generic name says nothing about where an object came from: config can hold one too.
            "val result = raw.optJSONObject(\"result\")\nval x = result?.optString(\"name\")",
            "val user = config.raw.optJSONObject(\"user\") ?: return\nval n = user.optString(\"name\")",
            "val error = card.raw.optJSONObject(\"error\")\nval t = error?.optString(\"text\")",
            """val m = meta.optString("title")""",
        )
        for (src in config) assertEquals(src, 1, RawReads.count(src))
        val notConfig = listOf(
            """val d = stateObj.attributes.optString("friendly_name")""",
            """val e = msg.optJSONObject("result")?.optString("id")""",
            "val e = msg\n    .optJSONObject(\"result\")\n    ?.optString(\"id\")",
            """val f = ctx.haConfig().optJSONObject("unit_system")?.optString("temperature")""",
            """val i = raw.text("x")""",
            """// raw.optString("in a comment")""",
            """val j = "raw.optString(in a string)"""",
            """val k = raw.myoptString("x")""",
        )
        for (src in notConfig) assertEquals(src, 0, RawReads.count(src))
        assertEquals(2, RawReads.count("""raw.optString("a") + card.raw.optString("b")"""))
    }

    @Test
    fun aNullCheckGuardsOnlyTheReadOfItsOwnReceiverAndKey() {
        val guarded = listOf(
            """val h = if (raw.isNull("x")) null else raw.optString("x")""",
            """val h = if (raw.optJSONObject("a")?.isNull("x") == true) null else raw.optJSONObject("a")?.optString("x")""",
            """fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key, "").ifEmpty { null }""",
            """val alt = if (config.has("alt") && !config.isNull("alt")) config.optString("alt") else null""",
            """val p = raw?.takeIf { it.has("prefix") && !it.isNull("prefix") }?.optString("prefix", "")""",
        )
        for (src in guarded) assertEquals(src, 0, RawReads.count(src))
        val unguarded = listOf(
            """val f = c.isNull("a") && c.optString("b") == "x"""",
            """val g = if (other.isNull("x")) null else raw.optString("x")""",
            """val h = if (raw.isNull(key)) null else raw.optString(other)""",
            """val i = if (raw.optJSONObject("a")?.isNull("x") == true) null else raw.optJSONObject("b")?.optString("x")""",
            """val v = if (!raw.isNull("vertical")) raw.optBoolean("vertical") else raw.optString("layout") == "vertical"""",
            """val p = raw?.takeIf { !it.isNull("prefix") }?.optString("suffix", "")""",
            """val p = if (it.isNull("prefix")) null else raw.optString("prefix")""",
        )
        for (src in unguarded) assertEquals(src, 1, RawReads.count(src))
    }

    @Test
    fun anOptStringDeclarationReadsNothing() {
        val declarations = listOf(
            """override fun optString(name: String): String = fallback""",
            """fun JSONObject.optString(key: String, fallback: Int): String = fallback.toString()""",
            """private fun <T> T.optString(key: String) = key""",
        )
        for (src in declarations) assertEquals(src, 0, RawReads.count(src))
    }

    private object Ratchet {
        fun check(counts: Map<String, Int>, allowed: Map<String, Int>): List<String> {
            val problems = ArrayList<String>()
            for ((path, n) in counts.toSortedMap()) {
                val allowance = allowed[path]
                when {
                    allowance == null -> problems += "$path has $n raw optString reads of config and is not in ALLOWED: $FIX"
                    n > allowance -> problems += "$path has $n raw optString reads of config, over its allowance of $allowance: $FIX"
                    n < allowance -> problems += "$path is down to $n raw optString reads of config: lower its entry in ALLOWED to $n"
                }
            }
            for (path in allowed.keys - counts.keys) problems += "$path has no raw optString reads of config left: remove its entry from ALLOWED"
            return problems.sortedBy { it.substringBefore(' ') }
        }

        const val FIX = "read card, row and element config with text() (model/ConfigText.kt), or truthyText()/nullishText() " +
            "(cards/ConfigText.kt) where HA's check isn't a truthy one (#1659); a read of HA's own data names its receiver " +
            "for it (attributes, msg, haConfig(), …: PAYLOAD in this test)"
    }

    /** Raw `optString` reads of config in Kotlin source [src]. */
    private object RawReads {
        private val READ = Regex("""(?<![\w$])optString\(""")
        private val NULL_CHECK = Regex("""(?<![\w$])isNull\(""")

        /** What leads up to a declared name on its line: `fun `, `fun JSONObject.`, `override fun <T> T.`. */
        private val DECLARATION = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.<>?, ]+\.)?$""")

        fun count(src: String): Int {
            // The same source twice, at the same columns: [code] to find calls in (strings blanked, so a string holds
            // no call), [text] to compare what a call reads (its strings kept).
            val code = KotlinComments.code(src)
            val text = KotlinComments.strip(src)
            return READ.findAll(code).count { m -> isConfigRead(code, text, m.range.first) }
        }

        private fun isConfigRead(code: String, text: String, at: Int): Boolean {
            val lineStart = code.lastIndexOf('\n', at - 1) + 1
            if (DECLARATION.containsMatchIn(code.substring(lineStart, at))) return false
            if (guarded(code, text, lineStart, at)) return false
            return names(receiver(code, at)).none { it in PAYLOAD }
        }

        /**
         * Is the read at [at] behind a null check of the same receiver and key, earlier on its line
         * (`if (c.isNull("x")) … else c.optString("x")`, or `c.takeIf { !it.isNull("x") }?.optString("x")`)? A check of
         * another key or object guards nothing.
         */
        private fun guarded(code: String, text: String, lineStart: Int, at: Int): Boolean {
            val read = call(code, text, at)
            val readReceiver = receiverRange(code, at)
            return NULL_CHECK.findAll(code.substring(lineStart, at)).any { m ->
                val at2 = lineStart + m.range.first
                val check = call(code, text, at2)
                check == read ||
                    // `it` inside the read's own `takeIf { … }`: the object the read is called on.
                    check.first == "it" && check.second == read.second && at2 in readReceiver && ".takeIf{" in read.first
            }
        }

        /** The receiver and first argument of the call whose name starts at [at], as [text] spells them, without whitespace. */
        private fun call(code: String, text: String, at: Int): Pair<String, String> {
            val open = code.indexOf('(', at)
            var end = open + 1
            var depth = 0
            while (end < code.length) {
                val c = code[end]
                if (c == '(' || c == '[' || c == '{') depth++
                else if (c == ')' || c == ']' || c == '}') { if (depth == 0) break; depth-- }
                else if (c == ',' && depth == 0) break
                end++
            }
            fun squash(s: String) = s.filterNot { it.isWhitespace() }
            return squash(receiver(code, at, text)) to squash(text.substring(open + 1, end))
        }

        /**
         * The expression `optString` at [at] is called on: `card.raw.optJSONObject("x")` for
         * `card.raw.optJSONObject("x")?.optString(…)`, across a chain's line breaks; "" for a bare call. It's found in
         * [code] and read from [text], the same source at the same columns.
         */
        fun receiver(code: String, at: Int, text: String = code): String = text.substring(receiverRange(code, at))

        /** Where [receiver] is in [code]: from its first name (a `!` before it is the condition's, not the chain's) to its dot. */
        fun receiverRange(code: String, at: Int): IntRange {
            var i = at
            if (code.getOrNull(i - 1) != '.') return at until at
            i--
            if (code.getOrNull(i - 1) == '?') i--
            val end = i
            var depth = 0
            var k = i - 1
            while (k >= 0) {
                val c = code[k]
                when {
                    c == ')' || c == ']' || c == '}' -> depth++
                    c == '(' || c == '[' || c == '{' -> if (depth == 0) break else depth--
                    depth > 0 -> Unit
                    c.isLetterOrDigit() || c == '_' || c == '.' || c == '?' || c == '!' -> Unit
                    c.isWhitespace() -> {
                        // A chain broken over lines (`msg\n  .optJSONObject(…)`, or `.optString(` itself on the next
                        // line) goes on; anything else ends it.
                        // So does a call's trailing lambda after its name (`raw.takeIf { … }`).
                        val next = code.substring(k, end).trimStart()
                        var b = k
                        while (b >= 0 && code[b].isWhitespace()) b--
                        val before = code.getOrNull(b)
                        val lambda = next.startsWith("{") && before != null && (before.isLetterOrDigit() || before == '_')
                        if (!(next.isEmpty() || next.startsWith(".") || next.startsWith("?.") || lambda)) break
                    }
                    else -> break
                }
                k--
            }
            var start = k + 1
            while (start < end && code[start] == '!') start++
            return start until end
        }

        /** The names a receiver chain is made of, at its top level (not inside a call's parentheses or a lambda): `ctx`, `haConfig`, `optJSONObject` for `ctx.haConfig().optJSONObject(…)`. */
        fun names(chain: String): List<String> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var depth = 0
            fun flush() { if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() } }
            for (c in chain) {
                when {
                    c == '(' || c == '[' || c == '{' -> { if (depth == 0) flush(); depth++ }
                    c == ')' || c == ']' || c == '}' -> depth--
                    depth > 0 -> Unit
                    c.isLetterOrDigit() || c == '_' -> cur.append(c)
                    else -> flush()
                }
            }
            flush()
            return out
        }
    }

    private companion object {
        const val PKG_PATH = "dev/glassworks/engine/vitro/"

        /** The engine's folders that read card, row and element config. */
        val SCOPE = listOf("cards/", "model/", "compat/", "ui/")

        /**
         * Names that mark a receiver as HA's own data, not config: an entity's attributes, a WebSocket message, HA's
         * core config, its user and unit system. Only names no card config goes by: a generic one (`result`, `user`,
         * `error`, `meta`) can hold an object read out of config as easily as HA's reply, so it counts as config.
         */
        val PAYLOAD = setOf(
            "attributes", "attrs", "stateObj",
            "msg",
            "haConfig", "haUser", "currentUser", "unitSystem",
        )

        /**
         * Raw config reads per file when this was written (2026-12-10). Lower an entry when a read moves to a helper
         * (the test says to what), and remove it at zero. Never raise one: read the new key with a helper.
         */
        val ALLOWED: Map<String, Int> = mapOf(
            "cards/AlarmPanelCard.kt" to 1,
            "cards/AlertCard.kt" to 2,
            "cards/AreaCard.kt" to 5,
            "cards/AutoEntitiesCard.kt" to 4,
            "cards/BubbleCard.kt" to 4,
            "cards/ButtonCard.kt" to 1,
            "cards/ButtonCardModel.kt" to 1,
            "cards/CalendarCard.kt" to 4,
            "cards/ClockCard.kt" to 8,
            "cards/ClockWeatherCardModel.kt" to 2,
            "cards/ConfigText.kt" to 2,
            "cards/CustomButtonCard.kt" to 15,
            "cards/DateCard.kt" to 6,
            "cards/EntitiesCard.kt" to 1,
            "cards/EntitiesHeaderFooter.kt" to 5,
            "cards/EntityCard.kt" to 2,
            "cards/EntityRowControls.kt" to 1,
            "cards/EntityRowSupport.kt" to 1,
            "cards/FullCalendarLocale.kt" to 3,
            "cards/GaugeCard.kt" to 2,
            "cards/GraphFooterView.kt" to 5,
            "cards/HaConfirmDialog.kt" to 2,
            "cards/HaHistory.kt" to 1,
            "cards/HaLogbook.kt" to 2,
            "cards/HeadingCard.kt" to 6,
            "cards/HistoryGraphCard.kt" to 4,
            "cards/HomeAdminCards.kt" to 3,
            "cards/HomeSummaryCard.kt" to 1,
            "cards/IframeCard.kt" to 8,
            "cards/LayoutCard.kt" to 13,
            "cards/LegacyWeatherCard.kt" to 5,
            "cards/MarkdownCard.kt" to 2,
            "cards/MiniGraphCard.kt" to 1,
            "cards/MiniGraphCompat.kt" to 3,
            "cards/MiniGraphConfig.kt" to 9,
            "cards/MoreInfoControls.kt" to 1,
            "cards/MoreInfoHistory.kt" to 6,
            "cards/MoreInfoSheet.kt" to 1,
            "cards/MoreInfoStateCards.kt" to 1,
            "cards/MoreInfoUpdate.kt" to 4,
            "cards/MoreInfoVacuum.kt" to 1,
            "cards/MushroomChipsCard.kt" to 10,
            "cards/MushroomNumberCard.kt" to 2,
            "cards/MushroomParts.kt" to 1,
            "cards/MushroomSelectCard.kt" to 1,
            "cards/MushroomTileLayout.kt" to 1,
            "cards/MushroomTitleCard.kt" to 3,
            "cards/PictureCard.kt" to 6,
            "cards/PictureElementsCard.kt" to 14,
            "cards/PictureHeaderFooterView.kt" to 3,
            "cards/ShortcutCard.kt" to 4,
            "cards/SpecialRows.kt" to 7,
            "cards/StackInCard.kt" to 2,
            "cards/StatisticCard.kt" to 6,
            "cards/StatisticsGraphCard.kt" to 6,
            "cards/SwipeCard.kt" to 2,
            "cards/TemplateVariables.kt" to 3,
            "cards/ThermostatCard.kt" to 1,
            "cards/TileCard.kt" to 3,
            "cards/TileCardFeatures.kt" to 4,
            "cards/TileCardModeFeatures.kt" to 5,
            "cards/TileCardNumericFeatures.kt" to 2,
            "cards/TileFeatureControls.kt" to 1,
            "cards/TodoListCard.kt" to 4,
            "cards/ToggleGroupCard.kt" to 3,
            "cards/WeatherCard.kt" to 2,
            "cards/WebIslandBridge.kt" to 3,
            "cards/WebIslandPage.kt" to 3,
            "compat/ButtonCardCompat.kt" to 3,
            "compat/DataImages.kt" to 2,
            "compat/IslandCardSizes.kt" to 3,
            "compat/NativeOptions.kt" to 5,
            "compat/WebFallback.kt" to 12,
            "model/EntityFilterConfig.kt" to 2,
            "model/EntityRowConfig.kt" to 4,
            "model/HaConfigErrors.kt" to 1,
            "model/HomeDashboardStrategy.kt" to 3,
            "model/HomeEntityFilters.kt" to 1,
            "model/LovelaceModel.kt" to 28,
            "model/OriginalStatesStrategy.kt" to 7,
            "model/ViewChrome.kt" to 3,
            "ui/ActionGestures.kt" to 1,
            "ui/HaGridLayout.kt" to 3,
            "ui/VitroCardContext.kt" to 1,
            "ui/VitroView.kt" to 1,
            "ui/VitroViewBuilders.kt" to 1,
        )
    }
}
