/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.i18n.Language
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class ManageLanguageTest {
    private val android = Language.android

    @After fun restore() {
        Language.android = android
        Language.reset()
    }

    @Test fun nextRequestUsesThePanelLanguageIncludingTheScript() {
        Language.android = { Locale.US }
        Language.reset()
        val pages = ManagePages()
        val viewer = ManagePages.Viewer("Alex", "")
        val status = PanelStatus("Glassworks Panel", "Android", "1.2", 0L, null, emptyList(), emptyList(), emptyList(), emptyList())
        fun page() = pages.panels(status, viewer, "http://homeassistant.local", "")

        assertTrue(page().contains("All panels"))
        assertEquals("Restart app", OverviewAction.RESTART.label)
        Language.setProfile("de-CH")
        assertEquals("1 Tag, 2 Std.", ManagePages.duration(26 * 3_600_000L))
        assertEquals("2 Tage, 0 Std.", ManagePages.duration(48 * 3_600_000L))
        val html = page()
        assertTrue(html.contains("""<html lang="de">"""))
        assertTrue(html.contains("Alle Panels"))
        assertTrue(html.contains("Einstellungen kopieren"))
        assertEquals("App neu starten", OverviewAction.RESTART.label)
        val same = panelWords().getJSONObject("same")
        assertEquals("{count} Einstellung ist bereits gleich.", same.getString("one"))
        assertEquals("{count} Einstellungen sind bereits gleich.", same.getString("other"))
        Language.setProfile("fr")
        assertTrue(page().contains("Copy settings"))
        assertEquals("Restart app", OverviewAction.RESTART.label)
    }
}
