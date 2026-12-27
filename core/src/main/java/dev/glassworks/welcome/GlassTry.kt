/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import android.content.Context
import dev.glassworks.setup.SetupPrefs

/**
 * A graphics driver that takes the app down leaves nothing to catch, and a new panel would start into the same crash again,
 * before its setup. So the glass is a try until its first picture is up: noted before the first call to the driver and
 * ended after it. A try that never ended took the process with it, and the next welcome is the plain one.
 *
 * Kept with setup's answers, so a reset forgets it.
 */
object GlassTry {
    private const val KEY = "welcome_glass_try"

    /** The try that's on is this process's own. */
    @Volatile private var here = false

    /** Before the first call to the driver, on the thread that makes it: written once this returns. */
    fun begin(context: Context) { here = true; prefs(context).edit().putBoolean(KEY, true).commit() }

    /** The first picture is up, or the glass went without one and the process is still here. */
    fun end(context: Context) { if (here) { here = false; prefs(context).edit().remove(KEY).apply() } }

    /** An earlier process never came back from its try. */
    fun failed(context: Context): Boolean = !here && prefs(context).getBoolean(KEY, false)

    /** The plain one came in its place: that was the once. */
    fun forgive(context: Context) { if (failed(context)) prefs(context).edit().remove(KEY).commit() }

    /** For tests: another process. */
    fun anotherProcess() { here = false }

    private fun prefs(context: Context) = SetupPrefs.file(context)
}
