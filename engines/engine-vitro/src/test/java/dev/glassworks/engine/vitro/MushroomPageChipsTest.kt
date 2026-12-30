/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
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
 * Mushroom's `back` and `menu` chips on a page of their own (`back-chip.ts`, `menu-chip.ts`): `window.history.back()`,
 * and the `hass-toggle-menu` event HA's menu button fires. Neither reads an action from its config.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class MushroomPageChipsTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val root = "${FakeHaServer.BASE}/wall-test"
    private lateinit var activity: Activity
    private val server = FakeHaServer().apply { dashboardConfig = JSONObject(DASHBOARD) }
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private lateinit var view: VitroView
    private val host = RecordingHost()

    @Before fun setUp() { activity = Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun tearDown() {
        runCatching { engine.islandServer.stop() }
        runCatching {
            val f = page.javaClass.getDeclaredField("client"); f.isAccessible = true
            (f.get(page) as? HaDashboardClient)?.close()
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun open(path: String, hideHeader: Boolean = false, hideSidebar: Boolean = false) {
        engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "$root/home") },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
        )
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(page.view)
        idle()
        view = (page.view as ViewGroup).getChildAt(0) as VitroView
        view.applyKiosk(JSONObject().put("hideHeader", hideHeader).put("hideSidebar", hideSidebar))
        go(path)
        awaitCondition("the dashboard is ready", tick = { idle() }) { host.messages("ready").isNotEmpty() }
        layout()
    }

    private fun go(path: String) { page.load("$root/$path"); idle() }

    private fun layout() {
        view.measure(MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
        view.layout(0, 0, 480, 480)
        idle()
    }

    private fun View.all(): Sequence<View> = sequence {
        yield(this@all)
        if (this@all is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).all())
    }

    /** The view on screen's chip [index]: 0 is back, 1 is menu. */
    private fun chip(index: Int): View = view.all().filterIsInstance<MushroomChipsCardView>()
        .single { card -> generateSequence(card as View) { it.parent as? View }.takeWhile { it !== view }.all { it.visibility == View.VISIBLE } }
        .getChildAt(index)

    /** Taps the chip; the pages it started. */
    private fun tap(index: Int): List<String> {
        host.pageStarts.clear()
        assertTrue(chip(index).performClick())
        idle()
        return host.pageStarts.toList()
    }

    @Test fun backGoesToThePreviousPageAndDoesNothingWithoutOne() {
        open("home")
        assertEquals("nothing behind it", emptyList<String>(), tap(0))
        go("other")
        assertEquals(listOf("$root/home"), tap(0))
        assertEquals("back at the start", emptyList<String>(), tap(0))
    }

    @Test fun backFollowsTheHistoryNotASubviewsBackPath() {
        // history.back(), where the subview's own arrow goes to its back_path.
        open("other")
        go("list")
        assertEquals(listOf("$root/other"), tap(0))
        // A subview the panel opened on: its arrow has somewhere to go, history.back() doesn't.
        page.loadHome("$root/list")
        idle()
        assertEquals(emptyList<String>(), tap(0))
    }

    @Test fun lastUpdatedKeepsMenuAndBackOnTheDashboard() {
        // Without the resource, even an unsupported Mushroom option has no island to open.
        server.resources.put(JSONObject().put("url", "/hacsfiles/lovelace-mushroom/mushroom.js").put("type", "module"))
        open("home")
        go("updated")
        layout()
        assertTrue(chip(2).isShown)
        tap(1)
        layout()
        assertTrue(view.sidebar.open)
        tap(1)
        layout()
        assertFalse(view.sidebar.open)
        assertEquals(listOf("$root/home"), tap(0))
    }

    @Test fun menuOpensAndClosesTheSidebarAsTheHeadersButtonDoes() {
        for (hideSidebar in listOf(false, true)) {
            if (hideSidebar) view.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", true)) else open("home")
            layout()
            assertFalse(view.sidebar.open)
            tap(1); layout()
            assertTrue("hide sidebar $hideSidebar", view.sidebar.open)
            tap(1); layout()
            assertFalse(view.sidebar.open)
        }
    }

    @Test fun menuOpensTheDrawerInAKioskWithoutHeaderOrSidebar() {
        open("home", hideHeader = true, hideSidebar = true)
        assertEquals(View.GONE, view.sidebar.visibility)
        tap(1)
        // Until it's closed: a layout, a refresh and the kiosk's settings sent again leave it open.
        repeat(2) { layout(); assertTrue(view.sidebar.open) }
        view.sidebar.refresh()
        view.applyKiosk(JSONObject().put("hideHeader", true).put("hideSidebar", true))
        layout()
        assertTrue(view.sidebar.open)
        assertEquals(View.VISIBLE, view.sidebar.visibility)
        tap(1); layout()
        assertFalse("the chip again", view.sidebar.open)
        tap(1); layout()
        page.goBack(); layout()
        assertFalse("Back", view.sidebar.open)
        tap(1); layout()
        go("other"); layout()
        assertFalse("another view", view.sidebar.open)
    }

    @Test fun nothingButTheChipOpensTheDrawerInThatKiosk() {
        open("home", hideHeader = true, hideSidebar = true)
        fun stays(why: String) { layout(); assertFalse(why, view.sidebar.open); assertEquals(why, View.GONE, view.sidebar.visibility) }
        stays("at first")
        view.sidebar.toggle()
        stays("the header's own button")
        // Having been opened by the chip doesn't let anything else open it later.
        tap(1); layout(); tap(1)
        view.sidebar.toggle()
        stays("after the chip closed it")
    }

    @Test fun neitherChipHasAnActionOfItsOwnOrAHold() {
        open("custom")
        for (index in 0..1) assertFalse(chip(index).isLongClickable)
        assertEquals("a configured tap_action isn't read", emptyList<String>(), tap(0))
    }

    private companion object {
        const val CHIPS = """{"type": "custom:mushroom-chips-card", "chips": [{"type": "back"}, {"type": "menu"}]}"""
        const val DASHBOARD = """{"title": "Chips", "views": [
          {"title": "Home", "path": "home", "cards": [$CHIPS]},
          {"title": "Other", "path": "other", "cards": [$CHIPS]},
          {"title": "List", "path": "list", "subview": true, "back_path": "/wall-test/home", "cards": [$CHIPS]},
          {"title": "Updated", "path": "updated", "subview": true, "cards": [{"type": "custom:mushroom-chips-card", "chips": [
            {"type": "back"}, {"type": "menu"}, {"type": "entity", "entity": "sensor.kitchen_temp", "content_info": "last-updated"}]}]},
          {"title": "Custom", "path": "custom", "cards": [{"type": "custom:mushroom-chips-card", "chips": [
            {"type": "back", "tap_action": {"action": "navigate", "navigation_path": "/wall-test/other"}, "hold_action": {"action": "more-info"}},
            {"type": "menu", "hold_action": {"action": "more-info"}}]}]}
        ]}"""
    }
}
