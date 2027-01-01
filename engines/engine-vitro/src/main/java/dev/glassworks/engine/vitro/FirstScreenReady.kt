/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.firstScreenDrawn
import dev.glassworks.engine.vitro.ui.firstScreenStatesReady
import dev.glassworks.engine.vitro.ui.hasUnsettledPlaceholders
import dev.glassworks.engine.vitro.ui.onLoadingSlotsSettled
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates lifting the host's loading cover for a native [VitroView]: signals ready as soon as the active view's
 * first screen has been drawn AND its first states are settled (no placeholders or guessed states), while cards below
 * the fold continue building in slices. Used identically by the home app, Pocket, and screensaver return.
 *
 * Main thread only (EntityStore callbacks marshal via [post]).
 */
internal class FirstScreenReady(
    private val view: VitroView,
    private val post: (() -> Unit) -> Unit,
    private val active: () -> Boolean,
    private val hasClient: () -> Boolean,
    private val onReady: (why: String) -> Unit,
) {
    private var pendingWhy: String? = null
    private var unsubStates: (() -> Unit)? = null

    init {
        view.onLoadingSlotsSettled { index ->
            if (index == view.currentViewIndex) tryReveal(index, completed = view.currentViewBuilt)
        }
    }

    /** Clears any pending ready signal and detaches state watchers (on navigation, fallback, or dispose). */
    fun clear() {
        pendingWhy = null
        stopWatching()
    }

    /** Signals ready now if the current view's first screen (or whole view) is drawn and settled, else waits for it. */
    fun whenReady(why: String) {
        val empty = view.dashboard?.views?.isEmpty() == true
        if (empty) {
            view.hideStatus()
            clear()
            onReady(why)
            return
        }
        val idx = view.currentViewIndex
        if (canReveal(idx, completed = view.currentViewBuilt)) {
            clear()
            onReady(why)
            return
        }
        pendingWhy = why
        if (view.currentViewBuilt || view.firstScreenDrawn(idx)) watchStates(idx)
    }

    /** The first screen of a sliced view has been drawn; lift the loading cover if its states are already settled. */
    fun onFirstScreenDrawn(index: Int) {
        if (pendingWhy == null || !active() || index != view.currentViewIndex) return
        if (!tryReveal(index, completed = false)) watchStates(index)
    }

    /** All slices of [index] finished building. */
    fun onViewBuilt(index: Int) {
        if (pendingWhy == null || !active() || index != view.currentViewIndex) return
        if (!tryReveal(index, completed = true)) watchStates(index)
    }

    /** Returning from screensaver or another full-screen cover: reveal immediately if the first screen is ready. */
    fun onUncovered() {
        if (pendingWhy == null || !active()) return
        tryReveal(view.currentViewIndex, completed = view.currentViewBuilt)
    }

    private fun canReveal(index: Int, completed: Boolean): Boolean {
        if (!active() || index != view.currentViewIndex) return false
        if (view.hasUnsettledPlaceholders(index)) return false
        if (completed) return view.currentViewBuilt
        if (!view.firstScreenDrawn(index)) return false
        if (!hasClient()) return true
        return view.firstScreenStatesReady(index)
    }

    private fun tryReveal(index: Int, completed: Boolean): Boolean {
        val why = pendingWhy ?: return false
        if (!canReveal(index, completed)) return false
        clear()
        onReady(why)
        return true
    }

    private fun watchStates(index: Int) {
        if (unsubStates != null || !hasClient()) return
        val queued = AtomicBoolean(false)
        fun schedule() {
            if (!queued.compareAndSet(false, true)) return
            post {
                queued.set(false)
                if (pendingWhy != null && active() && index == view.currentViewIndex) {
                    tryReveal(index, completed = view.currentViewBuilt)
                }
            }
        }
        val unsubSnap = view.store.subscribeSnapshot { schedule() }
        val unsubAny = view.store.subscribeAny { schedule() }
        unsubStates = {
            unsubSnap()
            unsubAny()
        }
        // Catch states that settled between the check and subscribing.
        if (canReveal(index, completed = view.currentViewBuilt)) schedule()
    }

    private fun stopWatching() {
        unsubStates?.invoke()
        unsubStates = null
    }
}
