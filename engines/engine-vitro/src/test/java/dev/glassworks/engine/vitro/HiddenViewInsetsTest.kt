/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Insets
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.WindowInsets
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.SubviewToolbar
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.renderView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** New window insets go to the view on screen. A hidden one gets them once, before the first frame it's shown in (#4867). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34], application = Application::class, qualifiers = "w960dp-h640dp-mdpi")
class HiddenViewInsetsTest {
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    @Suppress("DEPRECATION")
    private fun bars(top: Int, bottom: Int) = Insets.of(0, top, 0, bottom).let {
        // Below Android 11 the bars are the stable insets.
        WindowInsets.Builder().setSystemWindowInsets(it).setStableInsets(it).build()
    }

    private fun VitroView.layout() {
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
        measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
        layout(0, 0, 960, 640)
    }

    /** Counts what reaches the card level of a view. */
    private class Spy(tree: View) : View(tree.context) {
        val got = ArrayList<WindowInsets>()
        init { ((tree as ViewGroup).getChildAt(0) as ViewGroup).addView(this, ViewGroup.LayoutParams(1, 1)) }
        override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
            got += insets
            return super.onApplyWindowInsets(insets)
        }
    }

    private fun page(check: (VitroView) -> Unit) {
        val store = EntityStore().apply { putLocal(EntityState("sensor.a", "1", emptyMap())) }
        val cards = (1..24).joinToString { """{"type":"entity","entity":"sensor.a"}""" }
        val views = """{"views":[{"path":"home","cards":[$cards]},{"path":"room","subview":true,"cards":[$cards]}]}"""
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val owner = VitroView(controller.get(), store, 0)
            owner.useTestSession()
            owner.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", true))
            controller.get().setContentView(owner, ViewGroup.LayoutParams(960, 640))
            owner.dispatchApplyWindowInsets(bars(10, 20))
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject(views)), "home")
            owner.layout()
            owner.renderView(1, forceRebuild = false)
            owner.layout()
            check(owner)
        }
    }

    @Test
    fun aHiddenViewWaitsForItsInsetsAndHasThemInItsFirstFrame() = page { owner ->
        val home = Spy(owner.viewCache.getValue(0))
        val room = Spy(owner.viewCache.getValue(1))
        val fresh = bars(32, 48)
        owner.dispatchApplyWindowInsets(fresh)
        assertEquals("the hidden view isn't gone through", 0, home.got.size)
        assertEquals("the one on screen is, once", listOf(fresh), room.got)

        owner.renderView(0, forceRebuild = false)
        owner.layout()
        assertEquals(listOf(fresh), home.got)
        assertEquals("its last card ends above the bar", 48, owner.currentScroll()!!.paddingBottom)

        // Back again, and new ones twice while the subview is hidden: it needs only the last.
        owner.dispatchApplyWindowInsets(bars(40, 60))
        owner.dispatchApplyWindowInsets(bars(24, 36))
        owner.renderView(1, forceRebuild = false)
        owner.layout()
        assertEquals(listOf(fresh, bars(24, 36)), room.got)
        assertEquals(24, all(owner.viewCache.getValue(1)).filterIsInstance<SubviewToolbar>().single().paddingTop)
        assertEquals(36, owner.currentScroll()!!.paddingBottom)
    }

    /** Something in a hidden view asks for the insets, and the window sends the ones it has: the view gets them as it's shown. */
    @Test
    fun aHiddenViewThatAskedGetsTheSameInsetsAgain() = page { owner ->
        val same = bars(10, 20)
        // It got them while it was on screen.
        owner.renderView(0, forceRebuild = false)
        owner.layout()
        owner.dispatchApplyWindowInsets(same)
        owner.renderView(1, forceRebuild = false)
        owner.layout()
        val home = Spy(owner.viewCache.getValue(0))
        home.requestApplyInsets()
        owner.dispatchApplyWindowInsets(same)
        assertEquals(0, home.got.size)
        owner.renderView(0, forceRebuild = false)
        owner.layout()
        assertEquals(listOf(same), home.got)
        owner.layout()
        assertEquals("once", 1, home.got.size)
    }
}
