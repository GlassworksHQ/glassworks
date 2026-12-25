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
import android.widget.ScrollView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.IslandPanelFrame
import dev.glassworks.engine.vitro.ui.SafeAreaHost
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import android.widget.FrameLayout

/**
 * The dashboard's header and content on an edge-to-edge display with a safe area (#2957), as hui-root.ts and
 * home-assistant-main.ts at 20261125.1 keep it: the toolbar below the top inset and its ends past the side ones, the
 * view container's right inset (and left one where the sidebar reserves nothing) as its padding, and its bottom inset
 * inside each view's scroll, so the last card ends above the bar and the cards still scroll under it. With no safe area,
 * nothing moves. At mdpi, so CSS px are device px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class SafeAreaContentTest {
    private val store = EntityStore()

    private fun state(id: String, value: String, attrs: Map<String, Any?> = emptyMap()) = dev.glassworks.engine.vitro.data.EntityState(
        entityId = id, state = value, attributes = mapOf<String, Any?>("friendly_name" to id.substringAfter('.')) + attrs,
        lastChanged = 1_794_500_000.0, lastUpdated = 1_794_500_000.0,
    )

    private fun bars(left: Int, top: Int, right: Int, bottom: Int) =
        WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(left, top, right, bottom)).build()

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    private fun cards(n: Int) = JSONArray().apply {
        for (i in 0 until n) {
            store.putLocal(state("sensor.s$i", "${10 + i}", mapOf("unit_of_measurement" to "W")))
            put(JSONObject().put("type", "entity").put("entity", "sensor.s$i"))
        }
    }

    private val masonry get() = JSONObject().put("path", "v").put("cards", cards(24))
    private val sections get() = JSONObject().put("path", "v").put("type", "sections")
        .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", cards(24))))
    private val sidebarView get() = JSONObject().put("path", "v").put("type", "sidebar").put("cards", cards(24))
    private val subview get() = masonry.put("subview", true)
    private val panel get() = JSONObject().put("path", "v").put("type", "panel").put("cards", JSONArray().put(
        JSONObject().put("type", "entities").put("entities", JSONArray().apply { for (i in 0 until 40) put("sensor.p$i") })))
    private val panelSubview get() = panel.put("subview", true)

    /**
     * [view] on a [width] × 640 VitroView, its header shown and the sidebar [hideSidebar] or not, with [insets] (before
     * the dashboard, or after it with [insetsAfter]).
     */
    private fun withView(
        view: JSONObject, width: Int, insets: WindowInsets?, hideSidebar: Boolean = true, insetsAfter: Boolean = false,
        check: (VitroView, () -> Unit) -> Unit,
    ) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val vv = VitroView(activity.get(), store, 0)
            vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
            vv.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", hideSidebar))
            // Laid out by Android at the size it's measured at below.
            activity.get().setContentView(FrameLayout(activity.get()).apply { addView(vv, FrameLayout.LayoutParams(width, 640)) })
            if (insets != null && !insetsAfter) vv.dispatchApplyWindowInsets(insets)
            vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), "v")
            if (insets != null && insetsAfter) vv.dispatchApplyWindowInsets(insets)
            fun layout() {
                repeat(6) { idle() }
                vv.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
                vv.layout(0, 0, width, 640)
            }
            layout()
            check(vv, ::layout)
        }
    }

    private fun bottomOf(v: View) = IntArray(2).also { v.getLocationInWindow(it) }[1] + v.height

    /** The current view's scroller, at its bottom: the last card ends [inset] above it, its drawing still reaches it. */
    private fun checkScrolledToTheEnd(vv: VitroView, layout: () -> Unit, inset: Int, what: String) {
        val scroll: ScrollView = requireNotNull(vv.currentScroll()) { "$what: no scroller" }
        assertEquals("$what: the scroller's bottom padding", inset, scroll.paddingBottom)
        assertFalse("$what: not clipped to it", scroll.clipToPadding)
        val content = scroll.getChildAt(0)
        assertTrue("$what: taller than the view", content.height > scroll.height - inset)
        scroll.scrollTo(0, content.height)
        layout()
        assertEquals("$what: at the end, the last card ends above the bar", scroll.height - inset, content.bottom - scroll.scrollY)
        assertEquals("$what: the scroller draws to the bottom", bottomOf(vv.contentHost), bottomOf(scroll))
    }

    @Test fun theToolbarSitsBelowTheTopInsetAndItsEndPastTheRightOne() = withView(masonry, 960, bars(0, 32, 40, 0)) { vv, _ ->
        assertEquals("hui-root: padding-top: inset-top", 32, vv.header.paddingTop)
        assertEquals("--header-height + the top inset", 56 + 32, vv.header.height)
        assertEquals("the content below both", vv.header.height, vv.contentHost.top)
        assertEquals("the toolbar's end: 12px + inset-right", 12 + 40, vv.header.paddingRight)
        assertEquals(12, vv.header.paddingLeft)
        assertEquals("--view-container-inset-right", 40, vv.contentHost.paddingRight)
        assertEquals(0, vv.contentHost.paddingLeft)
    }

    @Test fun beforeAModalDrawerTheLeftInsetIsTheToolbarsAndTheContents() = withView(masonry, 600, bars(24, 0, 0, 0)) { vv, _ ->
        assertEquals("the sidebar reserves nothing", 0, vv.sidebar.inset)
        assertEquals("the narrow toolbar: 4px + inset-left", 4 + 24, vv.header.paddingLeft)
        assertEquals(4, vv.header.paddingRight)
        assertEquals("--safe-area-content-inset-left: inset-left", 24, vv.contentHost.paddingLeft)
    }

    @Test fun besideADockTheLeftInsetIsTheSidebarsAlone() = withView(masonry, 960, bars(24, 0, 0, 0), hideSidebar = false) { vv, _ ->
        assertEquals("the dock reserves it (#2208)", 256 + 24, vv.sidebar.inset)
        assertEquals(12, vv.header.paddingLeft)
        assertEquals("--safe-area-content-inset-left: 0", 0, vv.contentHost.paddingLeft)
    }

    private fun backRow(vv: VitroView): ViewGroup {
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        return all(vv.contentHost).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>().single { it.isShown }
    }

    @Test fun aSubviewsBackRowSitsBelowTheTopInset() = withView(subview, 960, bars(0, 32, 0, 0)) { vv, _ ->
        // A subview hides the dashboard's header; HA keeps hui-root's .header, `padding-top: inset-top` (#2973 review).
        val row = backRow(vv)
        assertEquals("padding-top: inset-top", 32, row.paddingTop)
        assertEquals("--header-height + the top inset", 56 + 32, row.height)
        assertTrue("the back arrow below the inset", row.getChildAt(0).top >= 32)
    }

    @Test fun withNoTopInsetASubviewsBackRowDoesntMove() = withView(subview, 960, null) { vv, _ ->
        val row = backRow(vv)
        assertEquals(0, row.paddingTop)
        assertEquals(56, row.height)
    }

    @Test fun aMasonryViewsCardsScrollUnderTheBottomInset() = withView(masonry, 960, bars(0, 0, 0, 48)) { vv, layout ->
        checkScrolledToTheEnd(vv, layout, 48, "masonry")
    }

    @Test fun aSectionsViewsCardsScrollUnderTheBottomInset() = withView(sections, 960, bars(0, 0, 0, 48)) { vv, layout ->
        checkScrolledToTheEnd(vv, layout, 48, "sections")
    }

    @Test fun aSubviewsCardsScrollUnderTheBottomInsetBelowItsToolbar() = withView(subview, 960, bars(0, 0, 0, 48)) { vv, layout ->
        checkScrolledToTheEnd(vv, layout, 48, "subview")
    }

    @Test fun aPanelViewsCardScrollsUnderTheBottomInset() {
        for (i in 0 until 40) store.putLocal(state("sensor.p$i", "$i"))
        withView(panel, 960, bars(0, 0, 0, 48)) { vv, layout -> checkScrolledToTheEnd(vv, layout, 48, "panel") }
    }

    @Test fun insetsThatComeAfterTheViewIsBuiltReachItsScrollerToo() =
        withView(masonry, 960, bars(0, 0, 0, 48), insetsAfter = true) { vv, layout -> checkScrolledToTheEnd(vv, layout, 48, "masonry, insets after") }

    @Test fun everyViewTheBuildersMakeHasExactlyOneBottomInsetTarget() {
        for (i in 0 until 40) store.putLocal(state("sensor.p$i", "$i"))
        for ((what, view) in listOf("masonry" to masonry, "sections" to sections, "sidebar" to sidebarView, "subview" to subview,
            "panel" to panel, "panel subview" to panelSubview)) {
            withView(view, 960, null) { vv, _ ->
                val built = (0 until vv.contentHost.childCount).map { vv.contentHost.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
                assertEquals("$what: one view shown", 1, built.size)
                assertEquals("$what: one bottom inset target", 1, SafeAreaHost.targets(built.single()).size)
            }
        }
    }

    @Test fun aPanelsIslandFrameTakesTheBottomInsetAsItsPadding() {
        val frame = IslandPanelFrame(Robolectric.buildActivity(Activity::class.java).setup().get())
        frame.setPadding(0, 0, 0, 3)
        frame.applyBottomInset(48)
        assertEquals("added to its own", 3 + 48, frame.paddingBottom)
        frame.applyBottomInset(0)
        assertEquals(3, frame.paddingBottom)
    }

    @Test fun aScrollersBottomInsetIsAddedToItsOwnPadding() {
        val scroll = dev.glassworks.engine.vitro.ui.PanelScrollView(Robolectric.buildActivity(Activity::class.java).setup().get())
        scroll.setPadding(0, 0, 0, 5)
        scroll.applyBottomInset(48)
        assertEquals(5 + 48, scroll.paddingBottom)
        assertFalse(scroll.clipToPadding)
        scroll.applyBottomInset(0)
        assertEquals(5, scroll.paddingBottom)
        assertTrue("clipped again with no inset", scroll.clipToPadding)
    }

    @Test fun withNoSafeAreaNothingMovesAndNoInsetAsksForALayout() = withView(masonry, 960, null) { vv, layout ->
        val scroll = requireNotNull(vv.currentScroll())
        assertEquals(listOf(12, 0, 12), listOf(vv.header.paddingLeft, vv.header.paddingTop, vv.header.paddingRight))
        assertEquals(listOf(0, 0, 0, 0), listOf(vv.contentHost.paddingLeft, vv.contentHost.paddingTop, vv.contentHost.paddingRight, vv.contentHost.paddingBottom))
        assertEquals(0, scroll.paddingBottom)
        assertTrue("clipped as before", scroll.clipToPadding)
        val before = listOf(vv.header.height, vv.contentHost.top, vv.contentHost.width, vv.contentHost.height, scroll.height)
        // A frame that keeps the bars itself: its insets are all 0, no change, so no layout is asked for.
        vv.dispatchApplyWindowInsets(bars(0, 0, 0, 0))
        assertFalse("the header", vv.header.isLayoutRequested)
        assertFalse("the content", vv.contentHost.isLayoutRequested)
        layout()
        assertEquals(before, listOf(vv.header.height, vv.contentHost.top, vv.contentHost.width, vv.contentHost.height, scroll.height))
    }
}
