/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.testing.FreshFrames
import dev.glassworks.theme.Themes
import dev.glassworks.ui.OverlayLook
import java.time.Duration
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class AssistPromptTest {
    @get:Rule val frames = FreshFrames()

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private var ready = true
    private var runs = 0
    private val prompt = AssistPrompt()
    private var typed = 0
    private var accepted = true
    private fun open(listen: Boolean) = prompt.open(activity, listen, { ready }, { typed++ }) { runs++; accepted }
        .also { settle() }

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
        val first = ShadowDialog.getLatestDialog()
        assertTrue(open(false))
        assertTrue(first === ShadowDialog.getLatestDialog())
        first.findViewById<View>(android.R.id.button3)!!.performClick()
        settle()
        assertEquals(1, typed)
        assertEquals(0, runs)
        assertTrue(open(false))
        prompt.close()
        assertFalse(ShadowDialog.getLatestDialog().isShowing)
    }

    private fun tap() {
        ShadowDialog.getLatestDialog().findViewById<View>(android.R.id.button1)!!.performClick()
        settle()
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
        ShadowDialog.getLatestDialog().cancel()
        assertEquals(0, runs)
        assertTrue(open(true))
        assertEquals(1, runs)
        assertEquals(0, typed)
    }

    @Test fun aStaleClickCannotAnswerAnotherQuestion() {
        open(false)
        val old = ShadowDialog.getLatestDialog()
        old.findViewById<View>(android.R.id.button1)!!.performClick()
        prompt.close()
        open(false)
        settle()
        assertTrue(ShadowDialog.getLatestDialog().isShowing)
        assertEquals(0, runs)
        assertEquals(0, typed)
    }

    @Test fun aSecondTapCannotChooseAgainWhileTheCardCloses() {
        open(false)
        val dialog = ShadowDialog.getLatestDialog()
        dialog.findViewById<View>(android.R.id.button1)!!.performClick()
        dialog.findViewById<View>(android.R.id.button3)!!.performClick()
        assertTrue(dialog.isShowing)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertFalse(dialog.isShowing)
        assertEquals(1, runs)
        assertEquals(0, typed)
    }

    @Test fun veilAndCardFadeTogether() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(5))
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val clock = shadowOf(Looper.getMainLooper())
        prompt.open(activity, false, { true }, {}) { true }
        val dialog = ShadowDialog.getLatestDialog()
        val veil = dialog.findViewById<FrameLayout>(android.R.id.content)!!.getChildAt(0) as FrameLayout
        val card = veil.getChildAt(0)
        val shade = veil.background as ColorDrawable
        fun advance(ms: Int) = repeat(ms / 5) { clock.idleFor(Duration.ofMillis(5)) }
        advance(100)
        assertTrue("card ${card.alpha}, veil ${shade.alpha}", card.alpha > 0 && card.alpha < 1)
        val entering = shade.alpha
        advance(200)
        val full = shade.alpha
        assertTrue(entering in 1 until full)
        dialog.findViewById<View>(android.R.id.button2)!!.performClick()
        advance(90)
        assertTrue(shade.alpha in 1 until full)
        assertEquals(card.alpha, shade.alpha.toFloat() / full, .02f)
        advance(110)
        assertFalse(dialog.isShowing)
    }

    @Test @Config(sdk = [34]) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun listenRingReadsAgainstItsActualFillWhenPressedOrFocused() {
        val bitmap = Bitmap.createBitmap(120, 44, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val states = listOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_pressed))
        for (r in 0..255 step 17) for (g in 0..255 step 17) for (b in 0..255 step 17) {
            val ground = Color.rgb(r, g, b)
            val look = OverlayLook(Themes.Palette(ground, ground, ground))
            val face = choiceBackground(look, 1f, primary = true)
            face.setBounds(0, 0, bitmap.width, bitmap.height)
            for (state in states) {
                face.state = state
                face.draw(canvas)
                val ring = bitmap.getPixel(60, 3)
                val fill = bitmap.getPixel(60, 12)
                assertTrue(Themes.contrast(ring, fill) >= 3.0)
                assertEquals(fill, bitmap.getPixel(60, 1))
            }
        }
    }

    @Test fun backOrATapOutsideCancelsAndTheKeyboardStartsOnTheCard() {
        open(false)
        settle()
        val first = ShadowDialog.getLatestDialog()
        assertEquals("Assist", first.window!!.attributes.title.toString())
        assertEquals(android.R.id.button1, first.currentFocus?.id)
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            first.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
        }
        settle()
        assertFalse(first.isShowing)
        open(false)
        settle()
        val second = ShadowDialog.getLatestDialog()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, 4f, 4f, 0)
            second.dispatchTouchEvent(e)
            e.recycle()
        }
        settle()
        assertFalse(second.isShowing)
        assertEquals(0, runs)
        assertEquals(0, typed)
    }
}
