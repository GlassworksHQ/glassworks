/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity
import android.app.AlertDialog
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistPromptTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private var ready = true
    private var runs = 0
    private val prompt = AssistPrompt()
    private var typed = 0
    private var accepted = true
    private fun open(listen: Boolean) = prompt.open(activity, listen, { ready }, { typed++ }) { runs++; accepted }

    @Test fun anUnreadyPaneLeavesTheImmediateRequestToHomeAssistant() {
        ready = false
        assertFalse(open(true))
        assertEquals(0, runs)
        assertEquals(0, typed)
    }

    @Test fun aBusyPaneOffersTypingAndConsumesTheImmediateStart() {
        accepted = false
        assertTrue("falling through would ask the browser to start listening", open(true))
        assertEquals(1, runs)
        assertEquals(1, typed)
    }

    @Test fun aRejectedTapOffersTyping() {
        accepted = false
        assertTrue(open(false))
        tap()
        assertEquals(1, typed)
    }

    @Test fun onePromptOffersTypingAndClosesWithThePage() {
        assertTrue(open(false))
        val first = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(open(false))
        assertTrue(first === ShadowAlertDialog.getLatestAlertDialog())
        first.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, typed)
        assertEquals(0, runs)
        assertTrue(open(false))
        prompt.close()
        assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing)
    }

    private fun tap() {
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun waitsForTheTapAndRechecksTheRunningPane() {
        assertTrue(open(false))
        assertEquals(0, runs)
        tap()
        assertEquals(1, runs)
        assertTrue(open(false))
        ready = false
        tap()
        assertEquals(1, runs)
        assertFalse(open(true))
        assertEquals(1, runs)
    }

    @Test fun cancelDoesNothingAndAnExplicitStartNeedsNoSecondTap() {
        assertTrue(open(false))
        ShadowAlertDialog.getLatestAlertDialog().cancel()
        assertEquals(0, runs)
        assertTrue(open(true))
        assertEquals(1, runs)
        assertEquals(0, typed)
    }
}
