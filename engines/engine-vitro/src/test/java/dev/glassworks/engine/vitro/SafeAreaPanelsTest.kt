/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Insets
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.ScrollView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.LogbookPanelView
import dev.glassworks.engine.vitro.panels.RecorderPanelView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * The native History and Logbook panels on an edge-to-edge display with a safe area (#2957), as ha-top-app-bar-fixed.ts
 * (frontend 20261125.1) keeps it: the top app bar below the top inset (and taller by it), its row past the side insets
 * (the left one only where the sidebar reserves nothing), the content padded by the side insets and its bottom inset
 * inside the panel's scroll. With no safe area, nothing moves. At mdpi, so CSS px are device px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class SafeAreaPanelsTest {
    private val nowMs = 1_765_382_400_000L
    private val store = EntityStore()

    private fun bars(left: Int, top: Int, right: Int, bottom: Int) =
        WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(left, top, right, bottom)).build()

    private fun panel(logbook: Boolean, reservedStart: Int = 0): RecorderPanelView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val session = testSession(store = store, now = { nowMs }, callWs = { _, done -> done(false, null, null) })
        val ctx = testContext(activity, store, session = session, viewIndex = -1)
        val run = Executor { it.run() }
        val view = if (logbook) {
            LogbookPanelView(ctx, HistoryQuery.of("/logbook", nowMs), {}, {}, {}, false, worker = run)
        } else {
            HistoryPanelView(ctx, HistoryQuery.of("/history", nowMs), {}, {}, {}, false, worker = run)
        }
        // The panel beside a dock takes its width as its start margin (RecorderPanelView.sidebar).
        activity.setContentView(FrameLayout(activity).apply {
            addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { marginStart = reservedStart })
        })
        shadowOf(Looper.getMainLooper()).idle()
        return view
    }

    private fun layout(v: View) {
        shadowOf(Looper.getMainLooper()).idle()
        v.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
        v.layout(0, 0, 960, 640)
    }

    private fun bar(p: RecorderPanelView) = p.getChildAt(0) as ViewGroup
    private fun row(p: RecorderPanelView) = bar(p).getChildAt(0)
    private fun main(p: RecorderPanelView) = p.getChildAt(1) as ViewGroup

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test fun theTopAppBarSitsBelowTheTopInsetAndItsRowPastTheRightOne() {
        val p = panel(logbook = false)
        p.dispatchApplyWindowInsets(bars(0, 32, 40, 0))
        layout(p)
        assertEquals("ha-top-app-bar-fixed: padding-top: inset-top", 32, bar(p).paddingTop)
        assertEquals("--header-height + the top inset", 56 + 32, bar(p).height)
        assertEquals("the row's end past the right inset", 12 + 40, row(p).paddingRight)
        assertEquals(12, row(p).paddingLeft)
        assertEquals("the content's right inset", 40, main(p).paddingRight)
        assertEquals("the content below the bar", 56 + 32, main(p).top)
    }

    @Test fun whereTheSidebarReservesNothingTheLeftInsetIsTheBarsAndTheContents() {
        val p = panel(logbook = false)
        p.dispatchApplyWindowInsets(bars(24, 0, 0, 0))
        layout(p)
        assertEquals(12 + 24, row(p).paddingLeft)
        assertEquals(24, main(p).paddingLeft)
    }

    @Test fun besideADockTheLeftInsetIsTheSidebarsAlone() {
        val p = panel(logbook = false, reservedStart = 280)
        p.dispatchApplyWindowInsets(bars(24, 0, 0, 0))
        layout(p)
        assertEquals(12, row(p).paddingLeft)
        assertEquals(0, main(p).paddingLeft)
    }

    @Test fun historysChartsScrollUnderTheBottomInset() {
        val p = panel(logbook = false)
        p.dispatchApplyWindowInsets(bars(0, 0, 0, 48))
        layout(p)
        val scroll = p.insetScroller as ScrollView
        assertEquals(48, scroll.paddingBottom)
        assertFalse("not clipped to it", scroll.clipToPadding)
    }

    @Test fun logbooksListScrollsUnderTheBottomInset() {
        val p = panel(logbook = true)
        p.dispatchApplyWindowInsets(bars(0, 0, 0, 48))
        layout(p)
        // Logbook's list scrolls its rows (in the panel once they load).
        val list = p.insetScroller as ListView
        assertEquals(48, list.paddingBottom)
        assertFalse("not clipped to it", list.clipToPadding)
    }

    @Test fun withNoSafeAreaNothingMovesAndNoInsetAsksForALayout() {
        for (logbook in listOf(false, true)) {
            val p = panel(logbook)
            layout(p)
            val before = listOf(bar(p).height, bar(p).paddingTop, row(p).paddingLeft, row(p).paddingRight, main(p).paddingLeft, main(p).paddingRight)
            p.dispatchApplyWindowInsets(bars(0, 0, 0, 0))
            assertFalse("no layout asked for", p.isLayoutRequested)
            layout(p)
            assertEquals(listOf(56, 0, 12, 12, 0, 0), before)
            assertEquals(before, listOf(bar(p).height, bar(p).paddingTop, row(p).paddingLeft, row(p).paddingRight, main(p).paddingLeft, main(p).paddingRight))
            val scroller = requireNotNull(p.insetScroller)
            assertTrue("clipped as before", scroller.clipToPadding)
            assertEquals(0, scroller.paddingBottom)
        }
    }
}
