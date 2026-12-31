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
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.SafeAreaHost
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.SidebarTabsView
import dev.glassworks.engine.vitro.ui.ViewFooterLayout
import dev.glassworks.engine.vitro.ui.ViewHeaderLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs

/**
 * HA's sections view footer (`hui-view-footer.ts`, frontend 20261125.5, #3341): sticky at `bottom: var(--row-gap)`
 * (default 24 px), centered up to `max_width` (default 600 px), `8px` top / `max(8px, safeBottom)` bottom padding,
 * `max-height: 25dvh`, `--ha-card-box-shadow: var(--ha-view-footer-box-shadow, var(--ha-box-shadow-l))`, and standard
 * card routing for unsupported or custom footer cards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class ViewFooterTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun tile(entity: String) = JSONObject().put("type", "tile").put("entity", entity)
    private fun section(cards: List<JSONObject>) = JSONObject().put("type", "grid").put("cards", JSONArray().apply { cards.forEach(::put) })
    private fun section(vararg cards: JSONObject) = section(cards.asList())
    private fun bars(left: Int, top: Int, right: Int, bottom: Int) =
        WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(left, top, right, bottom)).build()

    private fun render(
        view: JSONObject,
        w: Int,
        h: Int,
        insets: WindowInsets? = null,
        setup: (VitroView) -> Unit = {},
    ): VitroView {
        for (i in 0 until 24) {
            store.putLocal(EntityState("light.l$i", "on", mapOf("friendly_name" to "Light $i")))
        }
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        setup(vv)
        activity.setContentView(vv)
        if (insets != null) vv.dispatchApplyWindowInsets(insets)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view.put("type", "sections")))), null)
        draw(vv, w, h)
        return vv
    }

    private fun draw(v: View, w: Int, h: Int) {
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
        ShadowLooper.idleMainLooper()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private inline fun <reified T : View> VitroView.find(): T = all(this).filterIsInstance<T>().first()
    private fun near(expected: Int, actual: Int, what: String) = assertTrue("$what: $actual, not $expected", abs(expected - actual) <= 1)

    @Test
    fun aHeaderAndFooterNeedNeitherCardsNorSections() {
        val dash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{
            "header":{"card":{"type":"heading","heading":"Welcome"}},
            "badges":["light.entry"],"footer":{"card":{"type":"tile","entity":"light.hall"}}
        },{"cards":null},{"cards":[]},{"cards":[],"sections":[]},{"panel":true},{"type":"masonry"}]}"""))
        assertEquals(listOf("sections", "sections", "masonry", "sections", "panel", "masonry"), dash.views.map { it.type })
        val entry = dash.views.first()
        assertEquals(listOf(CardRouter.Place.HEADER, CardRouter.Place.FOOTER), CardRouter.viewRoots(entry).map { it.place })
        assertEquals(setOf("light.entry", "light.hall"), CardRouter.referencedEntities(entry))
        for (id in CardRouter.referencedEntities(entry)) store.putLocal(EntityState(id, "on", emptyMap()))
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                val vv = VitroView(activity, store, 0xff000000.toInt())
                vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
                activity.setContentView(vv)
                vv.setDashboard(dash, null)
                draw(vv, (480 * dp).toInt(), (640 * dp).toInt())
                val header = vv.find<ViewHeaderLayout>()
                assertEquals(2, header.childCount)
                assertTrue(header.getChildAt(0).height > 0)
                assertTrue(vv.find<ViewFooterLayout>().card.height > 0)
            }
        } finally {
            metrics.density = original
        }
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-port-mdpi")
    fun phoneWidthFitsFooterInsideWrapperAndPinsOnScroll() {
        val many = List(20) { i -> tile("light.l$i") }
        val view = JSONObject()
            .put("sections", JSONArray().put(section(many)))
            .put("footer", JSONObject().put("card", tile("light.l0")))
        val vv = render(view, w = 390, h = 844) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val footer = vv.find<ViewFooterLayout>()
        val scroll = requireNotNull(vv.currentScroll())
        // Phone <= 600 px uses narrow colGap 8 px each side -> wrapper innerWidth 374 px (< default max_width 600).
        assertEquals(374, footer.width)
        assertEquals(374, footer.card.width)
        // Pinned 24 px (`--row-gap`) above viewport bottom at scrollY = 0.
        val footerBottomAtTop = footer.top + footer.translationY + footer.height
        near(844 - 24, footerBottomAtTop.toInt(), "sticky bottom at scroll 0")

        // Scroll down 300 px: sticky footer tracks the viewport, staying 24 px above the visible bottom.
        scroll.scrollTo(0, 300)
        val footerBottomScrolled = footer.top + footer.translationY + footer.height - scroll.scrollY
        near(844 - 24, footerBottomScrolled.toInt(), "sticky bottom after scroll")
        val footerBg = footer.card.background as? dev.glassworks.engine.vitro.ui.HaCardDrawable
        assertTrue("footer card casts --ha-box-shadow-l", footer.card.elevation > 0f || footerBg?.drawsShadow == true)
        assertNotNull("footer card parses --ha-box-shadow-l layers", footerBg?.boxShadows)
    }

    @Test
    fun s1KioskAndCustomMaxWidthCenterFooterAndCapHeightAt25Dvh() {
        val tallMarkdown = JSONObject()
            .put("type", "markdown")
            .put("content", (1..30).joinToString("\n\n") { "Line $it of a very tall footer card" })
        val view = JSONObject()
            .put("sections", JSONArray().put(section(tile("light.l0"))))
            .put("footer", JSONObject().put("card", tallMarkdown).put("max_width", 320))
        val vv = render(view, w = 960, h = 480) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val footer = vv.find<ViewFooterLayout>()
        assertEquals("max_width: 320", 320, footer.card.width)
        near((footer.width - 320) / 2, footer.card.left, "footer card centered in wrapper")
        // 25dvh of 480 px = 120 px.
        assertTrue("card height capped at 25dvh (120px), got ${footer.card.height}", footer.card.height <= 120)
        // Short view: still pinned 24 px above viewport bottom (`position: sticky; bottom: 24px`).
        near(480 - 24, (footer.top + footer.translationY + footer.height).toInt(), "short view sticky bottom")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tabletWithSidebarDockCentersDefault600PxFooterInRemainingSpace() {
        val view = JSONObject()
            .put("max_columns", 3)
            .put("sections", JSONArray().put(section(tile("light.l0"))).put(section(tile("light.l1"))))
            .put("footer", JSONObject().put("card", tile("light.l2")))
        val vv = render(view, w = 1280, h = 800) {
            it.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
        }
        val footer = vv.find<ViewFooterLayout>()
        assertEquals("docked sidebar reserves 256 px", 256, vv.sidebar.inset)
        assertEquals("default max_width is 600 px", 600, footer.card.width)
        val vvXy = IntArray(2)
        vv.getLocationInWindow(vvXy)
        val xy = IntArray(2)
        footer.card.getLocationInWindow(xy)
        // Centered within the 1024 px content area right of the 256 px dock.
        near(256 + (1024 - 600) / 2, xy[0] - vvXy[0], "footer card centered beside dock")
        // Header is 56 px tall -> scroll viewport is 744 px -> footer bottom sits at 800 - 24 = 776 px inside VitroView.
        near(800 - 24, (xy[1] - vvXy[1]) + footer.card.height + 8, "footer pinned 24px above bottom below header")
    }

    @Test
    fun bottomSafeAreaPadsFooterAndKeepsSingleBottomInsetTarget() {
        val many = List(16) { i -> tile("light.l$i") }
        val view = JSONObject()
            .put("sections", JSONArray().put(section(many)))
            .put("footer", JSONObject().put("card", tile("light.l0")))
        val vv = render(view, w = 960, h = 480, insets = bars(0, 0, 0, 48)) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val built = (0 until vv.contentHost.childCount).map { vv.contentHost.getChildAt(it) }.single { it.visibility == View.VISIBLE }
        assertEquals("still exactly one BottomInsetTarget", 1, SafeAreaHost.targets(built).size)
        val footer = vv.find<ViewFooterLayout>()
        assertEquals("bottom inset reaches ViewFooterLayout", 48, footer.bottomInsetPx)
        // Footer height = 8 (top pad) + card height + max(8, 48) (bottom pad).
        assertEquals(8 + footer.card.height + 48, footer.height)
    }

    @Test
    fun visibilityConditionHidesAndShowsFooterDynamically() {
        val footerCard = tile("light.l0").put(
            "visibility",
            JSONArray().put(JSONObject().put("condition", "state").put("entity", "light.l1").put("state", "off")),
        )
        val view = JSONObject()
            .put("sections", JSONArray().put(section(tile("light.l0"))))
            .put("footer", JSONObject().put("card", footerCard))
        val vv = render(view, w = 960, h = 480)
        val footer = vv.find<ViewFooterLayout>()
        assertFalse("hidden while light.l1 is on", footer.shown())
        assertEquals(0, footer.height)

        store.putLocal(EntityState("light.l1", "off", mapOf("friendly_name" to "Light 1")))
        draw(vv, 960, 480)
        assertTrue("shown once light.l1 turns off", footer.shown())
        assertTrue("footer takes height once visible", footer.height > 0)
    }

    @Test
    fun routingEntitiesAndThemesIncludeFooterCard() {
        val nativeView = LovelaceParser.parseView(
            0,
            JSONObject("""{"type":"sections","sections":[],"footer":{"card":{"type":"tile","entity":"light.footer_only","theme":"FooterTheme"},"max_width":480}}"""),
        )
        assertTrue("footer-only sections view still uses sections layout", nativeView.isSectionsLayout)
        assertNull("native footer card stays native", WebFallback.viewReason(nativeView))
        assertTrue("footer entity is subscribed", "light.footer_only" in CardRouter.referencedEntities(nativeView))
        assertEquals(listOf(CardRouter.Place.FOOTER), CardRouter.viewRoots(nativeView).map { it.place })

        // Built-in card Vitro doesn't draw in footer -> HA frontend, positioned as `footer › card`.
        val unsupportedBuiltIn = LovelaceParser.parseView(
            0,
            JSONObject("""{"type":"sections","sections":[],"footer":{"card":{"type":"map","entities":["zone.home"]}}}"""),
        )
        val decision = WebFallback.viewDecision(unsupportedBuiltIn)
        assertNotNull(decision)
        assertEquals("footer › card", decision!!.position)

        // Unknown custom card in footer -> web island (not HA frontend, same as any other card).
        val customFooter = LovelaceParser.parseView(
            0,
            JSONObject("""{"type":"sections","sections":[],"footer":{"card":{"type":"custom:my-footer-bar","entity":"light.a"}}}"""),
        )
        assertNull("custom footer card routes to island, not HA frontend", WebFallback.viewReason(customFooter))
        val report = CompatChecker.check(customFooter)
        assertEquals(1, report.islands.size)
        assertEquals(CardRoute.ISLAND, report.islands.single().verdict.route)
        assertTrue(report.islands.single().path.contains("footer › card"))

        // auto-entities in footer sets followsAllEntities.
        val autoFooter = LovelaceParser.parseView(
            0,
            JSONObject("""{"type":"sections","sections":[],"footer":{"card":{"type":"custom:auto-entities","filter":{"include":[{"domain":"light"}]}}}}"""),
        )
        assertTrue(CardRouter.followsAllEntities(autoFooter))
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun mediaControlAndAlertFootersUseNaturalHeightInsteadOf25Dvh() {
        store.putLocal(EntityState("media_player.speaker", "idle", mapOf("friendly_name" to "Speaker", "supported_features" to 0)))
        val mediaView = JSONObject()
            .put("sections", JSONArray().put(section(tile("light.l0"))))
            .put("footer", JSONObject().put("card", JSONObject().put("type", "media-control").put("entity", "media_player.speaker")))
        val mediaVv = render(mediaView, w = 1280, h = 800) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val mediaFooter = mediaVv.find<ViewFooterLayout>()
        // 25dvh of 800 px is 200 px; an idle media-control card is ~90-100 px tall, never stretched to 200 px.
        assertTrue("idle media-control footer should keep natural height (< 150 px), got ${mediaFooter.card.height}", mediaFooter.card.height in 40..150)

        store.putLocal(EntityState("alert.door", "on", mapOf("friendly_name" to "Front door open")))
        val alertView = JSONObject()
            .put("sections", JSONArray().put(section(tile("light.l0"))))
            .put("footer", JSONObject().put("card", JSONObject().put("type", "alert").put("entity", "alert.door")))
        val alertVv = render(alertView, w = 1280, h = 800) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val alertFooter = alertVv.find<ViewFooterLayout>()
        assertTrue("alert footer should keep natural height (< 150 px), got ${alertFooter.card.height}", alertFooter.card.height in 40..150)
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-port-mdpi")
    fun focusingFooterInputDoesNotScrollLongDashboard() {
        store.putLocal(EntityState("input_text.note", "Hello", mapOf("friendly_name" to "Note", "mode" to "text", "min" to 0, "max" to 100)))
        val many = List(24) { i -> tile("light.l$i").put("grid_options", JSONObject().put("columns", 12)) }
        val entitiesFooter = JSONObject()
            .put("type", "entities")
            .put("entities", JSONArray().put("input_text.note"))
        val view = JSONObject()
            .put("sections", JSONArray().put(section(many)))
            .put("footer", JSONObject().put("card", entitiesFooter))
        val vv = render(view, w = 390, h = 844) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val scroll = requireNotNull(vv.currentScroll())
        val footer = vv.find<ViewFooterLayout>()
        assertTrue("view must be taller than viewport so scrolling is possible", scroll.getChildAt(0).height > scroll.height + 200)
        val input = all(footer).filterIsInstance<EditText>().first()

        // Focusing the EditText in the sticky footer at scrollY = 0 must not jump the page to the bottom.
        assertTrue("input accepts focus", input.requestFocus())
        ShadowLooper.idleMainLooper()
        assertEquals("focusing footer input at top must keep scrollY at 0", 0, scroll.scrollY)

        input.requestRectangleOnScreen(Rect(0, 0, input.width, input.height), true)
        ShadowLooper.idleMainLooper()
        assertEquals("requestRectangleOnScreen inside footer must not scroll dashboard", 0, scroll.scrollY)

        // Same while scrolled partway down, including when the viewport shrinks for a soft keyboard.
        scroll.scrollTo(0, 120)
        input.clearFocus()
        assertTrue(input.requestFocus())
        input.requestRectangleOnScreen(Rect(0, 0, input.width, input.height), true)
        assertEquals("focusing footer input partway down must keep scrollY", 120, scroll.scrollY)
        draw(vv, 390, 500)
        assertEquals("keyboard resize while footer input is focused must not scroll to bottom", 120, scroll.scrollY)
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-port-mdpi")
    fun contentRequestRectangleOnScreenStillScrollsWhenFocusIsInFooter() {
        store.putLocal(EntityState("input_text.note", "Hello", mapOf("friendly_name" to "Note", "mode" to "text", "min" to 0, "max" to 100)))
        val many = List(24) { i -> tile("light.l$i").put("grid_options", JSONObject().put("columns", 12)) }
        val entitiesFooter = JSONObject()
            .put("type", "entities")
            .put("entities", JSONArray().put("input_text.note"))
        val view = JSONObject()
            .put("sections", JSONArray().put(section(many)))
            .put("footer", JSONObject().put("card", entitiesFooter))
        val vv = render(view, w = 390, h = 844) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val scroll = requireNotNull(vv.currentScroll())
        val frame = vv.find<SectionsViewLayout>()
        val footer = vv.find<ViewFooterLayout>()
        val input = all(footer).filterIsInstance<EditText>().first()
        assertTrue(input.requestFocus())
        assertEquals(0, scroll.scrollY)

        // Focus stays in the footer, but a content card below the fold asks to be shown (e.g. TalkBack ACTION_SHOW_ON_SCREEN).
        val contentTiles = all(frame.content).filterIsInstance<TileCardView>()
        val belowFold = contentTiles.last()
        assertTrue("target tile must start below viewport", belowFold.top > scroll.height)
        belowFold.requestRectangleOnScreen(Rect(0, 0, belowFold.width, belowFold.height), true)
        assertTrue("content card below fold must still scroll into view when focus is in footer (scrollY=${scroll.scrollY})", scroll.scrollY > 0)
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    fun sidebarTabsUnderFooterRespectBottomSafeAreaInset() {
        val many = List(24) { i -> tile("light.l$i") }
        val sidebar = JSONObject()
            .put("sections", JSONArray().put(section(tile("light.l1"))))
            .put("content_label", "Devices")
            .put("sidebar_label", "Activity")
        val view = JSONObject()
            .put("sections", JSONArray().put(section(many)))
            .put("sidebar", sidebar)
            .put("footer", JSONObject().put("card", tile("light.l0")))
        val vv = render(view, w = 400, h = 800, insets = bars(0, 0, 0, 48)) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val frame = vv.find<SectionsViewLayout>()
        val footer = vv.find<ViewFooterLayout>()
        val tabs = all(vv).filterIsInstance<SidebarTabsView>().single()
        val scroll = requireNotNull(vv.currentScroll())
        assertTrue(frame.indexOfChild(tabs) < frame.indexOfChild(footer))
        // HA `.sidebar-tabs`: `bottom: calc(var(--ha-space-3) + var(--safe-area-inset-bottom))` = 12 + 48 = 60 px.
        near(800 - 12 - 48, (tabs.top + tabs.translationY + tabs.height).toInt(), "tabs bottom with 48 px safe area at scroll 0")
        scroll.scrollTo(0, 200)
        near(800 - 12 - 48, (tabs.top + tabs.translationY + tabs.height - scroll.scrollY).toInt(), "tabs bottom with 48 px safe area after scroll")
    }

    @Test
    fun dpadReachesStickyFooterWithoutScrollingToBottomAndReturnsToContent() {
        val many = List(24) { i -> tile("light.l$i") }
        val view = JSONObject()
            .put("sections", JSONArray().put(section(many)))
            .put("footer", JSONObject().put("card", tile("light.l0")))
        val vv = render(view, w = 960, h = 480) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val scroll = requireNotNull(vv.currentScroll())
        val footer = vv.find<ViewFooterLayout>()
        val frame = vv.find<SectionsViewLayout>()
        assertTrue("view must scroll", frame.height > scroll.height + 200)

        // Start focused on the first focusable view in the visible content at scrollY = 0.
        val firstContent = all(frame.content).first { it.isFocusable && it.isShown }
        assertTrue(firstContent.requestFocus())
        assertEquals(0, scroll.scrollY)

        // Pressing D-pad DOWN across the visible rows reaches the sticky footer without scrolling all the way down.
        var reachedFooter = false
        repeat(10) {
            if (!reachedFooter) {
                scroll.arrowScroll(View.FOCUS_DOWN)
                val focused = vv.findFocus()
                if (focused != null && all(footer).any { it === focused }) reachedFooter = true
            }
        }
        assertTrue("D-pad DOWN must reach the sticky footer without scrolling to the bottom", reachedFooter)
        assertEquals("reaching the sticky footer from the top viewport must keep scrollY at 0", 0, scroll.scrollY)

        // Pressing D-pad UP from the footer returns to visible content without scrolling to the bottom.
        scroll.arrowScroll(View.FOCUS_UP)
        val afterUp = vv.findFocus()
        assertNotNull(afterUp)
        assertTrue("D-pad UP from footer returns to content", all(frame.content).any { it === afterUp })
        assertEquals("returning from footer must keep scrollY at 0", 0, scroll.scrollY)

        // Re-entering the footer and pressing DOWN again advances through the scrollable dashboard below.
        scroll.arrowScroll(View.FOCUS_DOWN)
        assertTrue("back in footer", all(footer).any { it === vv.findFocus() })
        scroll.arrowScroll(View.FOCUS_DOWN)
        assertTrue("D-pad DOWN from footer scrolls down into remaining content (scrollY=${scroll.scrollY})", scroll.scrollY > 0)
        assertTrue("focus moved into content after scrolling", all(frame.content).any { it === vv.findFocus() })
    }

    @Test
    @Config(qualifiers = "w960dp-h800dp-land-mdpi")
    fun mushroomCollapsibleControlsFooterResizesWhenEntityToggles() {
        store.putLocal(
            EntityState(
                "light.dim",
                "off",
                mapOf("friendly_name" to "Dimmer", "supported_color_modes" to listOf("brightness")),
            ),
        )
        val mushCard = JSONObject()
            .put("type", "custom:mushroom-light-card")
            .put("entity", "light.dim")
            .put("collapsible_controls", true)
            .put("show_brightness_control", true)
        val view = JSONObject()
            .put("sections", JSONArray().put(section(tile("light.l0"))))
            .put("footer", JSONObject().put("card", mushCard))
        val vv = render(view, w = 960, h = 800) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val footer = vv.find<ViewFooterLayout>()
        // Built while off: 1 row = 56 px.
        assertEquals("collapsed mushroom footer while off", 56, footer.card.height)

        // Turn on: grows to 2 rows = 2 * (56 + 8) - 8 = 120 px.
        store.putLocal(
            EntityState(
                "light.dim",
                "on",
                mapOf("friendly_name" to "Dimmer", "supported_color_modes" to listOf("brightness"), "brightness" to 180),
            ),
        )
        draw(vv, 960, 800)
        assertEquals("expanded mushroom footer once on", 120, footer.card.height)

        // Turn back off: shrinks to 1 row = 56 px.
        store.putLocal(
            EntityState(
                "light.dim",
                "off",
                mapOf("friendly_name" to "Dimmer", "supported_color_modes" to listOf("brightness")),
            ),
        )
        draw(vv, 960, 800)
        assertEquals("collapsed mushroom footer once off again", 56, footer.card.height)

        // Island fallback (an info Mushroom does not have) for collapsible mushroom card leaves initial fitHeightPx unset so island sizes itself.
        val islandMush = JSONObject(mushCard.toString()).put("primary_info", "age")
        val islandView = JSONObject()
            .put("sections", JSONArray().put(section(tile("light.l0"))))
            .put("footer", JSONObject().put("card", islandMush))
        val server = dev.glassworks.engine.vitro.island.VitroIslandServer(
            haBase = { FakeHaServer.BASE },
            accessToken = { FakeHaServer.TOKEN },
        )
        try {
            val islandVv = render(islandView, w = 960, h = 800) {
                it.resourcesList = listOf(dev.glassworks.engine.vitro.model.LovelaceResource("/hacsfiles/lovelace-mushroom/mushroom.js", "module"))
                it.useTestSession(
                    accessToken = { FakeHaServer.TOKEN },
                    islandServer = server,
                    openIslandPage = { RecordingPage(activity) },
                )
                it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
            }
            val islandFooter = islandVv.find<ViewFooterLayout>()
            assertTrue("island card built", all(islandFooter).any { it is WebIslandCardView })
            assertNull("island collapsible footer must not lock initial fitHeightPx", islandFooter.fitHeightPx)
        } finally {
            server.stop()
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    fun sidebarTabsDrawUnderFooterAndYieldOverlapTapsToFooter() {
        val many = List(24) { i -> tile("light.l$i") }
        val sidebar = JSONObject()
            .put("sections", JSONArray().put(section(tile("light.l1"))))
            .put("content_label", "Devices")
            .put("sidebar_label", "Activity")
        val view = JSONObject()
            .put("sections", JSONArray().put(section(many)))
            .put("sidebar", sidebar)
            .put("footer", JSONObject().put("card", tile("light.l0")))
        val vv = render(view, w = 400, h = 800) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val frame = vv.find<SectionsViewLayout>()
        val footer = vv.find<ViewFooterLayout>()
        val tabs = all(vv).filterIsInstance<SidebarTabsView>().single()
        assertTrue("tabs should be hosted inside SectionsViewLayout under footer", tabs.parent === frame)
        assertTrue(
            "tabs (${frame.indexOfChild(tabs)}) must precede footer (${frame.indexOfChild(footer)}) in draw/touch order",
            frame.indexOfChild(tabs) < frame.indexOfChild(footer),
        )
        assertTrue("footer must not sit at lower Z than tabs", footer.z >= tabs.z)
        // Tabs still stay pinned 12 px above viewport bottom at scrollY = 0 and after scrolling.
        val scroll = requireNotNull(vv.currentScroll())
        near(800 - 12, (tabs.top + tabs.translationY + tabs.height).toInt(), "tabs bottom at scroll 0")
        scroll.scrollTo(0, 200)
        near(800 - 12, (tabs.top + tabs.translationY + tabs.height - scroll.scrollY).toInt(), "tabs bottom after scroll")

        // A tap on the Activity tab option where the footer card overlaps it hits the footer, not the tab switcher.
        val activityOpt = all(tabs).first { it.isClickable && it.contentDescription == "Activity" }
        val optLoc = IntArray(2).also(activityOpt::getLocationInWindow)
        val footLoc = IntArray(2).also(footer.card::getLocationInWindow)
        val vvLoc = IntArray(2).also(vv::getLocationInWindow)
        val tapX = ((maxOf(optLoc[0], footLoc[0]) + minOf(optLoc[0] + activityOpt.width, footLoc[0] + footer.card.width)) / 2f) - vvLoc[0]
        val tapY = ((maxOf(optLoc[1], footLoc[1]) + minOf(optLoc[1] + activityOpt.height, footLoc[1] + footer.card.height)) / 2f) - vvLoc[1]
        assertTrue("footer card overlaps Activity tab option", footLoc[1] < optLoc[1] + activityOpt.height && footLoc[1] + footer.card.height > optLoc[1])
        val now = SystemClock.uptimeMillis()
        vv.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, tapX, tapY, 0))
        vv.dispatchTouchEvent(MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, tapX, tapY, 0))
        ShadowLooper.idleMainLooper()
        assertFalse("footer on top must intercept tap instead of switching sidebar tab", tabs.sidebarChosen)
    }

    @Test
    @Config(qualifiers = "w960dp-h800dp-land-mdpi")
    fun resizingViewportHeightUpdates25DvhCapOnFirstMeasurePass() {
        val tallMarkdown = JSONObject()
            .put("type", "markdown")
            .put("content", (1..30).joinToString("\n\n") { "Line $it of a very tall footer card" })
        val view = JSONObject()
            .put("sections", JSONArray().put(section(tile("light.l0"))))
            .put("footer", JSONObject().put("card", tallMarkdown))
        val vv = render(view, w = 960, h = 800) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        val footer = vv.find<ViewFooterLayout>()
        assertEquals("25dvh of 800 px", 200, footer.card.height)

        // Single measure + layout pass with same width and half height (e.g. soft keyboard opens): cap updates immediately.
        vv.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 960, 400)
        assertEquals("25dvh of 400 px on first measure pass after height shrink", 100, footer.card.height)

        // Single measure + layout pass after rotation to 480x960: cap updates immediately to 240 px.
        vv.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 480, 960)
        assertEquals("25dvh of 960 px on first measure pass after rotation", 240, footer.card.height)
    }
}
