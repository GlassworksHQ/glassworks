/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import dev.glassworks.frame.Input
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bluetooth setup listens by itself while setup asks for Wi-Fi. */
class ImprovListeningTest {
    private val l = ImprovListening()
    private fun due(now: Long, input: Input = Input.TOUCH, auto: Boolean = true, online: Boolean = false, active: Boolean = false) = l.due(input, auto, online, active, now)

    @Test fun atOnceWhileThePanelIsOffline() {
        assertTrue(due(0))
        assertFalse("it's listening already", due(0, active = true))
        assertFalse(due(0, online = true))
        assertFalse("switched off on this panel", due(0, auto = false))
        assertFalse("there it would let a phone in without asking", due(0, input = Input.NONE))
    }

    @Test fun aRefusalIsKeptForAWhile() {
        l.refused(1_000)
        assertFalse(due(1_000 + ImprovListening.REFUSED_MS - 1))
        assertTrue(due(1_000 + ImprovListening.REFUSED_MS))
    }

    @Test fun oneThatDoesntStartIsntTriedAtEveryRefresh() {
        l.failed(1_000)
        assertFalse(due(3_000))
        assertTrue("Bluetooth may be on by now", due(1_000 + ImprovListening.RETRY_MS))
    }
}
