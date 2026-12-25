/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Keeps clip paths out of what draws on every frame, unless there's a reason.
 *
 * On Android 6 to 8.1 `canvas.clipPath` with a round shape is dear on a slow graphics chip, and a card without a hardware layer
 * draws again on every frame of a scroll. With one in each slider, a view full of dimmers had 4 of 10 frames late, and 1 in 12
 * without (NSPanel Pro 120, Android 8.1, 2026-12-25). From Android 9 on the path is the cheaper one: the same view was as fast
 * with it, and took 12 MB less graphics memory than with outlines (Aqara S1 Plus, Android 10).
 *
 * What to use instead: `drawRoundRect` with the shader or color, for a shape of one paint;
 * [dev.glassworks.engine.vitro.cards.RoundClip], for all a view draws, which picks the cheaper one.
 *
 * [ALLOWED] has each file with its calls and why they're there. A new call needs its reason here; one that goes, goes here too.
 */
class VitroClipPathRatchetTest {
    private val engine = RepoFiles.modules.single { RepoFiles.rel(it) == "engines/engine-vitro" }

    private val counts: Map<String, Int> by lazy {
        RepoFiles.sources(atLeast = 200, inModules = listOf(engine)) { it.extension == "kt" }
            .associate { f -> RepoFiles.packagePath(f).removePrefix("dev/glassworks/engine/vitro/") to count(f.readText()) }
            .filterValues { it > 0 }
    }

    /** The calls in [source], not the names of paths and not what comments say. */
    private fun count(source: String): Int =
        source.replace(COMMENT, "").lineSequence().sumOf { line -> CALL.findAll(line.substringBefore("//")).count() }

    @Test fun everyClipPathHasItsReason() {
        val problems = (counts.keys + ALLOWED.keys).sorted().mapNotNull { file ->
            val (now, known) = (counts[file] ?: 0) to (ALLOWED[file]?.first ?: 0)
            if (now == known) null else "$file has $now, not $known: " + if (now > known) "draw it another way, or add it to ALLOWED with its reason" else "lower its entry in ALLOWED"
        }
        assertTrue("a clip path costs a slow panel its frames: see this class, then\n" + problems.joinToString("\n"), problems.isEmpty())
        for ((file, why) in ALLOWED) assertTrue("$file: why?", why.second.length > 20)
    }

    @Test fun itCountsCallsAlone() {
        assertEquals(2, count("canvas.clipPath(a)\ncanvas.clipOutPath(b)"))
        assertEquals(0, count("private val clipPath = Path()\n/** canvas.clipPath(a) */\nx() // clipPath(b)\ncorners.path(bounds, dp, clipPath)"))
    }

    private companion object {
        val COMMENT = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
        val CALL = Regex("""\bclip(Out)?Path\(""")

        const val DIALOG = "in a dialog or More Info, which draws no scrolling dashboard"
        const val UNMEASURED = "on main before this test; its cost on a slow panel isn't measured yet"

        val ALLOWED = mapOf(
            "cards/ClockWeatherListGrid.kt" to (1 to "a track's shadow outside the track alone, a row each: $UNMEASURED"),
            "cards/ColorTempSlider.kt" to (1 to DIALOG),
            "cards/HaSkeletonText.kt" to (1 to "the wave over a placeholder, only while something loads"),
            "cards/HaTimeField.kt" to (1 to "corners that differ, in a field that's being typed in"),
            "cards/LightModeButton.kt" to (1 to DIALOG),
            "cards/MeteoconSvg.kt" to (1 to "a clip the picture's own file asks for"),
            "cards/MiniMediaPlayerParts.kt" to (1 to "a cover that's contained (full-cover-fit), one in a card"),
            "cards/MoreInfoControls.kt" to (3 to DIALOG),
            "cards/MoreInfoCover.kt" to (1 to DIALOG),
            "cards/MoreInfoUpdate.kt" to (1 to DIALOG),
            "cards/PictureStateBadge.kt" to (1 to "a picture in the badge's circle, for badges that have one"),
            "cards/RoundClip.kt" to (2 to "from Android 9 on; below, for corners that differ and a software canvas, which can't clip by an outline"),
            "cards/TileLightColor.kt" to (1 to "the cursor's shadow outside the cursor alone, one in a tile, from Android 9 on"),
            "cards/TileTextButtons.kt" to (1 to "corners that differ, which an outline can't clip to before Android 13"),
            "ui/BoxShadows.kt" to (1 to "outside the card alone, as a shadow's bitmap is made"),
            "ui/HaCardDrawable.kt" to (1 to "what a card with a shadow holds, which its own outline would cut the shadow from"),
            "ui/SidebarTabsView.kt" to (1 to "the shadow outside the one pill of tabs a sidebar view has"),
        )
    }
}
