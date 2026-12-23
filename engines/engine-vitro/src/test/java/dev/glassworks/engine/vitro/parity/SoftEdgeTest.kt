/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A square that starts on a line's last soft column judges the line, not that column (#3628), and nothing else is judged
 * otherwise than before.
 *
 * The pair is `w324/power-sources-graph-split-light` on umbra's device run of 2a2e16364b, at (192, 102) in its crop, where a
 * line drops to the newest reading: 96 x 96 px at density 1.5. HA's line covers px 44 to 48 and Vitro's 45 to 47, and the
 * square at (48, 24) starts on HA's last column.
 */
class SoftEdgeTest {
    private val n = 96
    private val density = 1.5f

    private fun real(side: String): IntArray =
        ImageIO.read(requireNotNull(javaClass.getResource("soft-edge-$side.png"))).getRGB(0, 0, n, n, null, 0, n)

    private fun grey(v: Int) = 0xff000000.toInt() or (v * 0x10101)

    /** The picture as it is, and its line to the left of the square, over it and under it. */
    private val ways = listOf<Pair<String, (IntArray) -> IntArray>>(
        "upright" to { it },
        "upright, from the right" to ::mirrored,
        "level" to ::turned,
        "level, from below" to { turned(mirrored(it)) },
    )

    private fun turned(p: IntArray) = IntArray(n * n) { p[(it % n) * n + it / n] }
    private fun mirrored(p: IntArray) = IntArray(n * n) { p[(it / n) * n + n - 1 - it % n] }

    /** [p] with [xs] x [ys] painted by [color] (column, row). */
    private fun painted(p: IntArray, xs: IntRange, ys: IntRange, color: (Int, Int) -> Int) =
        IntArray(n * n) { i -> if (i % n in xs && i / n in ys) color(i % n, i / n) else p[i] }

    /** A line over white from row [top]: how much of each column from [x0] it covers, percent. */
    private fun line(x0: Int, cover: List<Int>, top: Int) = IntArray(n * n) { i ->
        if (i / n in top until 80) grey(255 - 235 * (cover.getOrNull(i % n - x0) ?: 0) / 100) else grey(255)
    }

    /** The columns measured in GeckoView, and Vitro's of the same line. */
    private val stretched = listOf(43, 90, 84, 32)
    private val sharp = listOf(26, 100, 100)

    private fun score(a: IntArray, b: IntArray, softEdges: Boolean = true) = ParityGates.worstSsim(a, b, n, n, density, softEdges = softEdges).ssim

    @Test
    fun theSameLineSoftAndSharpIsTheSameShape() {
        val pairs = mapOf("the real one" to (real("web") to real("vitro"))) +
            listOf(12, 26, 40, 44).associate { "from row $it" to (line(39, stretched, it) to line(39, sharp, it)) }
        for ((name, pair) in pairs) for ((way, f) in ways) {
            val now = score(f(pair.first), f(pair.second))
            assertTrue("$name, $way: $now", now >= 0.75)
        }
        assertEquals("the device run's red", 0.44, score(real("web"), real("vitro"), softEdges = false), 0.015)
        assertTrue("level too", score(turned(real("web")), turned(real("vitro")), softEdges = false) < ParityGates.MIN_SSIM)
    }

    /** The report points at the square that gave the score: the moved one, or the first one when that's judged as it is. */
    @Test
    fun aScoreComesWithTheSquareThatGaveIt() {
        fun at(a: IntArray, b: IntArray, softEdges: Boolean) = requireNotNull(ParityGates.worstSsim(a, b, n, n, density, softEdges = softEdges).at).take(2)
        // The line to the right of the square, which moves 6 px to it.
        val web = mirrored(line(39, stretched, 12))
        val vitro = mirrored(line(39, sharp, 12))
        assertEquals("the square with the soft edge", listOf(30, 12), at(web, vitro, softEdges = false))
        assertEquals("the one with the line", listOf(36, 12), at(web, vitro, softEdges = true))
        val short = mirrored(line(39, sharp, 18))
        assertEquals("a line that's too short is judged where it is", at(web, short, softEdges = false), at(web, short, softEdges = true))
    }

    /** Vitro's half of the real pair, broken: each is red where the line's end meets the square, as before. */
    @Test
    fun aBrokenLineBesideTheSquareIsStillRed() {
        val web = real("web")
        val vitro = real("vitro")
        fun at(x: Int, y: Int) = vitro[y * n + x]
        val broken = mapOf(
            "missing" to painted(vitro, 45..50, 24..62) { _, _ -> grey(255) },
            "2 px to the left" to painted(vitro, 40..54, 24..62) { x, y -> at(x + 2, y) },
            "2 px to the right" to painted(vitro, 40..54, 24..62) { x, y -> at(x - 2, y) },
            "4 px to the left" to painted(vitro, 40..54, 24..62) { x, y -> at(x + 4, y) },
            "4 px to the right" to painted(vitro, 40..54, 24..62) { x, y -> at(x - 4, y) },
            "twice as wide" to painted(vitro, 48..50, 24..62) { _, y -> at(47, y) },
            "without its corner" to painted(vitro, 45..50, 24..29) { _, _ -> grey(255) },
            "without its upper third" to painted(vitro, 45..50, 24..35) { _, _ -> grey(255) },
        )
        for ((name, b) in broken) for ((way, f) in ways) {
            val before = score(f(web), f(b), softEdges = false)
            assertEquals("$name, $way", before, score(f(web), f(b)), 0.0)
            if (!way.contains("from")) assertTrue("$name, $way: $before", before < ParityGates.MIN_SSIM)
        }
    }

    /**
     * Lines drawn from the measured columns, with their ends at, in and before the square's border: judged as before. The
     * shape check lets a line sit 2 CSS px off and be half as strong, before and after: the ink share has those.
     */
    @Test
    fun aBrokenLineIsJudgedAsBefore() {
        val red = setOf("missing", "4 px to the left", "6 px short", "3 px short")
        for (top in listOf(12, 26, 40, 44)) {
            val broken = mapOf(
                "missing" to line(39, emptyList(), top),
                "2 px to the left" to line(37, sharp, top),
                "2 px to the right" to line(41, sharp, top),
                "4 px to the left" to line(35, sharp, top),
                "4 px to the right" to line(43, sharp, top),
                "half as strong" to line(39, sharp.map { it / 2 }, top),
                "twice as wide" to line(39, sharp + listOf(100, 100), top),
                "3 px short" to line(39, sharp, top + 3),
                "6 px short" to line(39, sharp, top + 6),
            )
            for ((name, b) in broken) for ((way, f) in ways) {
                val a = f(line(39, stretched, top))
                val now = score(a, f(b))
                val before = score(a, f(b), softEdges = false)
                assertEquals("from row $top, $name, $way: $before, now $now", before < ParityGates.MIN_SSIM, now < ParityGates.MIN_SSIM)
                if (name in red) assertTrue("from row $top, $name, $way: $now", now < ParityGates.MIN_SSIM)
            }
        }
    }

    /** A line that belongs in the square, however thin, isn't a soft edge: only one side draws it, or it stands alone. */
    @Test
    fun aThinLineOfItsOwnAtTheBorderIsStillRed() {
        val blank = line(39, emptyList(), 12)
        for (cover in listOf(32, 60, 100)) for ((way, f) in ways) {
            val thin = f(line(42, listOf(cover), 12))
            assertEquals("$cover % alone, $way", score(thin, f(blank), softEdges = false), score(thin, f(blank)), 0.0)
            val beside = f(line(39, sharp + cover, 12))
            val without = f(line(39, sharp, 12))
            if (cover > 40) assertEquals("$cover % beside a line, $way", score(beside, without, softEdges = false), score(beside, without), 0.0)
        }
    }
}
