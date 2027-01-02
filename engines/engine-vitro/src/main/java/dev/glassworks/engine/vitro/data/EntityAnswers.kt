/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import java.util.concurrent.atomic.AtomicReference

/**
 * Answers for one dashboard subscription, including its separately requested parts. In either set null means
 * no reply yet and an empty set means every entity. A failure ends the wait but cannot prove absence.
 * The UI can replace the owner without waiting for the socket reader to apply a large snapshot.
 */
internal class EntityAnswers {
    private data class Scope(val owner: Any?, val answered: Set<String>? = null, val failed: Set<String>? = null, val live: Boolean = true)

    private val current = AtomicReference(Scope(null))
    val anyAnswered get() = current.get().answered != null
    val anySettled get() = current.get().run { answered != null || failed != null }
    val answeredAll get() = current.get().answered?.isEmpty() == true
    val settledAll get() = current.get().run { answered?.isEmpty() == true || failed?.isEmpty() == true }

    private fun Set<String>?.covers(id: String) = this != null && (isEmpty() || id in this)
    fun answered(id: String) = current.get().answered.covers(id)
    fun failed(id: String) = current.get().run { failed.covers(id) && !answered.covers(id) }

    /** Said by a subscription that still runs: [answered] or [failed], on the connection there is ([ended]). */
    fun current(id: String) = current.get().run { live && (answered.covers(id) || failed.covers(id)) }
    val currentAll get() = current.get().live && settledAll

    /** The connection is gone. What it answered stays known, but nobody keeps it up to date until the next subscription ([reset]). */
    fun ended() = update { it.copy(live = false) }

    fun reset(owner: Any?) = current.set(Scope(owner))
    fun clear() = update { Scope(it.owner) }

    fun forget(ids: Set<String>) = update { it.copy(answered = it.answered.without(ids), failed = it.failed.without(ids)) }

    /** An additive retry can use the same owner as the refused part. */
    fun retry(ids: Set<String>, owner: Any?) = update {
        if (it.owner !== owner || it.failed == null) return
        it.copy(failed = it.failed.without(ids))
    }

    fun record(ids: Set<String>, owner: Any?, failed: Boolean): Boolean {
        update {
            if (it.owner !== owner) return false
            // A live update over the socket limit re-reads the same ids under the same owner.
            if (failed) it.copy(answered = it.answered.without(ids), failed = it.failed.including(ids))
            else it.copy(answered = it.answered.including(ids), failed = it.failed.without(ids))
        }
        return true
    }

    private inline fun update(change: (Scope) -> Scope) {
        while (true) {
            val old = current.get()
            if (current.compareAndSet(old, change(old))) return
        }
    }

    private fun Set<String>?.including(ids: Set<String>) = when {
        this == null -> ids
        isEmpty() || ids.isEmpty() -> emptySet()
        else -> this + ids
    }

    private fun Set<String>?.without(ids: Set<String>): Set<String>? = when {
        this == null || ids.isEmpty() -> null
        isEmpty() -> this // An all-entity subscription is replaced as a whole.
        else -> (this - ids).ifEmpty { null }
    }
}
