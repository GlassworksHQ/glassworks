/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stack on the panel's pages: Manage draws several, and on a phone the sidebar's is hidden. */
class PageShellMarkTest {
    @Test
    fun eachStackIsLitByItsOwnLight() {
        // The sidebar's, the phone header's and the Overview's, as ManagePages draws them.
        val marks = listOf("bm", "m", "hm").map { PageShell.mark(PageShell.Look.DONE, it) }
        val lights = marks.map { Regex("""linearGradient id="([^"]+)"""").findAll(it).single().groupValues[1] }
        assertEquals("a name each", lights.size, lights.toSet().size)
        marks.zip(lights).forEach { (mark, light) -> assertTrue(mark, mark.contains("""fill="url(#$light)"""")) }
    }
}
