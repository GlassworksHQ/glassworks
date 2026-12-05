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
        val outside = gates.filterKeys { it != TABLE && it !in GATES_ELSEWHERE }.values.flatten()
        assertTrue(
            "version checks outside HaRelease's table: give each a HaChange row (data/HaRelease.kt) and a line in the engine README's " +
                "\"Home Assistant releases\" table, and gate with HaRelease.has:\n${outside.joinToString("\n")}",
            outside.isEmpty(),
        )
        // An allowlisted file keeps exactly the gates it is allowed: one that moved to its row leaves the list with it.
        for ((path, allowed) in GATES_ELSEWHERE) {
            val left = gates[path].orEmpty()
            assertEquals("$path is allowed $allowed old gate(s) and has ${left.size}: lower its GATES_ELSEWHERE entry, or drop it\n${left.joinToString("\n")}", allowed, left.size)
        }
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

        /** A version check: the release helpers, called or referenced, or a year and month pair. */
        val GATE = Regex("""\b(atLeast|haAtLeast|is20\d{4})\s*\(|::\s*(atLeast|haAtLeast|is20\d{4})\b|\b20\d\d\s*,\s*\d{1,2}\s*[,)]""")

        /** A read of HA's version: `get_config`'s `version`, auth_ok's `ha_version`, the theme catalog's. */
        val VERSION_READ = Regex("""optString\(\s*"(ha_)?version"|\.haVersion\b""")

        /**
         * Gates in files other work owns today, still on the old helpers, with exactly how many each has. Each moves to its
         * row when the file is free: MoreInfoSheet's media Stop row is `is202612` today, MEDIA_MORE_INFO_STOP's row.
         */
        val GATES_ELSEWHERE = mapOf("dev/glassworks/engine/vitro/cards/MoreInfoSheet.kt" to 1)

        /** Where HA's version is read, and why. Each hands it to [HaRelease.has] or keeps it for that. */
        val VERSION_READERS = mapOf(
            TABLE to "the table",
            "dev/glassworks/engine/vitro/data/HaBootstrapMetadata.kt" to "auth_ok's ha_version, kept for the theme catalog",
            "dev/glassworks/engine/vitro/data/HaDashboardClient.kt" to "the facade's haVersion and onConnected, handed through from HaBootstrapMetadata",
            "dev/glassworks/engine/vitro/theme/ThemeResolver.kt" to "the catalog's version: COVER_ACTIVE_COLOR, THEME_PRIMARY_PALETTE",
            "dev/glassworks/engine/vitro/ui/VitroViewRouting.kt" to "the view cache's theme key (no gate: a new release resolves the theme again)",
            "dev/glassworks/engine/vitro/cards/MoreInfoUpdate.kt" to "RELEASE_NOTES_LANGUAGE, sent only to an HA known to have it",
            "dev/glassworks/engine/vitro/data/WarmDashboardCache.kt" to "the theme catalog's version, kept on disk with the themes for the warm start (no gate)",
        )
    }
}

/**
 * Kotlin (and Java) source with its comments blanked out, line breaks kept so lines keep their numbers. It reads strings
 * as the compiler does, so a comment opener (slash-star) or a URL's `//` inside one opens nothing: plain strings with
 * their escapes and `${…}` templates (code again, strings inside them included), raw `"""` strings, char literals and
 * backticked names.
 * Block comments nest, as Kotlin's do.
 */
internal object KotlinComments {
    private enum class Mode { CODE, STRING, RAW }

    /** A template's code inside a string: the string it returns to, and the braces opened since. */
    private class Template(val back: Mode, var depth: Int = 0)

    fun strip(src: String): String {
        val out = StringBuilder(src.length)
        val templates = ArrayDeque<Template>()
        var mode = Mode.CODE
        var i = 0
        fun blank(to: Int) {
            for (k in i until to) out.append(if (src[k] == '\n') '\n' else ' ')
            i = to
        }
        fun copy(to: Int) {
            out.append(src, i, to)
            i = to
        }
        while (i < src.length) {
            val c = src[i]
            when (mode) {
                Mode.CODE -> when {
                    src.startsWith("//", i) -> blank(src.indexOf('\n', i).let { if (it < 0) src.length else it })
                    src.startsWith("/*", i) -> {
                        var open = 0
                        var j = i
                        while (j < src.length) {
                            if (src.startsWith("/*", j)) { open++; j += 2 } else if (src.startsWith("*/", j)) { open--; j += 2; if (open == 0) break } else j++
                        }
                        blank(j.coerceAtMost(src.length))
                    }
                    src.startsWith("\"\"\"", i) -> { copy(i + 3); mode = Mode.RAW }
                    c == '"' -> { copy(i + 1); mode = Mode.STRING }
                    c == '\'' -> {
                        val close = src.indexOf('\'', if (src.getOrNull(i + 1) == '\\') i + 3 else i + 2)
                        copy(if (close < 0) i + 1 else close + 1)
                    }
                    c == '`' -> copy(src.indexOf('`', i + 1).let { if (it < 0) i + 1 else it + 1 })
                    c == '{' && templates.isNotEmpty() -> { templates.last().depth++; copy(i + 1) }
                    c == '}' && templates.isNotEmpty() -> {
                        copy(i + 1)
                        val t = templates.last()
                        if (t.depth == 0) { templates.removeLast(); mode = t.back } else t.depth--
                    }
                    else -> copy(i + 1)
                }
                Mode.STRING -> when {
                    c == '\\' -> copy((i + 2).coerceAtMost(src.length))
                    c == '"' || c == '\n' -> { copy(i + 1); mode = Mode.CODE }
                    src.startsWith("${'$'}{", i) -> { copy(i + 2); templates.addLast(Template(Mode.STRING)); mode = Mode.CODE }
                    else -> copy(i + 1)
                }
                Mode.RAW -> when {
                    src.startsWith("\"\"\"", i) -> {
                        var j = i + 3
                        while (j < src.length && src[j] == '"') j++
                        copy(j)
                        mode = Mode.CODE
                    }
                    src.startsWith("${'$'}{", i) -> { copy(i + 2); templates.addLast(Template(Mode.RAW)); mode = Mode.CODE }
                    else -> copy(i + 1)
                }
            }
        }
        return out.toString()
    }
}
