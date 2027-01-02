/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Rect
import android.view.DisplayCutout
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.panels.showRecorderPanel
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.math.roundToInt
import org.junit.Rule

/**
 * Right-to-left (Hebrew) sidebar placement, slide animation, edge-swipe open/close, and right-edge
 * display cutout safe-area behavior via [dev.glassworks.engine.vitro.ui.pageRtl] without `supportsRtl` (#5560).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SidebarRtlTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val ref = JSONObject(File("src/test/resources/dev/glassworks/engine/vitro/dashboard-sidebar.json").readText())
    private val panels = requireNotNull(HaPanels.parse(JSONObject().put("success", true).put("result", ref.get("panels")))).sidebar

    private fun hebrewWords(): Map<String, String> = mapOf(
        "panel.home" to "סקירה כללית",
        "panel.states" to "סקירה כללית",
        "panel.energy" to "אנרגיה",
        "panel.map" to "מפה",
        "panel.logbook" to "פעילות",
        "panel.history" to "היסטוריה",
        "panel.calendar" to "לוח שנה",
        "panel.shopping_list" to "רשימות מטלות",
        "panel.media_browser" to "מדיה",
        "panel.config" to "הגדרות",
        "panel.developer_tools" to "כלי פיתוח",
        "ui.notification_drawer.title" to "התראות",
        "ui.sidebar.sidebar_toggle" to "החלף מצב סרגל צד",
        "state.default.on" to "מופעל",
        "state.default.off" to "כבוי",
    )

    private fun setHebrew() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        HaText.install("he", hebrewWords())
    }

    private fun setEnglish() {
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        HaText.reset()
    }

    @Before
    fun setUp() {
        setHebrew()
    }

    @After
    fun tearDown() {
        setEnglish()
    }

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun withOwner(
        widthDp: Int,
        heightDp: Int = 640,
        insets: WindowInsets? = null,
        dark: Boolean = true,
        withDashboard: Boolean = false,
        check: (VitroView, () -> Unit) -> Unit,
    ) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val store = EntityStore()
            if (withDashboard) {
                store.putLocal(EntityState("light.hall_lamp", "on", mapOf("friendly_name" to "מנורת מסדרון", "brightness" to 180)))
                store.markSnapshot(emptySet())
            }
            val owner = VitroView(activity.get(), store, 0xFF111111.toInt())
            owner.darkMode = dark
            owner.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", false))
            owner.sidebar.panels = { panels }
            if (withDashboard) {
                owner.useTestSession(testSession(
                    store = store,
                    haUser = { JSONObject().put("id", "sam").put("name", "Sam").put("is_admin", true) },
                    subscribeWs = { msg, cb, _ ->
                        if (msg.optString("key") == "sidebar") cb(JSONObject().put("value", JSONObject()))
                        ({})
                    },
                ))
                val cfg = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
                    JSONObject()
                        .put("title", "סלון")
                        .put("type", "sections")
                        .put("max_columns", 2)
                        .put("sections", JSONArray().put(
                            JSONObject().put("type", "grid").put("cards", JSONArray().put(
                                JSONObject().put("type", "tile").put("entity", "light.hall_lamp"),
                            )),
                        )),
                )))
                owner.setDashboard(cfg, null)
            }
            activity.get().setContentView(owner)
            if (insets != null) owner.dispatchApplyWindowInsets(insets)
            val wPx = (widthDp * owner.dp).roundToInt()
            val hPx = (heightDp * owner.dp).roundToInt()
            fun layout() {
                owner.measure(MeasureSpec.makeMeasureSpec(wPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(hPx, MeasureSpec.EXACTLY))
                owner.layout(0, 0, wPx, hPx)
            }
            layout()
            if (withDashboard) {
                ShadowLooper.idleMainLooper()
                layout()
            }
            check(owner, ::layout)
        }
    }

    private fun capture(v: View, name: String) {
        val dir = System.getProperty("vitro.mockupDir") ?: return
        val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        v.draw(canvas)
        val file = File(dir, "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun swipe(target: View, fromX: Float, fromY: Float, toX: Float, toY: Float, ms: Long) {
        fun send(action: Int, t: Long, x: Float, y: Float) {
            val ev = MotionEvent.obtain(0L, t, action, x, y, 0)
            target.dispatchTouchEvent(ev)
            ev.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0L, fromX, fromY)
        send(MotionEvent.ACTION_MOVE, ms, toX, toY)
        send(MotionEvent.ACTION_UP, ms + 10, toX, toY)
    }

    @Test
    fun hebrewDockedSidebarSitsOnRightAnimatesLeftwardAndMirrorsRows() = withOwner(960, withDashboard = true) { owner, layout ->
        // Android layoutDirection stays LTR (no supportsRtl); pageRtl alone drives RTL placement.
        assertEquals(View.LAYOUT_DIRECTION_LTR, owner.layoutDirection)
        val dock = owner.sidebar
        val shell = owner.contentHost.parent as View
        val panel = requireNotNull(dock.panelView)
        assertEquals(256, dock.inset)
        assertEquals("dock sits on the right edge", 960 - 256, dock.left)
        assertEquals(960, dock.right)
        assertEquals("1 px divider is on the left edge of the right-side dock", 1, panel.left)
        assertEquals(256, panel.right)
        assertEquals("content shell sits to the left of the dock", 0, shell.left)
        assertEquals(960 - 256, shell.right)

        val title = all(dock).filterIsInstance<TextView>().single { it.text == "Home Assistant" }
        assertEquals("title text is right-aligned in RTL", Gravity.RIGHT, title.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        assertTrue("default Home panel translates to Hebrew", all(dock).filterIsInstance<TextView>().any { it.text.toString() == "סקירה כללית" })
        val historyLabel = all(dock).filterIsInstance<TextView>().first { it.text.toString() == "היסטוריה" }
        assertEquals("nav row label is right-aligned in RTL", Gravity.RIGHT, historyLabel.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)

        // Dashboard header title "סלון" sits flush at the right of the header (24 + 12 px left of the dock).
        val headerTitle = all(owner.header).filterIsInstance<TextView>().single { it.text.toString() == "סלון" }
        assertEquals("header title flush right of content", 960 - 256 - 36, headerTitle.right)
        assertEquals("header title glyphs drawn at right edge, not centered", headerTitle.width.toFloat(), headerTitle.layout.getLineRight(0), 2f)

        capture(owner, "5560-vitro-he-docked")

        // Collapse to rail: page shifts left from open edge, clip stays anchored to the right edge.
        dock.toggle()
        layout()
        val collapse = requireNotNull(dock.motion.animator)
        assertEquals("collapse starts at the open edge without jumping", 960 - 256f, shell.x + shell.width, 0.5f)
        collapse.currentPlayTime = 125
        // CSS ease(0.5) = 0.8024 -> offset ~ 40 px, edge ~ 96 px from right edge.
        assertEquals("content right edge tracks animated dock", 960 - 96f, shell.x + shell.width, 1.5f)
        val clip = requireNotNull(dock.clipBounds)
        assertEquals("dock clip stays anchored to right edge", 256, clip.right)
        assertEquals("dock clip reveals right-side width", 256 - 96f, clip.left.toFloat(), 1.5f)
        collapse.end()
        layout()
        assertEquals(56, dock.inset)
        assertEquals(960 - 56, dock.left)
        assertEquals(960, dock.right)
        assertEquals(0, shell.left)
        assertEquals(960 - 56, shell.right)
        assertFalse(dock.docked)
    }

    @Test
    fun hebrewModalDrawerSlidesFromRightAndClosesWithRightwardSwipe() = withOwner(324, withDashboard = true) { owner, layout ->
        assertEquals(View.LAYOUT_DIRECTION_LTR, owner.layoutDirection)
        val drawer = owner.sidebar
        drawer.toggle()
        layout()
        val panel = requireNotNull(drawer.panelView)
        assertEquals("drawer panel sits flush on right edge", 324 - 256, panel.left)
        assertEquals(324, panel.right)
        assertEquals("drawer starts off-screen to the right", 256f, panel.translationX, 0.5f)

        val enter = requireNotNull(drawer.motion.animator)
        enter.currentPlayTime = 125
        assertEquals("mid-animation slides in from the right", 51f, panel.translationX, 1.5f)
        enter.end()
        layout()
        assertEquals(0f, panel.translationX, 0.1f)
        assertEquals(324 - 256, panel.x.roundToInt())

        capture(owner, "5560-vitro-he-drawer")

        // Swiping left (LTR close direction) must NOT close a right-side RTL drawer.
        swipe(drawer, 250f, 300f, 100f, 300f, 80L)
        assertTrue("leftward swipe does not close right-side RTL drawer", drawer.open)
        // Vertical scroll must NOT close it.
        swipe(drawer, 200f, 300f, 250f, 100f, 80L)
        assertTrue("vertical scroll does not close drawer", drawer.open)
        // Quick rightward swipe closes it.
        swipe(drawer, 120f, 300f, 190f, 300f, 80L)
        assertFalse("quick rightward swipe closes RTL drawer", drawer.open)
        layout()
        drawer.motion.animator?.end()
        layout()

        // Slow drag over half the drawer width rightward also closes it.
        drawer.toggle()
        layout()
        requireNotNull(drawer.motion.animator).end()
        layout()
        swipe(drawer, 100f, 300f, 250f, 300f, 800L)
        assertFalse("slow >50% rightward drag closes RTL drawer", drawer.open)
    }

    @Test
    fun edgeSwipeDoesNotOpenDrawerInEitherDirection() {
        // ha-drawer.ts only recognizes a swipe to close an already-open modal drawer; no swipe opens it.
        withOwner(324) { owner, _ ->
            swipe(owner, 314f, 300f, 120f, 300f, 80L)
            assertFalse("right-edge swipe does not open drawer in Hebrew", owner.sidebar.open)
            swipe(owner, 10f, 300f, 180f, 300f, 80L)
            assertFalse("left-edge swipe does not open drawer in Hebrew", owner.sidebar.open)
        }
        setEnglish()
        withOwner(324) { owner, _ ->
            swipe(owner, 10f, 300f, 180f, 300f, 80L)
            assertFalse("left-edge swipe does not open drawer in English", owner.sidebar.open)
            swipe(owner, 314f, 300f, 120f, 300f, 80L)
            assertFalse("right-edge swipe does not open drawer in English", owner.sidebar.open)
        }
    }

    @Test
    fun hebrewRightCameraCutoutRespectedByDockRailDrawerHeaderAndNativePanel() {
        val insets = WindowInsets.Builder()
            .setInsets(WindowInsets.Type.systemBars(), Insets.of(12, 32, 0, 20))
            .setDisplayCutout(DisplayCutout(Insets.of(0, 0, 30, 0), null, null, Rect(930, 200, 960, 280), null))
            .build()
        withOwner(960, insets = insets, withDashboard = true) { owner, layout ->
            val dock = owner.sidebar
            val col = requireNotNull(dock.panelView) as LinearLayout
            val menu = col.getChildAt(0) as ViewGroup
            val scroll = col.getChildAt(1) as ScrollView
            val fixed = col.getChildAt(2) as ViewGroup

            assertEquals("dock reserves 256 + right cutout 30", 286, dock.inset)
            assertEquals(960 - 286, dock.left)
            assertEquals(960, dock.right)
            assertEquals("menu top padding keeps status bar", 32, menu.paddingTop)
            assertEquals("menu right padding clears right cutout", 30, menu.paddingRight)
            assertEquals("menu left padding stays 0", 0, menu.paddingLeft)
            assertEquals("scroll right margin clears right cutout", 30, (scroll.layoutParams as LinearLayout.LayoutParams).rightMargin)
            assertEquals("fixed right margin clears right cutout", 30, (fixed.layoutParams as LinearLayout.LayoutParams).rightMargin)
            assertEquals("bottom safe padding preserved", 20, col.paddingBottom)
            assertEquals("contentHost keeps left safe area and drops right (reserved by dock)", 12, owner.contentHost.paddingLeft)
            assertEquals(0, owner.contentHost.paddingRight)
            assertEquals("header keeps left safe area", 12 + 12, owner.header.paddingLeft)
            assertEquals("header drops right safe area when docked on right", 12, owner.header.paddingRight)

            // Native panel beside the right-side Hebrew dock shifts left and drops right safe padding.
            assertTrue(owner.showRecorderPanel(
                url = "/history", nowMs = 1_762_963_680_000L, onFrontend = {}, onNavigate = {}, onBack = {}, wide = true,
                worker = java.util.concurrent.Executor { it.run() },
            ))
            layout()
            val panel = owner.nativePanel as HistoryPanelView
            val lp = panel.layoutParams as android.widget.FrameLayout.LayoutParams
            assertEquals("native panel rightMargin equals dock inset", 286, lp.rightMargin)
            assertEquals("native panel leftMargin is 0", 0, lp.leftMargin)

            // Collapse to rail: right cutout stays reserved and rail is not docked.
            dock.toggle()
            layout()
            requireNotNull(dock.motion.animator).end()
            layout()
            assertEquals(56 + 30, dock.inset)
            assertEquals(960 - 86, dock.left)
            assertFalse("rail past right cutout is still the rail", dock.docked)
        }

        // Modal drawer gives up right cutout width inside 256 px drawer, and contentHost keeps both sides.
        withOwner(324, insets = insets) { owner, layout ->
            val drawer = owner.sidebar
            drawer.toggle()
            layout()
            requireNotNull(drawer.motion.animator).end()
            layout()
            val col = requireNotNull(drawer.panelView) as LinearLayout
            val rows = (col.getChildAt(1) as ScrollView).getChildAt(0) as ViewGroup
            assertEquals(0, drawer.inset)
            assertEquals(256, col.width)
            assertEquals("drawer rows subtract right cutout", 240 - 30, rows.getChildAt(0).width)
            assertEquals(12, owner.contentHost.paddingLeft)
            assertEquals(30, owner.contentHost.paddingRight)
        }
    }

    @Test
    fun switchingEnglishAndHebrewMovesDockedSidebarBetweenLeftAndRight() {
        setEnglish()
        withOwner(960, withDashboard = true) { owner, layout ->
            val shell = owner.contentHost.parent as View
            assertEquals("starts on left in English", 0, owner.sidebar.left)
            assertEquals(256, shell.left)

            setHebrew()
            owner.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
            layout()
            assertEquals("moves to right in Hebrew", 960 - 256, owner.sidebar.left)
            assertEquals(960, owner.sidebar.right)
            assertEquals("content shifts left in Hebrew", 0, shell.left)
            assertEquals(960 - 256, shell.right)

            setEnglish()
            owner.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
            layout()
            assertEquals("returns to left in English", 0, owner.sidebar.left)
            assertEquals(256, shell.left)
        }
    }

    private fun checkHebrewSidebarAtCurrentDensity(expectedDp: Float) {
        val cutoutDp = 24
        withOwner(960, withDashboard = true) { owner, _ ->
            assertEquals(expectedDp, owner.dp, 0.02f)
            val cutoutPx = (cutoutDp * owner.dp).roundToInt()
            val wPx = (960 * owner.dp).roundToInt()
            val insets = WindowInsets.Builder()
                .setDisplayCutout(DisplayCutout(Insets.of(0, 0, cutoutPx, 0), null, null, Rect(wPx - cutoutPx, 100, wPx, 200), null))
                .build()
            owner.dispatchApplyWindowInsets(insets)
            owner.measure(MeasureSpec.makeMeasureSpec(wPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((640 * owner.dp).roundToInt(), MeasureSpec.EXACTLY))
            owner.layout(0, 0, wPx, (640 * owner.dp).roundToInt())

            val expectedInset = owner.px(256f) + cutoutPx
            val dock = owner.sidebar
            val shell = owner.contentHost.parent as View
            val panel = requireNotNull(dock.panelView)
            val dividerPx = owner.px(1f).coerceAtLeast(1)
            assertEquals("inset at dp=$expectedDp", expectedInset, dock.inset)
            assertEquals("dock flush right at dp=$expectedDp", wPx, dock.right)
            assertEquals("dock left at dp=$expectedDp", wPx - expectedInset, dock.left)
            assertEquals("1dp divider on left of dock at dp=$expectedDp", dividerPx, panel.left)
            assertEquals("shell left at dp=$expectedDp", 0, shell.left)
            assertEquals("shell right meets dock at dp=$expectedDp", wPx - expectedInset, shell.right)
            // Header title "סלון" stays flush right beside the docked sidebar at every density.
            val headerTitle = all(owner.header).filterIsInstance<TextView>().single { it.text.toString() == "סלון" }
            val expectedTitleRight = (wPx - expectedInset) - (12 * owner.dp).roundToInt() - (24 * owner.dp).roundToInt()
            assertEquals("header title right at dp=$expectedDp", expectedTitleRight, headerTitle.right)
            assertEquals("header title glyphs flush right at dp=$expectedDp", headerTitle.width.toFloat(), headerTitle.layout.getLineRight(0), 2f)
        }
        withOwner(324) { owner, layout ->
            val wPx = (324 * owner.dp).roundToInt()
            owner.sidebar.toggle()
            layout()
            requireNotNull(owner.sidebar.motion.animator).end()
            layout()
            val panel = requireNotNull(owner.sidebar.panelView)
            assertEquals("drawer flush right at dp=$expectedDp", wPx, panel.right)
            assertEquals("drawer width 256dp at dp=$expectedDp", owner.px(256f), panel.width)
        }
    }

    @Test @Config(qualifiers = "mdpi") fun layoutAtDensity100() = checkHebrewSidebarAtCurrentDensity(1f)
    @Test @Config(qualifiers = "tvdpi") fun layoutAtDensity133() = checkHebrewSidebarAtCurrentDensity(1.33125f)
    @Test @Config(qualifiers = "hdpi") fun layoutAtDensity150() = checkHebrewSidebarAtCurrentDensity(1.5f)
    @Test @Config(qualifiers = "xhdpi") fun layoutAtDensity200() = checkHebrewSidebarAtCurrentDensity(2f)
    @Test @Config(qualifiers = "420dpi") fun layoutAtDensity2625() = checkHebrewSidebarAtCurrentDensity(2.625f)
}
