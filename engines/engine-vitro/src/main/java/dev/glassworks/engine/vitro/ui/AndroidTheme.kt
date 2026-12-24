/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.Window
import android.widget.EditText
import dev.glassworks.engine.vitro.panels.nativePanel
import java.util.Collections
import java.util.WeakHashMap

/**
 * Android turned dark or light with the dashboard on screen, as a phone does by itself at night: Auto follows it at once
 * ([follow], which does nothing when the theme stays the same).
 *
 * A new theme builds the cards again, which closes their dialogs and puts the keyboard away. Nobody asked for it at that
 * moment, so it waits until More Info, a dialog or HA's History is closed, and until nobody types. Main thread.
 */
internal class AndroidTheme(private val owner: VitroView, private val follow: () -> Unit) {
    private val look = Runnable { look() }

    /** A hash of what the focused field says, never the text, which may be a code. */
    private var typed: Int? = null
    private var still = 0

    fun changed() {
        typed = null
        look()
    }

    private fun look() {
        owner.removeCallbacks(look)
        if (owner.sheetOpen || owner.nativePanel != null || OpenDialogs.any() || typing()) owner.postDelayed(look, LOOK_MS) else follow()
    }

    /** A field can keep the focus for days with nobody there: one that stays the same for [STILL] looks isn't typed in. */
    private fun typing(): Boolean {
        val now = (owner.findFocus() as? EditText)?.text?.toString()?.hashCode() ?: return false
        still = if (now == typed) still + 1 else 0
        typed = now
        return still < STILL
    }

    companion object {
        const val LOOK_MS = 1_000L
        const val STILL = 5
    }
}

/** The dialogs on screen, each a window of its own. Main thread. */
internal object OpenDialogs {
    private val windows: MutableSet<Window> = Collections.newSetFromMap(WeakHashMap())

    fun add(window: Window) { windows += window }

    fun any(): Boolean = windows.any { it.peekDecorView()?.isAttachedToWindow == true }
}
