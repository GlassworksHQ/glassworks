/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.device.ShownChars
import dev.glassworks.engine.vitro.device.VitroDump
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #3079: a character whose middle is within half a device px of the clip's edge, inside or out, on both engines, reads
 * either way ([ParityGates.sameButEdge]). Each run is read from its characters' middles as the dumps read them
 * ([ShownChars.Edges], [VitroDump.Lines]; lib/devicepage.mjs on the web, [web]), against the edge at 111.0 device px of
 * Bubble's name marquee at w150 (m-bubble-state-light-off).
 */
class EdgeCharsTest {
    private val name = "Kitchen Pendant"

    /** The name's middles, device px from its start: the "d" (char 11) at [d], the "n" before it at [n]. */
    private fun middles(d: Float, n: Float = 104f): FloatArray = FloatArray(name.length) { i ->
        when {
            i < 10 -> n - (10 - i) * 7f
            i == 10 -> n
            i == 11 -> d
            else -> d + (i - 11) * 7f
        }
    }

    /** A text's middles 7 px apart, the char at [k] at [mid]. */
    private fun middles(text: String, k: Int, mid: Float): FloatArray = FloatArray(text.length) { i -> mid + (i - k) * 7f }

    /** How a dump reads a char's middle: whether it shows, shows for sure, and may show. */
    private class Reader(val shows: (Float) -> Boolean, val sure: (Float) -> Boolean, val may: (Float) -> Boolean)

    /** Vitro's dump against [edges] (ShownChars.Edges). */
    private fun vitro(edges: ShownChars.Edges) = Reader({ edges.shows(it, it) }, { edges.sure(it, it) }, { edges.may(it, it) })

    /** The web probe against an edge from [l] to [r] (lib/devicepage.mjs: `shown`, and `spell`'s strict bounds inside). */
    private fun web(l: Float = -100f, r: Float = 111f): Reader {
        val e = ShownChars.EDGE
        return Reader({ it in l..r }, { it > l + e && it < r - e }, { it >= l - e && it <= r + e })
    }

    /** The edge both read against: at 111.0, exact. */
    private val exact = vitro(ShownChars.Edges(-100, 111, 111f))

    /**
     * One side's run of [lines] (each a text and its middles), read as its dump reads it with [reader] ([VitroDump.Lines]):
     * shown, and the edges moved in and out by [ShownChars.EDGE]. [lines] overrides the line count it reads.
     */
    private fun readLines(lines: List<Pair<String, FloatArray>>, reader: Reader = exact, count: Int? = null): ParityGates.Run {
        val read = VitroDump.Lines()
        for ((t, mids) in lines) {
            fun at(f: (Float) -> Boolean) = buildString { for (i in t.indices) if (f(mids[i])) append(t[i]) }
            read.add(at(reader.shows), at(reader.sure), at(reader.may))
        }
        val shown = VitroDump.readable(read.visible)
        val edgeChars = read.edgeChars(shown, false)
        val text = lines.joinToString(" ") { it.first }
        return ParityGates.Run(shown, text, count ?: read.lines, null, 13.0, 600, inner = edgeChars?.first, outer = edgeChars?.second)
    }

    private fun read(mids: FloatArray, text: String = name, lines: Int? = null, reader: Reader = exact) =
        readLines(listOf(text to mids), reader, lines)

    private fun problems(web: ParityGates.Run, vitro: ParityGates.Run) =
        ParityGates.matchTexts(listOf(web), listOf(vitro)).flatMap { it.problems }

    @Test
    fun theDOnTheEdgeReadsEitherWay() {
        // HA's page: the "d" at 111.024, just out. Vitro (Android's advances): 110.963, just in.
        val web = read(middles(111.024f))
        val vitro = read(middles(110.963f))
        assertEquals("Kitchen Pen", web.visible)
        assertEquals("Kitchen Pend", vitro.visible)
        assertTrue(problems(web, vitro).toString(), problems(web, vitro).isEmpty())
        // And the other way round: the web shows it, Vitro doesn't.
        assertTrue(problems(vitro, web).isEmpty())
    }

    /** `w150/rtl-he-entities-assumed-state` (#3822): two names end in "t", and Vitro describes each row by its whole name. */
    @Test
    fun aRowsDescriptionDoesNotStandForACutNameVitroDraws() {
        fun run(visible: String, text: String, y: Int, inner: String? = null, outer: String? = null) =
            ParityGates.Run(visible, text, 1, intArrayOf(0, y, 8, 26), 14.0, 400, inner = inner, outer = outer)
        val gate = run("t", "Gate light", 300)
        val web = listOf(run("t", "RF socket", 0, "t", "et"), gate)
        val described = listOf("RF socket", "Gate light")
        fun problems(vitro: ParityGates.Run?) = ParityGates.matchTexts(web, listOfNotNull(vitro, gate), described).flatMap { it.problems }
        assertEquals(emptyList<String>(), problems(run("et", "RF socket", 0, "t", "et")))
        // A character that shows for sure on one side only is still told: the "e" of "et", and the "k" before it.
        assertEquals(listOf("shows other characters: web “t”, Vitro “et”"), problems(run("et", "RF socket", 0)))
        assertEquals(listOf("shows other characters: web “t”, Vitro “ket”"), problems(run("ket", "RF socket", 0, "ket", "ket")))
        // Nor does the description stand for it where Vitro draws nothing: a "t" isn't one of its words (#4409).
        assertEquals(listOf("not in Vitro: “t”"), problems(null))
    }

    /** Two "Living Room Temperature" rows at w150 (#5032). The second web fragment matches the first Vitro one. */
    @Test
    fun repeatedNamesKeepTheirOwnRowsWhenBothEndOnAnEdge() {
        fun run(y: Int, visible: String, width: Int, outer: String? = null) =
            ParityGates.Run(visible, "Living Room Temperature", 1, intArrayOf(73, y, width, 17), 14.0, 400,
                inner = outer?.let { visible }, outer = outer)
        val web = listOf(run(16, "Liv", 18), run(64, "Li", 11))
        val first = run(16, "Li", 11, "Liv")
        val second = run(64, "L", 8, "Li")
        val at = intArrayOf(0, 0)
        fun match(vararg rows: ParityGates.Run) = ParityGates.matchTexts(web, rows.toList(), webAt = at, vitroAt = at)
        for (pairs in listOf(match(first, second), match(second, first))) {
            assertEquals(emptyList<String>(), pairs.flatMap { it.problems })
            assertEquals(listOf(16, 64), pairs.map { it.vitro?.box?.get(1) })
        }
        // No edge at the missing letter, a whole letter missing, or no second row.
        assertTrue(match(run(16, "Li", 11), second).any { it.problems.isNotEmpty() })
        assertTrue(match(run(16, "L", 8, "Li"), second).any { it.problems.isNotEmpty() })
        assertTrue(match(first).any { it.problems.isNotEmpty() })
    }

    /** `w324/rtl-he-glance-narrow-columns` (#4409): the edge is at the "פ"'s middle in Vitro only, the line 1.2 px apart. */
    @Test
    fun aLineAPxApartMayShowTheCharOnItsEdge() {
        fun run(visible: String, x: Int, w: Int, inner: String? = null, outer: String? = null) =
            ParityGates.Run(visible, "מופעל", 1, intArrayOf(x, 149, w, 26), 14.0, 400, inner = inner, outer = outer)
        val at = intArrayOf(0, 0)
        fun problems(web: ParityGates.Run, vitro: ParityGates.Run) = ParityGates.matchTexts(listOf(web), listOf(vitro), webAt = at, vitroAt = at).flatMap { it.problems }
        val web = run("מו", 119, 20)
        assertEquals(emptyList<String>(), problems(web, run("מופ", 107, 33, "מו", "מופ")))
        assertEquals(emptyList<String>(), problems(run("מופ", 107, 33, "מו", "מופ"), web))
        // Shown for sure, or another character missing, or the line in another place: told as before.
        assertEquals(1, problems(web, run("מופ", 107, 33)).size)
        assertEquals(1, problems(web, run("מופע", 95, 45, "מופ", "מופע")).size)
        assertEquals(1, problems(web, run("מופ", 112, 33, "מו", "מופ")).size)
        // The cut end in the same place doesn't count: this line starts 5 px further left.
        assertEquals(1, problems(run("מו", 107, 28), run("מופ", 107, 33, "מו", "מופ")).size)
        // The edge at a letter of its own on each side: a whole letter more, not a px.
        assertEquals(1, problems(run("מופ", 107, 33, "מו", "מופ"), run("מופע", 105, 35, "מופ", "מופע")).size)
    }

    /** The same from the left: "Kitchen Pen" and "Kitchen Pend", its start 1 px apart, and 3. */
    @Test
    fun aLeftToRightLineIsHeldAtItsLeft() {
        fun run(visible: String, x: Int, w: Int, inner: String? = null, outer: String? = null) =
            ParityGates.Run(visible, name, 1, intArrayOf(x, 0, w, 20), 13.0, 600, inner = inner, outer = outer)
        val at = intArrayOf(0, 0)
        fun problems(vitro: ParityGates.Run) = ParityGates.matchTexts(listOf(run("Kitchen Pen", 10, 90)), listOf(vitro), webAt = at, vitroAt = at).flatMap { it.problems }
        assertEquals(emptyList<String>(), problems(run("Kitchen Pend", 11, 99, "Kitchen Pen", "Kitchen Pend")))
        assertEquals(1, problems(run("Kitchen Pend", 13, 87, "Kitchen Pen", "Kitchen Pend")).size)
    }

    /** #4206 / #4401: "Energy" clipped on the left edge of an RTL card ("rgy" vs "ergy"), right edge within 1 px. */
    @Test
    fun aLeftClippedEnglishHeaderOnAnRtlCardIsHeldAtItsRight() {
        fun run(visible: String, x: Int, w: Int, inner: String? = null, outer: String? = null) =
            ParityGates.Run(visible, "Energy", 1, intArrayOf(x, 0, w, 20), 12.0, 400, inner = inner, outer = outer)
        val at = intArrayOf(0, 0)
        fun problems(web: ParityGates.Run, vitro: ParityGates.Run) =
            ParityGates.matchTexts(listOf(web), listOf(vitro), webAt = at, vitroAt = at).flatMap { it.problems }
        val web = run("rgy", 4, 21) // right edge = 25
        val vitro = run("ergy", -4, 29, inner = "rgy", outer = "ergy") // right edge = 25
        assertEquals(emptyList<String>(), problems(web, vitro))
        assertEquals(emptyList<String>(), problems(vitro, web))
        // Right edge 4 px off still fails, and neither side marking the edge still fails.
        assertEquals(1, problems(web, run("ergy", 0, 29, inner = "rgy", outer = "ergy")).size)
        assertEquals(1, problems(web, run("ergy", -4, 29)).size)
    }

    @Test
    fun aCharOnePxInsideStillFails() {
        val web = read(middles(111.024f))
        val vitro = read(middles(110f))
        assertEquals("Kitchen Pend", vitro.visible)
        assertTrue(problems(web, vitro).single().startsWith("shows other characters"))
    }

    @Test
    fun aCharOneOfTheEnginesLeavesOutStillFails() {
        val web = read(middles(111.024f))
        // The "n" before the "d" a px past the edge: Vitro shows "Kitchen Pe".
        val cut = read(middles(d = 113f, n = 112f))
        assertEquals("Kitchen Pe", cut.visible)
        assertTrue(problems(web, cut).single().startsWith("shows other characters"))
        // A char missing from what Vitro draws, far from the edge: the "h" of "Kitchen" (#3089). The same text, so the
        // runs pair and the edge rule reads them.
        val missing = read(middles(110.963f).also { it[4] = -1000f })
        assertEquals("Kitcen Pend", missing.visible)
        assertTrue(problems(web, missing).single().startsWith("shows other characters"))
    }

    @Test
    fun theEdgeIsHalfADevicePxEitherSide() {
        // 0.4 px out on the web and 0.4 px in on Vitro: both on the edge.
        assertTrue(problems(read(middles(111.4f)), read(middles(110.6f))).isEmpty())
        // 0.6 px in on Vitro: not on the edge there, so it must show on the web too.
        assertTrue(problems(read(middles(111.024f)), read(middles(110.4f))).isNotEmpty())
        // 0.6 px out on the web: not on the edge there, so Vitro must leave it out too.
        assertTrue(problems(read(middles(111.6f)), read(middles(110.963f))).isNotEmpty())
        // 0.6 px in on the web, just out in Vitro: the web shows it for sure, so Vitro must show it (#3089).
        assertTrue(problems(read(middles(110.4f)), read(middles(111.024f))).isNotEmpty())
    }

    @Test
    fun aMiddleExactlyHalfAPxInsideIsOnTheEdge() {
        // The "d" exactly 0.5 device px inside on Vitro, just out on the web: on the edge both ways, as 0.5 px out is.
        val web = read(middles(111.024f))
        val vitro = read(middles(110.5f))
        assertEquals("Kitchen Pend", vitro.visible)
        assertTrue(problems(web, vitro).toString(), problems(web, vitro).isEmpty())
    }

    @Test
    fun anEdgeCharOnAnotherLineCountStillFails() {
        // The same edge-only difference, but Vitro lays the name out on two lines where the web has one. The problem
        // names the line counts, as the exact match's does (#3089).
        val web = read(middles(111.024f))
        val vitro = read(middles(110.963f), lines = 2)
        assertEquals(listOf("“Kitchen Pen”: 1 line(s) on the web, 2 in Vitro"), problems(web, vitro))
    }

    @Test
    fun aWholePxClipsBandIsHalfAPxEitherSideOfItsEdge() {
        // The same clip at 111 on both, exact on the web and whole px in Vitro (#3089). Vitro's band is 110.5 to 111.5,
        // as the web's is, not 111 to 112: its "d" at 111.9 isn't on the edge, so the web's at 110.7 must not show.
        val whole = vitro(ShownChars.Edges(-100, 111, null))
        val web = read(middles(110.7f), reader = web())
        val far = read(middles(111.9f), reader = whole)
        assertEquals("Kitchen Pend", web.visible)
        assertEquals("Kitchen Pen", far.visible)
        assertTrue(problems(web, far).single().startsWith("shows other characters"))
        // At 110.8 in Vitro, 0.2 px in, the "d" is on the edge: the web's 0.2 px out passes.
        assertTrue(problems(read(middles(111.2f), reader = web()), read(middles(110.8f), reader = whole)).isEmpty())
        // At 111.3, past the clip but under its slack, Vitro shows it, and it's on the edge too.
        val slack = read(middles(111.3f), reader = whole)
        assertEquals("Kitchen Pend", slack.visible)
        assertTrue(problems(read(middles(111.2f), reader = web()), slack).isEmpty())
    }

    @Test
    fun theLeftEdgeReadsEitherWay() {
        // A name scrolled left past its clip at 50 (#3089): the "K" at 49.98 on the web, just out; 50.04 in Vitro, just
        // in. Vitro's whole-px left edge has half a px of slack for what shows, and none for its band.
        val k = middles(name, 0, 49.98f)
        val web = read(k, reader = web(l = 50f, r = 200f))
        val vitro = read(middles(name, 0, 50.04f), reader = vitro(ShownChars.Edges(50, 200, null)))
        assertEquals("itchen Pendant", web.visible)
        assertEquals("Kitchen Pendant", vitro.visible)
        assertTrue(problems(web, vitro).toString(), problems(web, vitro).isEmpty())
        // 0.6 px in on Vitro: not on the edge there.
        val inside = read(middles(name, 0, 50.6f), reader = vitro(ShownChars.Edges(50, 200, null)))
        assertTrue(problems(web, inside).single().startsWith("shows other characters"))
    }

    @Test
    fun anEdgeCharInTheMiddleOfTheStringReadsEitherWay() {
        // Two lines, "ab" and "cd", each cut at 111 (#3089): the "b" 0.3 px inside on the web, 0.3 px out in Vitro. The
        // web shows "ab cd", Vitro "a cd": the "b" is on the edge on both, mid-string.
        val web = readLines(listOf("ab" to floatArrayOf(100f, 110.7f), "cd" to floatArrayOf(100f, 105f)))
        val vitro = readLines(listOf("ab" to floatArrayOf(100f, 111.3f), "cd" to floatArrayOf(100f, 105f)))
        assertEquals("a cd", vitro.visible)
        assertTrue(problems(web, vitro).toString(), problems(web, vitro).isEmpty())
        // An English name with a Hebrew word: its first Hebrew letter is drawn rightmost, on the edge, mid-string.
        val text = "Lamp אבג"
        fun hebrew(alef: Float) = floatArrayOf(60f, 67f, 74f, 81f, 88f, alef, 103f, 96f)
        val w = read(hebrew(110.7f), text)
        val v = read(hebrew(111.3f), text)
        assertEquals("Lamp בג", v.visible)
        assertTrue(problems(w, v).toString(), problems(w, v).isEmpty())
        // Without the "b" on the edge, a missing "c" still fails.
        val noC = readLines(listOf("ab" to floatArrayOf(100f, 111.3f), "cd" to floatArrayOf(-1000f, 105f)))
        assertTrue(problems(web, noC).single().startsWith("shows other characters"))
    }

    @Test
    fun aLineWhoseOnlyCharIsOnTheEdgeReadsEitherWay() {
        // "Kitchen" and a wrapped "d" (#3089): the "d" 0.3 px inside on the web, 0.3 px out in Vitro. Vitro shows one line
        // and the web two; the "d" may show on Vitro's second line, so the line counts agree as the chars do.
        val kitchen = "Kitchen" to middles("Kitchen", 0, 60f)
        val web = readLines(listOf(kitchen, "d" to floatArrayOf(110.7f)))
        val vitro = readLines(listOf(kitchen, "d" to floatArrayOf(111.3f)))
        assertEquals(2, web.lines)
        assertEquals(1, vitro.lines)
        assertEquals("Kitchen\nd", vitro.outer)
        assertTrue(problems(web, vitro).toString(), problems(web, vitro).isEmpty())
        assertTrue(problems(vitro, web).toString(), problems(vitro, web).isEmpty())
        // A line with a char that shows for sure is a line on both: the name on two lines in Vitro, one on the web.
        val split = readLines(listOf(kitchen, "Pendant" to middles("Pendant", 3, 110.963f)))
        assertEquals("Kitchen Pend", split.visible)
        assertEquals(listOf("“Kitchen Pen”: 1 line(s) on the web, 2 in Vitro"), problems(read(middles(111.024f)), split))
    }

    @Test
    fun aLoneSymbolElsewhereDoesNotSpoilTheEdgeRule() {
        // HA draws a "°" on its own, and its name with the temperature; Vitro has the name and a "21°" (#3089). The "°"
        // claims the first Vitro run that has one, the name's: a claim of a symbol only, so the name's edge rule holds.
        val t = "Kitchen 21° Pendant"
        val d = t.indexOf('d')
        val web = read(middles(t, d, 111.024f), t)
        val vitro = read(middles(t, d, 110.963f), t)
        assertEquals("Kitchen 21° Pen", web.visible)
        val degree = ParityGates.Run("°", "°", 1, null, 13.0, 600)
        val temp = ParityGates.Run("21°", "21°", 1, null, 13.0, 600)
        val pairs = ParityGates.matchTexts(listOf(degree, web), listOf(vitro, temp))
        assertTrue(pairs.toString(), pairs.single { it.web === web }.problems.isEmpty())
        // The "°" moves to the "21°" Vitro run, so one Vitro "°" doesn't stand for two web runs.
        assertTrue(pairs.toString(), pairs.single { it.web === degree }.vitro === temp)
        // With no other "°" in Vitro, there's one fewer than on the web: the name doesn't pass on the edge rule.
        val alone = ParityGates.matchTexts(listOf(degree, web), listOf(vitro))
        assertTrue(alone.toString(), alone.single { it.web === web }.problems.single().startsWith("shows other characters"))
    }

    @Test
    fun eachSidesLineCountIsInTheOthersRange() {
        // ParityGates.sameLinesButEdge (#3089): two lines on the web, the second's only char on the edge (one to two
        // lines); one line in Vitro, no char on the edge. Vitro's one is in the web's range, the web's two isn't in
        // Vitro's: not the same lines, either way round.
        fun run(lines: Int, inner: String? = null, outer: String? = null) =
            ParityGates.Run("x", "x", lines, null, 13.0, 600, inner = inner, outer = outer)
        val mayWrap = run(2, "Kitchen", "Kitchen\nd")
        val one = run(1)
        assertEquals(1..2, ParityGates.edgeLines(mayWrap))
        assertFalse(ParityGates.sameLinesButEdge(mayWrap, one))
        assertFalse(ParityGates.sameLinesButEdge(one, mayWrap))
        // Both one to two lines, whichever each shows.
        assertTrue(ParityGates.sameLinesButEdge(mayWrap, run(1, "Kitchen", "Kitchen\nd")))
        assertTrue(ParityGates.sameLinesButEdge(run(1, "Kitchen", "Kitchen\nd"), mayWrap))
    }

    @Test
    fun charsInOrderAreEachUsedOnce() {
        // ParityGates.inOrder: every char of the first in the second, in order, each used once (#3089).
        assertTrue(ParityGates.inOrder("a cd", "ab cd"))
        assertTrue(ParityGates.inOrder("", "ab"))
        assertFalse(ParityGates.inOrder("aa", "a"))
        assertFalse(ParityGates.inOrder("ba", "ab"))
        assertFalse(ParityGates.inOrder("abc", "ab"))
    }

    @Test
    fun aLineWithNoCharShownKeepsItsEdgeChars() {
        // VitroDump.Lines: a line whose only char is just past the edge shows nothing, and may show that char (#3089).
        val read = VitroDump.Lines()
        assertTrue(read.add("Kitchen", "Kitchen", "Kitchen"))
        assertFalse(read.add("", "", "d"))
        assertEquals(1, read.lines)
        assertEquals("Kitchen" to "Kitchen\nd", read.edgeChars("Kitchen", false))
    }

    @Test
    fun aClipThatIsTheExactEdgeRoundedKeepsTheBandOnTheExactEdge() {
        // A name's box ends at 143.3, its whole-px clip at 143 (#3113: LogbookListPrimary rounds the subject's width).
        // The band is on 143.3, as the web's is: Vitro's "d" at 143.6 (just out) is on the edge, the web's at 143.2 too.
        val d = name.indexOf('d')
        val rounded = vitro(ShownChars.Edges(-100, 143, 143.3f))
        val web = read(middles(name, d, 143.2f), reader = web(r = 143.3f))
        assertEquals("Kitchen Pend", web.visible)
        val out = read(middles(name, d, 143.6f), reader = rounded)
        assertEquals("Kitchen Pen", out.visible)
        assertTrue(problems(web, out).toString(), problems(web, out).isEmpty())
        // 0.7 px inside the exact edge, Vitro's "d" shows for sure: the web must show it too, and its 0.1 px out doesn't
        // (on the whole-px clip's band, 0.4 px inside 143 was on the edge, and passed).
        val inside = read(middles(name, d, 142.6f), reader = rounded)
        val webOut = read(middles(name, d, 143.4f), reader = web(r = 143.3f))
        assertEquals("Kitchen Pen", webOut.visible)
        assertTrue(problems(webOut, inside).single().startsWith("shows other characters"))
    }

    @Test
    fun anAncestorThatClipsShortOfTheExactEdgeSetsTheBand() {
        // The same name with its box ending at 143.3, but an ancestor clips it at 120: the band is on 120, the edge
        // both engines cut at (#3113). Vitro's "d" 0.2 px inside, the web's 0.3 px out: on the edge.
        val d = name.indexOf('d')
        val ancestor = vitro(ShownChars.Edges(-100, 120, 143.3f, ownRight = false))
        val web = read(middles(name, d, 120.3f), reader = web(r = 120f))
        val vitro = read(middles(name, d, 119.8f), reader = ancestor)
        assertEquals("Kitchen Pend", vitro.visible)
        assertTrue(problems(web, vitro).toString(), problems(web, vitro).isEmpty())
        // 0.6 px inside it, the "d" shows for sure.
        assertTrue(problems(web, read(middles(name, d, 119.4f), reader = ancestor)).single().startsWith("shows other characters"))
    }

    @Test
    fun anAncestorJustInsideTheExactEdgeSetsTheBand() {
        // An ancestor clips at 143, a hair inside the view's exact edge at 143.3 (#3124 review): the band is on 143, the
        // ancestor's edge, not the view's. Vitro's "d" 0.4 px inside it is on the edge, against the web's 0.1 px out.
        val d = name.indexOf('d')
        val web = read(middles(name, d, 143.1f), reader = web(r = 143f))
        val vitro = read(middles(name, d, 142.6f), reader = vitro(ShownChars.Edges(-100, 143, 143.3f, ownRight = false)))
        assertEquals("Kitchen Pend", vitro.visible)
        assertTrue(problems(web, vitro).toString(), problems(web, vitro).isEmpty())
        // Read as the view's own clip, the band would be on 143.3, and the "d" shows for sure there.
        val own = read(middles(name, d, 142.6f), reader = vitro(ShownChars.Edges(-100, 143, 143.3f)))
        assertTrue(problems(web, own).single().startsWith("shows other characters"))
    }

    /** [t] cut on its edge char ([c]) at 111: 0.024 px out on the web, 0.037 px in for Vitro (as the "d" of [name]). */
    private fun edgePair(t: String, c: Char): Pair<ParityGates.Run, ParityGates.Run> {
        val k = t.indexOf(c)
        return read(middles(t, k, 111.024f), t) to read(middles(t, k, 110.963f), t)
    }

    @Test
    fun aLoneSymbolsClaimMovesAsOftenAsTheEdgeRuleTakesItsRun() {
        // A web "°" claims the "°" in Vitro's first name; the edge rule takes that name whole, so the claim moves to the
        // second name; the edge rule takes that one whole too, so it moves again, to the "23°" (#3113).
        val degree = ParityGates.Run("°", "°", 1, null, 13.0, 600)
        val (webKitchen, vitroKitchen) = edgePair("Kitchen 21° Pendant", 'd')
        val (webOffice, vitroOffice) = edgePair("Office 22° Pendant", 'd')
        val temp = ParityGates.Run("23°", "23°", 1, null, 13.0, 600)
        val pairs = ParityGates.matchTexts(listOf(degree, webKitchen, webOffice), listOf(vitroKitchen, vitroOffice, temp))
        // (The "23" no web run has is Vitro's extra text, a pair of its own.)
        assertTrue(pairs.toString(), pairs.filter { it.web === degree || it.web === webKitchen || it.web === webOffice }.all { it.problems.isEmpty() })
        assertTrue(pairs.toString(), pairs.single { it.web === degree }.vitro === temp)
        // With no third "°" in Vitro, there's one fewer than on the web: the second name doesn't pass on the edge rule.
        val short = ParityGates.matchTexts(listOf(degree, webKitchen, webOffice), listOf(vitroKitchen, vitroOffice))
        assertTrue(short.toString(), short.single { it.web === webKitchen }.problems.isEmpty())
        assertTrue(short.toString(), short.single { it.web === webOffice }.problems.single().startsWith("shows other characters"))
    }

    @Test
    fun aLoneSymbolsClaimNeverMovesToACutRun() {
        // The only other Vitro "°" is in a text an ellipsis cuts: what it shows of its own text, which a symbol's claim
        // can't stand on (as a word inside a run can't, ParityGates.partOrNone). The name fails on the edge rule.
        val degree = ParityGates.Run("°", "°", 1, null, 13.0, 600)
        val (web, vitro) = edgePair("Kitchen 21° Pendant", 'd')
        val cut = ParityGates.Run("Office 22° L…", "Office 22° Lamp", 1, null, 13.0, 600)
        val pairs = ParityGates.matchTexts(listOf(degree, web), listOf(vitro, cut))
        assertTrue(pairs.toString(), pairs.single { it.web === web }.problems.single().startsWith("shows other characters"))
    }

    @Test
    fun aSurrogatePairIsOneChar() {
        // Grapheme boundaries (#3113): an emoji is two UTF-16 units read as one, but not across the end it's read to.
        val t = "Hall \uD83D\uDCA1 Lamp"
        val at = t.indexOf('\uD83D')
        val graphemes = ShownChars.Graphemes(t)
        assertEquals(2, graphemes.units(at, t.length))
        assertEquals(1, graphemes.units(at, at + 1))
        assertEquals(1, graphemes.units(at + 1, t.length))
        assertEquals(1, graphemes.units(0, t.length))
    }

    @Test
    fun aVitroRunAnotherWebRunClaimedPartOfIsNotExcused() {
        // A web "Kitchen" claims that word inside Vitro's "Kitchen Pend"; the web's "Kitchen Pen" can't then pass the
        // edge rule on the same Vitro run, whose "Kitchen" it no longer has.
        val web = read(middles(111.024f))
        val vitro = read(middles(110.963f))
        val word = ParityGates.Run("Kitchen", "Kitchen", 1, null, 13.0, 600)
        val problems = ParityGates.matchTexts(listOf(word, web), listOf(vitro)).flatMap { it.problems }
        assertTrue(problems.toString(), problems.isNotEmpty())
    }
}
