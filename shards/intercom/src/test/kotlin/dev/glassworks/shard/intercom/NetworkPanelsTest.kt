/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun `a panel with many addresses and a long name still fits every TXT string`() {
        val many = (1..8).map { "10.0.$it.200" } + (1..4).map { "fd12:3456:789a:bcde:1234:5678:9abc:de0$it" } + "fe80::1"
        val name = "😀".repeat(64) // 256 bytes of UTF-8
        val txt = NsdNetworkPanels.txt(PeerRecord("b000000000000002", name, many, 5060, fp))
        for ((k, v) in txt) assertTrue("$k is ${k.length + 1 + v.toByteArray().size} bytes", k.length + 1 + v.toByteArray().size <= NsdNetworkPanels.TXT_MAX)
        assertEquals("two IPv4 and one IPv6, never link-local", "10.0.1.200,10.0.2.200,fd12:3456:789a:bcde:1234:5678:9abc:de01", txt["a"])
        assertEquals("whole emoji, not halves", 62, txt.getValue("name").codePointCount(0, txt.getValue("name").length))
        // And what another panel reads back from it.
        val back = NsdNetworkPanels.record(txt, "fe80::1", 5060)!!
        assertEquals(listOf("10.0.1.200", "10.0.2.200", "fd12:3456:789a:bcde:1234:5678:9abc:de01"), back.addresses)
        assertTrue("its name cut to whole emoji", back.name.isNotEmpty() && back.name.codePoints().allMatch { it == 0x1F600 })
    }

    @Test fun `an IPv6-only LAN with global addresses still finds and calls its panels`() {
        val dir = PanelDirectory({ "a000000000000001" })
        dir.own(listOf("2001:db8:1:2::30", "fe80::30"))
        // Kitchen, on the same /64, announces a global address only.
        val r = NsdNetworkPanels.record(attrs("2001:db8:1:2::40"), "fe80::40", 5060)!!
        assertEquals(listOf("2001:db8:1:2::40"), r.addresses)
        dir.network(listOf(r))
        val kitchen = dir.entries().single()
        assertEquals(listOf("2001:db8:1:2::40"), kitchen.addresses)
        assertEquals("sip:gw-panel@[2001:db8:1:2::40]:5060", Panels.uri(Panels.callAddress(kitchen.addresses), 5060))
        // A call from it comes from that address: accepted. One from another network's global address isn't local.
        assertTrue(dir.from("b000000000000002", "2001:db8:1:2::40"))
        assertTrue(!dir.local("2001:db8:9:9::40"))
        // A ULA-only LAN needs nothing of the sort.
        assertTrue(PanelDirectory.isLocal("fd00::40"))
    }

    @Test fun `panel call details that don't parse still make a panel call, which then has no proof`() {
        assertNull("a server call has none", NativeBaresip.panelCall(null))
        val junk = NativeBaresip.panelCall("garbage")!!
        assertEquals("garbage", junk.source)
        assertNull(junk.header)
        assertNull(junk.fingerprint)
        assertNull(NativeBaresip.panelCall("10.0.0.40		")!!.header)
    }

    @Test fun `the same address however it's written, and a removed panel stays out however it's found`() {
        assertTrue(PanelDirectory.same("2001:DB8:0:0::40", "2001:db8::40"))
        assertTrue(!PanelDirectory.same("10.0.0.40", "10.0.0.41"))
        val dir = PanelDirectory({ "a000000000000001" })
        dir.network(listOf(PeerRecord("b000000000000002", "Kitchen", listOf("fd00::40"), 5060, fp)))
        assertTrue(dir.from("b000000000000002", "FD00:0::40"))
        dir.revoked(setOf("b000000000000002"))
        assertTrue(dir.entries().isEmpty())
        assertNull(dir.trustedFp("b000000000000002"))
        assertTrue(!dir.from("b000000000000002", "fd00::40"))
    }
}
