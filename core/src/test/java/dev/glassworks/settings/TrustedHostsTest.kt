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
        assertEquals(listOf("192.0.2.20", "192.0.2.21", "nas"), TrustedHosts.parse("192.0.2.20, 192.0.2.21;nas 192.0.2.20"))
        assertEquals(emptyList<String>(), TrustedHosts.parse("  "))
    }

    @Test fun whatIsNoAddressIsRefused() {
        for (typed in listOf("http://", "a:b:c", "192.0.2.20, <camera>", "-x")) assertNull(typed, TrustedHosts.parse(typed))
    }

    /** A version before this one saved anything: what it holds of hosts counts now. */
    @Test fun whatWasSavedBeforeCountsToo() = assertEquals(listOf("192.0.2.20", "nas"), TrustedHosts.saved("http://192.0.2.20:8080, <x>, nas"))
}
