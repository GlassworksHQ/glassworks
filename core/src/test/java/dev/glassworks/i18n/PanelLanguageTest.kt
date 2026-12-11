/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import dev.glassworks.auth.HaGatewayClient.ProfileLanguage
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where the panel's language comes from: Android's until signed in, then the HA profile's, three ways. */
class PanelLanguageTest {
    private var signedIn = false
    private var now = 0L
    private val set = ArrayList<String?>()
    private val asks = ArrayList<(ProfileLanguage?) -> Unit>()

    private fun subject() = PanelLanguage({ signedIn }, { done -> asks += done }, { set += it }, clock = { now })

    @Test fun signedOutAtStartAsksNothing() {
        subject().start { false }
        assertEquals(0, asks.size)
        assertEquals(emptyList<String?>(), set)
    }

    @Test fun signedInAtStartReadsTheProfile() {
        signedIn = true
        subject().start { false }
        asks.single()(ProfileLanguage("de"))
        assertEquals(listOf<String?>("de"), set)
    }

    @Test fun aSignInReadsItAndASignOutGoesBackToAndroid() {
        val l = subject().apply { start { false } }
        signedIn = true
        l.signedInChanged(true)
        asks.single()(ProfileLanguage("fr"))
        signedIn = false
        l.signedInChanged(false)
        assertEquals(listOf("fr", null), set)
    }

    @Test fun aProfileWithNoneIsAndroidsAndNoAnswerKeepsWhatItHas() {
        signedIn = true
        val l = subject().apply { start { false } }
        asks[0](null)
        assertEquals(emptyList<String?>(), set)
        now += PanelLanguage.REREAD_MS
        l.menuOpened()
        asks[1](ProfileLanguage(null))
        assertEquals(listOf<String?>(null), set)
    }

    @Test fun anAnswerFromBeforeASignInChangeIsDropped() {
        signedIn = true
        val l = subject().apply { start { false } }
        l.signedInChanged(false)
        asks[0](ProfileLanguage("de"))
        assertEquals(listOf<String?>(null), set)
    }

    @Test fun theMenuReadsAgainAtMostOnceAMinute() {
        signedIn = true
        val l = subject().apply { start { false } }
        l.menuOpened()
        assertEquals(1, asks.size)
        now += PanelLanguage.REREAD_MS
        l.menuOpened()
        assertEquals(2, asks.size)
        signedIn = false
        now += PanelLanguage.REREAD_MS
        l.menuOpened()
        assertEquals(2, asks.size)
    }

    @Test fun theEnginesLiveLanguageWhileSignedIn() {
        var live: ((String) -> Unit)? = null
        signedIn = true
        subject().start { l -> live = l; true }
        live!!("nl")
        signedIn = false
        live!!("de")
        assertEquals(listOf<String?>("nl"), set)
    }
}
