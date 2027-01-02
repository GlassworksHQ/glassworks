/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.app.Application
import dev.glassworks.i18n.Language
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeniedReasonTest {
    @After fun reset() = Language.reset()

    /** What Home Assistant has against an account it says in English only. What isn't known stays: it's the only clue there is. */
    @Test
    fun whyAnAccountIsntAllowedInThePanelsLanguage() {
        Language.setProfile("de")
        assertEquals("Dieses Konto ist in Home Assistant deaktiviert.", HaAuth.deniedMessage("User is not active"))
        for (local in listOf("User is local only", "User cannot authenticate remotely")) assertEquals("Dieses Konto funktioniert nur in deinem Heimnetz.", HaAuth.deniedMessage(local))
        assertEquals("Home Assistant l\u00e4sst dieses Konto nicht zu: Backup refused", HaAuth.deniedMessage("Backup refused"))
        assertEquals("Home Assistant l\u00e4sst dieses Konto gerade nicht zu.", HaAuth.deniedMessage(null))
        Language.setProfile(null)
        assertEquals("This account is turned off in Home Assistant.", HaAuth.deniedMessage(" User is\nnot active "))
    }
}
