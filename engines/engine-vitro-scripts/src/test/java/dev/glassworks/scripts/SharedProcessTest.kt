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

    /** A page with a process that lives or not, or none yet; and whether it was told to let go. */
    private class Page(val lives: Boolean?) { var letGo = false; val user = SharedProcess.User({ lives }, { letGo = true }) }
    private fun pages(vararg lives: Boolean?) = lives.map { Page(it).also { p -> shared.join(p.user) } }

    @Test fun `nobody holds on to a process that's gone while another asks for the next`() {
        val (me, gone, lives, waits) = pages(null, false, true, null)
        shared.letGoOfGone(me.user)
        assertEquals(listOf(false, true, false, false), listOf(me, gone, lives, waits).map { it.letGo })
    }

    @Test fun `who ends the process has all let go of it, and nobody of the next one`() {
        val (me, other, waits) = pages(true, true, null)
        shared.endsFor(me.user)
        assertEquals("it's still there, and everybody has the same", listOf(false, true, false), listOf(me, other, waits).map { it.letGo })
        users.forEach(shared::leave); listOf(me, other, waits).forEach { shared.leave(it.user) }
        val (late, old, next) = pages(false, false, true)
        shared.endsFor(late.user)
        assertEquals("it's gone already, and one has the next", listOf(false, true, false), listOf(late, old, next).map { it.letGo })
    }

    @Test fun `when none comes, all who wait begin anew, and it's only held against the first`() {
        val (me, waits, lives) = pages(null, null, true)
        shared.nothingCame(me.user)
        assertEquals(listOf(false, true, false), listOf(me, waits, lives).map { it.letGo })
        assertEquals(listOf(false, true, false), listOf(me, waits, lives).map { it.user.endedForAnother })
    }

    @Test fun `ending it for one tells the others, but not who has left`() {
        shared.leave(users[2])
        shared.endsFor(users[0])
        assertEquals(listOf(false, true, false), told())
    }
}
