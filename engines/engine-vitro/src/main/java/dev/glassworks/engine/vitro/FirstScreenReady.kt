/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.firstScreenDrawn
import dev.glassworks.engine.vitro.ui.firstStatesIn
import java.util.concurrent.atomic.AtomicBoolean

/**
 * When the host's loading cover goes, for the native view on screen:
 * - **Early**, once its first screen is drawn and Home Assistant has answered for all its entities, while the cards below
 *   keep coming. Not on a pop-up's address: the pop-up comes with the whole view.
 * - **At the latest when the whole view is built**, with or without its states: they show as placeholders or as unavailable, as
 *   they do on a page that's open already. A view is always built: its waits for states and resources end by themselves.
 * - **After [LIMIT_MS] whatever happens**, should a build ever not end. The host says from this that a start got going.
 *
 * Main thread only. The store's listeners come from the socket's, through [post].
 *
 * @param later runs a block after so many ms; the result takes it back
 */
internal class FirstScreenReady(
    private val view: VitroView,
    private val post: (() -> Unit) -> Unit,
    private val later: (Long, () -> Unit) -> (() -> Unit),
    private val active: () -> Boolean,
    private val hasClient: () -> Boolean,
    private val onReady: (why: String) -> Unit,
) {
    private var pendingWhy: String? = null
    private var stopWatching: (() -> Unit)? = null
    private var stopLimit: (() -> Unit)? = null

    /** Somebody waits for the view on screen. */
    val pending: Boolean get() = pendingWhy != null

    /** Nobody waits any more: another page, the web engine's, or none. */
    fun clear() {
        pendingWhy = null
        stopWatching?.invoke()
        stopWatching = null
        stopLimit?.invoke()
        stopLimit = null
    }

    /** Says ready for [why] now if the view on screen is, else as soon as it is. */
    fun whenReady(why: String) {
        // A dashboard with no views has nothing to build: it's ready as it is, its "Connecting…" gone.
        val empty = view.dashboard?.views?.isEmpty() == true
        if (empty) view.hideStatus()
        pendingWhy = why
        if (empty || ready()) return reveal()
        // Counted from the first time: the same page's config can come again meanwhile.
        if (stopLimit == null) stopLimit = later(LIMIT_MS) { if (active()) reveal() }
        if (view.firstScreenDrawn(view.currentViewIndex)) watchStates()
    }

    /** View [index]'s first screen is drawn. */
    fun onFirstScreenDrawn(index: Int) = check(index)

    /** View [index] has all its cards. */
    fun onViewBuilt(index: Int) = check(index)

    /** Nothing covers the page any more (a screensaver). */
    fun onUncovered() = check(view.currentViewIndex)

    private fun check(index: Int) {
        if (!pending || !active() || index != view.currentViewIndex) return
        if (ready()) reveal() else if (view.firstScreenDrawn(index)) watchStates()
    }

    private fun ready(): Boolean {
        if (!active()) return false
        if (view.currentViewBuilt) return true
        val index = view.currentViewIndex
        // The address asks for a pop-up, which opens over the finished view: a tap meant for the page would land on it.
        if (view.popUps.hashOn(index).isNotEmpty()) return false
        return view.firstScreenDrawn(index) && (!hasClient() || view.firstStatesIn(index))
    }

    private fun reveal() {
        val why = pendingWhy ?: return
        clear()
        onReady(why)
    }

    private fun watchStates() {
        if (stopWatching != null || !hasClient()) return
        // One check queued at a time: a snapshot tells of hundreds of entities at once.
        val queued = AtomicBoolean(false)
        fun look() {
            if (!queued.compareAndSet(false, true)) return
            post {
                queued.set(false)
                check(view.currentViewIndex)
            }
        }
        val stops = listOf(view.store.subscribeSnapshot { look() }, view.store.subscribeAny { look() })
        stopWatching = { stops.forEach { it() } }
        look() // what came in between the check before and the listeners
    }

    companion object {
        /** As long as the host waits for a web page that never says it's ready. */
        const val LIMIT_MS = 15_000L
    }
}
