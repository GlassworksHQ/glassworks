/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which of the addresses Home Assistant gives is kept beside the one a home has. */
class HomeFactsTest {
    private val local = "http://homeassistant.local:8123"
    private val config = """{"location_name":" Harbour House ","external_url":"https://harbour.example:8443/","internal_url":"http://192.0.2.10:8123"}"""
    private fun cloud(on: Boolean = true, loggedIn: Boolean = true) =
        JSONObject("""{"logged_in":$loggedIn,"remote_domain":"made-up.ui.nabu.casa","remote_connected":false,"prefs":{"remote_enabled":$on}}""")
    private fun facts(external: String? = null, internal: String? = null, cloud: String? = null) = HomeFacts(null, external, internal, cloud)

    @Test fun readsWhatHomeAssistantAnswers() {
        assertEquals(HomeFacts("Harbour House", "https://harbour.example:8443/", "http://192.0.2.10:8123", "https://made-up.ui.nabu.casa"), HomeFacts.of(JSONObject(config), cloud()))
        val bare = JSONObject("""{"location_name":"","external_url":null,"internal_url":null}""")
        assertEquals("no cloud integration", HomeFacts(null, null, null, null), HomeFacts.of(bare, null))
        assertNull("remote access is off", HomeFacts.of(bare, cloud(on = false)).cloud)
        assertNull(HomeFacts.of(bare, cloud(loggedIn = false)).cloud)
    }

    /** #4224's rule goes on: a token only ever goes over plain http where someone chose that. */
    @Test fun fromAwayOnlyASecureAddress() {
        assertEquals("https://harbour.example:8443", facts(external = "https://harbour.example:8443/").learntBy(Home("a", dashboard = local)).away)
        assertEquals("the one someone set comes first", "https://harbour.example", facts(external = "https://harbour.example", cloud = "https://made-up.ui.nabu.casa").learntBy(Home("a", dashboard = local)).away)
        assertEquals("https://made-up.ui.nabu.casa", facts(external = "http://harbour.example:8123", cloud = "https://made-up.ui.nabu.casa").learntBy(Home("a", dashboard = local)).away)
        assertNull("over plain http not by itself", facts(external = "http://harbour.example:8123").learntBy(Home("a", dashboard = local)).away)
        assertNull("one that works at home alone is no way in", facts(external = "https://192.168.1.10:8123").learntBy(Home("a", dashboard = local)).away)
        assertNull(facts(external = "not an address").learntBy(Home("a", dashboard = local)).away)
    }

    @Test fun signedInFromAwayTheOneAtHomeIsTheOther() {
        val away = "https://harbour.example"
        assertEquals("http://192.168.1.10:8123", facts(external = away, internal = "http://192.168.1.10:8123/").learntBy(Home("a", dashboard = away)).atHome)
        assertEquals(local, facts(internal = local).learntBy(Home("a", dashboard = away)).atHome)
        assertEquals("a name that only the home's own network knows", "http://harbour.lan.example:8123", facts(internal = "http://harbour.lan.example:8123").learntBy(Home("a", dashboard = away)).atHome)
        assertTrue("the one it has already", facts(internal = "$away/").learntBy(Home("a", dashboard = away)).alternatives.isEmpty())
    }

    @Test fun externalAndCloudKeepTheirOrderAndChecksIndependently() {
        val first = "https://harbour.example"
        val second = "https://cloud.example"
        val said = facts(external = "$first/", cloud = second)
        val h = said.learntBy(Home("a", dashboard = local))
        assertEquals(listOf(local, first, second), h.routes.map { it.url })
        assertTrue(h.alternatives.none { it.address.checked })
        val tried = h.copy(alternatives = h.alternatives.map { it.checked(true) }).shift(second, -2)
        assertEquals(tried, said.learntBy(tried))
        val changed = said.copy(external = "https://changed.example").learntBy(tried)
        assertEquals(listOf(second, local, "https://changed.example"), changed.routes.map { it.url })
        assertTrue(changed.routes.first().address.checked)
        assertFalse(changed.routes.last().address.checked)
        assertEquals(listOf(local, first), said.copy(cloud = first).learntBy(h).routes.map { it.url })
        val removed = tried.replaceRoute(tried.routes.first(), null).copy(hiddenSuggestions = setOf(Where.AWAY))
        assertEquals(listOf(local, first), said.learntBy(removed).routes.map { it.url })
        assertEquals(h.routes.map { it.url }, said.learntBy(removed.copy(hiddenSuggestions = emptySet())).routes.map { it.url })
    }

    @Test fun manualAddressesCanCoexistWithSuggestionsAndRestoreThemAfterAnEdit() {
        val manual = manualRoute(Where.AWAY, "https://backup.example", false)
        val advertised = "https://harbour.example"
        val facts = facts(external = advertised)
        val h = facts.learntBy(Home("a", dashboard = local, alternatives = listOf(manual)))
        assertEquals(listOf(local, manual.url, advertised), h.routes.map { it.url })
        assertFalse(h.routes.last().address.checked)
        val typed = manualRoute(Where.AWAY, "https://typed.example", false)
        val edited = h.replaceRoute(h.routes.last(), typed)
        assertEquals(listOf(local, manual.url, typed.url), facts.learntBy(edited).routes.map { it.url })
        val restored = facts.learntBy(edited.copy(hiddenSuggestions = emptySet()))
        assertEquals(listOf(local, manual.url, typed.url, advertised), restored.routes.map { it.url })
        assertFalse(restored.routes.last().address.checked)
        assertEquals(restored, facts.learntBy(restored))
    }

    @Test fun anAccountThatOnlyWorksAtHomeGetsNoAddressForOutside() {
        val said = HomeFacts.of(JSONObject("""{"location_name":"Harbour House","internal_url":null}"""), cloud()) // as Home Assistant leaves it out
        assertTrue(said.localOnly)
        val manual = Home("typed", dashboard = "$local/", alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://harbour.example", "manual", checked = true))))
        val restricted = said.learntBy(manual)
        assertTrue(restricted.localOnly)
        assertEquals(manual.away, restricted.away)
        assertFalse(restricted.alternatives.single().address.checked)
        assertNull(said.learntBy(Home("a", dashboard = local)).away)
        val before = Home("a", dashboard = "$local/", alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://harbour.example", HomeFacts.SOURCE))))
        assertTrue("nor keeps one from before", said.learntBy(before).alternatives.isEmpty())
        assertFalse(HomeFacts.of(JSONObject(config), null).localOnly)
    }

    @Test fun aNameThatHomeAssistantCallsInternalIsTheOneAtHome() {
        val name = "https://ha.example.com"
        val home = Home("a", dashboard = "$name/lovelace")
        assertEquals("by its look it's from anywhere", Where.AWAY, home.where)
        val learnt = HomeFacts(null, "https://harbour.example", name, null).learntBy(home)
        assertEquals(name, learnt.atHome)
        assertEquals("https://harbour.example", learnt.away)
        val both = HomeFacts(null, name, name, null).learntBy(home)
        assertEquals("one for both works from anywhere", name, both.away)
        assertNull(both.atHome)
        val typed = home.copy(alternatives = listOf(HomeRoute(Where.AT_HOME, HomeAddress("http://192.168.1.10:8123", "manual"))))
        assertEquals("nothing swaps under what someone typed", name, HomeFacts(null, null, name, null).learntBy(typed).away)
    }

    /** After a restart of Home Assistant its cloud integration takes a while. */
    @Test fun aKnownCloudAddressOutlastsACloudThatIsNotUpYet() {
        fun of(state: String, vararg components: String) = HomeFacts.of(JSONObject().put("external_url", JSONObject.NULL).put("state", state).put("components", org.json.JSONArray(components.toList())), null)
        val home = Home("a", dashboard = "$local/", alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://made-up.ui.nabu.casa", HomeFacts.SOURCE, checked = true))))
        assertEquals(home.alternatives, of("STARTING").learntBy(home).alternatives)
        assertEquals(home.alternatives, of("RUNNING", "cloud").learntBy(home).alternatives)
        assertTrue("there's no cloud at all", of("RUNNING", "light").learntBy(home).alternatives.isEmpty())
        val off = HomeFacts.of(JSONObject("""{"external_url":null,"state":"RUNNING","components":["cloud"]}"""), cloud(on = false))
        assertTrue("someone turned it off", off.learntBy(home).alternatives.isEmpty())
    }

    @Test fun anAddressSaidAgainStaysChecked() {
        val said = HomeFacts(null, "https://harbour.example/", null, null)
        val home = Home("a", dashboard = "$local/", alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://harbour.example", HomeFacts.SOURCE, checked = true))))
        assertEquals(home.alternatives, said.learntBy(home).alternatives)
        assertFalse("another one isn't", HomeFacts(null, "https://new.example", null, null).learntBy(home).alternatives.single().address.checked)
    }

    @Test fun someSignInsOnlyWorkWhereTheyWereMade() {
        for (local in listOf(local, "http://192.168.1.10:8123", "http://10.0.0.2:8123", "http://[fd00::10]:8123", "https://harbour.example", "http://127.0.0.1:8123"))
            assertNull(local, HomeFacts.boundTo("$local/glassworks/"))
        for (bound in listOf("http://100.101.102.103:8123", "http://203.0.113.7:8123", "http://[2001:db8::10]:8123")) assertEquals(bound, HomeFacts.boundTo("$bound/glassworks/"))
    }

    @Test fun aProofIsTheWholeOfWhatAHomeAssistantSaysOfItself() {
        val said = """{"latitude":52.5,"longitude":13,"location_name":"Harbour House","time_zone":"Europe/Berlin","version":"2026.12.0","components":["api"]}"""
        val mark = HomeProof.mark(said)!!
        assertEquals(HomeProof.Mark(52.5, 13.0, "Harbour House", "Europe/Berlin", "2026.12.0"), mark)
        assertEquals("a number is a number", mark, HomeProof.mark(said.replace("13,", "13.0,")))
        for (other in listOf("52.5" to "52.6", "13," to "14,", "Harbour House" to "Cabin", "Berlin" to "Paris")) assertNotEquals(mark, HomeProof.mark(said.replace(other.first, other.second)))
        for (none in listOf("", "{}", "[]", "OK", said.replace("\"latitude\"", "\"lat\""))) assertNull(none, HomeProof.mark(none))
    }

    @Test fun aHomeKeepsWhatSomeoneTypedAndFollowsTheRest() {
        val home = Home("a", dashboard = "$local/lovelace/hall")
        val said = HomeFacts("Harbour House", "https://harbour.example", null, null)
        val learnt = said.learntBy(home)
        assertEquals("Harbour House", learnt.name)
        assertEquals(HomeAddress("https://harbour.example", HomeFacts.SOURCE), learnt.alternatives.single().address)
        assertEquals(local, learnt.atHome)
        assertEquals("https://harbour.example", learnt.away)
        assertTrue("no longer there, no longer kept", HomeFacts(null, null, null, null).learntBy(learnt).alternatives.isEmpty())
        val typed = learnt.replaceRoute(learnt.alternatives.single(), HomeRoute(Where.AWAY, HomeAddress("http://100.101.102.103:8123", "manual")))
        assertEquals(setOf(Where.AWAY), typed.hiddenSuggestions)
        assertEquals(typed.alternatives, said.learntBy(typed).alternatives)
        val fromAway = Home("b", dashboard = "https://harbour.example/lovelace")
        assertEquals("https://harbour.example", fromAway.away)
        assertNull(fromAway.atHome)
        assertTrue("the one it has already", said.learntBy(fromAway).alternatives.isEmpty())
    }
}
