/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import android.content.Context
import dev.glassworks.setup.SetupPrefs

/**
 * Whether this install has shown "Welcome to Glassworks" ([WelcomeScene]). One for the panel's setup and the phone's: the
 * generic app shows it before it asks which of the two it is, and whichever is picked goes on with its own first step.
 *
 * A factory reset brings it back. It is kept with setup's own answers (`setup`).
 */
object WelcomeSeen {
    /**
     * It's still to come. An app that was updated from a build without it has no answer: [setUpBefore] says whether there's
     * any trace of a setup, which then counts as seen.
     */
    fun due(context: Context, setUpBefore: () -> Boolean): Boolean = prefs(context).let { if (it.contains(KEY)) !it.getBoolean(KEY, false) else !setUpBefore() }

    /** It's on screen now: not again, also if the app starts over in the middle of it. */
    fun seen(context: Context) { prefs(context).edit().putBoolean(KEY, true).commit() }

    /** For a reset of setup's answers: a no, not nothing, since a panel's identity outlives the reset and would look like a setup. */
    internal const val KEY = "welcomed"

    private fun prefs(context: Context) = SetupPrefs.file(context)
}
