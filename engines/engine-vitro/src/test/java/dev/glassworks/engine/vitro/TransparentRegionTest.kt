/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Region
import android.view.SurfaceView
import android.view.View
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

    @Test
    fun anOpaqueWindowLeavesNoRegionForTheDashboardToSubtractFrom() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = VitroView(activity, EntityStore(), 0xFF000000.toInt())
        val cards = FrameLayout(activity)
        var visits = 0
        repeat(100) {
            cards.addView(object : View(activity) {
                override fun gatherTransparentRegion(region: Region?): Boolean {
                    visits++
                    return super.gatherTransparentRegion(region)
                }
            })
        }
        view.addView(cards)
        activity.setContentView(view)
        val island = object : SurfaceView(activity) {
            override fun gatherTransparentRegion(region: Region?): Boolean {
                // Android adds the hole for a drawn, below-window surface, even to an empty region.
                region?.op(10, 10, 30, 30, Region.Op.UNION)
                return true
            }
        }
        cards.addView(island)
        assertTrue(island.isAttachedToWindow)
        // ShadowSurfaceView skips the framework's request in onAttachedToWindow.
        cards.requestTransparentRegion(island)
        val hole = Region()
        view.gatherTransparentRegion(hole)
        assertTrue("an attached island still opens its hole", hole.contains(20, 20))
        cards.removeView(island)

        val covered = Region()
        visits = 0
        repeat(10) { view.gatherTransparentRegion(covered) }
        assertTrue(covered.isEmpty)
        assertEquals("an empty region needs no descendant visits", 0, visits)

        // A window with transparency left must still get Android's normal walk.
        view.gatherTransparentRegion(Region(0, 0, 500, 900))
        assertEquals(100, visits)
    }
}
