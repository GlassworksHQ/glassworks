/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.CoreSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** About's star line: the panel shows GitHub's address, and the Manage page's row links to it, in a new tab. */
class ManageAboutStarTest {
    @Test
    fun theStarRowLinksToTheRepositoryInANewTab() {
        val f = ManageFixture()
        val star = SettingsItem.Info({ CoreSettings.STAR_TITLE }, { "${CoreSettings.STAR_DETAIL}\n${CoreSettings.STAR_ADDRESS}" })
        f.statusFn = { f.status.copy(sections = f.status.sections + SettingsSection("about", "About", listOf(star))) }
        val b = f.Browser().also { it.signInWithHa() }
        val page = b.get("/about").text()
        val row = page.substringAfter("""<a class="row" href="https://github.com/GlassworksHQ/glassworks" target="_blank" rel="noopener noreferrer">""", "")
        assertTrue(page, row.isNotEmpty())
        val inRow = row.substringBefore("</a>")
        assertTrue(inRow, inRow.contains("<b>Enjoying Glassworks?</b>") && inRow.contains("Star it on GitHub to help others find it."))
        // the address on its own line, as on the panel: the detail's line break kept, not run on
        assertTrue(inRow, inRow.contains("<span class=\"lines\">Star it on GitHub to help others find it.\ngithub.com/GlassworksHQ/glassworks</span>"))
        assertTrue(page, page.contains(".row span.lines{white-space:pre-line}"))
        assertFalse("not the static row other Info items get", page.contains("""<div class="row static"><div><b>Enjoying Glassworks?</b>"""))
    }
}
