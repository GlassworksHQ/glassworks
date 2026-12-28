/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.graphics.RectF
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.edge.EdgeLights
import dev.glassworks.frame.Input
import dev.glassworks.testing.FreshFrames
import dev.glassworks.ui.halo.AudioHalo
import java.time.Duration
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], qualifiers = "w480dp-h480dp-mdpi")
class PanelMessageTest {
    @get:Rule val frames = FreshFrames()
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val announced = mutableListOf<String>()
    private val important = mutableListOf<Boolean>()
    private val root = object : FrameLayout(activity) {
        override fun requestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
            if (event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT) {
                announced += event.text.joinToString()
                // AccessibilityRecord hides this flag from the public SDK.
                important += event.javaClass.getMethod("isImportantForAccessibility").invoke(event) as Boolean
            }
            return super.requestSendAccessibilityEvent(child, event)
        }
    }
    private val lights = EdgeLights(activity)
    private val dashboard = View(activity).apply { isClickable = true; elevation = 24f }
    private val message get() = root.getChildAt(root.childCount - 1) as TextView

    init {
        activity.setContentView(root)
        root.addView(lights)
        root.addView(dashboard)
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }

    private fun waitMs(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun layout() {
        val spec = View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY)
        root.measure(spec, spec)
        root.layout(0, 0, 480, 480)
        root.viewTreeObserver.dispatchOnPreDraw()
    }

    @Test fun aStartThatNeverShowsTheCrashNoticeLeavesItForTheNext() {
        val prefs = KioskPrefs(activity)
        assertTrue(prefs.turnVitroOffAfterCrashes("test", 1L))
        Robolectric.buildActivity(Activity::class.java).setup().use { previous ->
            previous.get().showVitroOffNotice(prefs)
        }
        assertTrue(prefs.vitroOffNoticePending)
        activity.showVitroOffNotice(prefs)
        assertTrue(prefs.vitroOffNoticePending)
        layout()
        waitMs(200)
        assertTrue(prefs.vitroOffNoticePending)
        root.removeView(message)
        waitMs(300)
        assertTrue("it went while it was still fading in", prefs.vitroOffNoticePending)
        activity.showVitroOffNotice(prefs)
        layout()
        waitMs(260)
        assertFalse(prefs.vitroOffNoticePending)
        assertEquals(dev.glassworks.settings.CoreSettings.VITRO_OFF_NOTICE, message.text.toString())
    }

    @Test fun oneMessageAtATimeAndTheSameWordsAreSpokenAgain() {
        shadowOf(activity.getSystemService(android.view.accessibility.AccessibilityManager::class.java)).setEnabled(true)
        activity.panelMessage("Muted", short = true)
        layout()
        assertTrue(message.height >= 46)
        assertEquals(456, message.bottom)
        assertTrue(message.elevation > dashboard.elevation)
        assertEquals(1f, message.alpha)
        assertEquals(0f, message.translationY)
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 240f, 432f, 0)
        assertTrue(root.dispatchTouchEvent(down))
        assertTrue(dashboard.isPressed)
        down.recycle()
        waitMs(1500)
        activity.panelMessage("Muted")
        layout()
        layout()
        waitMs(600)
        assertEquals("Muted", message.text.toString())
        assertEquals(3, root.childCount)
        assertEquals(listOf("Muted", "Muted"), announced)
        assertEquals(listOf(true, true), important)
        waitMs(2900)
        assertEquals(2, root.childCount)
    }

    @Test fun movesWithTheDockAndTheNoTouchPreview() {
        val halo = AudioHalo(activity, "music").apply {
            input = Input.NONE
            this.lights = this@PanelMessageTest.lights
        }
        root.addView(halo)
        halo.update(AudioHalo.Content("one", "Low Tide", source = "AirPlay"))
        activity.panelMessage("Muted", short = true)
        layout()
        val panel = lights.audioPanels.single()
        assertTrue(panel.isShown)
        assertTrue(message.bottom < panel.top)
        lights.dockBounds = RectF(100f, 410f, 380f, 466f)
        layout()
        assertTrue(message.bottom < panel.top)
        halo.release()
        layout()
        assertEquals(398, message.bottom)
        lights.dockBounds = null
        layout()
        assertEquals(456, message.bottom)
        waitMs(2000)
        assertEquals(3, root.childCount)
    }

    @Test fun replacingAnExitingMessageCannotDismissItsReplacement() {
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        activity.panelMessage("First", short = true)
        layout()
        waitMs(2050)
        activity.panelMessage("Next")
        layout()
        waitMs(400)
        assertEquals("Next", message.text.toString())
        assertEquals(1f, message.alpha)
        waitMs(3500)
        assertEquals(2, root.childCount)
    }
}
