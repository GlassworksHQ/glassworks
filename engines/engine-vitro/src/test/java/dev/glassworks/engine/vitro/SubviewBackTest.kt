/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.headerBorder
import dev.glassworks.engine.vitro.ui.sameOriginPath
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The way out of a subview (#1001). A kiosk hides HA's header, so a subview keeps HA's toolbar, its back arrow and
 * title, and the host's Back key or gesture ([Page.goBack]) leaves a subview as the arrow does: to `back_path` when the
 * view has one, else back through the page's history, else to the dashboard's root (HA frontend 20261125.1
 * `hui-root.ts` `_goBack`). Every case runs with the header hidden and shown: the arrow and Back are the same either
 * way. On a view that isn't a subview, Back with nothing behind it does nothing (the host then stays put: the kiosk
 * never leaves on Back).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SubviewBackTest {
    /** VitroView's collaborators are changed on the main thread only ([MainThreadChecks]). */
    @get:Rule val mainThread = MainThreadChecks()

    /** Its clients never go to the network for HA's frontend files ([NoHaFrontendFetch]). */
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val root = "$base/wall-test"
    private fun at(view: String) = "$root/$view"

    private lateinit var activity: Activity
    private val server = FakeHaServer().apply { dashboardConfig = JSONObject(DASHBOARD) }
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()

    @Before fun setUp() { activity = Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun tearDown() {
        engines.forEach { runCatching { it.islandServer.stop() } }
        opened.forEach { page ->
            runCatching {
                val f = page.javaClass.getDeclaredField("client"); f.isAccessible = true
                (f.get(page) as? HaDashboardClient)?.close()
            }
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** A page that opened on [url] (a deep link: nothing behind it), its header [hidden] or not. */
    private inner class Panel(url: String, hidden: Boolean, signedIn: Boolean = false) {
        val host = RecordingHost()
        val fallback = RecordingEngine()
        val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = at("home"))
        val page: Page
        val view: VitroView

        init {
            if (signedIn) host.redirectTo = { target ->
                if (FrontendUrls.needsFlag(target, base)) FrontendUrls.withFlag(target) else null
            }
            val engine = VitroEngine(
                fallback = fallback,
                settings = { settings },
                enabled = { true },
                tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
                socketFactory = server::connect,
            ).also { engines += it }
            page = engine.open(activity, host, Color.BLACK).also { opened += it }
            idle()
            view = (page.view as ViewGroup).getChildAt(0) as VitroView
            view.hideHeader = hidden
            page.load(url)
            awaitCondition("the dashboard is ready", tick = { idle() }) { host.messages("ready").isNotEmpty() }
        }

        val title: String get() = server.dashboardConfig.getJSONArray("views").getJSONObject(view.currentViewIndex).getString("title")

        fun open(url: String) { page.load(url); idle() }

        /** The host's Back; the pages it started. */
        fun back(): List<String> {
            host.pageStarts.clear()
            page.goBack()
            idle()
            return host.pageStarts.toList()
        }

        /** The subview's back arrow, tapped; the pages it started. */
        fun tapArrow(): List<String> {
            val arrow = arrows().single()
            host.pageStarts.clear()
            assertTrue(arrow.performClick())
            idle()
            return host.pageStarts.toList()
        }

        fun arrowShown(): Boolean = arrows().any()

        /** The back arrows on screen: in the view showing, not in one the cache keeps hidden. */
        fun arrows(): List<MdiIconView> = view.all().filterIsInstance<MdiIconView>().filter { arrow ->
            arrow.icon == "mdi:arrow-left" && shown(arrow)
        }.toList()

        /** The toolbar's title: the text beside the arrow. */
        fun toolbarTitle(): TextView = (arrows().single().parent as ViewGroup).let { bar ->
            (0 until bar.childCount).map(bar::getChildAt).filterIsInstance<TextView>().single()
        }

        private fun shown(v: View) = generateSequence(v) { it.parent as? View }.takeWhile { it !== view }.all { it.visibility == View.VISIBLE }
    }

    private fun View.all(): Sequence<View> = sequence {
        yield(this@all)
        if (this@all is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).all())
    }

    private fun bothHeaders(block: (hidden: Boolean) -> Unit) = listOf(true, false).forEach { hidden ->
        try {
            block(hidden)
        } catch (e: AssertionError) {
            throw AssertionError("header ${if (hidden) "hidden" else "shown"}: ${e.message}", e)
        }
    }

    @Test
    fun backOnASubviewWithABackPathGoesThereEvenWithNothingBehindIt() = bothHeaders { hidden ->
        // The trap in #1001: the panel opened on the subview (a deep link, a restart), so there's no history.
        val p = Panel(at("list"), hidden)
        assertEquals("List", p.title)
        assertTrue("the arrow shows, header hidden or not", p.arrowShown())
        assertTrue("Back has somewhere to go", p.page.canGoBack)
        assertEquals(listOf(at("home")), p.back())
        assertEquals("Home", p.title)

        // With history behind it, `back_path` still wins, as HA's arrow: not the view the subview was opened from.
        p.open(at("other"))
        p.open(at("list"))
        assertEquals(listOf(at("home")), p.back())
        assertEquals("Home", p.title)
    }

    @Test
    fun backFromTheHistoryPanelOverASubviewReturnsToTheSubview() {
        // The subview opened HA's History panel (its `back=1` arrow): Back leaves the panel, not the subview under it
        // by its back_path.
        val p = Panel(at("list"), hidden = false)
        p.fallback.started = p.settings // A warm runtime can resolve saved sources and draw History natively.
        p.open("$base/history?entity_id=sensor.x&back=1")
        assertTrue("drawn natively", dev.glassworks.engine.vitro.panels.NativePanels.isOpen(p.view))
        assertEquals(listOf(at("list")), p.back())
        assertEquals("List", p.title)
        assertFalse(dev.glassworks.engine.vitro.panels.NativePanels.isOpen(p.view))
    }

    @Test
    fun backOnASubviewWithoutABackPathWalksTheHistoryElseGoesToTheDashboardRoot() = bothHeaders { hidden ->
        val p = Panel(at("room"), hidden)
        assertTrue("Back has somewhere to go", p.page.canGoBack)
        assertEquals("nothing behind it: the dashboard's root, as HA's goBack(route.prefix)", listOf(root), p.back())
        assertEquals("Home", p.title)

        // The root view with nothing behind it: Back does nothing, and the panel stays on the dashboard.
        assertFalse(p.page.canGoBack)
        assertEquals(emptyList<String>(), p.back())
        assertEquals("Home", p.title)

        // With history: back to the view it was opened from.
        p.open(at("other"))
        p.open(at("room"))
        assertEquals(listOf(at("other")), p.back())
        assertEquals("Other", p.title)
    }

    @Test
    fun nestedSubviewsComeBackOneLevelAtATimeToTheRootView() = bothHeaders { hidden ->
        // Opened on the inner subview: its back_path, then the outer one's way back (the dashboard root), then nothing.
        val p = Panel(at("detail"), hidden)
        assertEquals(listOf(at("room")), p.back())
        assertEquals("Room", p.title)
        assertEquals(listOf(root), p.back())
        assertEquals("Home", p.title)
        assertEquals(emptyList<String>(), p.back())
        assertEquals("Home", p.title)

        // Walked in from the root view: back out the same way, with no Back that leaves the view as it is.
        p.open(at("room"))
        p.open(at("detail"))
        assertEquals(listOf(at("room")), p.back())
        assertEquals("Room", p.title)
        assertEquals(listOf(at("home")), p.back())
        assertEquals("Home", p.title)
        assertFalse(p.page.canGoBack)
        assertEquals(emptyList<String>(), p.back())
    }

    @Test
    fun aRelativeBackPathNamesASiblingAndABlankPathLeavesHistoryAlone() = bothHeaders { hidden ->
        assertEquals(listOf(at("other")), Panel(at("sibling"), hidden).back())
        val p = Panel(at("other"), hidden)
        p.open(at("blank"))
        assertEquals(listOf(at("other")), p.back())
    }

    @Test
    fun aBackPathOffHomeAssistantsOriginIsIgnoredAsHaDoes() = bothHeaders { hidden ->
        // HA's sanitizeNavigationPath: a `javascript:` path or another site is no back_path at all.
        for (view in listOf("script", "away", "scheme-relative", "wrong-port")) {
            val p = Panel(at(view), hidden)
            assertEquals(view, listOf(root), p.back())
            assertEquals(view, "Home", p.title)
        }
        // A full URL on the panel's Home Assistant is one, its scheme in any case, as a browser reads it.
        assertEquals(listOf(at("other")), Panel(at("full"), hidden).back())
        assertEquals(listOf(at("other")), Panel(at("upper"), hidden).back())
        // A control character in it is percent-encoded, as HA's browser does: Back still goes (HA then shows the
        // dashboard's first view for a path no view has), instead of ending with nothing loaded.
        assertEquals(listOf(at("ho%01me")), Panel(at("control"), hidden).back())
    }

    @Test
    fun aBackPathIsResolvedAsHomeAssistantsBrowserResolvesIt() {
        // HA keeps a back_path when `new URL(path, origin).origin` is its own, and the browser resolves it the same way.
        val ha = "http://192.0.2.10:8123"
        assertEquals("/wall-test/home", sameOriginPath("/wall-test/home", ha))
        assertEquals("/wall-test/home", sameOriginPath("wall-test/home", ha))
        assertEquals("/wall-test/other?a=1#b", sameOriginPath("HTTP://192.0.2.10:8123/wall-test/other?a=1#b", ha))
        assertEquals("/wall-test/other", sameOriginPath("HtTp://192.0.2.10:8123/wall-test/other", ha))
        assertEquals("/", sameOriginPath("http://192.0.2.10:8123", ha))
        assertEquals("/wall-test/home", sameOriginPath("//192.0.2.10:8123/wall-test/home", ha))
        assertEquals("/wall-test/home", sameOriginPath("\\wall-test/home", ha))
        assertEquals("/wall-test/home", sameOriginPath(" \t/wall-test/ho\nme\u0000 ", ha))
        assertEquals("/wall-test/ho%01me%20x", sameOriginPath("/wall-test/ho\u0001me x", ha))
        // HA's own scheme with no host is a path on HA (the URL parser's special-scheme rule).
        assertEquals("/wall-test/home", sameOriginPath("http:wall-test/home", ha))
        // Not on HA's origin: no back_path at all.
        for (off in listOf("javascript:alert(1)", "https://example.com/x", "//example.com/x", "\\\\example.com/x", "https:example", "https://192.0.2.10:8123/x", "data:text/html,x", "", " ")) {
            assertEquals(off, null, sameOriginPath(off, ha))
        }
        assertEquals(null, sameOriginPath(null, ha))
        val page = "$ha/dashboard-wall/floor/room?old=1#previous"
        assertEquals("/dashboard-wall/hall", sameOriginPath("../hall", ha, page))
        assertEquals("/dashboard-wall/floor/room?new=2", sameOriginPath("?new=2", ha, page))
        assertEquals("/dashboard-wall/floor/room?old=1#detail", sameOriginPath("#detail", ha, page))
        assertEquals(null, sameOriginPath("../..//example.com", ha, page))
    }

    @Test
    fun backOnASubviewThatIsTheDashboardsFirstViewGoesToHomeAssistantsRoot() = bothHeaders { hidden ->
        // HA's _goBack: with the first view a subview, not route.prefix (that subview again) but navigate("/"), where
        // HA opens its Home panel (DEFAULT_PANEL). Vitro reads `/` as Overview, the dashboard on screen here: Back
        // would open the same subview again and never leave it (Greptile and HeyDeer on #1567).
        server.dashboardConfig = JSONObject(FIRST_IS_SUBVIEW)
        try {
            val p = Panel("$base/lovelace/entry", hidden)
            assertEquals("Entry", p.title)
            assertTrue(p.page.canGoBack)
            val before = p.host.locations.size
            p.back()
            // HA's Home panel, whose overview Vitro draws: no page of HA's frontend opens for it.
            assertEquals("HA's root, its Home panel", "$base/home", p.host.locations.drop(before).firstOrNull())
            // Its first view filled in, as HA's hui-root does for a route without one
            // (`_navigateToView(views[0].path, {replace: true})`): HA's browser ends on /home/overview.
            awaitCondition("its first view", tick = { idle() }) { p.host.locations.lastOrNull() == "$base/home/overview" }
            assertEquals("drawn natively", emptyList<String>(), p.fallback.pages.flatMap { it.loads })
        } finally {
            server.dashboardConfig = JSONObject(DASHBOARD)
        }
    }

    @Test
    fun turningFullScreenOnOrOffKeepsTheSubviewAndItsToolbar() {
        // The toolbar shows header hidden or not, so Full screen no longer rebuilds a subview (HeyDeer on #1567).
        val p = Panel(at("list"), hidden = true)
        val arrow = p.arrows().single()
        p.view.hideHeader = false
        idle()
        assertSame("the subview isn't built again", arrow, p.arrows().single())
        p.view.hideHeader = true
        idle()
        assertSame(arrow, p.arrows().single())
    }

    @Test
    fun sameViewHashTapsKeepTheViewAndThePreviousBackTarget() {
        val p = Panel(at("home"), hidden = false, signedIn = true)
        p.open(at("other"))
        val scroll = checkNotNull(p.view.currentScroll())
        val session = checkNotNull(p.view.session)
        val ctx = testContext(activity, session = session)
        val action = ActionConfig("navigate", navigationPath = "#popup")
        val target = FrontendUrls.withFlag(at("other") + "#popup")
        p.host.pageStarts.clear()
        repeat(51) {
            ctx.performAction(action, null)
            idle()
            assertSame(scroll, p.view.currentScroll())
            assertEquals(View.VISIBLE, scroll.visibility)
        }
        assertEquals(target, p.host.locations.last())
        assertEquals(target, session.pageUrl())
        assertTrue(p.host.pageStarts.isEmpty())
        assertTrue("Back still reaches Home", p.page.canGoBack)
        p.back()
        assertEquals("Home", p.title)
        assertFalse(p.page.canGoBack)
    }

    @Test
    fun sameViewHashReplaceKeepsTheLocationForFurtherActions() {
        val p = Panel(at("other"), hidden = false, signedIn = true)
        val session = checkNotNull(p.view.session)
        val ctx = testContext(activity, session = session)
        fun tap(path: String, replace: Boolean = false) {
            ctx.performAction(ActionConfig("navigate", navigationPath = path, replace = replace), null)
            idle()
        }
        p.host.pageStarts.clear()
        tap("#popup", replace = true)
        assertEquals(FrontendUrls.withFlag(at("other") + "#popup"), p.host.locations.last())
        assertEquals(p.host.locations.last(), session.pageUrl())
        assertEquals(session.pageUrl(), p.host.ports.first().url)
        assertTrue(p.host.pageStarts.isEmpty())
        assertFalse(p.page.canGoBack)
        tap("?at=2")
        assertEquals(FrontendUrls.withFlag(at("other") + "?at=2"), p.host.pageStarts.single())
        tap("#popup")
        tap("home")
        assertEquals(FrontendUrls.withFlag(at("home")), p.host.pageStarts.last())
        assertEquals("Home", p.title)
    }

    @Test
    fun sameViewHashStillHonorsRedirectsAndLoadsChangedQueries() {
        val p = Panel(at("other"), hidden = false, signedIn = true)
        val session = checkNotNull(p.view.session)
        p.host.pageStarts.clear()
        session.navigate("/wall-test/other?at=2#popup")
        idle()
        assertEquals(FrontendUrls.withFlag(at("other") + "?at=2#popup"), p.host.pageStarts.single())
        p.host.redirectTo = { if (it == at("other") + "#popup") at("home") else null }
        session.navigate("/wall-test/other#popup")
        idle()
        assertEquals("Home", p.title)
    }

    @Test
    fun sameViewHashReloadReturnsToTheSelectedTab() {
        val p = Panel(at("home"), hidden = false, signedIn = true)
        p.open(at("other"))
        val session = checkNotNull(p.view.session)
        session.navigate("/wall-test/other#popup")
        idle()
        assertEquals(FrontendUrls.withFlag(at("other") + "#popup"), session.pageUrl())
        val before = p.host.messages("ready").size
        p.page.reload()
        awaitCondition("the dashboard reloaded", tick = { idle() }) { p.host.messages("ready").size > before }
        assertEquals("Other", p.title)
    }

    @Test
    fun sameViewHashKeepsAssistOpenUntilARealLoad() {
        val p = Panel(at("other"), hidden = false, signedIn = true)
        p.host.trust = { true }
        p.view.openAssist()
        idle()
        val assist = p.fallback.pages.single()
        assertFalse(assist.closed)
        val ctx = testContext(activity, session = checkNotNull(p.view.session))
        ctx.performAction(ActionConfig("navigate", navigationPath = "#popup"), null)
        idle()
        assertFalse(assist.closed)
        ctx.performAction(ActionConfig("navigate", navigationPath = "home"), null)
        idle()
        assertTrue(assist.closed)
        assertEquals("Home", p.title)
    }

    @Test
    fun aTabTapFromTheDashboardsBareUrlIsAStepBack() {
        // The page opened on the dashboard's own URL (no view in it) and nothing behind it: a tab tap is still a step
        // Back returns through. Each view change reports its own URL (onViewSelected), so the entry the tab tap
        // recorded is never the page on screen, which backInHistory drops (a Sourcery finding on #1567).
        val p = Panel(root, hidden = false)
        assertEquals("Home", p.title)
        val otherTab = p.view.all().first { it.tag == 1 && it.isClickable }
        assertTrue(otherTab.performClick())
        idle()
        assertEquals("Other", p.title)
        assertTrue(p.page.canGoBack)
        p.back()
        assertEquals("Home", p.title)
        assertFalse(p.page.canGoBack)
    }

    @Test
    fun theArrowGoesTheSameWayAsBack() = bothHeaders { hidden ->
        // `back_path` replaces the subview, as HA's navigate(back_path, {replace}), so Back afterwards doesn't reopen it.
        val p = Panel(at("home"), hidden)
        assertFalse("a view that isn't a subview has no arrow", p.arrowShown())
        p.open(at("list"))
        assertEquals(listOf(at("home")), p.tapArrow())
        assertEquals("Home", p.title)
        assertEquals("the subview isn't a step back", emptyList<String>(), p.back())
        assertEquals("Home", p.title)

        // Nothing behind it and no back_path: the dashboard's root, not HA's default dashboard.
        val q = Panel(at("room"), hidden)
        assertEquals(listOf(root), q.tapArrow())
        assertEquals("Home", q.title)

        // With history and no back_path: the view it was opened from, as Back.
        q.open(at("other"))
        q.open(at("room"))
        assertEquals(listOf(at("other")), q.tapArrow())
        assertEquals("Other", q.title)
    }

    @Test
    fun aSubviewKeepsHomeAssistantsToolbarWithTheHeaderHidden() {
        // The kiosk's header is hidden, but a subview keeps HA's toolbar (#1001), as the web engine's kiosk CSS keeps
        // it: HA's 56 px `--header-height`, a 48 px arrow button, and the view's title at 20 px beside it.
        val p = Panel(at("list"), hidden = true)
        val arrow = p.arrows().single()
        val bar = arrow.parent as View
        val metrics = activity.resources.displayMetrics
        val dp = metrics.density
        bar.measure(View.MeasureSpec.makeMeasureSpec((960 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertEquals("the toolbar is HA's header height", (56 * dp).toInt(), bar.measuredHeight)
        assertEquals((48 * dp).toInt(), arrow.measuredWidth)
        assertEquals("Back", arrow.contentDescription)
        assertEquals("List", p.toolbarTitle().text.toString())
        assertEquals(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 20f, metrics), p.toolbarTitle().textSize, 0.01f)
        // HA's theme draws `--app-header-border-bottom: 1px solid var(--divider-color)` inside the toolbar's height.
        assertEquals(1f to dev.glassworks.engine.vitro.theme.ThemeResolver.parseColor("rgba(0, 0, 0, 0.12)"), headerBorder(null, "rgba(0, 0, 0, 0.12)"))
        assertEquals(2f to android.graphics.Color.RED, headerBorder("2px solid #ff0000", "rgba(0, 0, 0, 0.12)"))
        assertEquals(0f to 0, headerBorder("none", "rgba(0, 0, 0, 0.12)"))
        // Fixed, as HA's header: it sits above the view's scroller, not in it.
        assertTrue("the toolbar doesn't scroll with the cards", generateSequence(bar) { it.parent as? View }.none { it is android.widget.ScrollView })
    }

    private companion object {
        const val DASHBOARD = """{"title": "Back Test", "views": [
          {"title": "Home", "path": "home", "cards": [{"type": "markdown", "content": "home"}]},
          {"title": "Other", "path": "other", "cards": [{"type": "markdown", "content": "other"}]},
          {"title": "List", "path": "list", "subview": true, "back_path": "/wall-test/home", "cards": [{"type": "markdown", "content": "list"}]},
          {"title": "Room", "path": "room", "subview": true, "cards": [{"type": "markdown", "content": "room"}]},
          {"title": "Sibling", "path": "sibling", "subview": true, "back_path": "other", "cards": []},
          {"title": "Blank", "path": "blank", "subview": true, "back_path": null, "cards": []},
          {"title": "Detail", "path": "detail", "subview": true, "back_path": "/wall-test/room", "cards": [{"type": "markdown", "content": "detail"}]},
          {"title": "Script", "path": "script", "subview": true, "back_path": "javascript:alert(1)", "cards": [{"type": "markdown", "content": "s"}]},
          {"title": "Remote", "path": "scheme-relative", "subview": true, "back_path": "//example.com/other", "cards": []},
          {"title": "Port", "path": "wrong-port", "subview": true, "back_path": "http://192.0.2.10:8124/other", "cards": []},
          {"title": "Away", "path": "away", "subview": true, "back_path": "https://example.com/elsewhere", "cards": [{"type": "markdown", "content": "a"}]},
          {"title": "Full", "path": "full", "subview": true, "back_path": "http://192.0.2.10:8123/wall-test/other", "cards": [{"type": "markdown", "content": "f"}]},
          {"title": "Upper", "path": "upper", "subview": true, "back_path": "HTTP://192.0.2.10:8123/wall-test/other", "cards": [{"type": "markdown", "content": "u"}]},
          {"title": "Control", "path": "control", "subview": true, "back_path": "/wall-test/ho\u0001me", "cards": [{"type": "markdown", "content": "c"}]}
        ]}"""

        /** A dashboard whose first view is a subview with no back_path. */
        const val FIRST_IS_SUBVIEW = """{"title": "Entry Test", "views": [
          {"title": "Entry", "path": "entry", "subview": true, "cards": [{"type": "markdown", "content": "entry"}]},
          {"title": "Home", "path": "home", "cards": [{"type": "markdown", "content": "home"}]}
        ]}"""
    }
}
