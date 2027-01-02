/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * All of the app's [ScriptConnection]s share one process, and what ends it for one ends it for all. This keeps them from taking the
 * blame for each other: who runs something alone is alone in the process, and when it ends then, the others know it wasn't them.
 *
 * It also keeps them from holding on to one that's gone while another asks for the next: Android 8 then starts none at all for as long as
 * somebody holds the old one.
 */
internal class SharedProcess {
    /**
     * One connection's time with the process, from its start to the next one. [there]: whether the process it holds lives; null while it has
     * none yet. [letGo]: of that, or of the wait for it. Any thread.
     */
    class User(internal val there: () -> Boolean? = { null }, internal val letGo: () -> Unit = {}) {
        /** The process was ended for somebody else, or stopped in a call of somebody else's while this one was in none. */
        @Volatile var endedForAnother = false
            internal set

        /** In a call now. */
        @Volatile internal var calling = false
    }

    private val users = CopyOnWriteArraySet<User>()
    private val turns = ReentrantReadWriteLock(true)

    fun join(user: User = User()) = user.also(users::add)
    fun leave(user: User) { users -= user }

    /** The process ends because of [by], or has. Nobody holds on to it, and who already has the next one or waits for it isn't meant. */
    fun endsFor(by: User?) {
        val same = by?.there?.invoke() == true
        for (user in users) if (user !== by) {
            user.endedForAnother = true
            if (user.there()?.let { lives -> same || !lives } == true) user.letGo()
        }
    }

    /** Before [by] asks for a process: nobody holds one that's gone. */
    fun letGoOfGone(by: User) { for (user in users) if (user !== by && user.there() == false) user.letGo() }

    /** [by] waited for a process in vain. Android may have lost it, and starts none while anybody else still waits for the same: all begin anew. */
    fun nothingCame(by: User) { for (user in users) if (user !== by && user.there() == null) { user.endedForAnother = true; user.letGo() } }

    /** Makes [call], which says null when the process is gone. [alone]: while nobody else is in a call. */
    fun <T : Any> turn(by: User?, alone: Boolean, call: () -> T?): T? {
        val turn = if (alone) turns.writeLock() else turns.readLock()
        turn.lock()
        by?.calling = true
        try {
            // Told before anybody else's turn, who would find the process gone and take that for their own doing. Who was in a call may have been it.
            return call().also { if (it == null) for (user in users) if (user !== by && !user.calling) user.endedForAnother = true }
        } finally {
            by?.calling = false
            turn.unlock()
        }
    }
}
