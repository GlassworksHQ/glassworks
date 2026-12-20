/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hebrew climate menus (#3131, #3141). Device runs 50541539008 (b004) and 50549752153 (b301).
 * Both pairs are unscaled crops at (536, 870), 238 by 36 px, with the readers' boxes relative to that origin.
 * Both readers returned the same characters. Only the screenshots show which end the modifier landed on.
 */
class LineInkOrderTest {
    private fun pixels(name: String): IntArray {
        val image = ImageIO.read(requireNotNull(javaClass.getResource("menu-$name.png")))
        return image.getRGB(0, 0, 238, 36, null, 0, 238)
    }

    private fun problems(vitro: IntArray, fixed: Boolean = false): List<String> {
        fun menu(value: String, x: Int, width: Int, fixedWidth: Int = width): ParityGates.TextPair {
            fun run(y: Int, color: Int, offset: Int = 0, w: Int = width) = ParityGates.Run(value, value, 1, intArrayOf(x + offset, y, w, 26), 14.0, 400, color)
            return ParityGates.TextPair(run(7, 0xffc2c2c2.toInt()), run(9, 0xffe1e1e1.toInt(), if (fixed) -1 else 0, if (fixed) fixedWidth else width), emptyList())
        }
        val menus = listOf(menu("Autoˆ", 1, 56), menu("ˈEco", 199, 39, 40))
        return ParityGates.rowProblems(menus, pixels(if (fixed) "fixed-web" else "web"), 238, 36, 0, vitro, 238, 36, 0, 1.5f)
    }

    @Test fun bothModifiersAtTheWrongEndFail() {
        val issues = problems(pixels("vitro"))
        assertEquals(issues.toString(), 2, issues.size)
        for (value in listOf("Autoˆ", "ˈEco")) {
            assertTrue(issues.toString(), issues.any { it.startsWith("different horizontal ink distribution") && value in it })
        }
    }

    @Test fun theFixedDeviceDrawsBothModifiersAtTheSameEndAsGeckoView() {
        assertEquals(emptyList<String>(), problems(pixels("fixed-vitro"), fixed = true))
    }

    private fun profile(weights: List<Double>): ParityGates.Profile {
        val mass = weights.sum()
        return ParityGates.Profile(mass, weights.size, 1, columns = weights.map { it / mass })
    }

    @Test fun aTwoPercentStretchOfALongLineOnlyChangesItsWidth() {
        fun stripes(width: Int) = profile(List(width) { if ((it * 8 / width) % 2 == 0) 1.0 else 0.25 })
        assertEquals(0.0, ParityGates.horizontalDistance(stripes(400), stripes(408)), 1e-9)
    }

    @Test fun aLocalShiftAcrossOddAndEvenWidthsFailsInBothDirections() {
        // Same top and bottom, 20 ink pixels per line. Sixteen move two columns within the width slack.
        fun draw(columns: IntArray) = IntArray(columns.size * 20) { i ->
            val y = i / columns.size
            val count = columns[i % columns.size]
            if (y < count / 2 || y >= 20 - count / 2) 0xff000000.toInt() else -1
        }
        fun run(w: Int) = ParityGates.Run("AB", "AB", 1, intArrayOf(0, 0, w, 20), 14.0, 400)
        val web = IntArray(30).apply { this[0] = 18; this[29] = 2 }
        val vitro = IntArray(31).apply { this[0] = 2; this[2] = 16; this[30] = 2 }
        val pair = ParityGates.TextPair(run(web.size), run(vitro.size), emptyList())
        assertTrue(vitro.size - web.size <= ParityGates.MIN_WIDTH_SLACK_CSS * 1.5)
        repeat(2) {
            val issues = ParityGates.rowProblems(listOf(pair), draw(web), web.size, 20, 0, draw(vitro), vitro.size, 20, 0, 1.5f)
            assertTrue(issues.toString(), issues.singleOrNull()?.startsWith("different horizontal ink distribution") == true)
            web.reverse()
            vitro.reverse()
        }
    }


    @Test fun evenAndOddExtentsShareAFractionalCenter() {
        val even = profile(List(40) { 1.0 })
        val odd = profile(List(41) { 1.0 })
        assertEquals(0.0, ParityGates.horizontalDistance(even, odd), 1e-9)
    }

    // Forty ten-pixel cells, each with a pair of strokes. The modifier is shorter than the other glyphs.
    // Both readers always see the same string, even when the drawn modifier changes cells.
    private fun longLine(modifierCell: Int, width: Int = 400): List<String> {
        val value = "ˆ" + "H".repeat(39)
        fun run(w: Int) = ParityGates.Run(value, value, 1, intArrayOf(0, 0, w, 16), 14.0, 400)
        fun draw(w: Int, modifier: Int) = IntArray(w * 16) { i ->
            val x = (i % w) * 400 / w
            val stroke = x % 10 < 2 || x % 10 >= 8
            if (stroke && i / w < (if (x / 10 == modifier) 2 else 12)) 0xff000000.toInt() else -1
        }
        val pair = ParityGates.TextPair(run(400), run(width), emptyList())
        return ParityGates.rowProblems(listOf(pair), draw(400, 0), 400, 16, 0, draw(width, modifierCell), width, 16, 0, 1.5f)
    }

    @Test fun aLongLineCannotHideAnAdjacentSwapOrAReversedModifier() {
        for (cell in listOf(1, 39)) {
            val problems = longLine(cell)
            assertTrue("cell $cell: $problems", problems.singleOrNull()?.startsWith("different horizontal ink distribution") == true)
        }
    }

    @Test fun aTwoPercentWiderRenderingOfTheSameLongLinePasses() {
        assertEquals(emptyList<String>(), longLine(0, width = 408))
    }

    @Test fun fractionalPlacementDoesNotChangeTheOrder() {
        val web = pixels("web")
        // Half a device pixel right, averaging adjacent grey pixels.
        val shifted = IntArray(web.size) { i ->
            val left = if (i % 238 == 0) i else i - 1
            val grey = ((web[i] and 255) + (web[left] and 255)) / 2
            0xff000000.toInt() or (grey * 0x010101)
        }
        assertEquals(emptyList<String>(), problems(shifted))
    }
}
