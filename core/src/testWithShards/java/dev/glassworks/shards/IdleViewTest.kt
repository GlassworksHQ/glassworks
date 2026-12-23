/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.PanelExtensions
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem
import dev.glassworks.screen.SaverView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Where the dashboard view sits over the screensaver, and what happens when there's none to show (#3923). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h360dp-land-mdpi")
class IdleViewTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val prefs = KioskPrefs(app)
    private val layer = FrameLayout(app).apply { addView(View(app)) }

    private class Page : PanelExtensions.Page {
        override val url: String? = null
        override fun show(url: String) = false
        override fun startVoice() = false
        val asked = ArrayList<ViewBlock>()
        var closes = 0
        lateinit var answer: (View?, ViewProblem?) -> Unit
        override fun openBlock(block: ViewBlock, done: (View?, ViewProblem?) -> Unit): AutoCloseable {
            asked += block
            answer = done
            return AutoCloseable { closes++ }
        }
    }

    private val page = Page()
    private fun open() = IdleView(prefs, page).open(layer)

    @After fun reset() { SaverView.problem = null }

    @Test fun `none is set until the owner picks one`() {
        assertNull(open())
        assertTrue(page.asked.isEmpty())
    }

    @Test fun `the view goes above the shard's, where and as wide as set, and leaves with it`() {
        prefs.saverDashboard = "panels"
        prefs.saverView = "idle"
        prefs.saverViewAt = SaverView.At.BOTTOM_LEFT
        prefs.saverViewWidth = SaverView.Width.SMALL
        val open = open()!!
        assertEquals(ViewBlock("panels", "idle", 280, clearCards = true), page.asked.single())
        val view = View(app)
        page.answer(view, null)
        assertTrue("on top", layer.getChildAt(1) === view)
        val at = view.layoutParams as FrameLayout.LayoutParams
        assertEquals("its own room round the cards", 280 + 2 * IdleView.INSET_DP, at.width)
        assertEquals(SaverView.At.BOTTOM_LEFT.gravity, at.gravity)
        open.close()
        assertEquals(1, layer.childCount)
        assertEquals(1, page.closes)
    }

    @Test fun `the default dashboard has no path and full screen is as wide as the screen`() {
        prefs.saverDashboard = SaverView.DEFAULT_DASHBOARD
        prefs.saverViewAt = SaverView.At.FULL
        open()
        assertEquals(ViewBlock(null, null, 720, clearCards = true), page.asked.single())
        page.answer(View(app), null)
        assertEquals(-1, layer.getChildAt(1).layoutParams.width)
    }

    @Test fun `one that can't show leaves the photos alone and is remembered for the Screen page`() {
        prefs.saverDashboard = "panels"
        open()
        page.answer(null, ViewProblem.NEEDS_WEB)
        assertEquals(1, layer.childCount)
        assertEquals(ViewProblem.NEEDS_WEB, SaverView.problem)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3 * IdleView.RETRY_MS))
        assertEquals("trying again won't help", 1, page.asked.size)
        open()
        page.answer(View(app), null)
        assertNull("it showed", SaverView.problem)
    }

    @Test fun `an edited view takes the last one's place, and one that's gone leaves the photos`() {
        prefs.saverDashboard = "panels"
        val open = open()!!
        val first = View(app)
        val second = View(app)
        page.answer(first, null)
        page.answer(second, null)
        assertNull(first.parent)
        assertTrue(second.parent === layer)
        page.answer(null, ViewProblem.MISSING)
        assertEquals(1, layer.childCount)
        assertEquals(ViewProblem.MISSING, SaverView.problem)
        assertEquals("the same block: it hears of the next edit", 1, page.asked.size)
        open.close()
    }

    /** As the panel closes it: the screensaver's layer leaves the screen first. A timer left then holds the view, or opens one nobody closes. */
    @Test fun `closed after its layer has gone, nothing of it runs on`() {
        prefs.saverDashboard = "panels"
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)
        val main = shadowOf(Looper.getMainLooper())
        for (problem in listOf(null, ViewProblem.OFFLINE)) {
            root.addView(layer)
            main.idle()
            val asked = page.asked.size
            val open = open()!!
            page.answer(View(app).takeIf { problem == null }, problem)
            root.removeView(layer)
            open.close()
            main.idle()
            assertEquals("no timer left after ${problem ?: "a view"}", Duration.ZERO, main.nextScheduledTaskTime)
            main.idleFor(Duration.ofMillis(3 * maxOf(IdleView.RETRY_MS, IdleView.DRIFT_MS)))
            assertEquals("and none asked for", asked + 1, page.asked.size)
            assertEquals("each one closed", page.asked.size, page.closes)
        }
    }

    /** Bright text that never moves can stay on some screens as a shadow. */
    @Test fun `the view moves a little each minute, within the room round its cards`() {
        prefs.saverDashboard = "panels"
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        activity.setContentView(layer)
        val open = open()!!
        val view = View(app)
        page.answer(view, null)
        val places = (0 until 9).map {
            (view.translationX to view.translationY).also { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(IdleView.DRIFT_MS)) }
        }
        assertEquals("nine places", 9, places.toSet().size)
        assertTrue(places.toString(), places.all { (x, y) -> maxOf(kotlin.math.abs(x), kotlin.math.abs(y)) in 0f..6f })
        open.close()
        val last = view.translationX to view.translationY
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5 * IdleView.DRIFT_MS))
        assertEquals("and stops with the screensaver", last, view.translationX to view.translationY)
    }

    @Test fun `without Home Assistant it's asked for again until the screensaver goes`() {
        prefs.saverDashboard = "panels"
        // The retry is posted to the layer, which runs it once it's in a window.
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        activity.setContentView(layer)
        val open = open()!!
        page.answer(null, ViewProblem.OFFLINE)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(IdleView.RETRY_MS + 100))
        assertEquals(2, page.asked.size)
        page.answer(null, ViewProblem.OFFLINE)
        open.close()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3 * IdleView.RETRY_MS))
        assertEquals(2, page.asked.size)
        val late = View(app)
        page.answer(late, null)
        assertFalse("too late", late.parent === layer)
    }
}
