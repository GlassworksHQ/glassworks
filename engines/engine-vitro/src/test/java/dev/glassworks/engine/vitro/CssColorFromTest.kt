/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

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

    @Test fun eachColorIsGeckosWithinOneStep() {
        val off = ArrayList<String>()
        var read = 0
        for (c in cases) {
            val css = c.getString("css")
            val argb = ThemeResolver.parseColor(css)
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
        assertTrue("$read", read > 480)
    }

    @Test fun aThemesOwnColorsMakeOthers() {
        fun card(vararg vars: Pair<String, String>) = ThemeResolver.resolve(
            ThemeCatalog.parse(JSONObject().put("default_theme", "T").put("themes", JSONObject().put("T", JSONObject(mapOf(*vars))))), true, "T",
        ).cardBackgroundColor.let(Integer::toHexString)
        assertEquals("ff3c2f5f", card("base" to "#6750a4", "ha-card-background" to "hsl(from var(--base) h s calc(l - 20))"))
        assertEquals("a step kept in a variable", "ff3c2f5f", card("base" to "#6750a4", "step" to "20", "ha-card-background" to "hsl(from var(--base) h s calc(l - var(--step)))"))
        assertEquals("over lines", "ff3c2f5f", card("base" to "#6750a4", "ha-card-background" to "hsl(\n  from var(--base)\n  h s\n  calc(l - 20)\n)"))
    }

    /** A card's own CSS is read by the site and the audit script as well, which don't know these. */
    @Test fun aCardsOwnStaysUnread() {
        for (css in listOf("hsl(from red h s l)", "RGB(FROM red r g b / 0.2)", "hsl(from red h s calc(l - 20))")) assertNull(css, CssPaint.parse(css))
    }

    /** Themes come from outside: nothing in one may throw, or go round for ever. */
    @Test fun whatCantBeReadIsNoColor() {
        for (css in listOf(
            "hsl(from", "hsl(from )", "hsl(from red", "hsl(from red h s l", "hsl(from red h s calc(", "hsl(from red h s calc()", "hsl(from red h s calc(l -", "hsl(from red h s calc(l)))", "hsl(from red h s (l))", "hsl(from red h s l /)",
            "hsl(from red h s calc(l ** 2))", "hsl(from red h s calc(- 5))", "hsl(from red h s calc(1e999))", "hsl(fromred h s l)", "hsl(from red h s calc(l l))", "hsl(from red h s calc(l + 1%))",
            "hsl(from red h s calc(" + "(".repeat(5000) + "l" + ")".repeat(5000) + "))", "hsl(from ".repeat(3000) + "red" + " h s l)".repeat(3000), "hsl(from red h s calc(" + "l + ".repeat(5000) + "l))",
        )) assertNull(css.take(60), ThemeResolver.parseColor(css))
    }
}
