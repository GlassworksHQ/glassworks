/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Region
import android.view.SurfaceView
import android.view.View
import android.view.animation.AlphaAnimation
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.VitroView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransparentRegionTest {
    @get:Rule val mainThread = MainThreadChecks()

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val view = VitroView(activity, EntityStore(), 0xFF000000.toInt()).also { activity.setContentView(it) }

    private class CountingView(activity: Activity) : View(activity) {
        var visits = 0
        override fun gatherTransparentRegion(region: Region?): Boolean {
            visits++
            return super.gatherTransparentRegion(region)
        }
    }

    private fun island(x: Int) = object : SurfaceView(activity) {
        override fun gatherTransparentRegion(region: Region?): Boolean {
            // Android adds the hole for a drawn, below-window surface, even to an empty region.
            region?.op(x, 10, x + 20, 30, Region.Op.UNION)
            return true
        }
    }

    private fun FrameLayout.attach(surface: SurfaceView) {
        addView(surface)
        assertTrue(surface.isAttachedToWindow)
        // ShadowSurfaceView skips the framework's request in onAttachedToWindow.
        requestTransparentRegion(surface)
    }

    private fun gather() = Region().also { view.gatherTransparentRegion(it) }

    @Test
    fun anOpaqueWindowLeavesNoRegionForTheDashboardToSubtractFrom() {
        val cards = FrameLayout(activity)
        val children = List(100) { CountingView(activity).also { cards.addView(it) } }
        view.contentHost.addView(cards)
        val island = island(10)
        cards.attach(island)
        assertTrue("an attached island still opens its hole", gather().contains(20, 20))
        cards.removeView(island)
        children.forEach { it.visits = 0 }
        repeat(10) { assertTrue(gather().isEmpty) }
        assertEquals("an empty region needs no descendant visits", 0, children.sumOf { it.visits })

        // A window with transparency left must still get Android's normal walk.
        view.gatherTransparentRegion(Region(0, 0, 500, 900))
        assertEquals(100, children.sumOf { it.visits })
    }

    @Test
    fun aCachedPageCanHideAndReturnWithoutDetachingItsSurface() {
        val cards = CountingView(activity)
        view.contentHost.addView(cards)
        val page = FrameLayout(activity)
        view.contentHost.addView(page)
        val surface = island(10)
        page.attach(surface)
        page.visibility = View.GONE
        assertTrue(surface.isAttachedToWindow)
        assertTrue(gather().isEmpty)
        assertEquals(0, cards.visits)
        // Android still visits hidden children while an animation is present.
        page.animation = AlphaAnimation(1f, 0f)
        assertTrue(gather().contains(20, 20))
        page.clearAnimation()
        page.visibility = View.VISIBLE
        assertTrue(gather().contains(20, 20))
        surface.visibility = View.INVISIBLE
        assertTrue(gather().isEmpty)
        assertEquals(2, cards.visits)
        surface.visibility = View.VISIBLE
        assertTrue(gather().contains(20, 20))
    }

    @Test
    fun anOverlaySurfaceDoesNotForceAnEmptyWalkThroughDashboardCards() {
        val cards = CountingView(activity)
        view.contentHost.addView(cards)
        val overlay = island(50)
        view.overlayLayer.attach(overlay)
        assertTrue(gather().contains(60, 20))
        assertEquals(0, cards.visits)

        val content = island(10)
        view.contentHost.attach(content)
        val both = gather()
        assertTrue(both.contains(20, 20) && both.contains(60, 20))
        view.contentHost.removeView(content)
        assertTrue(gather().contains(60, 20))
        assertEquals(1, cards.visits)
        view.contentHost.attach(content)
        view.overlayLayer.removeView(overlay)
        assertTrue(gather().contains(20, 20))
        assertEquals(2, cards.visits)
    }
}
