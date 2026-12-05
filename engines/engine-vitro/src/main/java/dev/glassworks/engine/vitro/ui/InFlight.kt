/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

/**
 * Requests on their way, so one picture asked for many times at once is fetched once ([VitroCardContext.loadImage]):
 * the first caller to [join] a key fetches, later ones wait, and [finish] hands back every waiter, the first one too,
 * to deliver the result to. A key carries the cache generation it started under, so a request made after a clear (a
 * new sign-in) never waits for one made before it. Callers lock on the instance to check their cache and join as one step.
 */
internal class InFlight<T> {
    /** A request: the cache generation it started under and what it fetches. */
    data class Key(val generation: Int, val key: String)

    private val waiting = HashMap<Key, ArrayList<(T?) -> Unit>>()

    /** Waits for [key] with [deliver]: true when nothing was on its way yet, so the caller fetches and then [finish]es. */
    fun join(key: Key, deliver: (T?) -> Unit): Boolean = synchronized(this) {
        val list = waiting[key]
        if (list != null) {
            list += deliver
            false
        } else {
            waiting[key] = arrayListOf(deliver)
            true
        }
    }

    /** [key]'s request is done: it leaves no entry behind, and its waiters (in the order they joined) are returned. */
    fun finish(key: Key): List<(T?) -> Unit> = synchronized(this) { waiting.remove(key) ?: emptyList() }

    /** Requests on their way (tests). */
    val size: Int get() = synchronized(this) { waiting.size }
}
