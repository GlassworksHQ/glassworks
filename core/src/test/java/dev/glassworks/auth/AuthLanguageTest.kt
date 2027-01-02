/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.i18n.Language
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.Locale

/**
 * The sign-in page a phone opens from the panel's QR code, and the panel's sign-in words (auth/en.json), in the
 * panel's language: German from its draft de.json, then English again as it read before the catalog.
 */
class AuthLanguageTest {
    private val server = SignInServer(0, { "http://homeassistant.local:8123/" }, HaTokenClient(UrlConnectionPoster()),
        { _, _ -> }, bindAddress = InetAddress.getLoopbackAddress(), firstSignIn = { first })

    private var first = false
    private fun landing() = String(server.handle(SignInServer.Request("GET", "/", emptyMap(), emptyMap())).body, Charsets.UTF_8)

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
        val de = landing()
        assertTrue(de, "<html lang=\"de\">" in de)
        assertTrue(de, "Bei diesem Panel anmelden" in de && "Weiter zu Home Assistant" in de)
        assertEquals("Angemeldet", DashboardAccount.SIGNED_IN)
        assertEquals("Home Assistant ist gerade nicht erreichbar.", HaBlueprintClient.UNREACHABLE)

        Language.setProfile(null)
        val en = landing()
        assertTrue(en, "<html lang=\"en\">" in en)
        assertTrue(en, "Sign in to this panel" in en && "You sign in directly on Home Assistant. The panel never sees your password." in en)
        assertEquals("Signed in", DashboardAccount.SIGNED_IN)
    }

    /** People type on their phone, so it has the tip as well: once, and only for the panel's first sign-in. */
    @Test
    fun theFirstSignInHasATipAboutThePanelsOwnUser() {
        val tip = "Tip: Give the panel its own Home Assistant user, not an administrator."
        val foot = "You sign in directly on Home Assistant. The panel never sees your password."
        val later = landing()
        assertTrue(later, "Tip:" !in later && foot in later)
        first = true
        val page = landing()
        assertEquals(page, 2, page.split(tip).size)
        assertTrue("under the button, over the line there was", page.indexOf("Continue to Home Assistant") < page.indexOf(tip) && page.indexOf(tip) < page.indexOf(foot))
        Language.setProfile("de")
        assertTrue("Tipp: Gib dem Panel einen eigenen Benutzer in Home Assistant, keinen Administrator." in landing())
    }
}
