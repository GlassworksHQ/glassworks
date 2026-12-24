/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

/**
 * The entities a More Info sheet holds its body for until their state words come (MoreInfoWords), each with how many
 * sheets wait: the client tells their listeners as each words answer lands ([EntityStore.renotify]), not once every
 * display request is in (#1793: a slow icon mustn't hold words already here). Any thread.
 */
class WordsWaiters {
    private val waiting = HashMap<String, Int>() // guarded by itself (ConcurrentHashMap.merge is API 24)

    /** A sheet waits for [entityId]'s state words: until the returned handle is called (once is enough). */
    fun waitFor(entityId: String): () -> Unit {
        synchronized(waiting) { waiting[entityId] = (waiting[entityId] ?: 0) + 1 }
        var done = false
        return {
            synchronized(waiting) {
                if (!done) {
                    done = true
                    val n = (waiting[entityId] ?: 1) - 1
                    if (n > 0) waiting[entityId] = n else waiting.remove(entityId)
                }
            }
        }
    }

    /** The entities some sheet waits for the words of ([waitFor]). */
    fun entities(): Set<String> = synchronized(waiting) { HashSet(waiting.keys) }
}
