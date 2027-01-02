/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.SidebarPlace
import dev.glassworks.engine.SidebarRow
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.data.SidebarPreferences
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.DashboardSidebar
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.blockDashboardFocus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class DashboardSidebarTest {
    private val ref = JSONObject(java.io.File("src/test/resources/dev/glassworks/engine/vitro/dashboard-sidebar.json").readText())
    private val panels = requireNotNull(HaPanels.parse(JSONObject().put("success", true).put("result", ref.get("panels")))).sidebar
    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun withSidebar(width: Int, check: (VitroView, () -> Unit) -> Unit) {
        for (dark in listOf(false, true)) Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            owner.darkMode = dark
            owner.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", false))
            owner.sidebar.panels = { panels }
            activity.get().setContentView(owner)
            fun layout() {
                owner.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
                owner.layout(0, 0, width, 640)
            }
            layout()
            check(owner, ::layout)
        }
    }

    // Seek the actual Android clock to sample the same frame regardless of the looper's frame interval.
    private fun animation(sidebar: DashboardSidebar) = requireNotNull(sidebar.motion.animator)

    /** TalkBack's click opens the page without a touch: what somebody types is left, and sent, before that. */
    @Test fun aRowLeavesTheFieldSomebodyTypesInBeforeItOpens() = withSidebar(960) { owner, layout ->
        val field = TypingField(owner.context)
        owner.addView(field, 100, 40)
        layout()
        assertTrue(field.requestFocus())
        var typing: Boolean? = null
        owner.useTestSession(navigate = { typing = field.isFocused })
        all(owner.sidebar).first { it.isClickable && it.contentDescription?.toString() == "Energy" }.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals("left by the time the page opens", false, typing)
    }

    @Test fun dockMovesThePageOnceAndFadesLabelsWithThePinnedDelay() = withSidebar(960) { owner, layout ->
        val dock = owner.sidebar
        fun title() = all(dock).filterIsInstance<TextView>().single { it.text == "Home Assistant" }
        assertEquals(256, dock.inset)
        dock.toggle()
        layout()
        assertEquals("collapse starts at the open edge", 256f, (owner.contentHost.parent as View).x)
        val collapse = animation(dock)
        assertEquals(250L, collapse.duration)
        collapse.currentPlayTime = 125
        // ha-drawer.ts:303–316 and ha-sidebar.ts:723–735, CSS ease(0.5) = 0.8024.
        assertEquals(96f, (owner.contentHost.parent as View).x, 1f)
        assertEquals(0.198f, title().alpha, 0.01f)
        val row = dock.panelView
        collapse.currentPlayTime = 175
        assertTrue("no row rebuild per frame", row === dock.panelView)
        collapse.end()
        layout()
        assertEquals(56, dock.width)
        assertEquals(56f, (owner.contentHost.parent as View).x)
        dock.toggle()
        layout()
        val expand = animation(dock)
        expand.currentPlayTime = 80
        assertEquals(0f, title().alpha)
        expand.currentPlayTime = 205
        assertEquals(0.802f, title().alpha, 0.01f)
        assertEquals(56, dock.inset)
        expand.end()
        layout()
        assertEquals(256, dock.inset)
        assertEquals(0f, owner.backdrop.translationX)
        assertEquals(1f, title().alpha)
    }

    @Test fun modalSlidesFadesAndReversesFromTheCurrentFrameOnBack() = withSidebar(324) { owner, layout ->
        val drawer = owner.sidebar
        drawer.toggle()
        layout()
        fun panel() = requireNotNull(drawer.panelView)
        assertEquals(-256f, panel().translationX)
        assertEquals(0, drawer.background.alpha)
        val enter = animation(drawer)
        assertEquals(250L, enter.duration)
        enter.currentPlayTime = 125
        val x = panel().translationX
        assertEquals(-51f, x, 1f)
        assertEquals(0.802f, panel().alpha, 0.01f)
        assertEquals(51, drawer.background.alpha)
        assertTrue(drawer.close())
        layout()
        assertFalse(drawer.open)
        assertEquals(x, panel().translationX, 0.01f)
        animation(drawer).currentPlayTime = 125
        assertEquals(-91f, panel().translationX, 1f)
        drawer.toggle()
        layout()
        assertEquals(-91f, panel().translationX, 1f)
        animation(drawer).end()
        assertEquals(0f, panel().x)
        assertEquals(64, drawer.background.alpha)
        assertTrue(drawer.close())
        layout()
        animation(drawer).end()
        layout()
        assertEquals(View.GONE, drawer.visibility)
        assertFalse(drawer.close())
    }

    @Test fun closingDrawerConsumesTouchesUntilHiddenWithoutDispatchingToRows() = withSidebar(324) { owner, layout ->
        val drawer = owner.sidebar
        var clicks = 0
        val dashboard = View(owner.context).apply { setOnClickListener { clicks++ } }
        owner.addView(dashboard, owner.indexOfChild(drawer))
        drawer.toggle()
        layout()
        animation(drawer).end()
        val row = all(drawer).first { it.contentDescription == "History" }
        var rowTouches = 0
        row.setOnTouchListener { _, _ -> rowTouches++; true }
        val point = IntArray(2)
        row.getLocationInWindow(point)
        val center = point[1] + row.height / 2f
        owner.getLocationInWindow(point)
        val y = center - point[1]
        fun tap(x: Float, target: View = owner) {
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0, 0, action, x, y, 0)
                val handled = target.dispatchTouchEvent(event)
                event.recycle()
                assertTrue("tap consumed at x=$x", handled)
            }
        }
        tap(60f)
        assertEquals(2, rowTouches)
        drawer.close()
        tap(300f) // Back precedes the layout that starts the animation.
        layout()
        val exit = animation(drawer)
        exit.currentPlayTime = 125
        assertFalse(drawer.close())
        tap(60f)
        tap(300f)
        tap(300f, drawer)
        exit.end()
        tap(300f, drawer) // Still visible until the next layout.
        layout()
        ShadowLooper.idleMainLooper()
        assertEquals("no clicks through the scrim", 0, clicks)
        assertEquals("exiting rows ignore touches", 2, rowTouches)
        layout()
        tap(300f)
        ShadowLooper.idleMainLooper()
        assertEquals("dashboard interactive after exit", 1, clicks)
    }

    @Test fun modalUsesTheThemeOverlayColor() = withSidebar(324) { owner, layout ->
        val custom = ThemeCatalog.ThemeDefinition(mapOf("wa-color-overlay-modal" to "#123456"))
        owner.setThemes(ThemeCatalog(themes = mapOf("Custom" to custom)))
        owner.setUserTheme("Custom", owner.darkMode)
        owner.sidebar.toggle()
        layout()
        animation(owner.sidebar).end()
        assertEquals(Color.rgb(18, 52, 86), (owner.sidebar.background as ColorDrawable).color)
    }

    /** The page's storage is handed out as it is ([dev.glassworks.web.HaPageStorage.items]): the choice goes into a copy. */
    @Test fun foldingTheSidebarLeavesThePagesStorageAsItWas() = withSidebar(960) { owner, _ ->
        val held = JSONObject().put("dockedSidebar", "\"docked\"")
        owner.useTestSession(testSession(store = owner.store, haBase = "https://homeassistant.local", pageStorage = { held }))
        val before = held.toString()
        owner.sidebar.toggle()
        assertEquals(before, held.toString())
    }

    @Test fun detachingMidTransitionClearsTheDockAndPageOffsets() = withSidebar(960) { owner, layout ->
        val dock = owner.sidebar
        dock.toggle()
        layout()
        val collapse = animation(dock)
        collapse.currentPlayTime = 125
        assertTrue(owner.backdrop.translationX > 0)
        assertTrue(dock.clipBounds != null)
        owner.removeView(dock)
        assertFalse(collapse.isRunning)
        assertEquals(null, dock.clipBounds)
        assertEquals(null, dock.panelView?.clipBounds)
        for (view in owner.insetViews) assertEquals(0f, view.translationX)
    }

    @Test fun backReleasesKeyboardAndAccessibilityBeforeTheLastDrawerFrame() = withSidebar(324) { owner, layout ->
        val drawer = owner.sidebar
        drawer.toggle()
        layout()
        animation(drawer).end()
        val rows = drawer.getChildAt(0) as ViewGroup
        val control = all(rows).first { it.isFocusable && it.contentDescription != null }
        assertTrue(control.requestFocus())
        drawer.close()
        layout()
        assertTrue(drawer.isShown)
        assertFalse("still focused: ${rows.findFocus()}", rows.hasFocus())
        assertFalse(control.requestFocus())
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, rows.importantForAccessibility)
        drawer.toggle()
        layout()
        animation(drawer).end()
        assertTrue(all(drawer).first { it.isFocusable && it.contentDescription != null }.requestFocus())
    }

    @Test fun tappingAgainWhileWideningReturnsToTheRail() = withSidebar(960) { owner, layout ->
        val dock = owner.sidebar
        dock.toggle()
        layout()
        animation(dock).end()
        layout()
        dock.toggle()
        layout()
        animation(dock).currentPlayTime = 125
        val before = owner.backdrop.translationX
        assertTrue(before > 0)
        dock.toggle()
        layout()
        assertEquals(before, owner.backdrop.translationX, 0.01f)
        animation(dock).end()
        layout()
        assertEquals(56, dock.inset)
        assertEquals(0f, owner.backdrop.translationX)
        assertEquals(null, dock.clipBounds)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theModalShadowFadesToThePlainBackdropOutsideThePanel() = withSidebar(324) { owner, layout ->
        val drawer = owner.sidebar
        drawer.toggle()
        layout()
        animation(drawer).end()
        val image = Bitmap.createBitmap(drawer.width, drawer.height, Bitmap.Config.ARGB_8888)
        drawer.draw(Canvas(image))
        val edge = Color.alpha(image.getPixel(256, 320))
        val outside = Color.alpha(image.getPixel(323, 320))
        assertEquals(64, outside)
        assertTrue("shadow at the drawer edge: $edge vs $outside", edge > outside)
        assertTrue(Color.alpha(image.getPixel(271, 320)) < edge)
    }

    @Test fun reducedMotionSkipsTheDrawerAndDockTransitions() {
        val scale = dev.glassworks.engine.vitro.cards.AnimatorScale
        val saved = scale.reader
        try {
            scale.reader = { 0f }
            withSidebar(324) { owner, layout ->
                owner.sidebar.toggle()
                layout()
                assertEquals(0f, owner.sidebar.getChildAt(0).x)
                assertEquals(64, owner.sidebar.background.alpha)
                owner.sidebar.close()
                layout()
                assertEquals(View.GONE, owner.sidebar.visibility)
            }
            withSidebar(960) { owner, layout ->
                owner.sidebar.toggle()
                layout()
                assertEquals(56, owner.sidebar.width)
                assertEquals(0f, owner.backdrop.translationX)
            }
        } finally {
            scale.reader = saved
        }
    }

    /** Presses [target] at its centre for [ms], in [menu]'s coordinates, moving by [moveBy] after 100 ms. */
    private fun press(menu: View, target: View, ms: Long, moveBy: Float = 0f) {
        var x = target.width / 2f
        var y = target.height / 2f
        var v: View = target
        while (v !== menu) { x += v.left; y += v.top; v = v.parent as View }
        fun send(action: Int, t: Long, dx: Float = 0f) {
            val event = MotionEvent.obtain(0L, t, action, x + dx, y, 0)
            menu.dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0L)
        if (moveBy != 0f) {
            ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            send(MotionEvent.ACTION_MOVE, 100L, moveBy)
            ShadowLooper.idleMainLooper(ms - 100, java.util.concurrent.TimeUnit.MILLISECONDS)
        } else ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        send(MotionEvent.ACTION_UP, ms, moveBy)
        ShadowLooper.idleMainLooper()
    }

    // The hold's 500 ms runs the window's own frames: a window of the width the test lays out keeps its rows.
    @Test @Config(qualifiers = "w960dp-h640dp-mdpi")
    fun aHoldOnTheDockMenuOpensHasSidebarEditorAndNeverTogglesTheDock() = withSidebar(960) { owner, layout ->
        // #2197, ha-sidebar.ts: `.menu` has a 500 ms hold (action-handler-directive.ts) that calls showEditSidebarDialog,
        // with no admin check (this sidebar has no user at all); its toggle button acts on a tap only.
        val dock = owner.sidebar
        val actions = mutableListOf<HeaderAction>()
        dock.frontendAction = { actions += it }
        fun menu() = all(dock).filterIsInstance<dev.glassworks.engine.vitro.ui.SidebarMenu>().single()
        fun button() = all(menu()).first { it.contentDescription == HeaderAction.SIDEBAR.label }
        fun title() = all(menu()).filterIsInstance<TextView>().single { it.text == "Home Assistant" }
        assertEquals(256, dock.inset)
        val held = button()
        press(menu(), held, 600)
        assertFalse("the hold ends the button's press (and its ripple)", held.isPressed)
        layout()
        assertEquals("a hold on the button", listOf(HeaderAction.EDIT_SIDEBAR), actions)
        assertEquals("the hold doesn't also collapse the dock", 256, dock.inset)
        assertFalse(dock.motion.running)
        // The title holds too; a short press there does nothing.
        press(menu(), title(), 300)
        assertEquals(listOf(HeaderAction.EDIT_SIDEBAR), actions)
        press(menu(), title(), 600)
        assertEquals(listOf(HeaderAction.EDIT_SIDEBAR, HeaderAction.EDIT_SIDEBAR), actions)
        // A move past the touch slop before 500 ms is a drag, not a hold.
        press(menu(), title(), 600, moveBy = 40f)
        assertEquals(2, actions.size)
        layout()
        assertEquals(256, dock.inset)
        // A tap still toggles, and opens nothing in HA; on the rail, a hold on the button still opens the editor.
        press(menu(), button(), 100)
        layout()
        dock.motion.animator?.end() // the window's own frames may have run it already
        layout()
        assertEquals("a tap collapses the dock", 56, dock.inset)
        assertEquals(2, actions.size)
        press(menu(), button(), 600)
        layout()
        assertEquals(3, actions.size)
        assertEquals("the hold doesn't widen the rail", 56, dock.inset)
    }

    @Test @Config(qualifiers = "w324dp-h640dp-mdpi")
    fun aHoldOnTheDrawerTitleClosesTheDrawerAndOpensHasSidebarEditor() = withSidebar(324) { owner, layout ->
        val drawer = owner.sidebar
        val actions = mutableListOf<HeaderAction>()
        drawer.frontendAction = { actions += it }
        drawer.toggle()
        layout()
        animation(drawer).end()
        val menu = all(drawer).filterIsInstance<dev.glassworks.engine.vitro.ui.SidebarMenu>().single()
        val title = all(menu).filterIsInstance<TextView>().single { it.text == "Home Assistant" }
        press(menu, title, 600)
        assertEquals(listOf(HeaderAction.EDIT_SIDEBAR), actions)
        assertFalse("the drawer closes as the editor opens in HA", drawer.open)
    }

    /** [target]'s accessibility actions: id to label. */
    private fun actionsOf(target: View) = target.createAccessibilityNodeInfo().actionList.associate { it.id to it.label?.toString() }

    @Test @Config(qualifiers = "w960dp-h640dp-mdpi")
    fun talkBackAndTheDpadHoldTheDockButtonOnceWithoutTogglingIt() = withSidebar(960) { owner, layout ->
        // Codacy on #2833: the hold was touch only. TalkBack's "double-tap and hold" is the button's long-click
        // action, named as HA's editor; the D-pad's centre held past the long-press timeout is the same hold.
        val dock = owner.sidebar
        val actions = mutableListOf<HeaderAction>()
        dock.frontendAction = { actions += it }
        fun button() = all(dock).first { it.contentDescription == HeaderAction.SIDEBAR.label }
        assertEquals("Edit sidebar", actionsOf(button())[android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK])
        assertTrue(button().performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        ShadowLooper.idleMainLooper()
        layout()
        assertEquals(listOf(HeaderAction.EDIT_SIDEBAR), actions)
        assertEquals("TalkBack's hold doesn't collapse the dock", 256, dock.inset)
        // DPAD_CENTER: down, the long-press repeat, one more repeat, up. One hold, and the release clicks nothing.
        val key = button()
        fun send(action: Int, repeat: Int, flags: Int = 0) =
            key.dispatchKeyEvent(android.view.KeyEvent(0L, repeat * 50L, action, android.view.KeyEvent.KEYCODE_DPAD_CENTER, repeat, 0, -1, 0, flags))
        send(android.view.KeyEvent.ACTION_DOWN, 0)
        send(android.view.KeyEvent.ACTION_DOWN, 1, android.view.KeyEvent.FLAG_LONG_PRESS)
        send(android.view.KeyEvent.ACTION_DOWN, 2)
        send(android.view.KeyEvent.ACTION_UP, 0)
        ShadowLooper.idleMainLooper()
        layout()
        assertEquals(listOf(HeaderAction.EDIT_SIDEBAR, HeaderAction.EDIT_SIDEBAR), actions)
        assertFalse(key.isPressed)
        assertEquals("the D-pad's hold doesn't collapse the dock", 256, dock.inset)
        // A plain press of the centre still toggles.
        send(android.view.KeyEvent.ACTION_DOWN, 0)
        send(android.view.KeyEvent.ACTION_UP, 0)
        ShadowLooper.idleMainLooper()
        layout()
        dock.motion.animator?.end()
        layout()
        assertEquals(56, dock.inset)
        assertEquals(2, actions.size)
    }

    @Test @Config(qualifiers = "w960dp-h640dp-mdpi")
    fun aLongTouchHoldStillOpensTheEditorOnce() = withSidebar(960) { owner, _ ->
        // Exactly one hold per gesture: no long press of View's own beside the 500 ms one.
        val actions = mutableListOf<HeaderAction>()
        owner.sidebar.frontendAction = { actions += it }
        val menu = all(owner.sidebar).filterIsInstance<dev.glassworks.engine.vitro.ui.SidebarMenu>().single()
        val button = all(menu).first { it.contentDescription == HeaderAction.SIDEBAR.label }
        press(menu, button, 1500)
        assertEquals(listOf(HeaderAction.EDIT_SIDEBAR), actions)
        // Robolectric's long-press timeout is the hold's 500 ms, so a long click would lose the race here; on a device
        // it's 400 ms and would fire first. The button never takes one.
        assertFalse(button.isLongClickable)
    }

    @Test @Config(qualifiers = "w324dp-h640dp-mdpi")
    fun talkBackHoldsTheDrawerHeaderByHasTitle() = withSidebar(324) { owner, layout ->
        val drawer = owner.sidebar
        val actions = mutableListOf<HeaderAction>()
        drawer.frontendAction = { actions += it }
        drawer.toggle()
        layout()
        animation(drawer).end()
        // The drawer's header has no button: the header itself is the node, named as HA's title.
        val header = all(drawer).single { it.contentDescription == "Home Assistant" }
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, header.importantForAccessibility)
        assertEquals("Edit sidebar", actionsOf(header)[android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK])
        assertTrue(header.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        assertEquals(listOf(HeaderAction.EDIT_SIDEBAR), actions)
        assertFalse(drawer.open)
    }

    /** The app's own rows (#1878): between Home Assistant's notifications and profile, over what the app draws in their place. */
    private fun checkAppRows(owner: VitroView, layout: () -> Unit, inList: Boolean) {
        val drawer = owner.sidebar
        val places = mutableListOf<SidebarPlace>()
        drawer.appRows = { listOf(SidebarRow("settings", "Glassworks", "M2,2H22V22H2Z") { places += it }, SidebarRow("app", "Another app", "M4,4H20V20H4Z", leaves = true) { places += it }) }
        drawer.toggle()
        layout()
        animation(drawer).end()
        fun row(tag: String) = all(drawer).single { it.tag == tag }
        fun top(v: View) = IntArray(2).also(v::getLocationInWindow)[1]
        val order = listOf("notifications", "app:settings", "app:app", "profile").map { row(it) }
        if (!inList) assertEquals(order, order.sortedBy(::top))
        assertEquals(inList, generateSequence(row("app:settings").parent) { it.parent }.any { it is ScrollView })
        row("app:settings").performClick()
        assertTrue("the drawer stays under the app's settings", drawer.open)
        assertTrue(places.single().view === drawer.panelView)
        row("app:app").performClick()
        assertFalse("another app opens: the drawer closes", drawer.open)
        assertEquals(2, places.size)
        assertFalse("closed already", places.last().close())
    }

    @Test @Config(qualifiers = "w324dp-h640dp-mdpi")
    fun theAppsOwnRowsSitUnderHomeAssistantsNotifications() = withSidebar(324) { owner, layout -> checkAppRows(owner, layout, inList = false) }

    @Test @Config(qualifiers = "w640dp-h324dp-mdpi")
    fun onALowScreenTheAppsRowsScrollWithThePages() = withSidebar(640) { owner, layout -> checkAppRows(owner, layout, inList = true) }

    @Test fun withNoRowsOfTheAppsTheSidebarIsHomeAssistants() = withSidebar(324) { owner, layout ->
        owner.sidebar.toggle()
        layout()
        assertTrue(all(owner.sidebar).none { (it.tag as? String).orEmpty().startsWith("app:") })
    }

    @Test fun drawerClosesOnAHorizontalSwipeButLeavesVerticalScrollingAlone() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            owner.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
            activity.get().setContentView(owner)
            val drawer = owner.sidebar
            fun draw() {
                if (!drawer.open) drawer.toggle()
                owner.measure(MeasureSpec.makeMeasureSpec(324, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
                owner.layout(0, 0, 324, 640)
            }
            fun drag(x: Float, y: Float, ms: Long) {
                fun send(action: Int, t: Long, atX: Float, atY: Float) {
                    val event = MotionEvent.obtain(0L, t, action, atX, atY, 0)
                    drawer.dispatchTouchEvent(event)
                    event.recycle()
                }
                send(MotionEvent.ACTION_DOWN, 0L, 210f, 310f)
                send(MotionEvent.ACTION_MOVE, ms, x, y)
                send(MotionEvent.ACTION_UP, ms + 10, x, y)
            }
            draw()
            drag(150f, 100f, 80)
            assertTrue(drawer.open)
            drag(145f, 310f, 500)
            assertTrue(drawer.open)
            drag(145f, 310f, 80)
            assertFalse("a quick swipe", drawer.open)
            draw()
            drag(60f, 310f, 800)
            assertFalse("more than half the drawer", drawer.open)
        }
    }

    @Test fun kioskWithoutASidebarStopsItsFeedWithoutReadingTheUser() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            var reads = 0
            var subscriptions = 0
            owner.useTestSession(testSession(store = owner.store,
                haUser = { reads++; JSONObject().put("id", "sam") },
                subscribeWs = { request, _, _ ->
                    val sidebar = request.optString("key") == "sidebar"
                    if (sidebar) subscriptions++
                    val stop: () -> Unit = { if (sidebar) subscriptions-- }
                    stop
                }))
            activity.get().setContentView(owner)
            owner.sidebar.prepare(960)
            assertEquals("the default kiosk needs no profile", 0, reads)
            owner.applyKiosk(JSONObject().put("hideSidebar", false))
            owner.sidebar.prepare(324)
            assertEquals("a closed, enabled drawer keeps its feed", 1, subscriptions)
            owner.applyKiosk(JSONObject().put("hideSidebar", true))
            val beforeLayout = reads
            owner.sidebar.prepare(324)
            assertEquals(0, subscriptions)
            assertEquals("turning the sidebar off needs no profile", beforeLayout, reads)
        }
    }

    @Test fun firstFrameOnReopenKeepsTheLiveOrderAndHiddenPanels() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            val events = mutableListOf<(JSONObject) -> Unit>()
            owner.useTestSession(testSession(store = owner.store, haUser = { JSONObject().put("id", "sam") },
                subscribeWs = { msg, callback, _ ->
                    if (msg.optString("key") == "sidebar") events += callback
                    val stop: () -> Unit = {}
                    stop
                }))
            owner.sidebar.panels = { listOf("One", "Two", "Three").map { panels.first().copy(path = it, title = it, admin = false, show = true, defaultVisible = true) } }
            owner.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
            activity.get().setContentView(owner)
            fun rows(): List<String> {
                owner.sidebar.prepare(324)
                return all(owner.sidebar).mapNotNull { it.contentDescription?.toString() }.filter { it in listOf("One", "Two", "Three") }.toList()
            }
            owner.sidebar.toggle()
            val beforeSettings = rows()
            events.single()(JSONObject("""{"value":{"panelOrder":["Three","One"],"hiddenPanels":["Two"]}}"""))
            ShadowLooper.idleMainLooper()
            assertEquals(listOf("Three", "One"), rows())
            owner.sidebar.close()
            owner.sidebar.prepare(324)
            owner.sidebar.toggle()
            assertEquals(listOf("Three", "One"), rows())
            assertEquals(1, events.size)
            assertTrue("do not flash hidden panels before HA supplies this user's preferences", beforeSettings.isEmpty())
        }
    }

    @Test fun dockKeepsKeyboardFocusOnTheSamePanelWhenRowsChange() = checkDockFocus("History")

    @Test fun dockKeepsKeyboardFocusOnTheMenuButtonWhenRowsChange() = checkDockFocus(HeaderAction.SIDEBAR.label)

    private fun checkDockFocus(description: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            owner.sidebar.panels = { panels }
            owner.applyKiosk(JSONObject().put("hideSidebar", false))
            activity.get().setContentView(owner)
            fun control(): View {
                owner.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
                owner.layout(0, 0, 960, 640)
                return all(owner.sidebar).single { it.contentDescription == description }
            }
            owner.isFocusable = true
            val initial = control()
            assertTrue(owner.requestFocus())
            owner.sidebar.refresh()
            val old = control()
            assertTrue(initial !== old)
            assertTrue("an unfocused dock must not take focus from the dashboard", owner.isFocused)
            assertFalse(owner.sidebar.hasFocus())
            assertTrue(old.requestFocus())
            owner.sidebar.refresh()
            val updated = control()
            assertTrue(old !== updated)
            assertTrue(updated.isFocused)
        }
    }

    @Test fun modalBlocksTheDockButTheDrawerCanTakeFocus() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            owner.applyKiosk(JSONObject().put("hideSidebar", false))
            activity.get().setContentView(owner)
            owner.sidebar.prepare(960)
            owner.blockDashboardFocus(true)
            assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, owner.sidebar.descendantFocusability)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, owner.sidebar.importantForAccessibility)
            owner.blockDashboardFocus(false)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, owner.sidebar.importantForAccessibility)
            owner.sidebar.prepare(324)
            owner.sidebar.toggle()
            assertTrue(owner.sidebar.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, owner.sidebar.importantForAccessibility)
        }
    }

    @Test fun reconnectRefreshesTheAdminRepairBadgeAndIgnoresAnOlderReply() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            val replies = mutableListOf<(Boolean, Any?, JSONObject?) -> Unit>()
            owner.useTestSession(testSession(store = owner.store, haUser = { JSONObject("""{"id":"sam","is_admin":true}""") },
                callWs = { msg, done -> if (msg.optString("type") == "repairs/list_issues") replies += done }))
            owner.applyKiosk(JSONObject().put("hideSidebar", false))
            activity.get().setContentView(owner)
            owner.sidebar.prepare(960)
            assertEquals(1, replies.size)
            owner.connectionRestored()
            assertEquals(2, replies.size)
            replies.last()(true, JSONObject("""{"issues":[{"ignored":false},{"ignored":true}]}"""), null)
            replies.first()(true, JSONObject("""{"issues":[]}"""), null)
            ShadowLooper.idleMainLooper()
            owner.sidebar.prepare(960)
            assertTrue(all(owner.sidebar).any { it.contentDescription == "Settings, 1" })
        }
    }

    @Test fun drawerTakesFocusAndHidesThePageFromAccessibility() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            activity.get().setContentView(owner)
            owner.sidebar.panels = { panels }
            owner.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
            owner.showStatus("Connecting")
            owner.sidebar.toggle()
            owner.measure(MeasureSpec.makeMeasureSpec(324, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
            owner.layout(0, 0, 324, 640)
            ShadowLooper.idleMainLooper()
            val focused = requireNotNull(owner.sidebar.findFocus()) { "focus moves into the drawer" }
            assertTrue(focused.contentDescription != null)
            val last = all(owner.sidebar).last { it.isFocusable && it.contentDescription != null }
            assertEquals(focused, last.focusSearch(View.FOCUS_FORWARD))
            val status = all(owner).filterIsInstance<TextView>().first { it.text == "Connecting" }
            for (v in listOf(status, owner.backdrop)) assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, v.importantForAccessibility)
            owner.sidebar.close()
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, status.importantForAccessibility)
        }
    }

    @Test @Config(qualifiers = "ldrtl-mdpi")
    fun rtlDockMirrorsItsButtonAndDrawerClosesToTheRight() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val info = activity.get().applicationInfo
            val saved = info.flags
            info.flags = saved or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            try {
                val owner = VitroView(activity.get(), EntityStore(), 0)
                owner.layoutDirection = View.LAYOUT_DIRECTION_RTL
                owner.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
                activity.get().setContentView(owner)
                val drawer = owner.sidebar
                fun draw(width: Int) {
                    owner.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
                    owner.layout(0, 0, width, 640)
                }
                draw(960)
                assertEquals(960, drawer.right)
                assertEquals(-1f, all(drawer).first { it.contentDescription == "Sidebar toggle" }.scaleX)
                drawer.toggle()
                draw(960)
                val collapse = animation(drawer)
                collapse.currentPlayTime = 125
                assertEquals(-40f, owner.backdrop.translationX, 1f)
                val clip = requireNotNull(drawer.clipBounds)
                assertEquals(160, clip.left)
                assertEquals(256, clip.right)
                collapse.end()
                draw(324)
                drawer.toggle()
                draw(324)
                assertEquals(324, drawer.getChildAt(0).right)
                assertEquals(256f, drawer.getChildAt(0).translationX)
                animation(drawer).end()
                fun send(action: Int, t: Long, x: Float) {
                    val event = MotionEvent.obtain(0L, t, action, x, 300f, 0)
                    drawer.dispatchTouchEvent(event)
                    event.recycle()
                }
                send(MotionEvent.ACTION_DOWN, 0, 100f)
                send(MotionEvent.ACTION_MOVE, 80, 170f)
                send(MotionEvent.ACTION_UP, 90, 170f)
                assertFalse(drawer.open)
            } finally {
                info.flags = saved
            }
        }
    }

    @Test fun stockIconsAndMarketplaceFollowHaPanelData() {
        val paths = listOf("calendar", "energy", "history", "logbook", "map", "media-browser", "todo")
        assertEquals(listOf("calendar", "lightning-bolt", "chart-box", "format-list-bulleted-type", "map", "play-box-multiple", "clipboard-list")
            .map { "mdi:$it" }, paths.map { SidebarPanel.of(it, JSONObject())?.icon })
        assertEquals("mdi:star", SidebarPanel.of("map", JSONObject().put("icon", "mdi:star"))?.icon)
        assertEquals("Marketplace", SidebarPanel.of("marketplace", JSONObject().put("title", "store"))?.label())
    }

    /** The dock Vitro draws at 960 px with Hide sidebar [hide] and HA's page storage [items] (#2890). */
    private fun insetWith(items: JSONObject, hide: Boolean): Int {
        var inset = -1
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            owner.useTestSession(testSession(store = owner.store, haBase = "https://homeassistant.local", pageStorage = { JSONObject(items.toString()) }))
            owner.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", hide))
            owner.sidebar.prepare(960)
            inset = owner.sidebar.inset
        }
        return inset
    }

    private fun kioskHid(before: String) = JSONObject().put("dockedSidebar", "\"always_hidden\"").put("glassworksDockedSidebar", before)

    /** #2890: with Hide sidebar off, the kiosk's own always_hidden reads as what it hid, as content.js puts it back. */
    @Test fun turningHideSidebarOffBringsBackTheDockTheKioskHid() {
        assertEquals("docked before", 256, insetWith(kioskHid("\"docked\""), hide = false))
        assertEquals("the rail before", 56, insetWith(kioskHid("\"auto\""), hide = false))
        assertEquals("nothing stored before: HA's default", 256, insetWith(kioskHid("none"), hide = false))
    }

    /** #2890: a user's own Always hide the sidebar (no kiosk marker) stays a drawer, and the kiosk still hides while on. */
    @Test fun aUsersOwnAlwaysHiddenAndTheKioskItselfStillHide() {
        assertEquals("the user's own choice", 0, insetWith(JSONObject().put("dockedSidebar", "\"always_hidden\""), hide = false))
        assertEquals("Hide sidebar on", 0, insetWith(kioskHid("\"docked\""), hide = true))
        assertEquals("changed since the kiosk hid it: as stored", 56,
            insetWith(JSONObject().put("dockedSidebar", "\"auto\"").put("glassworksDockedSidebar", "\"docked\""), hide = false))
    }

    @Test fun emptyNativeSnapshotLeavesTheBrowserPreferenceAlone() {
        val origin = "https://homeassistant.local"
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            owner.useTestSession(testSession(store = owner.store, haBase = origin, pageStorage = { null }))
            owner.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
            owner.sidebar.prepare(960)
            var browser = "always_hidden"
            owner.sidebar.connect(object : PagePort {
                override val url = "$origin/config"
                override val topLevel = true
                override fun post(message: JSONObject) { browser = message.getString("dock") }
            })
            assertEquals("always_hidden", browser)
        }
    }

    @Test fun aLiveNotificationKeepsThePanelListScrolled() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            lateinit var notify: (JSONObject, Boolean) -> Unit
            owner.useTestSession(testSession(store = owner.store, haUser = { JSONObject().put("id", "sam") },
                subscribeWs = { msg, event, _ ->
                    if (msg.optString("key") == "sidebar") event(JSONObject().put("value", JSONObject.NULL))
                    val stop: () -> Unit = {}
                    stop
                },
                subscribeWsFresh = { _, receive, _ ->
                    notify = receive
                    val stop: () -> Unit = {}
                    stop
                }))
            owner.sidebar.panels = { List(30) { panels.first().copy(path = "page-$it", title = "Page $it") } }
            owner.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
            activity.get().setContentView(owner)
            owner.layoutParams = owner.layoutParams.apply { width = 960; height = 640 }
            fun draw(): ScrollView {
                ShadowLooper.idleMainLooper()
                owner.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
                owner.layout(0, 0, 960, 640)
                return all(owner.sidebar).filterIsInstance<ScrollView>().single()
            }
            draw().scrollTo(0, 420)
            assertEquals(420, draw().scrollY)
            notify(JSONObject("""{"type":"current","notifications":{"first":{}}}"""), true)
            val updated = draw()
            assertTrue(all(owner.sidebar).any { it.contentDescription == "Notifications, 1" })
            assertEquals(420, updated.scrollY)
            notify(JSONObject("""{"type":"current","notifications":{"replacement":{}}}"""), true)
            draw()
            assertTrue(all(owner.sidebar).any { it.contentDescription == "Notifications, 1" })
            notify(JSONObject("""{"type":"current","notifications":{}}"""), true)
            draw()
            assertTrue(all(owner.sidebar).any { it.contentDescription == "Notifications" })
        }
    }

    @Test fun dockFollowsTheTopPageAndIgnoresStaleReportsWhileSwitching() {
        val origin = "https://homeassistant.local"
        val storage = JSONObject().put("dockedSidebar", JSONObject.quote("auto"))
        val sent = mutableListOf<String>()
        fun port(address: String, top: Boolean) = object : PagePort {
            override val url = address
            override val topLevel = top
            override fun post(message: JSONObject) { sent += message.getString("dock") }
        }
        val page = port("$origin/history", true)
        val frame = port(origin, false)
        val other = port("https://192.0.2.12", true)
        fun report(dock: String) = JSONObject().put("json", JSONObject().put("dockedSidebar", JSONObject.quote(dock)).toString())
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val owner = VitroView(activity.get(), EntityStore(), 0)
            owner.useTestSession(testSession(store = owner.store, haBase = origin, pageStorage = { JSONObject(storage.toString()) }))
            owner.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
            with(owner.sidebar) {
                prepare(960)
                assertEquals(56, inset)
                toggle()
                reported(page, report("auto"))
                prepare(960)
                assertEquals(256, inset)
                listOf(frame, other, page).forEach(::connect)
                assertEquals(listOf("docked"), sent)
                reported(page, report("docked"))
                connect(page)
                assertEquals("an acknowledged change is not replayed", listOf("docked"), sent)
                reported(frame, report("auto"))
                reported(other, report("auto"))
                prepare(960)
                assertEquals(256, inset)
                reported(page, report("always_hidden"))
                prepare(960)
                assertEquals(0, inset)
                toggle()
                assertTrue(open)
                owner.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
                prepare(960)
                assertFalse(open)
                assertEquals(View.GONE, visibility)
            }
        }
    }

    @Test fun orderVisibilityAndDefaultExceptionsComeFromHa() {
        val storage = JSONObject().put("defaultPanel", "\"map\"").put("sidebarPanelOrder", """["work","history"]""")
            .put("sidebarHiddenPanels", """["map","logbook"]""")
        fun paths(value: JSONObject?, user: String?, system: String?) =
            SidebarPanel.visible(panels, false, SidebarPreferences.read(value, user, system, storage)).map { it.path }
        assertEquals(listOf("work", "history", "map", "weather", "energy", "home"), paths(null, null, null))
        val explicit = JSONObject("""{"panelOrder":[],"hiddenPanels":["energy","map"]}""")
        assertEquals(listOf("energy", "weather", "logbook", "history", "home"), paths(explicit, null, "energy"))
        assertEquals(listOf("home", "weather", "logbook", "history"), paths(explicit, "lovelace", "energy"))
        val admin = SidebarPanel.of("admin", JSONObject("""{"title":"Private","require_admin":true}"""))!!
        assertTrue(SidebarPanel.visible(listOf(admin), false, SidebarPreferences.read(null, "admin", null, null)).isEmpty())
    }

    /**
     * ha-sidebar.ts fills the selected row with `--sidebar-selected-icon-color` (#009ac7) at `opacity:
     * var(--dark-divider-opacity)` (0.12) over the opaque sidebar, which the browser blends in float: green
     * over #1c1c1c is 28 + 126 × 0.12 = 43.12, so GeckoView reads (25, 43, 49). An alpha-31 fill premultiplies
     * to 8 bits first (154 × 31 / 255 = 18.7 → 19, plus 24.6) and drew (25, 44, 49) on the emulator (#2198).
     * A translucent selected color covers its alpha's share: at 0.5, 0.06 of the way over #fff, (240, 249, 252). Over a
     * translucent sidebar there's nothing opaque to mix over, so the row keeps the alpha fill, 0.12 → 31.
     */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theSelectedRowIsTheSelectedColorBlendedOverTheSidebarAsTheBrowserDoes() {
        val cases = listOf(
            Triple(true, emptyMap<String, String>(), Color.rgb(25, 43, 49)),
            Triple(false, emptyMap<String, String>(), Color.rgb(224, 243, 248)),
            // A theme without modes is a light one.
            Triple(false, mapOf("sidebar-selected-icon-color" to "rgba(0, 154, 199, 0.5)"), Color.rgb(240, 249, 252)),
            // A theme's "NaN" opacity takes the default 0.12 rather than failing to build the sidebar.
            Triple(false, mapOf("dark-divider-opacity" to "NaN"), Color.rgb(224, 243, 248)),
            Triple(false, mapOf("sidebar-background-color" to "rgba(28, 28, 28, 0.5)"), 0x1f009ac7),
        )
        for ((dark, vars, fill) in cases) {
            Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
                val vv = VitroView(activity.get(), EntityStore(), 0).apply {
                    sidebar.panels = { panels }
                    drawnDashboard = { "home" }
                    darkMode = dark
                    if (vars.isNotEmpty()) {
                        setThemes(ThemeCatalog(themes = mapOf("Custom" to ThemeCatalog.ThemeDefinition(vars))))
                        setUserTheme("Custom", dark)
                    }
                    applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
                }
                activity.get().setContentView(vv)
                vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Hall","cards":[]}]}""")), null)
                ShadowLooper.idleMainLooper()
                vv.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
                vv.layout(0, 0, 960, 640)
                val item = all(vv.sidebar).single { it.isSelected && it.contentDescription != null }
                val background = item.background as android.graphics.drawable.GradientDrawable
                assertEquals("dark $dark $vars", fill, requireNotNull(background.color).defaultColor)
                if (Color.alpha(fill) == 0xFF) {
                    val image = Bitmap.createBitmap(vv.sidebar.width, vv.sidebar.height, Bitmap.Config.ARGB_8888)
                    vv.sidebar.draw(Canvas(image))
                    val pos = IntArray(2).also(item::getLocationInWindow)
                    val origin = IntArray(2).also(vv.sidebar::getLocationInWindow)
                    // Right of the label's end margin and clear of the corner radius: the fill alone.
                    assertEquals("dark $dark $vars", fill, image.getPixel(pos[0] - origin[0] + item.width - 4, pos[1] - origin[1] + item.height / 2))
                }
            }
        }
    }

    @Test fun rowsMatchThePinnedSidebarAtEveryWidthAndDockPreference() {
        val cases = ref.getJSONArray("expected")
        for (i in 0 until cases.length()) {
            val spec = cases.getJSONObject(i)
            val storage = JSONObject().put("dockedSidebar", JSONObject.quote(spec.getString("dock")))
            val user = JSONObject().put("name", "Sam").put("id", "sam").put("is_admin", spec.getBoolean("admin"))
            val viewport = spec.getInt("width")
            val events = mutableMapOf<String, (JSONObject) -> Unit>()
            val visits = mutableListOf<String>()
            Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
                val vv = VitroView(activity.get(), EntityStore(), 0).apply {
                    useTestSession(testSession(store = store, haUser = { user }, pageStorage = { storage }, navigate = { visits += it },
                        haConfig = { JSONObject().put("version", "2026.12.0") },
                        subscribeWs = { msg, callback, _ ->
                            events[msg.optString("key", msg.getString("type"))] = callback
                            val stop: () -> Unit = {}
                            stop
                        }))
                    sidebar.panels = { panels }
                    drawnDashboard = { "home" }
                    darkMode = spec.getBoolean("dark")
                    applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
                }
                activity.get().setContentView(vv)
                vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Hall","cards":[]}]}""")), null)
                vv.layoutParams = vv.layoutParams.apply { width = viewport; height = 640 }
                fun draw() {
                    ShadowLooper.idleMainLooper()
                    vv.measure(MeasureSpec.makeMeasureSpec(viewport, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
                    vv.layout(0, 0, viewport, 640)
                }
                draw()
                if (spec.getBoolean("drawer")) {
                    assertFalse(vv.sidebar.isShown)
                    vv.sidebar.toggle()
                    draw()
                }
                events.getValue("sidebar")(JSONObject().put("value", JSONObject().put("panelOrder", ref.get("order")).put("hiddenPanels", ref.get("hidden"))))
                events.getValue("persistent_notification/subscribe")(JSONObject("""{"type":"current","notifications":{"a":{},"b":{}}}"""))
                draw()
                if (viewport == 150) {
                    val title = all(vv.sidebar).filterIsInstance<TextView>().first { it.text.toString() == "Home Assistant" }
                    assertEquals("ha-sidebar clips its nowrap title at the edge", null, title.ellipsize)
                }
                val box = spec.getJSONArray("box")
                assertEquals("case $i", box.getInt(2), vv.sidebar.getChildAt(0).width)
                val rows = spec.getJSONArray("rows")
                // The rows: not the menu's toggle, nor the drawer's header (an accessibility node for its hold, #2197).
                val items = all(vv.sidebar).filter { it.contentDescription != null && it.contentDescription != "Sidebar toggle" &&
                    it !is dev.glassworks.engine.vitro.ui.SidebarMenu }.toList()
                assertEquals("case $i", rows.length(), items.size)
                for ((n, item) in items.withIndex()) {
                    val row = rows.getJSONArray(n)
                    val path = row.getString(0)
                    assertEquals(row.getString(1) + if (path == "notifications") ", 2" else "", item.contentDescription)
                    assertEquals(path == "home", item.isSelected)
                    // ha-row-item: padding-inline + icon/avatar + the 16px start-slot gap.
                    val texts = all(item).filterIsInstance<TextView>()
                    if (spec.getBoolean("expanded") || spec.getBoolean("drawer")) {
                        val label = texts.first { it.text.toString() == row.getString(1) }
                        assertEquals("label start $path", if (path == "profile") 60 else 56, item.left + label.left)
                    } else if (path == "notifications") {
                        // ha-sidebar's 0.65em badge uses --ha-line-height-expanded (2).
                        assertEquals(18, texts.single().height)
                    }
                    val pos = IntArray(2)
                    item.getLocationInWindow(pos)
                    val origin = IntArray(2)
                    vv.getLocationInWindow(origin)
                    assertEquals("case $i $path", (2..5).map { row.getInt(it) },
                        listOf(pos[0] - origin[0], pos[1] - origin[1], item.width, item.height))
                }
                items.first().performClick()
                assertEquals(listOf("/work"), visits)
                assertFalse(vv.sidebar.open)
            }
        }
    }
}
