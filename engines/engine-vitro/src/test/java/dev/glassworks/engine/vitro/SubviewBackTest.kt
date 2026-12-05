/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * The way out of a subview (#1001). A kiosk hides HA's header, and a subview's back arrow with it, so the host's Back
 * key or gesture ([Page.goBack]) has to leave a subview as the arrow would: to `back_path` when the view has one, else
 * back through the page's history, else to the dashboard's root (HA frontend 20261125.1 `hui-root.ts` `_goBack`).
 * Every case runs with the header hidden and shown: Back is the same either way. On a view that isn't a subview, Back
 * with nothing behind it does nothing (the host then stays put: the kiosk never leaves on Back).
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
    private inner class Panel(url: String, hidden: Boolean) {
        val host = RecordingHost()
        val page: Page
        val view: VitroView

        init {
            val engine = VitroEngine(
                fallback = RecordingEngine(),
                settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = at("home")) },
                enabled = { true },
                tokenProvider = { _, done -> done(FakeHaServer.TOKEN) },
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
            val arrow = arrows().single().parent as View
            host.pageStarts.clear()
            assertTrue(arrow.performClick())
            idle()
            return host.pageStarts.toList()
        }

        fun arrowShown(): Boolean = arrows().any()

        /** The back arrows on screen: in the view showing, not in one the cache keeps hidden. */
        private fun arrows(): List<TextView> = view.all().filterIsInstance<TextView>().filter { arrow ->
            arrow.text.startsWith("←") && generateSequence<View>(arrow) { it.parent as? View }.takeWhile { it !== view }.all { it.visibility == View.VISIBLE }
        }.toList()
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
        assertEquals("the arrow shows with the header only", !hidden, p.arrowShown())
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
    fun aBackPathOffHomeAssistantsOriginIsIgnoredAsHaDoes() = bothHeaders { hidden ->
        // HA's sanitizeNavigationPath: a `javascript:` path or another site is no back_path at all.
        for (view in listOf("script", "away")) {
            val p = Panel(at(view), hidden)
            assertEquals(view, listOf(root), p.back())
            assertEquals(view, "Home", p.title)
        }
        // A full URL on the panel's Home Assistant is one.
        assertEquals(listOf(at("other")), Panel(at("full"), hidden).back())
    }

    @Test
    fun theArrowGoesTheSameWayAsBack() {
        // The arrow shows with the header: `back_path` replaces the subview, as HA's navigate(back_path, {replace}),
        // so Back afterwards doesn't reopen it.
        val p = Panel(at("home"), hidden = false)
        p.open(at("list"))
        assertEquals(listOf(at("home")), p.tapArrow())
        assertEquals("Home", p.title)
        assertEquals("the subview isn't a step back", emptyList<String>(), p.back())
        assertEquals("Home", p.title)

        // Nothing behind it and no back_path: the dashboard's root, not HA's default dashboard.
        val q = Panel(at("room"), hidden = false)
        assertEquals(listOf(root), q.tapArrow())
        assertEquals("Home", q.title)
    }

    private companion object {
        const val DASHBOARD = """{"title": "Back Test", "views": [
          {"title": "Home", "path": "home", "cards": [{"type": "markdown", "content": "home"}]},
          {"title": "Other", "path": "other", "cards": [{"type": "markdown", "content": "other"}]},
          {"title": "List", "path": "list", "subview": true, "back_path": "/wall-test/home", "cards": [{"type": "markdown", "content": "list"}]},
          {"title": "Room", "path": "room", "subview": true, "cards": [{"type": "markdown", "content": "room"}]},
          {"title": "Detail", "path": "detail", "subview": true, "back_path": "/wall-test/room", "cards": [{"type": "markdown", "content": "detail"}]},
          {"title": "Script", "path": "script", "subview": true, "back_path": "javascript:alert(1)", "cards": [{"type": "markdown", "content": "s"}]},
          {"title": "Away", "path": "away", "subview": true, "back_path": "https://example.com/elsewhere", "cards": [{"type": "markdown", "content": "a"}]},
          {"title": "Full", "path": "full", "subview": true, "back_path": "http://192.0.2.10:8123/wall-test/other", "cards": [{"type": "markdown", "content": "f"}]}
        ]}"""
    }
}
