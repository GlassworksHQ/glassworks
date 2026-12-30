/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import java.util.concurrent.atomic.AtomicInteger

/** Home Assistant's words for the Energy panel, read again where a panel lacks some: after an update they're the last release's. */
internal class EnergyWords(
    private val transport: HaWsTransport,
    /** Reads HA's strings in the user's language again, and says whether HA gave them all. */
    private val request: ((Boolean) -> Unit) -> Unit,
) {
    enum class Read {
        ALL,

        /** Home Assistant's files couldn't be read, or not all of them. */
        FAILED,

        /** The connection the panel's settings came on is gone, and what it said with it. */
        LOST,
    }

    /** How often a panel was generated again for them ([RETRY_MS]). */
    private val retries = AtomicInteger()

    /** Another panel or connection starts. */
    fun restart() = retries.set(0)

    /**
     * Reads them for a panel whose settings came on [connection]. Home Assistant answers before its files are there after an
     * update: when they can't be read, [again] runs a little later, a few times.
     */
    fun load(connection: Int, again: () -> Unit, ready: (Read) -> Unit) = read { all ->
        val how = if (connection != transport.generation) Read.LOST else if (all) Read.ALL else Read.FAILED
        if (how == Read.FAILED) RETRY_MS.getOrNull(retries.getAndIncrement())?.let { wait ->
            transport.schedule(wait) { if (connection == transport.generation) again() }
        }
        ready(how)
    }

    /** A language picked meanwhile is waited for too. */
    private fun read(ready: (Boolean) -> Unit) {
        val language = HaLocale.current.language
        request { all -> if (!all && HaLocale.current.language != language) read(ready) else ready(all) }
    }

    /** Reads them before a panel is begun, whatever comes of it. */
    fun before(begin: () -> Unit) = read { begin() }

    private companion object {
        val RETRY_MS = longArrayOf(5_000L, 30_000L, 120_000L)
    }
}
