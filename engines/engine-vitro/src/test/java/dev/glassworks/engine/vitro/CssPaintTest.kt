/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssPaint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A color of a card's own CSS, read once and looked up in a theme (#3545). */
class CssPaintTest {
    private val theme = mapOf(
        "ink" to "#112233", "through" to "var(--ink)", "loop" to "var(--loop)", "gradient" to "linear-gradient(red, blue)", "mix" to "color-mix(in srgb, red, blue)",
        "image" to "url(/local/a.png)", "triple" to "1, 2, 3", "four" to "255,0,0,.5", "spaced" to "1 2 3", "blank" to " ", "off" to "initial", "named" to "red",
    )
    private fun of(text: String): String = when (val o = CssPaint.parse(text)!!.resolve(theme::get)) {
        is CssPaint.Outcome.Color -> "%08x".format(o.argb)
        CssPaint.Outcome.Unset -> "unset"
        CssPaint.Outcome.Unreadable -> "unreadable"
    }

    @Test fun aPaintIsWhatCssMakesOfItInTheTheme() {
        assertEquals("CSS's red, not Home Assistant's", "ffff0000", of("red"))
        assertEquals("ffff0000", of("var(--named)"))
        for ((text, want) in listOf(
            "#abc" to "ffaabbcc", " RED " to "ffff0000", "transparent" to "00000000", "rgba(1, 2, 3, 0.5)" to "80010203", "rgb(1 2 3 / 50%)" to "80010203",
            "var(--ink)" to "ff112233", "var(--through)" to "ff112233", "var(--none, var(--ink, red))" to "ff112233", "var( --none , #fff )" to "ffffffff",
            "var(--none)" to "unset", "var(--none, var(--none))" to "unset", "var(--blank, white)" to "unreadable", "var(--off, white)" to "ffffffff",
            "var(--gradient)" to "unreadable", "var(--gradient, red)" to "unreadable", "var(--none, var(--mix))" to "ff800080", "var(--image)" to "unreadable", "var(--loop)" to "unreadable",
            "rgba(var(--triple), .4)" to "66010203", "rgba(var(--none), .4)" to "unset", "rgba(var(--ink), .4)" to "unreadable", "rgba(var(--four), .4)" to "unreadable", "rgba(var(--spaced), .4)" to "unreadable",
        )) assertEquals(text, want, of(text))
    }

    @Test fun aMixTakesTheThemesColors() {
        for ((text, want) in listOf(
            "color-mix(in srgb, var(--ink) 50%, #000)" to "ff09111a", "color-mix(in srgb, var(--named) 20%, transparent)" to "33ff0000",
            "Color-Mix(in OKLCH longer hue, 25% red, var(--none, blue))" to "%08x".format(CssColors.parse("color-mix(in oklch longer hue, red 25%, blue)")),
            "color-mix(in srgb, var(--mix), white 0%)" to "ff800080", "color-mix(in srgb, color-mix(in srgb, var(--named), blue), white 0%)" to "ff800080",
            "color-mix(in srgb, var(--none), blue)" to "unset", "color-mix(in srgb, var(--gradient), blue)" to "unreadable",
        )) assertEquals(text, want, of(text))
        for (bad in listOf("color-mix(in srgb, var(--ink)50, red)", "color-mix(in srgb, red50%, blue)", "color-mix(in srgb, 20%red, blue)", "color-mix(in srgb, red 20% 30%, blue)", "color-mix(in srgb, var(--a) 0%, red 0%)")) assertNull(bad, CssPaint.parse(bad))
        assertNotNull(CssPaint.parse("color-mix(in srgb, red, ".repeat(5) + "blue" + ")".repeat(5)))
        assertNull("one deeper", CssPaint.parse("color-mix(in srgb, red, ".repeat(6) + "blue" + ")".repeat(6)))
    }

    @Test fun onlyWordsOfCssAreColors() {
        // The three checkers' list, and what this draws, are one.
        val names = NativeOptions.schema.getJSONObject("defs").getJSONObject("cssNamedOpaque").getJSONArray("values").let { a -> (0 until a.length()).map(a::getString) }
        for (n in names) assertNotNull(n, CssPaint.parse(n))
        assertEquals(148, names.size)
        assertEquals(148, names.count { CssColors.namedOpaque(it) != null })
        for (n in listOf("foo", "windowtext", "menu", "infotext", "currentcolor", "inherit", "initial", "none", "amber", "primary", "", " ", "red blue", "var", "var()", "var(ink)", "var(--)", "var(--a,)", "rgb(1, 2)", "#12345", "red)", "(red)")) {
            assertNull(n, CssPaint.parse(n))
        }
        assertNotNull(CssPaint.parse("var(--a,".repeat(4) + "var(--b)" + ")".repeat(4)))
        assertNull("one deeper", CssPaint.parse("var(--a,".repeat(5) + "var(--b)" + ")".repeat(5)))
    }

    @Test fun aBorderIsAWidthAndAPaint() {
        fun of(text: String) = CssPaint.border(text)?.let { b -> "${b.width} ${(b.paint?.resolve(theme::get) as? CssPaint.Outcome.Color)?.argb?.let { "%08x".format(it) }}" }
        assertEquals("1.0 ff112233", of("1px solid var(--ink)"))
        assertEquals("0.5 24ffffff", of(" .5px  SOLID rgba(255, 255, 255, 0.14) "))
        assertEquals("0.0 null", of("none"))
        for (n in listOf("1px", "1px solid", "1px solidred", "1px dashed red", "solid 1px red", "1em solid red", "10px solid red", "1px solid red blue", "")) assertNull(n, of(n))
    }

    /** Whatever the text, each of its characters is looked at a few times at most. */
    @Test fun itNeverGoesBackOverWhatItRead() {
        class Counted(val of: String) : CharSequence {
            var reads = 0
            override val length get() = of.length
            override fun get(index: Int): Char { reads++; return of[index] }
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence { reads += endIndex - startIndex; return of.subSequence(startIndex, endIndex) }
            override fun toString(): String { reads += of.length; return of }
        }
        for (worst in listOf(
            "var(--a" + " ".repeat(5000), "var(--a,".repeat(800), "rgb(" + "1 ".repeat(3000), "a".repeat(6000), "rgba(var(--a)" + " ".repeat(5000), "#" + "f".repeat(6000),
            "1px solid " + "var(--a, ".repeat(700), " ".repeat(6000), "(".repeat(6000), "rgb(".repeat(1500),
        )) for (read in listOf<(CharSequence) -> Any?>({ CssPaint.parse(it) }, { CssPaint.border(it) })) {
            val c = Counted(worst)
            assertNull(read(c))
            assertTrue("${worst.take(12)}…: ${c.reads} of ${worst.length}", c.reads <= 12 * worst.length)
        }
    }
}
