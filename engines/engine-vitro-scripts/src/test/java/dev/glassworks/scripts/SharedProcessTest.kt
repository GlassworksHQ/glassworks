/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import org.junit.Assert.assertEquals
import org.junit.Test

class SharedProcessTest {
    private val shared = SharedProcess()
    private val users = List(3) { shared.join() }
    private fun told() = users.map { it.endedForAnother }

    @Test fun `who was in no call when the process stopped knows that it wasn't them, and who was in one doesn't`() {
        shared.turn(users[1], false) {
            Thread { shared.turn(users[0], false) { null } }.apply { start(); join() }
            1
        }
        assertEquals(listOf(false, false, true), told())
    }

    @Test fun `while one is alone nobody else can have been it`() {
        shared.turn(users[0], true) { null }
        assertEquals(listOf(false, true, true), told())
        assertEquals("a call that went well tells nobody anything", false, shared.join().also { shared.turn(users[0], true) { 1 } }.endedForAnother)
    }

    @Test fun `ending it for one tells the others, but not who has left`() {
        shared.leave(users[2])
        shared.endsFor(users[0])
        assertEquals(listOf(false, true, false), told())
    }
}
