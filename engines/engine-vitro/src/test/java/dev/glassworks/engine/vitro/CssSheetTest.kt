/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.theme.CssSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A card's own CSS split into rules, or refused whole (#3545). */
class CssSheetTest {
    private fun read(css: String): String = CssSheet.parse(css).sheet!!.rules.joinToString(" | ") { r ->
        r.selectors.joinToString(",") + " " + r.declarations.joinToString(";") { "${it.property}=${it.value}" + if (it.important) "!" else "" }
    }
    private fun problem(css: String): String? = CssSheet.parse(css).also { assertNull(css, it.sheet) }.problem

    @Test fun aSheetIsItsRulesInOrder() {
        assertEquals(".bubble-icon color=red!", read(".bubble-icon { color: red !important; }"))
        assertEquals(".a,.b color=red;opacity=.5 | .a color=blue", read(".a,\n .b{COLOR:red;;opacity:.5}\n.a { color : blue }"))
        assertEquals("a comment and its text are gone", ".a color=red", read("/* .b { color: blue } */ .a { /* x; */ color: red /* } */ }"))
        assertEquals("a custom property's name keeps its case", "ha-card --Bubble-X=1px", read("ha-card { --Bubble-X: 1px }"))
        assertEquals(".a background=rgba(1, 2, 3, .5)", read(".a { background: rgba(1, 2, 3, .5) }"))
        assertEquals(".a color=var(--x, red)!", read(".a { color: var(--x, red)!  IMPORTANT }"))
        assertEquals("", read("  \n /* nothing */ "))
        assertEquals("a rule with nothing in it", ".a ", read(".a {}"))
    }

    @Test fun whatItCantSplitForCertainIsRefusedWhole() {
        for ((css, why) in listOf(
            "@media (max-width: 300px) { .a { color: red } }" to "an `@` rule", ".a { color: red } @import x;" to "an `@` rule",
            ".a { &:hover { color: red } }" to "a rule in a rule", ".a { .b { color: red } }" to "a rule in a rule",
            ".a { color: \${x} }" to "a template", ".a { color: {{ x }} }" to "a template", ".a { color: [[[ x ]]] }" to "a template",
            ".a { color: red" to "a rule that doesn't end", ".a { color: red } b" to "text outside a rule", "color: red;" to "text outside a rule",
            ".a { color: red } }" to "text outside a rule", "/* .a { color: red }" to "a comment that doesn't end",
            ".a, { color: red }" to "a selector it doesn't read", " { color: red }" to "a selector it doesn't read", "} .a { color: red }" to "a selector it doesn't read",
            ".a { color red }" to "a declaration it doesn't read", ".a { color: }" to "a declaration it doesn't read", ".a { color: red !imp }" to "a declaration it doesn't read",
            ".a { color: red !important !important }" to "a declaration it doesn't read", ".a { 1x: 2 }" to "a declaration it doesn't read",
            ".a::after { content: \"x\" }" to "a character it doesn't read", ".\\61 { color: red }" to "a character it doesn't read",
        )) assertEquals(css, why, problem(css))
    }

    @Test fun itsLengthAndItsRulesAreBounded() {
        val rule = ".a{top:0}"
        assertNotNull(CssSheet.parse(rule.repeat(CssSheet.MAX_DECLARATIONS)).sheet)
        assertEquals("too many declarations", problem(rule.repeat(CssSheet.MAX_DECLARATIONS + 1)))
        assertEquals("a rule's selectors count too", "too many declarations", problem("a,".repeat(100) + "a{top:0;left:0}"))
        assertNotNull(CssSheet.parse(".a{x:" + "1".repeat(CssSheet.MAX_VALUE) + "}").sheet)
        assertEquals("a declaration it doesn't read", problem(".a{x:" + "1".repeat(CssSheet.MAX_VALUE + 1) + "}"))
        assertEquals("too long", problem(" ".repeat(CssSheet.MAX_LENGTH + 1)))
        // The worst texts of the length it takes: nothing here goes back over what it has read.
        for (worst in listOf("/*".repeat(2000), "{".repeat(4000), "}".repeat(4000), "a,".repeat(2000), ".a{" + ";".repeat(3990) + "}", ".a{" + "!".repeat(3990) + "}", "/**/".repeat(1000))) {
            val from = System.nanoTime()
            repeat(20) { CssSheet.parse(worst) }
            assertTrue("${worst.take(6)}…", System.nanoTime() - from < 1_000_000_000L)
        }
    }
}
