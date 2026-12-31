/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.view.MotionEvent
import android.view.MotionEvent.ACTION_CANCEL
import android.view.MotionEvent.ACTION_DOWN
import android.view.MotionEvent.ACTION_MOVE
import android.view.MotionEvent.ACTION_UP
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.MainActivity
import dev.glassworks.PanelExtensions
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.s1.KioskApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** The real MainActivity: what a finger and TalkBack still reach of the dashboard as the photos or the black cover it (#3985). */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowStorageController::class,
    ],
)
class BehindThePhotosTest {
    private val got = ArrayList<Int>()

    private fun slider(activity: MainActivity) = View(activity).apply { setOnTouchListener { _, ev -> got += ev.actionMasked; true } }

    private fun GeckoPinHarness.touch(vararg actions: Int) = actions.forEach { a -> MotionEvent.obtain(0, 0, a, 700f, 400f, 0).let { activity.dispatchTouchEvent(it); it.recycle() } }

    /** With [over] over the page: a slider's stand-in, which takes every touch it gets, unless a test says what. */
    private fun onTheDashboard(over: (MainActivity) -> View = ::slider, run: (GeckoPinHarness, Map<String, (Boolean) -> Unit>) -> Unit) =
        GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
            val root = h.rootChildren().first().parent as FrameLayout
            root.addView(over(h.activity), 1, FrameLayout.LayoutParams(-1, -1))
            h.idle()
            // The setup and loading screens aren't what's asked about: the dashboard is in sight.
            for (i in 2 until root.childCount) root.getChildAt(i).visibility = View.GONE
            val page = MainActivity::class.java.declaredFields.single { PanelExtensions.Page::class.java.isAssignableFrom(it.type) }
                .apply { isAccessible = true }.get(h.activity) as PanelExtensions.Page
            val screen = h.activity.glassworks.screen
            val black = ScreenPolicy::class.java.getDeclaredMethod("startBlackout").apply { isAccessible = true }
            run(h, mapOf("the photos" to page::setCovered, "the black" to { on -> if (on) black.invoke(screen) else screen.wake(ScreenReason.shard("test")); h.idle() }))
        }

    @Test fun aSliderUnderAFingerIsLetGoAndTheLiftReachesNobody() = onTheDashboard { h, covers ->
        for ((what, cover) in covers) {
            got.clear()
            h.touch(ACTION_DOWN, ACTION_MOVE)
            cover(true)
            assertEquals("$what: let go at once", listOf(ACTION_DOWN, ACTION_MOVE, ACTION_CANCEL), got)
            h.touch(ACTION_MOVE, ACTION_UP)
            cover(false)
            assertEquals("$what: nothing more", 3, got.size)
            h.touch(ACTION_DOWN, ACTION_UP)
            assertEquals("$what: the next touch is one", listOf(ACTION_DOWN, ACTION_UP), got.drop(3))
        }
    }

    /** Its touch ended, but the finger is on the glass: a browser that controls the panel still has to wait for it. */
    @Test fun theFingerCountsForRemoteControlUntilItLifts() = onTheDashboard { h, covers ->
        val remote = MainActivity::class.java.getDeclaredMethod("getRemoteTouch").apply { isAccessible = true }.invoke(h.activity)
        fun finger() = remote.javaClass.getDeclaredField("fingerOn").apply { isAccessible = true }.getBoolean(remote)
        for ((what, cover) in covers) {
            h.touch(ACTION_DOWN)
            cover(true)
            assertEquals("$what: still down", true, finger())
            h.touch(ACTION_MOVE)
            assertEquals("$what: and moving", true, finger())
            h.touch(ACTION_UP)
            assertEquals("$what: lifted", false, finger())
            cover(false)
        }
    }

    @Test fun aLongPressAboutToFireDoesnt() {
        val ran = ArrayList<String>()
        lateinit var button: View
        val hold = ViewConfiguration.getLongPressTimeout().toLong()
        fun after(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
        onTheDashboard({ a -> View(a).apply { setOnClickListener { ran += "tap" }; setOnLongClickListener { ran.add("hold") } }.also { button = it } }) { h, covers ->
            for ((what, cover) in covers) {
                h.touch(ACTION_DOWN)
                after(hold - 1)
                cover(true)
                assertFalse("$what: not pressed any more", button.isPressed)
                after(2 * hold)
                h.touch(ACTION_UP)
                cover(false)
                after(2 * hold)
                assertEquals("$what: neither a hold nor a tap", emptyList<String>(), ran)
            }
            h.touch(ACTION_DOWN)
            after(2 * hold)
            h.touch(ACTION_UP)
            assertEquals("held in sight", listOf("hold"), ran)
        }
    }

    /** No finger is down: there's nothing to end. It comes to rest where it was going, and the next touch is a touch. */
    @Test fun aScrollStillRunningComesToRestAndPressesNothing() {
        val ran = ArrayList<String>()
        lateinit var scroll: ScrollView
        onTheDashboard({ a -> ScrollView(a).apply { addView(View(a).apply { minimumHeight = 20_000; setOnClickListener { ran += "tap" } }) }.also { scroll = it } }) { h, covers ->
            for ((what, cover) in covers) {
                scroll.scrollTo(0, 0)
                scroll.fling(4_000)
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                cover(true)
                ShadowLooper.idleMainLooper(5_000, TimeUnit.MILLISECONDS)
                cover(false)
                ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
                scroll.computeScroll()
                val rest = scroll.scrollY
                assertNotEquals("$what: it scrolled", 0, rest)
                scroll.computeScroll()
                assertEquals("$what: at rest", rest, scroll.scrollY)
                assertEquals("$what: nothing pressed", emptyList<String>(), ran)
                h.touch(ACTION_DOWN, ACTION_UP)
                h.idle()
                assertEquals("$what: a tap in sight is a tap", listOf("tap"), ran)
                ran.clear()
            }
        }
    }

    @Test fun talkBackDoesntFindTheDashboardUntilItsThereAgain() = onTheDashboard { h, covers ->
        val page = h.rootChildren().first()
        val was = page.importantForAccessibility
        for ((what, cover) in covers) {
            cover(true)
            assertEquals(what, View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, page.importantForAccessibility)
            cover(false)
            assertEquals("$what gone", was, page.importantForAccessibility)
        }
    }
}
