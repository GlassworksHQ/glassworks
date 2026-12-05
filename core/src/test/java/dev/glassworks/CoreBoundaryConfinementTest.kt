/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Enforces architecture boundaries and UI string conventions that previously lived only as prose:
 * - `pane-api/` and `panes/` never reference `GlassworksRuntime` or S1-specific frame code.
 * - `core/` never imports `dev.glassworks.s1` or touches S1-specific device paths (`/dev/ttyS3`, `AqaraS1Plus`).
 * - User-visible Android strings (`res/values/strings.xml`) contain no exclamation marks.
 */
class CoreBoundaryConfinementTest {
    private val paneAndApiModules: List<File> by lazy {
        RepoFiles.appModules.filter { m ->
            val rel = RepoFiles.rel(m)
            rel == "pane-api" || rel.startsWith("panes/")
        }
    }

    private val coreModules: List<File> by lazy {
        RepoFiles.appModules.filter { RepoFiles.rel(it) == "core" }
    }

    @Test
    fun paneApiAndSharedPanesNeverReferenceGlassworksRuntime() {
        val sources = RepoFiles.code(atLeast = 30, inModules = paneAndApiModules)
        val found = sources.flatMap { f ->
            stripComments(f.readLines()).mapNotNull { (lineNo, code) ->
                if ("GlassworksRuntime" in code) "${RepoFiles.rel(f)}:$lineNo: ${code.trim()}" else null
            }
        }
        assertEquals("pane-api and panes must depend on Glassworks/PaneContext, never GlassworksRuntime", emptyList<String>(), found)
    }

    @Test
    fun coreAndSharedPanesStayFreeOfS1FrameInternals() {
        val sources = RepoFiles.code(atLeast = 80, inModules = coreModules + paneAndApiModules)
        val forbidden = Regex("""dev\.glassworks\.s1|/dev/ttyS3|AqaraS1Plus""")
        val found = sources.flatMap { f ->
            stripComments(f.readLines()).mapNotNull { (lineNo, code) ->
                if (forbidden.containsMatchIn(code)) "${RepoFiles.rel(f)}:$lineNo: ${code.trim()}" else null
            }
        }
        assertEquals("S1-specific internals belong in frames/aqara-s1-plus, behind a frame seam", emptyList<String>(), found)
    }

    @Test
    fun userVisibleStringsContainNoExclamationMarks() {
        val xmls = RepoFiles.sources(atLeast = 2, inModules = RepoFiles.appModules) { it.name == "strings.xml" }
        val found = xmls.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("<string ") && "!" in trimmed && !trimmed.startsWith("<!--")) {
                    "${RepoFiles.rel(f)}:${i + 1}: $trimmed"
                } else {
                    null
                }
            }
        }
        assertEquals("User-visible UI strings should stay calm and plain (no exclamation marks)", emptyList<String>(), found)
    }

    @Test
    fun commentStripperIgnoresDocsAndCatchesCode() {
        val sample = listOf(
            "/** dev.glassworks.s1 in kdoc",
            " * /dev/ttyS3 in kdoc",
            " */",
            "// GlassworksRuntime in line comment",
            "val x = GlassworksRuntime::class",
        )
        val kept = stripComments(sample)
        assertEquals(listOf(5 to "val x = GlassworksRuntime::class"), kept)
        assertTrue(kept.single().second.contains("GlassworksRuntime"))
    }

    private fun stripComments(lines: List<String>): List<Pair<Int, String>> {
        val out = mutableListOf<Pair<Int, String>>()
        var inBlock = false
        for ((idx, raw) in lines.withIndex()) {
            var line = raw
            if (inBlock) {
                val end = line.indexOf("*/")
                if (end < 0) continue
                line = line.substring(end + 2)
                inBlock = false
            }
            while (true) {
                val start = line.indexOf("/*")
                if (start < 0) break
                val end = line.indexOf("*/", start + 2)
                if (end < 0) {
                    line = line.substring(0, start)
                    inBlock = true
                    break
                }
                line = line.substring(0, start) + line.substring(end + 2)
            }
            val slash = line.indexOf("//")
            if (slash >= 0) line = line.substring(0, slash)
            if (line.isNotBlank()) out.add((idx + 1) to line)
        }
        return out
    }
}
