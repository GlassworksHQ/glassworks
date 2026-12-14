/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a DNS-SD record gives the directory, and which address a call goes to (S1 and tablet runs, #2289). */
class NetworkPanelsTest {
    private val fp = "dS4M-AJLKIrJCdgcI8DEBm_vlMjGxF0pGzYiovPlo0M"
    private fun attrs(a: String? = null) = buildMap<String, String?> {
        put("v", "1"); put("id", "b000000000000002"); put("name", "Kitchen"); put("fp", fp)
        if (a != null) put("a", a)
    }

    @Test fun `the addresses a record names come before the resolved host`() {
        val r = NsdNetworkPanels.record(attrs("10.0.0.40,fd00::40"), "fe80::1", 5060)!!
        assertEquals(listOf("10.0.0.40", "fd00::40"), r.addresses)
        assertEquals("Kitchen", r.name)
    }

    @Test fun `a resolved IPv6 link-local host is never used`() {
        assertNull("nothing else to call", NsdNetworkPanels.record(attrs(), "fe80::5e1:2ff:fe33:4455%wlan0", 5060))
        assertEquals(listOf("10.0.0.40"), NsdNetworkPanels.record(attrs(), "10.0.0.40", 5060)!!.addresses)
        assertEquals("link-local ones in the list go too", listOf("10.0.0.40"),
            NsdNetworkPanels.record(attrs("fe80::1,10.0.0.40"), null, 5060)!!.addresses)
    }

    @Test fun `another version or a missing field is no record`() {
        assertNull(NsdNetworkPanels.record(attrs("10.0.0.40") + ("v" to "2"), null, 5060))
        assertNull(NsdNetworkPanels.record(attrs("10.0.0.40") - "fp", null, 5060))
    }

    @Test fun `a call goes to an IPv4 address first, never a link-local IPv6 one if there's another`() {
        assertEquals("10.0.0.40", Panels.callAddress(listOf("fd00::40", "10.0.0.40")))
        assertEquals("fd00::40", Panels.callAddress(listOf("fe80::1", "fd00::40")))
        assertEquals("sip:gw-panel@[fd00::40]:5060", Panels.uri(Panels.callAddress(listOf("fe80::1", "fd00::40")), 5060))
    }
}
