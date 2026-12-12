/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import dev.glassworks.i18n.Language
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** The Silent updates step and the Update channel row (update/en.json) in German, its draft de.json, and back. */
class UpdateLanguageTest {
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
        val english = UpdateChannelRow.TO_BETA
        Language.setProfile("de")
        assertEquals("Stabil", UpdateChannel.STABLE.label)
        assertEquals("Update-Kanal", UpdateChannelRow.TITLE)
        // One question per language: a row asks the same one each time it is read.
        assertSame(UpdateChannelRow.TO_BETA, UpdateChannelRow.TO_BETA)
        assertNotSame(english, UpdateChannelRow.TO_BETA)
        assertEquals("Beta-Versionen erhalten?", UpdateChannelRow.TO_BETA.title)
        assertEquals("Automatische Updates erlauben?", SilentUpdatesStep.ALLOW_TITLE)

        Language.setProfile(null)
        assertSame(english, UpdateChannelRow.TO_BETA)
        assertEquals("Stable", UpdateChannel.STABLE.label)
        assertEquals(
            "On Android 9, only a device owner can install updates without a tap. Kiln can set that up on a factory-reset device with no accounts, and undo it anytime.",
            SilentUpdatesStep.ownerBody("9"),
        )
    }
}
