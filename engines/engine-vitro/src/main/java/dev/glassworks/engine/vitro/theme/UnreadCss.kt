/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import android.util.Log

/** The values of a theme's variables, and of a card's templated styles, that a browser reads and Vitro doesn't, each told to the log once: which ones to add. */
internal object UnreadCss {
    private val told = HashSet<String>()

    /** Whether this is the first time. */
    @Synchronized
    fun note(name: String, value: String): Boolean =
        (told.size < MOST && told.add("$name: ${value.take(LONG)}")).also { if (it) Log.i("Vitro", "theme: $name isn't read: ${value.take(LONG)}") }

    private const val MOST = 50
    private const val LONG = 80
}
