/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.EmptyStateCardView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * #1728: the admin's empty home's "Add new device" (`fire-dom-event` with `home_panel: {type: add_integration}`), which
 * `ha-panel-home.ts` `_handleLLCustomEvent` answers with HA's add-integration dialog. No URL opens that dialog without
 * a brand or a domain, so Vitro hands the tap to HA's integrations page, whose "Add integration" opens it. Only on the
 * Home panel: nothing else in HA's frontend listens for a `home_panel` event, and any other `fire-dom-event` does
 * nothing natively (it isn't drawn natively in the first place: NativeOptionsTest).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomePanelAddDeviceTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun context(pageUrl: String?, navigated: MutableList<String>, user: JSONObject = JSONObject()) = VitroCardContext(
        context = activity, haBase = BASE, store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = { navigated += it },
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, pageUrl = { pageUrl },
        showToast = { throw AssertionError("no toast: ${it.message}") },
        haUser = { user }, knownUserId = { user.optString("id").ifEmpty { null } },
    )

    @Test fun assignAreaOpensHasDialogForItsDeviceOnTheHomePanelOnlyAndChecksTheLiveRole() {
        val user = JSONObject().put("id", "wall").put("is_admin", true)
        val assigned = ArrayList<String>()
        val navigated = ArrayList<String>()
        fun tap(url: String?, json: String = """{"action": "fire-dom-event", "home_panel": {"type": "assign_area", "device_id": "desk"}}""") {
            val ctx = context(url, navigated, user)
            ctx.session.page = dev.glassworks.engine.vitro.ui.PageControls(back = {}, toggleMenu = {}, assignArea = { assigned += it })
            ctx.performAction(ActionConfig.parse(JSONObject(json)), null)
            ShadowLooper.idleMainLooper()
        }
        tap("$BASE/home/other-devices")
        assertEquals(listOf("desk"), assigned)
        for (url in listOf("$BASE/lovelace/other-devices", "$BASE/homes/other-devices", null)) tap(url)
        tap("$BASE/home/other-devices", """{"action": "fire-dom-event", "home_panel": {"type": "assign_area"}}""")
        assertEquals("nowhere else, and never without a device", listOf("desk"), assigned)
        user.put("is_admin", false)
        tap("$BASE/home/other-devices")
        tap("$BASE/home/other-devices", """{"action": "navigate", "navigation_path": "/config/devices/device/desk"}""")
        assertEquals(listOf("desk"), assigned)
        assertTrue(navigated.isEmpty())
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** HA's own empty-home welcome for an administrator on the Home panel (the oracle fixture, frontend 20261125.1). */
    private fun welcome(): JSONObject {
        val view = JSONObject(java.io.File("src/test/resources/dev/glassworks/engine/vitro/home-overview/empty-home.json").readText())
            .getJSONObject("expected")
        val cards = view.getJSONArray("cards")
        return cards.getJSONObject(cards.length() - 1).also { assertEquals("empty-state", it.getString("type")) }
    }

    @Test fun savedRoomButtonsCheckTheLiveRoleOnEveryTap() {
        val user = JSONObject().put("id", "wall").put("is_admin", true)
        val navigated = ArrayList<String>()
        val ctx = context("$BASE/home/areas-den", navigated, user)
        val fx = java.io.File("src/test/parity/corpus/home-area-admin-empty.json")
        val raw = JSONObject(fx.readText()).getJSONObject("view_config").getJSONArray("cards").getJSONObject(0)
        val card = EmptyStateCardView(ctx, CardConfig("empty-state", raw))
        activity.setContentView(card)
        val buttons = all(card).filterIsInstance<HaButton>()
        assertEquals(2, buttons.size)
        fun tap() {
            for (button in buttons) button.performClick()
            ctx.performAction(ActionConfig("navigate", navigationPath = "/config/devices/device/desk"), null)
            ShadowLooper.idleMainLooper()
        }
        tap()
        assertEquals(listOf("/config/integrations/dashboard", "/home/other-devices", "/config/devices/device/desk"), navigated)
        navigated.clear()
        user.put("is_admin", false)
        tap()
        assertTrue(navigated.isEmpty())
    }

    private fun tapButtons(pageUrl: String?): List<String> {
        val navigated = ArrayList<String>()
        val card = EmptyStateCardView(context(pageUrl, navigated), CardConfig("empty-state", welcome()))
        activity.setContentView(card)
        val buttons = all(card).filterIsInstance<HaButton>()
        assertEquals("Add new device and Edit areas", 2, buttons.size)
        buttons[0].performClick()
        ShadowLooper.idleMainLooper()
        return navigated
    }

    @Test
    fun addNewDeviceOnTheHomePanelOpensHasIntegrationsPage() {
        assertEquals(listOf("/config/integrations/dashboard"), tapButtons("$BASE/home/overview"))
        assertEquals(listOf("/config/integrations/dashboard"), tapButtons("$BASE/home"))
        assertEquals(listOf("/config/integrations/dashboard"), tapButtons("$BASE/home?kiosk"))
    }

    @Test
    fun theSameEventOffTheHomePanelDoesNothingAsInHa() {
        // ha-panel-lovelace has no `home_panel` listener: HA's tap does nothing there.
        assertEquals(emptyList<String>(), tapButtons("$BASE/lovelace/0"))
        assertEquals(emptyList<String>(), tapButtons("$BASE/dashboard-home/overview"))
        assertEquals(emptyList<String>(), tapButtons(null))
    }

    @Test
    fun onlyTheAddIntegrationEventIsHandedOff() {
        val navigated = ArrayList<String>()
        val ctx = context("$BASE/home/overview", navigated)
        fun tap(json: String) = ctx.performAction(ActionConfig.parse(JSONObject(json)), null)
        tap("""{"action": "fire-dom-event", "browser_mod": {"service": "browser_mod.popup"}}""")
        tap("""{"action": "fire-dom-event"}""")
        tap("""{"action": "fire-dom-event", "home_panel": "add_integration"}""")
        assertEquals(emptyList<String>(), navigated)
        tap("""{"action": "fire-dom-event", "home_panel": {"type": "add_integration"}}""")
        assertEquals(listOf("/config/integrations/dashboard"), navigated)
    }

    @Test
    fun theActionReadsItsHomePanelEventType() {
        assertEquals("add_integration", ActionConfig.parse(JSONObject("""{"action": "fire-dom-event", "home_panel": {"type": "add_integration"}}""")).homePanelEvent)
        assertNull(ActionConfig.parse(JSONObject("""{"action": "fire-dom-event", "home_panel": {"type": null}}""")).homePanelEvent)
        assertNull(ActionConfig.parse(JSONObject("""{"action": "fire-dom-event"}""")).homePanelEvent)
        assertEquals("/config/integrations/dashboard", HomeDashboardStrategy.eventPath("add_integration", "$BASE/home"))
        assertNull(HomeDashboardStrategy.eventPath("assign_area", "$BASE/home"))
        assertNull(HomeDashboardStrategy.eventPath("add_integration", "$BASE/lovelace"))
        assertNull(HomeDashboardStrategy.eventPath(null, "$BASE/home"))
        assertTrue(HomeDashboardStrategy.eventPath("add_integration", "$BASE/homes") == null)
    }

    private companion object {
        const val BASE = "http://192.0.2.10:8123"
    }
}
