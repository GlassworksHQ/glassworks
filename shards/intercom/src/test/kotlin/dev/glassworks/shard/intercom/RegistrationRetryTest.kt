/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The account registers again once the panel can reach out, and keeps trying, gently, while it can't. */
class RegistrationRetryTest {
    private var registers = 0
    private val scheduled = ArrayList<Pair<Long, () -> Unit>>()
    private val retry = RegistrationRetry({ d, a -> scheduled += d to a }, { registers++ })

    @Test fun `a panel that booted before its Wi-Fi registers once when the network comes up, same address or not`() {
        retry.addresses(emptyList())
        retry.accountChanged()
        retry.result(false, "Protocol not supported [93]")
        retry.addresses(listOf("192.0.2.30"))
        assertEquals(1, registers)
        retry.validated() // moments later: still waiting for the registrar's answer
        retry.addresses(listOf("192.0.2.30"))
        assertEquals("one REGISTER, not one per signal", 1, registers)
    }

    @Test fun `a registered account is left alone when the network comes back`() {
        retry.accountChanged()
        retry.result(true, "200 OK")
        retry.addresses(emptyList())
        retry.addresses(listOf("192.0.2.30"))
        retry.validated()
        assertEquals("registering again on the same contact can lose the panel", 0, registers)
    }

    @Test fun `no way out retries after 5 s, doubling to 5 minutes, and stops once it registers`() {
        // As the shard does it: the account first, then the network watch's first addresses (which then send nothing).
        retry.accountChanged()
        retry.addresses(listOf("192.0.2.30"))
        val delays = ArrayList<Long>()
        repeat(9) {
            retry.result(false, "Network is unreachable [101]")
            delays += scheduled.last().first
            scheduled.last().second() // the retry runs: a REGISTER goes out
        }
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 80_000L, 160_000L, 300_000L, 300_000L, 300_000L), delays)
        assertEquals(9, registers)

        retry.result(false, "Network is unreachable [101]")
        val pending = scheduled.last().second
        retry.result(true, "200 OK")
        pending()
        assertEquals("a retry from before the success does nothing", 9, registers)
    }

    @Test fun `a refusal from the server isn't retried`() {
        retry.accountChanged()
        retry.result(false, "403 Forbidden")
        retry.result(false, "401 Unauthorized")
        assertTrue(scheduled.isEmpty())
        assertFalse(RegistrationRetry.noWayOut("408 Request Timeout"))
        assertTrue(RegistrationRetry.noWayOut("Protocol not supported [93]"))
    }

    @Test fun `a new account cancels the retries of the old one`() {
        retry.accountChanged()
        retry.result(false, "No route to host [113]")
        val old = scheduled.last().second
        retry.accountChanged()
        old()
        assertEquals(0, registers)
    }
}
