/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * All of the app's [ScriptConnection]s share one process, and what ends it for one ends it for all. This keeps them from taking the
 * blame for each other: who runs something alone is alone in the process, and when it ends then, the others know it wasn't them.
 */
internal class SharedProcess {
    /** One connection's time with the process, from its start to the next one. */
    class User {
        /** The process was ended for somebody else, or stopped in a call of somebody else's while this one was in none. */
        @Volatile var endedForAnother = false
            internal set

        /** In a call now. */
        @Volatile internal var calling = false
    }

    private val users = CopyOnWriteArraySet<User>()
    private val turns = ReentrantReadWriteLock(true)

    fun join() = User().also(users::add)
    fun leave(user: User) { users -= user }

    /** The process ends because of [by], or has. */
    fun endsFor(by: User?) { for (user in users) if (user !== by) user.endedForAnother = true }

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
