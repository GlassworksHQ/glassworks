/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.engine.Drawing
import dev.glassworks.engine.ViewProblem
import dev.glassworks.i18n.Language
import dev.glassworks.manage.SettingsRequests
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.screen.SaverView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Screen page's rows for the dashboard view over the screensaver (#3923), as the panel and Manage use them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SaverViewRowsTest {
    private val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
    private var drawing: Drawing? = Drawing(null)
    private val rows = SaverViewRows(prefs, { listOf(Dashboard("wall-idle", "Idle"), Dashboard("wall-home", "Home")) }, { drawing })
    private val requests = SettingsRequests { listOf(SettingsSection("screen", "Screen", rows.items())) }
    private fun group() = rows.items().single() as SettingsItem.Group
    private fun post(key: String, value: String) = requests.post("screen", "screensaver_view/$key", value).status
    private fun keys(): Set<String> {
        val rows = JSONObject(requests.get().body.decodeToString()).getJSONArray("sections").getJSONObject(0).getJSONArray("items")
        return (0 until rows.length()).map { rows.getJSONObject(it).getString("key").removePrefix("screensaver_view/") }.toSet()
    }

    @After fun reset() { SaverView.problem = null; Language.reset() }

    @Test fun `off by default, and only with Vitro`() {
        assertEquals(setOf("dashboard"), keys())
        Language.setProfile("en")
        assertEquals("in a card that says what it's for", "Dashboard over the screensaver", group().title)
        drawing = null
        assertTrue(rows.items().isEmpty())
    }

    @Test fun `a dashboard brings the rest, and full screen has no width`() {
        assertEquals(200, post("dashboard", "wall-idle"))
        assertEquals(setOf("dashboard", "view", "at", "width", "clear"), keys())
        assertEquals(200, post("at", "full"))
        assertFalse("width" in keys())
        assertEquals(SaverView.At.FULL, prefs.saverViewAt)
        assertEquals(422, post("at", "middle"))
        assertEquals(422, post("dashboard", "unknown"))
        assertEquals("wall-idle", prefs.saverDashboard)
    }

    @Test fun `a view is its path, its number or its whole address, and goes with its dashboard`() {
        prefs.saverDashboard = "wall-idle"
        assertEquals(200, post("view", "http://homeassistant.local:8123/wall-idle/evening?kiosk#x"))
        assertEquals("evening", prefs.saverView)
        assertEquals(422, post("view", "two words"))
        assertEquals("evening", prefs.saverView)
        fun typed(text: String) = SaverView.viewIn(text, "wall-idle")
        assertEquals(SaverView.Typed.View("2"), typed(" 2 "))
        assertEquals(SaverView.Typed.View(""), typed(""))
        assertEquals(SaverView.Typed.View("evening"), typed("/wall-idle/evening/"))
        assertEquals(SaverView.Typed.Unreadable, typed("a b"))
        assertEquals(SaverView.Typed.OtherDashboard, typed("http://homeassistant.local:8123/wall-home/evening"))
        assertEquals(SaverView.Typed.OtherDashboard, typed("https://homeassistant.local/wall-home"))
        assertEquals(SaverView.Typed.NoView, typed("http://homeassistant.local:8123/wall-idle"))
        assertEquals(SaverView.Typed.NoView, typed("http://homeassistant.local:8123/"))
        assertEquals(SaverView.Typed.NoView, typed("/wall-idle"))
        assertEquals("a view named as its dashboard", SaverView.Typed.View("wall-idle"), typed("wall-idle"))
        assertEquals(SaverView.Typed.View("wall-idle"), typed("/wall-idle/wall-idle"))
        assertEquals("another dashboard's address says so", 422, post("view", "http://homeassistant.local:8123/wall-home/evening"))
        assertEquals("evening", prefs.saverView)
        assertEquals(200, post("dashboard", "wall-home"))
        assertEquals("the other dashboard's", "", prefs.saverView)
    }

    @Test fun `on a narrow screen the block fits with the room round its cards`() {
        prefs.saverDashboard = "wall-idle"
        prefs.saverViewWidth = SaverView.Width.LARGE
        assertEquals(360, SaverView.block(prefs, 360, 1f)!!.widthPx + 2 * SaverView.INSET_DP)
        assertEquals(480, SaverView.block(prefs, 960, 1f)!!.widthPx)
        // In device px: the app's dp aren't the dashboard's CSS px on every screen.
        assertEquals(1080, SaverView.block(prefs, 1080, 2.625f)!!.widthPx + 2 * 63)
        assertEquals(1260, SaverView.block(prefs, 2400, 2.625f)!!.widthPx)
        prefs.saverViewAt = SaverView.At.FULL
        assertEquals(1080, SaverView.block(prefs, 1080, 2.625f)!!.widthPx)
    }

    @Test fun `it says why the view didn't show until something changes`() {
        Language.setProfile("en")
        prefs.saverDashboard = "wall-idle"
        fun line() = group().items.filterIsInstance<SettingsItem.Info>().singleOrNull()
        assertNull(line())
        SaverView.problem = ViewProblem.NEEDS_WEB
        assertTrue(line()!!.fixable())
        assertTrue(line()!!.detail().contains("Home Assistant's own page"))
        post("view", "evening")
        assertNull(line())
    }

    @Test fun `a dashboard Home Assistant no longer lists stays picked`() {
        prefs.saverDashboard = "old-one"
        val choice = group().items.first() as SettingsItem.Choice
        assertEquals("old-one", choice.value())
        assertTrue(choice.options().any { it.first == "old-one" })
    }
}
