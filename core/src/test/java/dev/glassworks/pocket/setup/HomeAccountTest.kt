/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.dashboard.HomeLook
import dev.glassworks.dashboard.HomeScreen
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the setup asks Home Assistant for once someone is signed in, and what it makes of the answers. */
class HomeAccountTest {
    private fun panel(title: String, admin: Boolean = false, kind: String = "lovelace", show: Boolean = true) =
        JSONObject().put("title", title).put("component_name", kind).put("require_admin", admin).put("show_in_sidebar", show)

    private val panels = JSONObject().put("lovelace", panel("states")).put("upstairs", panel("Upstairs")).put("attic", panel("Attic"))
        .put("garage", panel("Garage", admin = true)).put("secret", panel("Secret", show = false)).put("map", panel("map", kind = "map"))

    private fun answers(vararg more: Pair<String, Any?>) = mapOf(
        "auth/current_user" to JSONObject().put("name", "Alex Example").put("is_admin", false),
        "get_config" to JSONObject().put("location_name", "Maple Street"),
        "get_panels" to panels,
        "lovelace/config upstairs" to JSONObject("""{"views":[{"cards":[{"type":"light","entity":"light.bedside"}]},{"title":"Two"}]}"""),
    ) + more

    private fun ask(ha: HaAnswers) = HomeAccount.ask("http://192.0.2.10:8123", "made-up", HomeScreen(400, 800)) { ha }

    @Test fun theDefaultComesFirstAndTheRestByName() {
        val ha = HaAnswers(answers())
        val a = ask(ha)!!
        assertEquals("Alex", a.firstName)
        assertEquals("Maple Street", a.homeName)
        assertEquals(listOf(null, "attic", "upstairs"), a.dashboards.map { it.path })
        assertEquals(listOf(true, false, false), a.dashboards.map { it.default })
        assertEquals("Home Assistant's own name for it is a word of its translations", listOf("", "Attic", "Upstairs"), a.dashboards.map { it.title })
        assertSame("no config to read: made up as it goes", DashboardOutline.STAND_IN, a.dashboards[0].outline)
        assertEquals(2, a.dashboards[2].outline.views)
        assertTrue(ha.closed)
        assertFalse("states are never asked for", ha.asked.any { "state" in it.getString("type") })
    }

    @Test fun aDefaultSomeoneChoseIsNotThereTwice() {
        val a = ask(HaAnswers(answers("frontend/get_user_data core" to JSONObject().put("value", JSONObject().put("default_panel", "upstairs")))))!!
        assertEquals("by its own path: the bare address is the Overview to Vitro", listOf("upstairs", "attic"), a.dashboards.map { it.path })
        assertEquals("Upstairs", a.dashboards[0].title)
    }

    @Test fun aDefaultThatIsNoDashboardHasItsOwnName() {
        val a = ask(HaAnswers(answers("frontend/get_user_data core" to JSONObject().put("value", JSONObject().put("default_panel", "map")))))!!
        assertEquals("the map opens, and isn't one to pick otherwise", listOf("map" to "Map", "attic" to "Attic", "upstairs" to "Upstairs"), a.dashboards.map { it.at to it.title })
        assertEquals("Map", SetupScenes.titleOf(a.dashboards[0]))
    }

    /** Home Assistant opens its Home for a panel that's gone, that they may not see, or an Overview nobody made. */
    @Test fun aDefaultThatIsNotThereForThemIsHome() {
        val own = JSONObject(panels.toString()).put("home", panel("home", kind = "home"))
        fun opens(user: String?, system: String?, p: JSONObject = own) = ask(HaAnswers(answers("get_panels" to p) + listOf("user" to user, "system" to system).mapNotNull { (who, what) ->
            what?.let { "frontend/get_${who}_data core" to JSONObject().put("value", JSONObject().put("default_panel", it)) } }))!!.dashboards.first().at
        assertEquals(listOf("home", "attic", "attic", "upstairs"), listOf(opens(null, null), opens("attic", "upstairs"), opens("attic", null), opens(null, "upstairs")))
        assertEquals(listOf("home", "home", "home"), listOf(opens("gone", null), opens("garage", null), opens("lovelace", null)))
        val made = JSONObject(own.toString()).apply { getJSONObject("lovelace").put("config", JSONObject().put("mode", "storage")) }
        assertEquals("lovelace", opens("lovelace", null, made))
        assertEquals("a Home Assistant without a Home", "lovelace", opens(null, null, panels))
    }

    @Test fun homeIsDrawnByItsRooms() {
        val own = JSONObject(panels.toString()).put("home", panel("home", kind = "home"))
        val ha = HaAnswers(answers("get_panels" to own, "config/area_registry/list" to org.json.JSONArray("""[{"area_id":"k","name":"Kitchen"}]""")))
        assertEquals(listOf("", "Kitchen"), ask(ha)!!.dashboards[0].outline.items.map { it.name })
        assertFalse("states are never asked for", ha.asked.any { "state" in it.getString("type") })
    }

    @Test fun homeAssistantsOwnHomeOpensWhereNobodyChose() {
        val own = JSONObject(panels.toString()).put("home", panel("home", kind = "home"))
        fun paths(p: JSONObject) = ask(HaAnswers(answers("get_panels" to p)))!!.dashboards.map { it.path to it.at }
        assertEquals(listOf(null to "home", "attic" to "attic", "upstairs" to "upstairs"), paths(own))
        own.getJSONObject("lovelace").put("config", JSONObject().put("mode", "storage"))
        assertEquals("the Overview is one more once it's someone's own", listOf(null to "home", "lovelace" to "lovelace"), paths(own).take(2))
    }

    @Test fun anAdministratorSeesTheirsToo() {
        val a = ask(HaAnswers(answers("auth/current_user" to JSONObject().put("name", "Alex").put("is_admin", true))))!!
        assertTrue("garage" in a.dashboards.map { it.path })
    }

    @Test fun aHomeAssistantThatSaysLittleStillOpens() {
        val a = ask(HaAnswers(mapOf("auth/current_user" to JSONObject())))!!
        assertEquals("", a.firstName)
        assertEquals(1, a.dashboards.size)
        assertNull(ask(HaAnswers(answers(), auth = "auth_invalid")))
        assertNull(HomeAccount.ask("http://192.0.2.10:8123", "made-up", HomeScreen(400, 800)) { throw java.io.IOException("gone") })
    }

    // ---- its colors

    @Test fun theThemeSomeoneChoseGivesTheGlow() {
        val themes = JSONObject("""{"default_theme":"default","themes":{"Sunset":{"primary-color":"#f59e5b","accent-color":"var(--my-teal)","my-teal":"rgb(45, 212, 191)",
            "modes":{"dark":{"primary-background-color":"#101010"},"light":{"primary-background-color":"#fefefe"}}},
            "Plain":{"primary-color":"#123456"},"Night":{"modes":{"dark":{}}}}}""")
        val look = HomeLook.of(themes, JSONObject().put("theme", "Sunset"), night = true)
        assertEquals(0xFFF59E5B.toInt(), look.primary)
        assertEquals(0xFF2DD4BF.toInt(), look.accent)
        val mixed = JSONObject("""{"default_theme":"M","themes":{"M":{"accent-color":"VaR(--Teal)","Teal":"RGB(45,212,191)"}}}""")
        assertEquals(look.accent, HomeLook.of(mixed, null, true).accent)
        assertEquals(0xFF101010.toInt(), look.page)
        assertEquals("their own choice over the phone's", 0xFFFEFEFE.toInt(), HomeLook.of(themes, JSONObject().put("theme", "Sunset").put("dark", false), night = true).page)
        fun dark(theme: String, wants: Boolean) = HomeLook.of(themes, JSONObject().put("theme", theme).put("dark", wants), night = wants).dark
        assertEquals("a theme with no modes is light, one with one is in it", listOf(false, true), listOf(dark("Plain", true), dark("Night", false)))
        assertEquals("a loop ends", HomeLook.of(null, null, true).primary, HomeLook.of(JSONObject("""{"default_theme":"L","themes":{"L":{"primary-color":"var(--primary-color)"}}}"""), null, true).primary)
        assertNull("no picture is read as a color", HomeLook.parse("url(/local/me.jpg)"))

        // accentChosen provenance: untouched HA is false, profile accent and theme accent-color are true, partial theme allows profile accent.
        assertEquals(false, HomeLook.of(null, null, true).accentChosen)
        assertEquals(false, HomeLook.of(null, JSONObject().put("primaryColor", "#2e9e5b"), true).accentChosen)
        assertEquals(true, HomeLook.of(null, JSONObject().put("primaryColor", "#2e9e5b").put("accentColor", "#ff9800"), true).accentChosen)
        assertEquals(true, HomeLook.of(null, JSONObject().put("primaryColor", "#2e9e5b").put("accentColor", "#2e9e5b"), true).accentChosen)
        assertEquals(true, look.accentChosen)
        assertEquals(false, HomeLook.of(themes, JSONObject().put("theme", "Plain"), true).accentChosen)
        val partialWithProfile = HomeLook.of(themes, JSONObject().put("theme", "Plain").put("accentColor", "#7c3aed"), true)
        assertEquals(0xFF123456.toInt(), partialWithProfile.primary)
        assertEquals(0xFF7C3AED.toInt(), partialWithProfile.accent)
        assertEquals(true, partialWithProfile.accentChosen)
    }

    @Test fun parseAcceptsCssNamedAndFunctionalColorsAndRejectsTransparent() {
        assertEquals(0xFFFF0000.toInt(), HomeLook.parse("red"))
        assertEquals(0xFF663399.toInt(), HomeLook.parse("rebeccapurple"))
        assertEquals(0xFFFF9800.toInt(), HomeLook.parse("rgb(255 152 0)"))
        assertEquals(0xFF4095BF.toInt(), HomeLook.parse("hsl(200 50% 50%)"))
        assertEquals(0xFFFF0000.toInt(), HomeLook.parse("#f00f"))
        assertNull(HomeLook.parse("transparent"))
        assertNull(HomeLook.parse("rgba(0, 0, 0, 0)"))
        assertNull(HomeLook.parse("linear-gradient(red, blue)"))

        val named = HomeLook.of(
            JSONObject("""{"default_theme":"Red","themes":{"Red":{"accent-color":"red"}}}"""),
            null,
            night = true,
        )
        assertEquals(0xFFFF0000.toInt(), named.accent)
        assertEquals(true, named.accentChosen)
    }

    @Test fun primaryVarResolvesProfilePrimaryAndHaColorPrimary40Palette() {
        // Light stock header defaults to var(--primary-color), so profile primaryColor colors both primary and header.
        val profileLight = HomeLook.of(null, JSONObject().put("primaryColor", "#2e9e5b"), night = false)
        assertEquals(0xFF2E9E5B.toInt(), profileLight.primary)
        assertEquals(0xFF2E9E5B.toInt(), profileLight.header)

        // Theme referencing var(--primary-color) in header and card resolves to profile primary when profile applies.
        val refs = JSONObject("""{"default_theme":"Refs","themes":{"Refs":{"app-header-background-color":"var(--primary-color)","card-background-color":"var(--primary-color)"}}}""")
        val withProfile = HomeLook.of(refs, JSONObject().put("primaryColor", "#2e9e5b"), night = true)
        assertEquals(0xFF2E9E5B.toInt(), withProfile.primary)
        assertEquals(0xFF2E9E5B.toInt(), withProfile.header)
        assertEquals(0xFF2E9E5B.toInt(), withProfile.card)

        // Theme setting only ha-color-primary-40 gives that color as primary (upstream: primary-color = var(--ha-color-primary-40)) and in header/card refs.
        val paletteOnly = JSONObject("""{"default_theme":"Pal","themes":{"Pal":{"ha-color-primary-40":"#2e9e5b","ha-card-background":"var(--primary-color)","modes":{"light":{},"dark":{"app-header-background-color":"var(--primary-color)"}}}}}""")
        val palLight = HomeLook.of(paletteOnly, null, night = false)
        assertEquals(0xFF2E9E5B.toInt(), palLight.primary)
        assertEquals(0xFF2E9E5B.toInt(), palLight.header)
        assertEquals(0xFF2E9E5B.toInt(), palLight.card)
        val palDark = HomeLook.of(paletteOnly, null, night = true)
        assertEquals(0xFF2E9E5B.toInt(), palDark.primary)
        assertEquals(0xFF2E9E5B.toInt(), palDark.header)
        assertEquals(0xFF2E9E5B.toInt(), palDark.card)
    }
}
