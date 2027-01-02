/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaWsTransport
import dev.glassworks.pocket.EarlySocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.SocketFactory

/** The WebSocket's connection has one time limit, however it's made: waiting for the early one and a second try are in it. */
class UpgradeDeadlineTest {
    private var now = 0L
    private val early = EarlySocket.Open(SocketFactory.getDefault().createSocket(), null)
    private val given = ArrayList<Pair<String, Int>>()

    private fun connect(claimMs: Long, upgrade: (EarlySocket.Open?) -> String) = HaWsTransport.inOneDeadline(
        300, claim = { left -> given += "claim" to left; now += claimMs; early }, clockMs = { now },
    ) { left, pre -> given += (if (pre != null) "early" else "new") to left; upgrade(pre) }

    @Test fun whatTheEarlyOneTookIsGone() {
        assertEquals("up", connect(claimMs = 250) { "up" })
        assertEquals(listOf("claim" to 300, "early" to 50), given)
    }

    @Test fun aSecondTryHasTheRest() {
        assertEquals("new", connect(claimMs = 100) { pre -> if (pre == null) "new" else { now += 150; throw IOException("closed by the peer") } })
        assertEquals(listOf("claim" to 300, "early" to 200, "new" to 50), given)
        assertTrue("the early one is closed", early.plain.isClosed)
    }

    @Test fun withNothingLeftThereIsNoSecondTry() {
        assertThrows(SocketTimeoutException::class.java) { connect(claimMs = 100) { now += 200; throw IOException("closed by the peer") } }
        assertEquals(listOf("claim" to 300, "early" to 200), given)
    }

    @Test fun anEarlyOneThatComesTooLateIsClosed() {
        assertThrows(SocketTimeoutException::class.java) { connect(claimMs = 300) { "too late" } }
        assertEquals(listOf("claim" to 300), given)
        assertTrue("the early one is closed", early.plain.isClosed)
    }
}
