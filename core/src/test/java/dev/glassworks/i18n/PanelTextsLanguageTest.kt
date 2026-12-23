/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import dev.glassworks.Licences
import dev.glassworks.dock.DockRow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** The core's own words outside setup (panel/en.json) in German, its draft de.json, and back in English. */
class PanelTextsLanguageTest {
    @Before fun setUp() {
        Language.android = { Locale.US }
        Language.reset()
    }

    @After fun tearDown() {
        Language.android = { Locale.getDefault() }
        Language.reset()
    }

    @Test
    fun germanThenEnglishAgain() {
        Language.setProfile("de")
        assertEquals("Angedockt", DockRow.DOCKED)
        assertEquals(listOf("Hinweise: was enthalten ist, Versionen, Quellen", "Lizenz von Glassworks (MIT)", "MIT"),
            Licences.documents(listOf("MIT.txt")).map { it.label })
        // The dock row finds itself by its title in the language it was drawn in.
        assertTrue(DockRow.shownIn(listOf(DockRow.item { true })))

        Language.setProfile(null)
        assertEquals("Docked", DockRow.DOCKED)
        assertEquals("Glassworks license (MIT)", Licences.documents(emptyList())[1].label)
    }
}
