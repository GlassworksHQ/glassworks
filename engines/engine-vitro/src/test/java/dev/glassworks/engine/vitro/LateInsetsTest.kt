/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.WindowInsets
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.NativePanelView
import dev.glassworks.engine.vitro.panels.RecorderPanelView
import dev.glassworks.engine.vitro.panels.TodoPanelView
import dev.glassworks.engine.vitro.panels.TodoRoute
import dev.glassworks.engine.vitro.panels.mountPanel
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.panels.showRecorderPanel
import dev.glassworks.engine.vitro.ui.VitroView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** A page added over the dashboard after the window's insets came keeps clear of the bars from its first frame. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 29, 34], application = Application::class, qualifiers = "w400dp-h800dp-mdpi")
class LateInsetsTest {
    private val nowMs = 1_765_382_400_000L

    @Suppress("DEPRECATION")
    private fun bars(top: Int, bottom: Int): WindowInsets {
        if (Build.VERSION.SDK_INT >= 29) {
            val at = android.graphics.Insets.of(0, top, 0, bottom)
            return WindowInsets.Builder().setSystemWindowInsets(at).setStableInsets(at).build()
        }
        val at = Rect(0, top, 0, bottom)
        return WindowInsets::class.java.getDeclaredConstructor(Rect::class.java, Rect::class.java, Rect::class.java, Boolean::class.java)
            .apply { isAccessible = true }.newInstance(at, null, at, false)
    }

    private fun open(show: (VitroView) -> Unit, check: (NativePanelView) -> Unit) {
        val store = EntityStore().apply { putLocal(EntityState("todo.a", "0", emptyMap())) }
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val owner = VitroView(controller.get(), store, 0)
            owner.useTestSession(testSession(store = store, now = { nowMs }, callWs = { _, done -> done(false, null, null) }))
            controller.get().setContentView(owner, ViewGroup.LayoutParams(400, 800))
            ShadowLooper.idleMainLooper()
            owner.dispatchApplyWindowInsets(bars(32, 48))
            show(owner)
            owner.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
            owner.layout(0, 0, 400, 800)
            check(requireNotNull(owner.nativePanel))
        }
    }

    private fun recorder(path: String) = open({ owner ->
        owner.showRecorderPanel(path, nowMs, {}, {}, {}, query = HistoryQuery.of(path, nowMs), worker = { it.run() })
    }) { panel ->
        val bar = (panel as RecorderPanelView).getChildAt(0)
        assertEquals("$path: its bar below the status bar", 32 to 56 + 32, bar.paddingTop to bar.height)
        assertEquals("$path: its last row above the navigation bar", 48, requireNotNull(panel.insetScroller).paddingBottom)
    }

    @Test fun history() = recorder("/history")
    @Test fun logbook() = recorder("/logbook")

    @Test fun todo() = open({ owner ->
        val ctx = testContext(owner.context, owner.store, session = requireNotNull(owner.session), viewIndex = -1)
        owner.mountPanel(TodoPanelView(ctx, requireNotNull(TodoRoute.parse("/todo")), {}, {}))
    }) { panel ->
        val bar = panel.getChildAt(0)
        assertEquals("its bar below the status bar", 32 to 56 + 32, bar.paddingTop to bar.height)
        assertEquals("its last row above the navigation bar", 48, panel.getChildAt(1).paddingBottom)
    }

    /** What's in a More Info sheet, say: the insets as they last came, once, and none before any did. */
    @Test fun anyViewAddedLaterGetsTheLastOnes() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val owner = VitroView(controller.get(), EntityStore(), 0)
            val got = ArrayList<WindowInsets>()
            fun spy() = object : View(controller.get()) {
                override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
                    got += insets
                    return insets
                }
            }
            owner.addView(spy())
            assertEquals(0, got.size)
            owner.dispatchApplyWindowInsets(bars(10, 20))
            val last = bars(32, 48)
            owner.dispatchApplyWindowInsets(last)
            got.clear()
            owner.addView(spy())
            assertEquals(listOf(last), got)
        }
    }
}
