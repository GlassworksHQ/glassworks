/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.theme.CssColorFrom
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssPaint
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.roundToInt

/** A color made from another, `hsl(from …)` and `rgb(from …)`, against what Gecko draws. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CssColorFromTest {
    private val cases: List<JSONObject> = javaClass.getResource("/dev/glassworks/engine/vitro/compat/css-color-from-cases.json")!!.readText()
        .let { JSONObject(it).getJSONArray("cases") }.let { a -> List(a.length()) { a.getJSONObject(it) } }

    private fun over(argb: Int, behind: Int): List<Int> {
        val a = (argb ushr 24) / 255.0
        return listOf(16, 8, 0).map { ((argb shr it and 255) * a + behind * (1 - a)).roundToInt() }
    }
    private fun JSONArray.ints() = List(length()) { getInt(it) }

    /** As a theme's own value. */
    private fun read(css: String): Int? = ThemeResolver.parseColor(CssColorFrom.fillIn(css))

    @Test fun eachColorIsGeckosWithinOneStep() {
        val off = ArrayList<String>()
        var read = 0
        for (c in cases) {
            val css = c.getString("css")
            val argb = read(css)
            if (!c.optBoolean("vitro", true)) { if (argb != null) off += "$css is read"; continue }
            read++
            if (argb == null) { off += "$css isn't read"; continue }
            for ((name, behind) in listOf("black" to 0, "white" to 255)) {
                val want = c.getJSONArray(name).ints()
                val got = over(argb, behind)
                // A see-through color is kept in 8 bits, so what's under it can add a step of its own.
                if (want.zip(got).any { (w, g) -> abs(w - g) > if (argb ushr 24 == 255) 1 else 2 }) off += "$css over $name: Gecko $want, Vitro $got"
            }
        }
        assertEquals(emptyList<String>(), off)
        assertTrue("$read", read > 700)
    }

    @Test fun aThemesOwnColorsMakeOthers() {
        fun card(vararg vars: Pair<String, String>) = theme(*vars).cardBackgroundColor.let(Integer::toHexString)
        assertEquals("ff3c2f5f", card("base" to "#6750a4", "ha-card-background" to "hsl(from var(--base) h s calc(l - 20))"))
        assertEquals("a step kept in a variable", "ff3c2f5f", card("base" to "#6750a4", "step" to "20", "ha-card-background" to "hsl(from var(--base) h s calc(l - var(--step)))"))
        assertEquals("made from a made one, past white and back", "ff6750a4", card("base" to "#6750a4", "light" to "hsl(from var(--base) h s calc(l + 90))", "ha-card-background" to "hsl(from var(--light) h s calc(l - 90))"))
        assertEquals("over lines", "ff3c2f5f", card("base" to "#6750a4", "ha-card-background" to "hsl(\n  from var(--base)\n  h s\n  calc(l - 20)\n)"))
    }

    /** In a shadow, a gradient or a mix, and what isn't read stays as it stands. */
    @Test fun oneInsideAnotherValueIsFilledIn() {
        assertEquals("0px 2px 1px -1px #00000033, 0px 1px 1px 0px #00000024", CssColorFrom.fillIn("0px 2px 1px -1px rgba(from #000000 r g b / 0.2), 0px 1px 1px 0px rgba(from #000 r g b / 0.14)"))
        assertEquals("linear-gradient(90deg, #ffffffff, blue 40%)", CssColorFrom.fillIn("linear-gradient(90deg, HSL(FROM red h s calc(l + 60)), blue 40%)"))
        assertEquals("url(\"/a) (.png\"), #ff0000ff", CssColorFrom.fillIn("url(\"/a) (.png\"), rgb(from red r g b)"))
        assertEquals("  #ff0000ff", CssColorFrom.fillIn("/* rgb(from */ rgb(from red r g b)"))
        for (same in listOf("color-mix(in srgb, red 20%, black)", "rgba(var(--rgb-x), 0.4)", "url(from here)", "oklch(from red l c h)", "hsl(from red h s min(l, 20)), red", "hsl(from red h s l", "my-rgb(from red r g b)", "url(\"/local/rgb(from red r g b).png\")", "url('/local/hsl(from red h s l).png') center", "url(/local/rgb(from red r g b).png)")) assertEquals(same, CssColorFrom.fillIn(same))
    }

    /** A card's own CSS is read by the site and the audit script as well, which don't know these: on no way in. */
    @Test fun aCardsOwnStaysUnread() {
        for (css in listOf("hsl(from red h s l)", "RGB(FROM red r g b / 0.2)", "hsl(from red h s calc(l - 20))", "color-mix(in srgb, hsl(from red h s l), black)")) {
            assertNull(css, CssColors.parse(css))
            assertNull(css, ThemeResolver.parseColor(css))
            assertNull(css, CssPaint.parse(css))
            assertNull("fill $css", ThemeResolver.parseCardMod("ha-card { background-color: $css; }").backgroundColor)
            assertNull("fill $css", ThemeResolver.parseCardMod("ha-card { background: $css; }").backgroundColor)
            assertNull("border $css", ThemeResolver.parseCardMod("ha-card { border-color: $css; }").borderColor)
            assertNull("border $css", ThemeResolver.parseCardMod("ha-card { border: 1px solid $css; }").borderColor)
            assertNull("gradient $css", ThemeResolver.parseCardMod("ha-card { background: linear-gradient($css, blue); }").backgroundGradient)
        }
        // The theme's color in a card is one like any other.
        val theme = theme("base" to "#6750a4", "mine" to "hsl(from var(--base) h s calc(l - 20))")
        assertEquals(0xFF3C2F5F.toInt(), ThemeResolver.parseCardMod("ha-card { background: var(--mine); }", theme.vars, theme).backgroundColor)
    }

    /** The theme's style for every card, and for some cards, is the theme's own: read, also where a card's own sheet joins it. */
    @Test fun aThemesCardStyleReadsThem() {
        val sheet = """
            /* once: hsl(from var(--base) h s calc(l - */
            :host(.type-entity) ha-card { background: hsl(from var(--base) h s calc(l - 20)); border: 2px solid rgba(from var(--base) r g b / 0.5); }
            :host(.type-gauge) ha-card { background: linear-gradient(90deg, hsl(from var(--base) h s calc(l - 20)), #000000); }
        """
        val theme = theme("base" to "#6750a4", "card-mod-theme" to "T", "card-mod-card" to sheet)
        fun style(card: String) = ThemeResolver.cardStyleForLayout(JSONObject(card), theme.vars, theme)
        val entity = style("""{"type":"entity"}""")
        assertEquals(0xFF3C2F5F.toInt(), entity.backgroundColor)
        assertEquals(0x806750A4.toInt(), entity.borderColor)
        assertTrue("a gradient's stop", 0xFF3C2F5F.toInt() in style("""{"type":"gauge"}""").backgroundGradient?.colors?.toList().orEmpty())
        assertNull("not a tile's", style("""{"type":"tile"}""").backgroundColor)
        assertEquals("the card's own over it", 0xFF0000FF.toInt(), style("""{"type":"entity","card_mod":{"style":"ha-card { background: blue !important; }"}}""").backgroundColor)
        assertEquals("beside one for something else", 0xFF3C2F5F.toInt(), style("""{"type":"entity","card_mod":{"style":"ha-card { border-width: 1px !important; }"}}""").backgroundColor)
        assertEquals("the whole card's", 0xFF3C2F5F.toInt(), theme("base" to "#6750a4", "card-mod-theme" to "T", "card-mod-card" to "/* rgb(from */ ha-card { background: hsl(from var(--base) h s calc(l - 20)); }").cardBackgroundColor)
    }

    /** An apostrophe in a comment opens no string. */
    @Test fun aCommentHidesNoColorAfterIt() {
        assertEquals("  ha-card { background: #ff0000ff; }", CssColorFrom.fillIn("/* don't */ ha-card { background: hsl(from red h s l); }"))
        assertEquals(0xFFFF0000.toInt(), theme("card-mod-theme" to "T", "card-mod-card" to "/* don't */ ha-card { background: hsl(from red h s l); }").cardBackgroundColor)
        assertEquals(0xFF3C2F5F.toInt(), theme("base" to "#6750a4", "ha-card-background" to "/* don't */ hsl(from var(--base) h s calc(l - 20))").cardBackgroundColor)
        assertEquals("  red", CssColorFrom.fillIn("/* rgb(from red r g b) */ red"))
    }

    /** Home Assistant's own reader of a theme's primary color (culori) knows no color made from another: its palette stays the default. */
    @Test fun thePaletteIsHomeAssistantsDefaultThen() {
        fun palette(primary: String) = theme("primary-color" to primary).vars.filterKeys { it.startsWith("ha-color-primary-") }
        assertEquals(palette("var(--no-color-it-reads, #123456)"), palette("hsl(from #6750a4 h s calc(l - 20))"))
        assertEquals(0xFF3C2F5F.toInt(), theme("primary-color" to "hsl(from #6750a4 h s calc(l - 20))").primaryColor)
    }

    private fun theme(vararg vars: Pair<String, String>) = ThemeResolver.resolve(
        ThemeCatalog.parse(JSONObject().put("default_theme", "T").put("themes", JSONObject().put("T", JSONObject(mapOf(*vars))))), true, "T",
    )

    /** Themes come from outside: nothing in one may throw, or go round for ever. */
    @Test fun whatCantBeReadIsNoColor() {
        for (css in listOf(
            "hsl(from", "hsl(from )", "hsl(from red", "hsl(from red h s l", "hsl(from red h s calc(", "hsl(from red h s calc()", "hsl(from red h s calc(l -", "hsl(from red h s calc(l)))", "hsl(from red h s (l))", "hsl(from red h s l /)",
            "hsl(from red h s calc(l ** 2))", "hsl(from red h s calc(- 5))", "hsl(from red h s calc(1e999))", "hsl(fromred h s l)", "hsl(from red h s calc(l l))", "hsl(from red h s calc(l + 1%))",
            "hsl(from red h s calc(" + "(".repeat(5000) + "l" + ")".repeat(5000) + "))", "hsl(from ".repeat(3000) + "red" + " h s l)".repeat(3000), "hsl(from red h s calc(" + "l + ".repeat(5000) + "l))",
        )) assertNull(css.take(60), read(css))
        for (css in listOf("hsl(from red 30 1e308 1e308)", "hsl(from red 30 calc(s * 1e307) calc(l * 1e307))", "rgb(from red calc(1e308 * 10) g b)", "color-mix(in srgb, hsl(from red 30 1e308 1e308), black)")) {
            assertNull("no number left: $css", read(css))
        }
        for (css in listOf("hsl(from rgb(from red 1e308 g b) h s l)", "hsl(from rgb(from red 1e308 -1e308 b) h s l)", "color-mix(in oklch, rgb(from red 1e308 g b), blue)", "color-mix(in hsl, rgb(from red 1e200 -1e200 b), blue)", "color-mix(in oklab, rgb(from red -1e308 g b), blue)")) read(css) // whatever it gives, without a throw
    }
}
