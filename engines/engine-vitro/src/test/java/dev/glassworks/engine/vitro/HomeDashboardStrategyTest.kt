/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HA's Home panel's dashboard ([HomeDashboardStrategy]), as `home-dashboard-strategy.ts` and `ha-panel-home.ts`
 * generate it at frontend 20261125.1.
 */
class HomeDashboardStrategyTest {
    private val localize: (String) -> String = { "<$it>" }

    private fun inputs(running: Boolean = true, recovery: Boolean = false, areas: JSONArray = JSONArray()) =
        HomeDashboardStrategy.Inputs(running, recovery, HomeDashboardStrategy.areasOf(areas), localize)

    private fun area(id: String, name: String) = JSONObject().put("area_id", id).put("name", name)

    private fun strategy(home: JSONObject? = null, security: JSONObject? = null) =
        HomeDashboardStrategy.config(home, security).getJSONObject("strategy")

    /** [o] with its objects' keys sorted: JSON compared by content (the unit tests' org.json keeps no key order). */
    private fun canon(o: Any?): Any? = when (o) {
        is JSONObject -> o.keys().asSequence().toList().associateWith { canon(o.get(it)) }.toSortedMap()
        is JSONArray -> (0 until o.length()).map { canon(o.get(it)) }
        else -> o
    }

    private fun assertJson(expected: String, actual: Any) =
        assertEquals(canon(if (expected.startsWith("[")) JSONArray(expected) else JSONObject(expected)), canon(actual))

    private fun views(config: JSONObject) = config.getJSONArray("views").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    @Test fun whileHomeAssistantStartsItsOnlyViewIsTheStartingCard() {
        val v = views(HomeDashboardStrategy.generate(strategy(), inputs(running = false, recovery = true)))
        assertEquals(1, v.size)
        assertEquals("sections", v[0].getString("type"))
        assertJson("""[{"cards":[{"type":"starting"}]}]""", v[0].getJSONArray("sections"))
        assertFalse("no path, no strategy: ${v[0]}", v[0].has("path") || v[0].has("strategy"))
    }

    @Test fun inRecoveryModeItsOnlyViewIsTheRecoveryModeCard() {
        val v = views(HomeDashboardStrategy.generate(strategy(), inputs(recovery = true)))
        assertJson("""[{"cards":[{"type":"recovery-mode"}]}]""", v.single().getJSONArray("sections"))
    }

    @Test fun theOverviewThenASubviewPerAreaThenTheMediaPlayersAndTheOtherDevices() {
        val areas = JSONArray().put(area("kitchen", "Kitchen")).put(area("lounge", "Lounge"))
        val v = views(HomeDashboardStrategy.generate(strategy(), inputs(areas = areas)))
        assertEquals(listOf("overview", "areas-kitchen", "areas-lounge", "media-players", "other-devices"), v.map { it.getString("path") })
        assertEquals(listOf("home-overview", "home-area", "home-area", "home-media-players", "home-other-devices"),
            v.map { it.getJSONObject("strategy").getString("type") })
        assertEquals("the overview is the only view that isn't a subview", listOf(false, true, true, true, true), v.map { it.optBoolean("subview", false) })
        assertEquals(listOf("mdi:home", null, null, "mdi:multimedia", "mdi:devices"), v.map { it.optString("icon", "").ifEmpty { null } })
        assertEquals(
            listOf(null, "Kitchen", "Lounge", "<ui.panel.lovelace.strategy.home.summary_list.media_players>", "<ui.panel.lovelace.strategy.home.devices>"),
            v.map { it.optString("title", "").ifEmpty { null } },
        )
        assertJson("""{"type":"home-area","area":"kitchen","home_panel":true}""", v[1].getJSONObject("strategy"))
        assertJson("""{"type":"home-other-devices","home_panel":true}""", v[4].getJSONObject("strategy"))
        assertJson("""{"type":"home-media-players"}""", v[3].getJSONObject("strategy"))
    }

    @Test fun anAreaIdThatIsAnArrayIndexComesFirstAsAJavaScriptObjectListsIt() {
        val areas = JSONArray().put(area("lounge", "Lounge")).put(area("10", "Ten")).put(area("2", "Two")).put(area("02", "Zero two"))
        assertEquals(listOf("2", "10", "lounge", "02"), HomeDashboardStrategy.areasOf(areas).map { it.id })
    }

    @Test fun theSystemDataOptionsGoToTheOverviewsStrategy() {
        val home = JSONObject().put("favorite_entities", JSONArray().put("light.lounge_lamp")).put("hide_welcome_message", true)
            .put("shortcuts", JSONArray().put(JSONObject().put("type", "area").put("area", "lounge"))).put("welcome_banner_dismissed", true)
        val security = JSONObject().put("alert_entities", JSONArray().put(JSONObject().put("entity", "binary_sensor.door")))
            .put("favorite_entities", JSONArray().put("lock.front"))
        val s = strategy(home, security)
        assertJson("""{"type":"home","alert_entities":[{"entity":"binary_sensor.door"}],"favorite_entities":["light.lounge_lamp"],""" +
                """"home_panel":true,"hide_welcome_message":true,"shortcuts":[{"type":"area","area":"lounge"}]}""", s)
        val overview = views(HomeDashboardStrategy.generate(s, inputs()))[0].getJSONObject("strategy")
        assertJson("""{"type":"home-overview","alert_entities":[{"entity":"binary_sensor.door"}],"favorite_entities":["light.lounge_lamp"],""" +
                """"home_panel":true,"hide_welcome_message":true,"shortcuts":[{"type":"area","area":"lounge"}]}""", overview)
        // No system data: only what the panel sets.
        assertJson("""{"type":"home","home_panel":true}""", strategy())
    }

    @Test fun vitroDrawsHomeAtStartupAndSupportsThreeViewsWhenRunning() {
        val running = JSONObject().put("state", "RUNNING")
        for (path in listOf(null, "overview", "nowhere")) {
            assertTrue("the overview (a path it doesn't make opens it): $path", HomeDashboardStrategy.drawsView(path, running))
        }
        assertTrue(HomeDashboardStrategy.drawsView("media-players", running))
        assertFalse(HomeDashboardStrategy.webOnly("http://192.0.2.10:8123/home/media-players", running))
        assertTrue(HomeDashboardStrategy.drawsView("other-devices", running))
        assertFalse(HomeDashboardStrategy.webOnly("http://192.0.2.10:8123/home/other-devices", running))
        assertTrue(HomeDashboardStrategy.drawsView("areas-lounge", running))
        assertTrue("HA's page going to the overview stays HA's page", HomeDashboardStrategy.webOnly("http://192.0.2.10:8123/home/overview", running, handBack = true))
        assertFalse("a load of it is Vitro's", HomeDashboardStrategy.webOnly("http://192.0.2.10:8123/home/overview", running))
        assertTrue(HomeDashboardStrategy.drawsView(null, JSONObject().put("state", "NOT_RUNNING")))
        // Not known yet (a cold start, before `get_config`): Vitro's, and the generated views go to HA's frontend on
        // their own if they must (#1855: a panel set to /home started on HA's page and never came back).
        for (unknown in listOf(JSONObject(), null)) for (path in listOf(null, "overview", "areas-lounge")) {
            assertTrue("not known yet: $path", HomeDashboardStrategy.drawsView(path, unknown))
            assertFalse("not known yet: a load is Vitro's: $path", HomeDashboardStrategy.webOnly("http://192.0.2.10:8123/home/${path.orEmpty()}", unknown))
        }
        assertTrue("its editor stays HA's", HomeDashboardStrategy.webOnly("http://192.0.2.10:8123/home?edit=1", null))
        assertTrue("HA's page going there stays HA's", HomeDashboardStrategy.webOnly("http://192.0.2.10:8123/home", null, handBack = true))
        assertTrue("a config with no state is a running Home Assistant's: its overview", HomeDashboardStrategy.drawsView(null, JSONObject().put("time_zone", "UTC")))
        // HA's page going to the panel stays there whatever the state, while Vitro draws none of the running panel's views.
        assertTrue(HomeDashboardStrategy.webOnly("http://192.0.2.10:8123/home", JSONObject().put("state", "NOT_RUNNING"), handBack = true))
        assertFalse("recovery mode", HomeDashboardStrategy.drawsView(null, JSONObject().put("state", "RUNNING").put("recovery_mode", true)))
        val base = "http://192.0.2.10:8123"
        assertFalse(HomeDashboardStrategy.webOnly("$base/home/areas-lounge", running))
        assertTrue(HomeDashboardStrategy.webOnly("$base/home?edit=1", running))
        assertFalse("not the Home panel", HomeDashboardStrategy.webOnly("$base/wall-test/living", running))
        assertFalse("starting", HomeDashboardStrategy.webOnly("$base/home", JSONObject().put("state", "NOT_RUNNING")))
    }

    /** `ha-panel-lovelace.ts` `_redirectToHome`: `/home` and the query, on the same origin; Overview's view goes. */
    @Test fun overviewSentToTheHomePanelKeepsOnlyTheQuery() {
        val base = "http://192.0.2.10:8123"
        assertEquals("$base/home", HomeDashboardStrategy.sentHome("$base/lovelace/0"))
        assertEquals("$base/home?external_auth=1", HomeDashboardStrategy.sentHome("$base/?external_auth=1#top"))
        assertEquals("$base/home?more-info-entity-id=light.lounge_lamp", HomeDashboardStrategy.sentHome("$base/lovelace?more-info-entity-id=light.lounge_lamp"))
        assertEquals("https://192.0.2.11:8443/home", HomeDashboardStrategy.sentHome("https://192.0.2.11:8443/lovelace/kitchen"))
        assertEquals(null, HomeDashboardStrategy.sentHome("not a url"))
    }
}
