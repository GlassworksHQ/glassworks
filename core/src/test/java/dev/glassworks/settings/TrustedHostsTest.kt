/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Trusted HTTP addresses: of what people type, the host is what Gecko and TrustedPages compare. */
class TrustedHostsTest {
    @Test fun aWholeAddressGivesItsHost() {
        assertEquals(listOf("192.0.2.20"), TrustedHosts.parse("http://192.0.2.20:8080"))
        assertEquals(listOf("camera.local"), TrustedHosts.parse(" https://user:pw@camera.local:8554/stream?x=1#y "))
        assertEquals(listOf("[2001:db8::1]"), TrustedHosts.parse("http://[2001:db8::1]:8080/"))
        assertEquals("as Gecko writes them, which compares letter by letter", listOf("nas.local", "[2001:db8::1]", "[2001:db8:0:1::]", "[::1]", "[1:2:3:4:5:6:0:8]"),
            TrustedHosts.parse("NAS.local, http://[2001:0DB8:0:0:0:0:0:1]/, [2001:db8:0:1:0:0:0:0] [0:0:0:0:0:0:0:1] [1:2:3:4:5:6:0:8]"))
        assertEquals(listOf("192.0.2.20", "192.0.2.21", "nas"), TrustedHosts.parse("192.0.2.20, 192.0.2.21;nas 192.0.2.20"))
        assertEquals(emptyList<String>(), TrustedHosts.parse("  "))
    }

    @Test fun whatIsNoAddressIsRefused() {
        for (typed in listOf("http://", "a:b:c", "192.0.2.20, <camera>", "-x", "[1::2::3]", "[12345::]")) assertNull(typed, TrustedHosts.parse(typed))
    }

    /** A version before this one saved anything, and trusted only hosts: an update trusts nothing more. */
    @Test fun whatWasSavedBeforeCountsAsItDid() {
        assertEquals(listOf("nas", "192.0.2.21", "[2001:db8::1]"), TrustedHosts.saved("http://192.0.2.20:8080, <x>, nas,192.0.2.21 , [2001:db8::1]"))
        for (old in listOf("http://192.0.2.20:8080", "192.0.2.20:8080", "a;b", "a b", "user:pw@cam.local", "")) assertEquals(old, emptyList<String>(), TrustedHosts.saved(old))
        val typed = TrustedHosts.parse("a;b http://NAS.local:8080")!!
        assertEquals("what this one saves counts as it is", typed, TrustedHosts.saved(typed.joinToString(", ")))
    }
}
