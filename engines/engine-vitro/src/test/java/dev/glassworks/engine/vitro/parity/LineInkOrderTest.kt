/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hebrew climate menus (#3131, #3141). Device run 50541539008, b004, cropped at (537, 870), 237 by 36 px.
 * Both readers returned the same characters. Only the screenshots show which end the modifier landed on.
 */
class LineInkOrderTest {
    private fun pixels(name: String): IntArray {
        val image = ImageIO.read(requireNotNull(javaClass.getResource("menu-$name.png")))
        return image.getRGB(0, 0, 237, 36, null, 0, 237)
    }

    private fun problems(vitro: IntArray): List<String> {
        fun menu(value: String, x: Int, width: Int): ParityGates.TextPair {
            fun run(y: Int, color: Int) = ParityGates.Run(value, value, 1, intArrayOf(x, y, width, 26), 14.0, 400, color)
            return ParityGates.TextPair(run(7, 0xffc2c2c2.toInt()), run(9, 0xffe1e1e1.toInt()), emptyList())
        }
        val menus = listOf(menu("Autoˆ", 0, 56), menu("ˈEco", 198, 39))
        return ParityGates.rowProblems(menus, pixels("web"), 237, 36, 0, vitro, 237, 36, 0, 1.5f)
    }

    @Test fun bothModifiersAtTheWrongEndFail() {
        val issues = problems(pixels("vitro"))
        assertEquals(issues.toString(), 2, issues.size)
        for (value in listOf("Autoˆ", "ˈEco")) {
            assertTrue(issues.toString(), issues.any { it.startsWith("different horizontal ink distribution") && value in it })
        }
    }

    @Test fun fractionalPlacementDoesNotChangeTheOrder() {
        val web = pixels("web")
        // Half a device pixel right, averaging adjacent grey pixels.
        val shifted = IntArray(web.size) { i ->
            val left = if (i % 237 == 0) i else i - 1
            val grey = ((web[i] and 255) + (web[left] and 255)) / 2
            0xff000000.toInt() or (grey * 0x010101)
        }
        assertEquals(emptyList<String>(), problems(shifted))
    }
}
