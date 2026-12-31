/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The dashboard setup shows as the default is the one that opens. Vitro starts by the same rule: the person's choice, else the
 * system's, and Home for one that isn't there for them.
 */
class HomeDashboardsTest {
    private val asked = mutableListOf<String?>()
    private val panels = JSONObject("""{"home":{"component_name":"home"},"lovelace":{"component_name":"lovelace","config":null},"map":{"component_name":"map"},
        "attic":{"component_name":"lovelace","title":"Attic"},"upstairs":{"component_name":"lovelace","title":"Upstairs"},"garage":{"component_name":"lovelace","title":"Garage","require_admin":true}}""")

    private fun of(user: String? = null, system: String? = null, admin: Boolean = false, panels: JSONObject = this.panels) =
        HomeDashboards(JSONObject().put("id", "alex").put("is_admin", admin), panels, HomeScreen(960, 480)) { m ->
            when (m.getString("type")) {
                "frontend/get_user_data" -> user
                "frontend/get_system_data" -> system
                "lovelace/config" -> {
                    asked += m.opt("url_path") as? String
                    return@HomeDashboards JSONObject("""{"views":[{"cards":[{"type":"map"}]}]}""")
                }
                "config/area_registry/list" -> return@HomeDashboards JSONArray("""[{"area_id":"k","name":"Kitchen"}]""")
                else -> null
            }.let { JSONObject().put("value", it?.let { panel -> JSONObject().put("default_panel", panel) } ?: JSONObject.NULL) }
        }
    private val overview get() = JSONObject(panels.toString()).apply { getJSONObject("lovelace").put("config", JSONObject().put("mode", "storage")) }

    @Test fun thePersonsChoiceComesFirst() = assertEquals("attic", of(user = "attic", system = "upstairs").default)
    @Test fun thenTheSystems() = assertEquals("upstairs", of(system = "upstairs").default)
    @Test fun nobodyChose() = assertEquals("home", of().default)
    @Test fun aBlankChoiceIsNone() = assertEquals(listOf("upstairs", "home"), listOf(of(user = " ", system = "upstairs").default, of(user = "", system = " ").default))
    @Test fun aDeletedOneIsHome() = assertEquals("home", of(user = "cellar").default)
    @Test fun aDeletedOneOfTheSystemsIsHome() = assertEquals("home", of(system = "cellar").default)
    /** As Home Assistant has it: a choice that's gone doesn't pass on to the system's. */
    @Test fun aDeletedOneIsHomeWhateverTheSystemsIs() = assertEquals("home", of(user = "cellar", system = "upstairs").default)
    @Test fun anAdminsOneIsHomeForOthers() = assertEquals("home", of(user = "garage").default)
    @Test fun anAdminsOneIsThereForAnAdmin() = assertEquals("garage", of(user = "garage", admin = true).default)
    @Test fun anOverviewNobodyMadeIsHome() = assertEquals("home", of(user = "lovelace").default)
    @Test fun anOverviewOfTheirOwnOpens() = assertEquals("lovelace", of(user = "lovelace", panels = overview).default)
    @Test fun anOverviewOfTheirOwnOpensOnlyWhenChosen() = assertEquals("home", of(panels = overview).default)
    @Test fun withoutAHomeItIsTheOverview() = assertEquals("lovelace", of(user = "cellar", panels = JSONObject(panels.toString()).apply { remove("home") }).default)

    @Test fun aPageThatIsNoDashboardHasItsOwnName() {
        val own = JSONObject(panels.toString()).put("energy", JSONObject("""{"component_name":"energy","title":"energy"}""")).put("media-browser", JSONObject("""{"component_name":"media-browser","title":"media_browser"}"""))
            .put("solar", JSONObject("""{"component_name":"custom","title":"solar roof"}""")).put("nameless", JSONObject("""{"component_name":"custom","title":null}"""))
        val all = of(user = "energy", panels = own)
        assertEquals("energy" to "Energy", all.default to all.title(all.default))
        assertEquals(listOf("Media browser", "solar roof", "nameless", "Attic"), listOf("media-browser", "solar", "nameless", "attic").map(all::title))
        assertEquals("words of the translations, and one for admins", listOf("", "", ""), listOf("home", "lovelace", "garage").map(all::title))
    }

    /** The picture is of that one, and of no other. */
    @Test fun thePictureIsOfTheOneThatOpens() {
        fun picture(d: HomeDashboards) = d.outline(d.default).items.map { it.kind }.also { asked.add("|") }
        assertEquals(listOf(DashboardOutline.Kind.PICTURE), picture(of(user = "attic", system = "upstairs")))
        assertEquals(listOf(DashboardOutline.Kind.PICTURE), picture(of(user = "lovelace", panels = overview)))
        assertEquals("Home by its rooms", listOf(DashboardOutline.Kind.HEADING, DashboardOutline.Kind.ROOM), picture(of(user = "garage")))
        assertEquals(listOf("attic", "|", null, "|", "|"), asked)
        val map = of(user = "map")
        assertEquals("map", map.default)
        assertSame("a page that's no dashboard", DashboardOutline.STAND_IN, map.outline(map.default))
    }
}
