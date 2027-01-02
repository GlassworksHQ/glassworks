/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.testing

import java.lang.reflect.Field
import java.util.concurrent.ExecutorService

/**
 * HaAuth's one `ha-auth` thread, which a whole test process shares. A request an earlier class left there, to an address that
 * never answers, can hold it for longer than a test waits. By name, as not every module with this folder has HaAuth.
 */
object AuthThread {
    private val auth by lazy { Class.forName("dev.glassworks.auth.HaAuth") }
    private val self by lazy { auth.getField("INSTANCE").get(null) }
    private fun field(name: String): Field? = auth.declaredFields.firstOrNull { it.name == name }?.apply { isAccessible = true }
    private fun get(name: String): Any = checkNotNull(field(name)?.get(self)) { "HaAuth has no $name" }

    /** HaAuth goes on with a new thread. Gives the one it had, whose work is the caller's to end. */
    fun replace(): ExecutorService = synchronized(get("homeLock")) {
        val old = get("exec") as ExecutorService
        checkNotNull(field("exec")).set(self, auth.getDeclaredMethod("authThread").apply { isAccessible = true }.invoke(self))
        old
    }

    /** For the start of a test: a thread with nothing to do. What waited for the old one is gone, and a late answer there is for a sign-in that's over. */
    fun renew() {
        replace().shutdownNow()
        synchronized(get("homeLock")) {
            get("cache").let { c -> c.javaClass.getMethod("clear").invoke(c) }
            for (name in listOf("refreshing", "inFlight")) field(name)?.set(self, null)
        }
    }
}
