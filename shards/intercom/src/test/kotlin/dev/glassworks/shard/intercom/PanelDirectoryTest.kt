/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import dev.glassworks.shard.intercom.PanelDirectory.Found
import dev.glassworks.shard.intercom.PanelDirectory.Via
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The panels found, merged by id: paired keys first, then Home Assistant's, then this network's; local addresses only. */
class PanelDirectoryTest {
    private val me = Identity.newId()
    private val kitchen = TestIdentity()
    private val hall = TestIdentity()
    private val logs = ArrayList<String>()
    private val dir = PanelDirectory({ me }, { logs += it })

    private fun rec(i: PanelIdentity, name: String, vararg addrs: String, fp: String = i.fingerprint) =
        PeerRecord(i.id, name, addrs.toList(), 5060, fp)

    @Test fun `a record survives its own format, and junk doesn't parse`() {
        val r = rec(kitchen, "Kitchen panel", "192.0.2.21", "fd00::21")
        assertEquals(r, PeerRecord.parse(r.format()))
        assertTrue(r.format().length <= 255)
        assertNull(PeerRecord.parse("photos-peer/v1 something else"))
        assertNull(PeerRecord.parse("intercom-peer/v2 ${kitchen.id} K 192.0.2.21 5060 ${kitchen.fingerprint}"))
        assertNull(PeerRecord.parse("intercom-peer/v1 nothex K 192.0.2.21 5060 ${kitchen.fingerprint}"))
    }

    @Test fun `the published value always fits Home Assistant's 255 characters`() {
        // The worst case: a long name in a script that percent-encodes to 9 characters a letter, two IPv4 addresses,
        // several long IPv6 ones (only one, not link-local, is published).
        val worst = PeerRecord(
            kitchen.id, "Küche-Обеденная-キッチン-".repeat(4),
            listOf("255.255.255.255", "254.254.254.254", "10.255.255.254",
                "fe80::ffff:ffff:ffff:ffff", "fd12:3456:789a:bcde:ffff:ffff:ffff:ffff", "fd12:3456:789a:bcde:eeee:eeee:eeee:eeee"),
            65535, kitchen.fingerprint,
        )
        val text = worst.format()
        assertTrue(text.length.toString(), text.length <= PeerRecord.MAX)
        val back = PeerRecord.parse(text)!!
        assertEquals(listOf("255.255.255.255", "254.254.254.254", "fd12:3456:789a:bcde:ffff:ffff:ffff:ffff"), back.addresses)
        assertTrue("the name is shortened, not dropped", back.name.isNotEmpty() && worst.name.startsWith(back.name))
    }

    @Test fun `this network's panels come and go, and this panel isn't one of them`() {
        dir.network(listOf(rec(kitchen, "Kitchen", "10.9.0.21"), PeerRecord(me, "Me", listOf("10.9.0.9"), 5060, kitchen.fingerprint)))
        assertEquals(listOf("Kitchen"), dir.entries().map { it.name })
        assertEquals(setOf(Via.NETWORK), dir.entries().single().via)
        dir.network(emptyList())
        assertTrue(dir.entries().isEmpty())
    }

    @Test fun `Home Assistant wins on the key and the address, and says so once`() {
        val other = TestIdentity()
        dir.network(listOf(rec(kitchen, "Kitchen", "10.9.0.21", fp = other.fingerprint)))
        dir.homeAssistant(listOf(rec(kitchen, "Kitchen", "10.0.0.21")))
        val e = dir.entries().single()
        assertEquals(kitchen.fingerprint, e.fp)
        assertEquals(listOf("10.0.0.21"), e.addresses)
        assertEquals(setOf(Via.NETWORK, Via.HOME_ASSISTANT), e.via)
        dir.entries()
        assertEquals("logged once", 1, logs.size)
    }

    @Test fun `a paired panel's key holds, and its address follows the others`() {
        dir.paired(listOf(PanelDirectory.Paired(hall.id, "Hall", hall.publicKey, listOf("10.8.0.30"), 5060)))
        assertEquals(hall.fingerprint, dir.trustedFp(hall.id))
        dir.homeAssistant(listOf(rec(hall, "Hall", "10.8.0.31", fp = kitchen.fingerprint)))
        assertEquals("the confirmed key, not another source's", hall.fingerprint, dir.trustedFp(hall.id))
        assertEquals(listOf("10.8.0.31"), dir.entries().single().addresses)
        assertEquals(listOf("10.8.0.31"), dir.pairedToRefresh().single().addresses)
    }

    @Test fun `only local addresses count, for listing and for who may call`() {
        dir.network(listOf(rec(kitchen, "Kitchen", "203.0.113.5")))
        assertTrue("an internet address isn't a panel here", dir.entries().isEmpty())
        dir.network(listOf(rec(kitchen, "Kitchen", "203.0.113.5", "10.9.0.21")))
        assertTrue(dir.from(kitchen.id, "10.9.0.21"))
        assertFalse(dir.from(kitchen.id, "10.9.0.99"))
        assertFalse(dir.from(hall.id, "10.9.0.21"))
        assertTrue(PanelDirectory.isLocal("fe80::1%wlan0"))
        assertTrue(PanelDirectory.isLocal("fd12::1"))
        assertFalse(PanelDirectory.isLocal("2001:db8::1"))
        assertFalse(PanelDirectory.isLocal("kitchen.local"))
    }

    @Test fun `Home Assistant's target finds a panel by name`() {
        dir.network(listOf(rec(kitchen, "Kitchen", "10.9.0.21"), rec(hall, "Hall", "10.9.0.22")))
        assertEquals(kitchen.id, (dir.byName("kitchen") as Found.One).entry.id)
        assertEquals(Found.None, dir.byName("Garage"))
        val twin = TestIdentity()
        dir.network(listOf(rec(kitchen, "Kitchen", "10.9.0.21"), rec(twin, "kitchen", "10.9.0.23")))
        assertEquals("an exact match wins over a case-insensitive one", kitchen.id, (dir.byName("Kitchen") as Found.One).entry.id)
        assertTrue(dir.byName("KITCHEN") is Found.Several)
    }
}
