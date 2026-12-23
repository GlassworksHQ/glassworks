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
    private fun post(key: String, value: String) = requests.post("screen", key, value).status
    private fun keys(): Set<String> {
        val rows = JSONObject(requests.get().body.decodeToString()).getJSONArray("sections").getJSONObject(0).getJSONArray("items")
        return (0 until rows.length()).map { rows.getJSONObject(it).getString("key") }.toSet()
    }

    @After fun reset() { SaverView.problem = null; Language.reset() }

    @Test fun `off by default, and only with Vitro`() {
        assertEquals(setOf("screensaver_dashboard"), keys())
        drawing = null
        assertTrue(rows.items().isEmpty())
    }

    @Test fun `a dashboard brings the rest, and full screen has no width`() {
        assertEquals(200, post("screensaver_dashboard", "wall-idle"))
        assertEquals(setOf("screensaver_dashboard", "screensaver_view", "screensaver_view_at", "screensaver_view_width", "screensaver_view_clear"), keys())
        assertEquals(200, post("screensaver_view_at", "full"))
        assertFalse("screensaver_view_width" in keys())
        assertEquals(SaverView.At.FULL, prefs.saverViewAt)
        assertEquals(422, post("screensaver_view_at", "middle"))
        assertEquals(422, post("screensaver_dashboard", "unknown"))
        assertEquals("wall-idle", prefs.saverDashboard)
    }

    @Test fun `a view is its path, its number or its whole address, and goes with its dashboard`() {
        prefs.saverDashboard = "wall-idle"
        assertEquals(200, post("screensaver_view", "http://homeassistant.local:8123/wall-idle/evening?kiosk#x"))
        assertEquals("evening", prefs.saverView)
        assertEquals(422, post("screensaver_view", "two words"))
        assertEquals("evening", prefs.saverView)
        assertEquals("2", SaverView.viewIn(" 2 "))
        assertEquals("", SaverView.viewIn(""))
        assertNull(SaverView.viewIn("a b"))
        assertEquals(200, post("screensaver_dashboard", "wall-home"))
        assertEquals("the other dashboard's", "", prefs.saverView)
    }

    @Test fun `it says why the view didn't show until something changes`() {
        Language.setProfile("en")
        prefs.saverDashboard = "wall-idle"
        fun line() = rows.items().filterIsInstance<SettingsItem.Info>().singleOrNull()
        assertNull(line())
        SaverView.problem = ViewProblem.NEEDS_WEB
        assertTrue(line()!!.fixable())
        assertTrue(line()!!.detail().contains("Home Assistant's own page"))
        post("screensaver_view", "evening")
        assertNull(line())
    }

    @Test fun `a dashboard Home Assistant no longer lists stays picked`() {
        prefs.saverDashboard = "old-one"
        val choice = rows.items().first() as SettingsItem.Choice
        assertEquals("old-one", choice.value())
        assertTrue(choice.options().any { it.first == "old-one" })
    }
}
