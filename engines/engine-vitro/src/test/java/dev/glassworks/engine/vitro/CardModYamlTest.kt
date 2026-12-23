/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.theme.CardModYaml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The ways a theme writes the card's own sheet in `card-mod-card-yaml`. */
class CardModYamlTest {
    private fun sheet(vararg lines: String) = CardModYaml.rootSheet(lines.joinToString("\n"))

    @Test fun theCardsSheetIsReadHoweverItsWritten() {
        val css = "ha-card {\n  color: red;\n}"
        assertEquals(css, sheet(".: |", "  ha-card {", "    color: red;", "  }"))
        assertEquals("after another, with a comment", css, sheet("# mine", "ha-icon$: |", "  a { b: c }", "\".\": |-", "    ha-card {", "      color: red;", "    }", "x: |", "  y {}"))
        assertEquals("indented, folded, with Windows' line ends", css, sheet("  '.': >\r", "    ha-card {\r", "      color: red;\r", "    }\r"))
        assertEquals("an indentation of its own", " ha-card {}", sheet(".: |1", "  ha-card {}"))
        assertEquals("a # of the sheet's stays", "#a {}\n\nb {}", sheet(".: |", "  #a {}", "", "  b {}"))
        assertEquals("ha-card { content: \"a\"; }", sheet(".: \"ha-card { content: \\\"a\\\"; }\""))
        assertEquals("ha-card { content: 'a'; }", sheet(".: 'ha-card { content: ''a''; }'"))
        assertEquals("ha-card { color:red }", sheet(".: ha-card { color:red } # red"))
    }

    @Test fun whatIsNoSheetIsNone() {
        assertNull(sheet(""))
        assertNull(sheet("ha-icon$: |", "  .: {}"))
        assertNull("invalid YAML", sheet(".: ha-card { color: red }"))
        assertNull("a map", sheet(".:", "  ha-card: |", "    a {}"))
        assertNull(sheet(".: |", ""))
        assertNull("no end", sheet(".: \"ha-card {}"))
        assertNull("not a map", sheet("ha-card { color: red }"))
    }
}
