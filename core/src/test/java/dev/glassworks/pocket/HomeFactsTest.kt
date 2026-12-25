/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals("https://harbour.example:8443", facts(external = "https://harbour.example:8443/").other(local))
        assertEquals("the one someone set comes first", "https://harbour.example", facts(external = "https://harbour.example", cloud = "https://made-up.ui.nabu.casa").other(local))
        assertEquals("https://made-up.ui.nabu.casa", facts(external = "http://harbour.example:8123", cloud = "https://made-up.ui.nabu.casa").other(local))
        assertNull("over plain http not by itself", facts(external = "http://harbour.example:8123").other(local))
        assertNull("one that works at home alone is no way in", facts(external = "https://192.168.1.10:8123").other(local))
        assertNull(facts(external = "not an address").other(local))
    }

    @Test fun signedInFromAwayTheOneAtHomeIsTheOther() {
        val away = "https://harbour.example"
        assertEquals("http://192.168.1.10:8123", facts(external = away, internal = "http://192.168.1.10:8123/").other(away))
        assertEquals(local, facts(internal = local).other(away))
        assertNull(facts(internal = "http://harbour.example:8123").other(away))
    }

    @Test fun aHomeKeepsWhatSomeoneTypedAndFollowsTheRest() {
        val home = Home("a", dashboard = "$local/lovelace/hall")
        val said = HomeFacts("Harbour House", "https://harbour.example", null, null)
        val learnt = said.learntBy(home)
        assertEquals("Harbour House", learnt.name)
        assertEquals(HomeAddress("https://harbour.example", HomeFacts.SOURCE), learnt.other)
        assertEquals(local, learnt.atHome)
        assertEquals("https://harbour.example", learnt.away)
        assertNull("no longer there, no longer kept", HomeFacts(null, null, null, null).learntBy(learnt).other)
        val typed = learnt.copy(other = HomeAddress("http://100.101.102.103:8123", "manual"))
        assertEquals(typed.other, said.learntBy(typed).other)
        val fromAway = Home("b", dashboard = "https://harbour.example/lovelace")
        assertEquals("https://harbour.example", fromAway.away)
        assertNull(fromAway.atHome)
        assertNull("the one it has already", said.learntBy(fromAway).other)
    }
}
