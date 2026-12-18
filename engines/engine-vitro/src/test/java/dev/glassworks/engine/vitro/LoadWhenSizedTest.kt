/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * HA's page waits for the fallback to have its size (#2884). A More Info deep link opens HA's dialog while HA boots,
 * and `ha-adaptive-dialog` picks the full-window bottom sheet for a window it measures at 0×0.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LoadWhenSizedTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val root = FrameLayout(activity).also { activity.setContentView(it) }
    private val loads = mutableListOf<String>()

    /** Runs the main looper past a frame, so a requested layout happens and what it posted runs. */
    private fun frame() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    private fun page(width: Int = MATCH_PARENT, height: Int = MATCH_PARENT) =
        FrameLayout(activity).also { root.addView(it, FrameLayout.LayoutParams(width, height)) }

    @Test fun aPageLoadsOnlyOnceItsViewIsLaidOutAtASize() {
        val view = page()
        LoadWhenSized.replace(view) { loads += "ha" }
        assertEquals("nothing before the view's first layout", emptyList<String>(), loads)
        frame()
        assertEquals(listOf("ha"), loads)
    }

    @Test fun aLayoutAtNoSizeDoesntCount() {
        val view = page(0, 0)
        LoadWhenSized.replace(view) { loads += "ha" }
        frame()
        assertEquals("laid out at 0×0: HA would measure no window", emptyList<String>(), loads)
        view.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        frame()
        assertEquals(listOf("ha"), loads)
    }

    @Test fun aViewAlreadyShowingLoadsAtOnce() {
        val view = page()
        frame()
        LoadWhenSized.replace(view) { loads += "ha" }
        assertEquals("a later hand-off loads as before", listOf("ha"), loads)
    }

    @Test fun aNewerLoadReplacesOneStillWaiting() {
        val view = page()
        LoadWhenSized.replace(view) { loads += "first" }
        LoadWhenSized.replace(view) { loads += "second" }
        frame()
        frame()
        assertEquals("the superseded page never loads", listOf("second"), loads)
    }

    @Test fun aSurfaceViewsPageWaitsForTheSurfacesSizeNotTheLayout() {
        val view = page()
        val surface = SurfaceView(activity).also { view.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        // GeckoView's own callback, there first: Gecko's window takes its size from it.
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                loads += "gecko ${width}x$height"
            }
        })
        LoadWhenSized.replace(view) { loads += "ha" }
        frame()
        assertEquals("laid out, but Gecko's window has no size yet", emptyList<String>(), loads)

        val holder = shadowOf(surface).fakeSurfaceHolder
        fun surfaceChanged(width: Int, height: Int) = holder.callbacks.toList().forEach { it.surfaceChanged(holder, 1, width, height) }
        surfaceChanged(0, 0)
        frame()
        assertEquals("a surface at no size doesn't count", listOf("gecko 0x0"), loads)

        surfaceChanged(1080, 1920)
        assertEquals("not inside the surface's callbacks", listOf("gecko 0x0", "gecko 1080x1920"), loads)
        frame()
        assertEquals("a turn after Gecko has its size", listOf("gecko 0x0", "gecko 1080x1920", "ha"), loads)
    }
}
