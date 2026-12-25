/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAddressTest {
    private fun tried(typed: String) = HomeAddress.candidates(typed)

    @Test fun aNameOrAnAddressAtHomeGetsHomeAssistantsPort() {
        assertEquals(listOf("http://homeassistant.local:8123", "https://homeassistant.local:8123", "http://homeassistant.local"), tried("homeassistant.local"))
        assertEquals("http://192.0.2.10:8123", tried(" 192.0.2.10 ").first())
        assertEquals(listOf("http://192.0.2.10:8124", "https://192.0.2.10:8124"), tried("192.0.2.10:8124"))
        assertEquals("http://homeassistant:8123", tried("homeassistant").first())
    }

    @Test fun aNameOnTheInternetIsNeverTriedInTheOpen() {
        assertEquals(listOf("https://home.example.com", "https://home.example.com:8123"), tried("home.example.com"))
        assertEquals(listOf("https://home.example.com:4443"), tried("home.example.com:4443"))
        assertTrue(tried("home.example.com/lovelace/0").all { it.startsWith("https://") })
        assertEquals("unless someone typed it", listOf("http://home.example.com", "http://home.example.com:8123"), tried("http://home.example.com"))
    }

    @Test fun whatWasTypedInFullIsTriedFirst() {
        assertEquals(listOf("https://home.example.com", "https://home.example.com:8123"), tried("HTTPS://Home.Example.com/"))
        assertEquals(listOf("http://192.0.2.10:8123"), tried("http://192.0.2.10:8123/lovelace/0"))
    }

    @Test fun whatIsNoAddressIsNotTried() {
        for (t in listOf("", "  ", "my home", "ftp://192.0.2.10", "http://", "192.0.2.10:99999")) assertEquals(t, emptyList<String>(), tried(t))
    }

    @Test fun atHome() {
        assertTrue(listOf("192.0.2.10", "ha.lan", "homeassistant", "[2001:db8::1]").all(HomeAddress::atHome))
        assertFalse(HomeAddress.atHome("home.example.com"))
        assertEquals("homeassistant.local", HomeAddress.shown("http://homeassistant.local:8123"))
    }
}
