/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypedAddressTest {
    private fun tried(typed: String) = TypedAddress.candidates(typed)

    @Test fun aServerAddressIsCheckedBeforeAnyCandidateCanBeProbed() {
        for (server in listOf("homeassistant.local", "192.0.2.10:8123", "https://homeassistant.local", "http://[2001:db8::1]:8123")) {
            assertTrue(TypedAddress.serverCandidates(server).isNotEmpty())
            assertEquals(tried(server), TypedAddress.serverCandidates(" $server/ "))
            for (tail in listOf("/lovelace/0", "/ha", "/ha/", "/%68a", "/./", "//", "?next=/ha", "/#panel", "?", "#")) {
                assertEquals(server, TypedAddress.serverPart(" $server$tail "))
                assertTrue(TypedAddress.serverCandidates(server + tail).isEmpty())
            }
        }
        assertEquals("https://homeassistant.local", TypedAddress.serverPart("https://guest@homeassistant.local/lovelace/0"))
        assertEquals("homeassistant.local", TypedAddress.serverPart("homeassistant.local?next=https://homeassistant.local"))
        assertEquals(null, TypedAddress.serverPart("ftp://homeassistant.local/ha"))
    }

    @Test fun aNameOrAnAddressAtHomeGetsHomeAssistantsPort() {
        assertEquals(listOf("http://homeassistant.local:8123", "https://homeassistant.local:8123", "http://homeassistant.local"), tried("homeassistant.local"))
        assertEquals("http://192.168.1.20:8123", tried(" 192.168.1.20 ").first())
        assertEquals(listOf("http://10.0.0.5:8124", "https://10.0.0.5:8124"), tried("10.0.0.5:8124"))
        assertEquals("http://homeassistant:8123", tried("homeassistant").first())
    }

    @Test fun aNameOnTheInternetIsNeverTriedInTheOpen() {
        assertEquals(listOf("https://home.example.com", "https://home.example.com:8123"), tried("home.example.com"))
        assertEquals(listOf("https://home.example.com:4443"), tried("home.example.com:4443"))
        for (t in listOf("home.example.com/lovelace/0", "203.0.113.5", "203.0.113.5:8123", "[2001:db8::1]")) {
            assertTrue(t, tried(t).isNotEmpty() && tried(t).all { it.startsWith("https://") })
        }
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
        for (h in listOf("192.168.1.20", "10.0.0.5", "172.16.0.1", "169.254.1.1", "100.64.0.1", "127.0.0.1", "[fd00::1]", "[fe80::1]", "[::1]", "ha.lan", "homeassistant")) {
            assertTrue(h, TypedAddress.atHome(h))
        }
        for (h in listOf("home.example.com", "192.0.2.10", "198.51.100.7", "203.0.113.5", "172.32.0.1", "100.128.0.1", "[2001:db8::1]", "[::ffff:203.0.113.5]")) {
            assertFalse(h, TypedAddress.atHome(h))
        }
        assertTrue(TypedAddress.localName("http://homeassistant.local:8123"))
        assertFalse(TypedAddress.localName("https://local.example.com"))
        assertEquals("homeassistant.local", TypedAddress.shown("http://homeassistant.local:8123"))
    }
}
