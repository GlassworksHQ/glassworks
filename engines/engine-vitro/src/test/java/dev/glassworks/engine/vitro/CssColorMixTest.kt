/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.MiniGraphCompat
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `color-mix()` (#4069), against what Gecko draws. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CssColorMixTest {
    private val cases: List<JSONObject> = javaClass.getResource("/dev/glassworks/engine/vitro/compat/css-color-mix-cases.json")!!.readText()
        .let { JSONObject(it).getJSONArray("cases") }.let { a -> List(a.length()) { a.getJSONObject(it) } }

    /** [argb] over a gray of [behind], as the canvas drew it. */
    private fun over(argb: Int, behind: Int): List<Int> {
        val a = (argb ushr 24) / 255.0
        return listOf(16, 8, 0).map { ((argb shr it and 255) * a + behind * (1 - a)).roundToInt() }
    }
    private fun JSONArray.ints() = List(length()) { getInt(it) }

    @Test fun eachMixIsGeckosWithinOneStep() {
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
        assertTrue("$read", read > 350)
    }

    @Test fun aThemesMixOfItsOwnColorsIsOneForEveryCard() {
        val vars = mapOf(
            "primary-color" to "#03a9f4", "tint" to "color-mix(in srgb, var(--primary-color) 20%, transparent)",
            "card-background-color" to "color-mix(in oklch, var(--primary-color) 30%, black)", "divider-color" to "var(--tint)",
        )
        val catalog = ThemeCatalog("mine", themes = mapOf("mine" to ThemeCatalog.ThemeDefinition(vars, dark = emptyMap(), hasLight = true, hasDark = true)))
        val theme = ThemeResolver.resolve(catalog, true, "mine")
        assertEquals(ThemeResolver.parseColor("color-mix(in oklch, #03a9f4 30%, black)"), theme.cardBackgroundColor)
        assertEquals(0x3303A9F4, theme.color("divider-color"))
        assertFalse("mini-graph-card reads it", MiniGraphCompat.unreadColor(theme.vars.getValue("tint")))
        assertTrue(MiniGraphCompat.unreadColor("oklch(0.7 0.1 150)"))
    }

    @Test fun onlyCssNamesAreColorsInAMix() {
        assertNotNull(CssColors.parse("color-mix(in srgb, Tomato, #FFF)"))
        assertNull("Home Assistant's own names aren't", CssColors.parse("color-mix(in srgb, amber, blue)"))
        assertNull(CssColors.parse("color-mix(in srgb, " + "color-mix(in srgb, red, ".repeat(9) + "blue" + ")".repeat(10)))
    }
}
