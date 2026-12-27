/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import dev.glassworks.KioskPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** When the hint that teaches the settings gesture shows (CornerHint): once, after setup, on a screen that takes a tap. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CornerHintRulesTest {
    private val app = RuntimeEnvironment.getApplication()

    @Before fun clean() {
        app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun onlyATouchscreenWithTheHintArmedAndNothingOverTheDashboard() {
        assertTrue(CornerHint.due(touch = true, armed = true, covered = false))
        assertFalse("no touchscreen (the Mirror): nobody can tap the corner", CornerHint.due(touch = false, armed = true, covered = false))
        assertFalse("not armed: setup hasn't finished, or it was dismissed", CornerHint.due(touch = true, armed = false, covered = false))
        assertFalse("setup, the loading screen or the menu is up: later", CornerHint.due(touch = true, armed = true, covered = true))
    }

    @Test fun armedBySetupUntilDoneAndNeverAgain() {
        val p = KioskPrefs(app)
        assertFalse("a fresh install, or a panel set up before the hint: nothing", p.cornerHintArmed)
        p.armCornerHint()
        assertTrue("setup finished", KioskPrefs(app).cornerHintArmed)
        p.cornerHintDone()
        assertFalse("Got it", KioskPrefs(app).cornerHintArmed)
        p.armCornerHint()
        assertFalse("setup again on the same install: they know the corner already", KioskPrefs(app).cornerHintArmed)
    }

    @Test fun theDashboardIsAloneForAMomentAfterSetup() {
        assertEquals("setup wasn't there", 0L, CornerHint.waits(null))
        assertEquals(2_500L, CornerHint.waits(0))
        assertEquals(500L, CornerHint.waits(2_000))
        assertEquals(0L, CornerHint.waits(60_000))
    }

    @Test fun aPanelSetUpBeforeTheHintNeverGetsIt() {
        val p = KioskPrefs(app)
        p.checkCornerHint(setUpBefore = true) // the first start of this build on a working panel
        p.armCornerHint() // later, setup shows again (Wi-Fi lost for a while) and finishes
        assertFalse(p.cornerHintArmed)
    }

    @Test fun aFreshInstallPassesTheCheckOnceAndGetsIt() {
        val p = KioskPrefs(app)
        p.checkCornerHint(setUpBefore = false) // the first start: nothing set up yet
        p.checkCornerHint(setUpBefore = true) // a later start, after setup saved a Home Assistant: no second check
        p.armCornerHint()
        assertTrue(p.cornerHintArmed)
    }

    @Test fun theGestureBeforeTheHintMeansItNeverShows() {
        val p = KioskPrefs(app)
        p.cornerHintDone() // five taps in the corner during setup
        p.armCornerHint()
        assertFalse(p.cornerHintArmed)
    }

}
