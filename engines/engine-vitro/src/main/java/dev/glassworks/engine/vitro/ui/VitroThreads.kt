/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Looper

/**
 * The main-thread contract of [VitroView]'s collaborators ([ViewCache], [LayerPool], [BuildScheduler] and
 * [IslandCoordinator]'s main-thread members), checked where they change state. Off in the app, where a check costs
 * one field read; tests that build views turn it on ([checking]), so a caller that reaches one of them from the
 * entity store's or the socket's thread fails there instead of racing on a panel.
 *
 * Not for the cross-thread members (IslandCoordinator's gaveUpReason, learnedReason and serverGeneration are read from
 * any thread by design), and never in data/ or model/, which run on any thread.
 */
internal object VitroThreads {
    /** Whether [assertMain] checks. Set by tests before the threads they check start; off in the app. */
    @JvmField var checking = false

    /** Throws when [checking] and this isn't the main thread: [what] names the entry point. */
    fun assertMain(what: String) {
        if (!checking) return
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            throw IllegalStateException("$what is main-thread only, called on ${Thread.currentThread().name}")
        }
    }
}
