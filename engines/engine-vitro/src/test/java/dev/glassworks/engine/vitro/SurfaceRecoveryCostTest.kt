/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.os.Looper
import android.view.View
import dev.glassworks.engine.vitro.ui.SurfaceRecovery
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * [SurfaceRecovery] asks whether the window can draw only after a traversal that drew nothing. On Android 10 that question is
 * a call to the system server, and asked after every frame it was 7% of the S1's main thread with states coming in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SurfaceRecoveryCostTest {
    private var asked = 0
    private var relayouts = 0

    /** The traversals are this test's own: the view's request for another one ([SurfaceRecovery]'s redraw) starts none. */
    private var ownTraversals = false
    private val view = object : View(Robolectric.buildActivity(Activity::class.java).setup().get()) {
        override fun requestLayout() {
            if (!ownTraversals) super.requestLayout()
        }
    }.also { v ->
        (v.context as Activity).setContentView(v)
        SurfaceRecovery(v, relayout = { relayouts++; true }, commits = false, canDraw = { asked++; true }).attach()
        shadowOf(Looper.getMainLooper()).idle()
        ownTraversals = true
    }

    /** The activity's own first traversals may have drawn nothing here: every test starts from a frame that was drawn. */
    @Before
    fun startFromADrawnFrame() {
        traversal(drew = true)
        asked = 0
        relayouts = 0
    }

    private fun traversal(drew: Boolean) {
        view.viewTreeObserver.dispatchOnPreDraw()
        if (drew) view.viewTreeObserver.dispatchOnDraw()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun framesThatDrawNeverAskForTheDisplay() {
        repeat(60) { traversal(drew = true) }
        assertEquals("asked after a frame that was drawn", 0, asked)
        assertEquals(0, relayouts)
    }

    @Test
    fun framesThatDrawNothingStillRecoverTheWindow() {
        repeat(SurfaceRecovery.Watch.MISSES) { traversal(drew = false) }
        assertEquals(SurfaceRecovery.Watch.MISSES, asked)
        assertEquals(1, relayouts)
    }
}
