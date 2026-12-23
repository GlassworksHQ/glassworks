/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Insets
import android.graphics.Rect
import android.view.DisplayCutout
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The sidebar on an edge-to-edge display with a safe area (#2208): HA's ha-sidebar.ts and home-assistant-main.ts at
 * 20261125.1 read `--safe-area-inset-*`. The dock and the rail reserve their width plus the left inset, the menu row
 * grows by the top inset (its content below it, and past the left one), the lists start past the left inset, the
 * sidebar keeps the bottom inset clear, and the modal drawer's rows give the left inset up. With no safe area (a
 * frame that already keeps the bars), nothing moves. At mdpi, so CSS px are device px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class DashboardSidebarSafeAreaTest {
    private val ref = JSONObject(java.io.File("src/test/resources/dev/glassworks/engine/vitro/dashboard-sidebar.json").readText())
    private val panels = requireNotNull(HaPanels.parse(JSONObject().put("success", true).put("result", ref.get("panels")))).sidebar

    private fun bars(left: Int, top: Int, right: Int, bottom: Int) =
        WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(left, top, right, bottom)).build()

    private fun withSidebar(width: Int, insets: WindowInsets?, systemUi: Int = 0, check: (VitroView, () -> Unit) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            // The frame's legacy immersive flags, on the window's decor (MainActivity.hideSystemUi before Android 11).
            activity.get().window.decorView.systemUiVisibility = systemUi
            val owner = VitroView(activity.get(), EntityStore(), 0)
            owner.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", false))
            owner.sidebar.panels = { panels }
            activity.get().setContentView(owner)
            if (insets != null) owner.dispatchApplyWindowInsets(insets)
            fun layout() {
                owner.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
                owner.layout(0, 0, width, 640)
            }
            layout()
            check(owner, ::layout)
        }
    }

    private fun column(owner: VitroView) = requireNotNull(owner.sidebar.panelView) as LinearLayout
    private fun menu(owner: VitroView) = column(owner).getChildAt(0) as ViewGroup
    private fun rows(owner: VitroView) = ((column(owner).getChildAt(1) as ScrollView).getChildAt(0) as ViewGroup)

    @Test fun theDockReservesTheLeftInsetAndKeepsItsRowsInTheSafeArea() = withSidebar(960, bars(24, 32, 0, 20)) { owner, _ ->
        val dock = owner.sidebar
        assertEquals("--ha-sidebar-width: 256px + the left inset", 280, dock.inset)
        assertEquals(280f, (owner.contentHost.parent as View).x)
        assertEquals("the menu: header-height + the top inset", 56 + 32, menu(owner).height)
        assertEquals("its content below the top inset", 32, menu(owner).paddingTop)
        assertEquals("and past the left one", 24, menu(owner).paddingLeft)
        assertEquals("ha-list-nav's margin-left: the left inset", 24, column(owner).getChildAt(1).left)
        assertEquals(24, column(owner).getChildAt(2).left)
        assertEquals("the host's padding-bottom: the bottom inset", 20, column(owner).paddingBottom)
    }

    @Test fun theRailReservesTheLeftInsetAndIsStillTheRail() = withSidebar(960, bars(24, 0, 0, 0)) { owner, layout ->
        val dock = owner.sidebar
        dock.toggle()
        layout()
        val collapse = requireNotNull(dock.motion.animator)
        collapse.currentPlayTime = 125
        // ha-drawer.ts: the width animates from 256 to 56, the left inset kept throughout (CSS ease(0.5) = 0.8024).
        assertEquals(24 + 56 + 40f, (owner.contentHost.parent as View).x, 1f)
        assertEquals("the dock shows to the animated edge", 24 + 56 + 40f, requireNotNull(dock.clipBounds).right.toFloat(), 1f)
        collapse.end()
        layout()
        assertEquals(24 + 56, dock.inset)
        assertEquals(24 + 56, dock.width)
        assertFalse("a rail past a left inset is still the rail", dock.docked)
    }

    @Test fun theModalDrawersRowsGiveTheLeftInsetUp() = withSidebar(324, bars(24, 0, 0, 0)) { owner, layout ->
        val drawer = owner.sidebar
        drawer.toggle()
        layout()
        requireNotNull(drawer.motion.animator).end()
        layout()
        assertEquals("the drawer reserves nothing", 0, drawer.inset)
        assertEquals("wa-drawer's --size: 256 px, the inset not added", 256, column(owner).width)
        assertEquals(":host([narrow][expanded]) ha-list-item-button: 240 px less the left inset", 240 - 24, rows(owner).getChildAt(0).width)
    }

    @Test fun aLeftInsetWiderThanTheDrawersRowsLeavesThemNoWidthNotAWholeRow() {
        // CSS clamps `calc(240px - inset)` at 0. A layout width under 0 is no width at all to Android: -1 is
        // MATCH_PARENT and -2 WRAP_CONTENT, so a 241 or 242 px inset would make every row as wide as the list (#2960).
        for (left in listOf(241, 242, 300)) withSidebar(324, bars(left, 0, 0, 0)) { owner, layout ->
            owner.sidebar.toggle()
            layout()
            requireNotNull(owner.sidebar.motion.animator).end()
            layout()
            assertEquals("a $left px inset", 0, rows(owner).getChildAt(0).layoutParams.width)
        }
    }

    @Test fun aDisplayCutoutIsPartOfTheSafeArea() {
        val cutout = DisplayCutout(Insets.of(30, 0, 0, 0), Rect(0, 200, 30, 260), null, null, null)
        withSidebar(960, WindowInsets.Builder().setDisplayCutout(cutout).build()) { owner, _ ->
            assertEquals(256 + 30, owner.sidebar.inset)
            assertEquals(30, menu(owner).paddingLeft)
        }
    }

    /**
     * Android 10 and older report the system bars only as the system window insets, which take in the keyboard when
     * the window resizes for it, and which are 0 where the frame has taken the bars (its decor fits them) or hidden
     * them. The stable insets keep the bars as if shown, consumed or not. The bars' share is the smaller of the two on
     * each side: a keyboard can't push the sidebar's bottom up, and a frame that took the bars keeps its layout.
     */
    @Test @Config(sdk = [29]) fun beforeAndroid11TheKeyboardAndTheBarsAFrameTookAreNotPartOfIt() {
        fun legacy(window: Int, stable: Int) = WindowInsets.Builder()
            .setSystemWindowInsets(Insets.of(0, 0, 0, window)).setStableInsets(Insets.of(0, 0, 0, stable)).build()
        withSidebar(960, legacy(window = 48 + 300, stable = 48)) { owner, _ ->
            assertEquals("the keyboard's 300 px aren't safe area", 48, column(owner).paddingBottom)
        }
        withSidebar(960, legacy(window = 48, stable = 48)) { owner, _ ->
            assertEquals("a visible navigation bar is", 48, column(owner).paddingBottom)
        }
        withSidebar(960, legacy(window = 0, stable = 48)) { owner, _ ->
            assertEquals("bars the frame took aren't", 0, column(owner).paddingBottom)
        }
    }

    /**
     * Before Android 11 a frame hides its bars with the legacy immersive flags (MainActivity.hideSystemUi), its window
     * resizing for the keyboard (`adjustResize`): the system window insets are then the keyboard alone, and the stable
     * ones still the hidden bars. A hidden bar is no part of the safe area, keyboard or not (#2960 review).
     */
    @Test @Config(sdk = [29]) fun beforeAndroid11BarsTheFrameHidImmersivelyAreNotPartOfItWithTheKeyboardUp() {
        val immersive = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN
        val keyboard = WindowInsets.Builder()
            .setSystemWindowInsets(Insets.of(0, 0, 0, 300)).setStableInsets(Insets.of(0, 24, 0, 48)).build()
        withSidebar(960, keyboard, immersive) { owner, _ ->
            assertEquals("the hidden navigation bar's 48 px aren't safe area", 0, column(owner).paddingBottom)
            assertEquals("nor the hidden status bar's 24", 0, menu(owner).paddingTop)
        }
    }

    @Test fun withNoSafeAreaNothingMoves() = withSidebar(960, bars(0, 0, 0, 0)) { owner, _ ->
        assertEquals(256, owner.sidebar.inset)
        assertEquals(56, menu(owner).height)
        assertEquals(listOf(0, 0, 0), listOf(menu(owner).paddingTop, menu(owner).paddingLeft, column(owner).paddingBottom))
        assertEquals(0, column(owner).getChildAt(1).left)
    }
}
