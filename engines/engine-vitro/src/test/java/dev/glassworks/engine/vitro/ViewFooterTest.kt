/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.TileCardView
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
import dev.glassworks.engine.vitro.ui.ViewFooterLayout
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
    private fun section(vararg cards: JSONObject) = JSONObject().put("type", "grid").put("cards", JSONArray().apply { cards.forEach(::put) })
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
    @Config(qualifiers = "w390dp-h844dp-port-mdpi")
    fun phoneWidthFitsFooterInsideWrapperAndPinsOnScroll() {
        val many = Array(20) { i -> tile("light.l$i") }
        val view = JSONObject()
            .put("sections", JSONArray().put(section(*many)))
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
        assertTrue("footer card casts --ha-box-shadow-l via elevation", footer.card.elevation > 0f)
        assertNotNull("footer card parses --ha-box-shadow-l layers", (footer.card.background as? dev.glassworks.engine.vitro.ui.HaCardDrawable)?.boxShadows)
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
        val many = Array(16) { i -> tile("light.l$i") }
        val view = JSONObject()
            .put("sections", JSONArray().put(section(*many)))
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
}
