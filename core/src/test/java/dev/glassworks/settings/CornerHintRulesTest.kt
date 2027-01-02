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


    /** On a 480 dp panel the card covered most of the header: it's smaller there, with room for a finger all the same. */
    @Test fun theCardIsSmallerOnASmallPanel() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val dp = activity.resources.displayMetrics.density
        fun card(widthDp: Int, heightDp: Int): android.view.ViewGroup {
            val hint = CornerHint(activity).apply { show(true) }
            hint.measure(android.view.View.MeasureSpec.makeMeasureSpec((widthDp * dp).toInt(), android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec((heightDp * dp).toInt(), android.view.View.MeasureSpec.EXACTLY))
            return hint.getChildAt(1) as android.view.ViewGroup
        }
        fun gotIt(v: android.view.View): android.view.View? = if (v.isClickable) v else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { gotIt(g.getChildAt(it)) } }
        val large = card(960, 480)
        for ((w, h) in listOf(480 to 480, 390 to 844)) {
            val small = card(w, h)
            assertTrue("$w: ${small.measuredWidth}", small.measuredWidth <= 264 * dp + 1 && small.measuredWidth < large.measuredWidth)
            assertTrue("$w: ${small.measuredHeight} and ${large.measuredHeight}", small.measuredHeight < large.measuredHeight * 0.8f)
            val button = gotIt(small)!!
            assertTrue("a finger's room", button.measuredHeight >= 48 * dp - 1)
            small.layout(0, 0, small.measuredWidth, small.measuredHeight)
            val row = button.parent as android.view.ViewGroup
            assertEquals("Got it at the row's end", row.width, button.right)
            assertTrue("clear of the five dots", button.left >= (11 + 4 * 20 + 12) * dp)
        }
    }
}
