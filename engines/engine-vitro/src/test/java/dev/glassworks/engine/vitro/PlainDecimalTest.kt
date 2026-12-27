/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [HaFormat.isPlainDecimal] reads by hand what this expression says a JavaScript decimal is. */
class PlainDecimalTest {
    private val rule = Regex("""[+-]?([0-9]+\.?[0-9]*|\.[0-9]+)([eE][+-]?[0-9]+)?""")

    @Test
    fun everyShortStringIsReadAsTheRuleReadsIt() {
        val letters = charArrayOf('0', '7', '.', '+', '-', 'e', 'E', 'x', ' ', '\u0663')
        var checked = 0
        fun check(s: String) {
            assertEquals("\"$s\"", rule.matches(s), HaFormat.isPlainDecimal(s))
            checked++
            if (s.length < 6) for (c in letters) check(s + c)
        }
        check("")
        assertEquals(1_111_111, checked)
    }

    @Test
    fun onlyAsciiDigitsCount() {
        for (s in listOf("21.5", "-0.0", "1e-7", "+.5E10", "100000000000000000000.25")) assertTrue(s, HaFormat.isPlainDecimal(s))
        for (s in listOf("\u0661\u0662", "1\u0663", "1,5", "1 2", "21.5\n", "\uFF11", "NaN", "1_000", "0x1F")) assertFalse(s, HaFormat.isPlainDecimal(s))
    }
}
