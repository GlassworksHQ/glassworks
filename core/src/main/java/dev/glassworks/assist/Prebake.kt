/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper

/**
 * Prepares an overlay's pictures ([bake]) before it's first shown, [afterMs] after it's on screen, and only while it's
 * [wanted]: a pane that's off, or a look that isn't picked, costs nothing at the start (#4655). A setting that makes it wanted
 * later prepares it then, so the first time still has its pictures. [bake] does nothing once they're there. Main thread.
 */
class Prebake(private val afterMs: Long, private val bake: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var wanted: () -> Boolean = { true }

    /** Held here: a settings file holds its listeners only weakly. */
    private var file: SharedPreferences? = null
    private var attached = false
    private var due = false
    private val later = Runnable { due = true; check() }
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> main.post(::check) }

    /** Only while [wanted], which is asked again at each change in [file]. */
    fun onlyWhile(file: SharedPreferences?, wanted: () -> Boolean) {
        if (attached) this.file?.unregisterOnSharedPreferenceChangeListener(changed)
        this.file = file
        this.wanted = wanted
        if (attached) file?.registerOnSharedPreferenceChangeListener(changed)
        check()
    }

    fun attach() {
        if (attached) return
        attached = true
        file?.registerOnSharedPreferenceChangeListener(changed)
        main.postDelayed(later, afterMs)
    }

    fun detach() {
        attached = false
        due = false
        main.removeCallbacks(later)
        file?.unregisterOnSharedPreferenceChangeListener(changed)
    }

    /** Prepares them now if they're wanted, once the start is over. */
    fun check() {
        if (attached && due && wanted()) bake()
    }
}
