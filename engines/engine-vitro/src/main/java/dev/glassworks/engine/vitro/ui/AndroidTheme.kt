/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.res.Configuration
import android.view.View
import android.view.Window
import android.widget.EditText
import dev.glassworks.engine.vitro.panels.nativePanel
import java.util.Collections
import java.util.WeakHashMap

/**
 * Android turned dark or light with the dashboard on screen, as a phone does by itself at night: Auto follows it at once.
 *
 * A new theme builds the cards again, which closes their dialogs and menus and puts the keyboard away. Nobody asked for
 * it at that moment, so [dark] stays as it was, whatever else asks for it, until More Info, a dialog, a menu or HA's
 * History is closed, no finger is down, and nobody typed for a while. Then [follow] takes the new one. Main thread.
 */
internal class AndroidTheme(private val owner: VitroView, private val follow: () -> Unit) {
    private var followed = now()
    private var waiting = false
    private val look = Runnable { look() }

    /** A hash of what the focused field says, never the text, which may be a code. */
    private var typed: Int? = null
    private var still = 0

    /** Android's mode, as far as the dashboard follows it now. */
    val dark: Boolean
        get() {
            if (!waiting) followed = now()
            return followed
        }

    /** Any change of Android's configuration. */
    fun changed() {
        if (now() == followed) return stop()
        if (!waiting) typed = null
        waiting = true
        look()
    }

    private fun look() {
        owner.removeCallbacks(look)
        if (inUse()) {
            owner.postDelayed(look, LOOK_MS)
            return
        }
        stop()
        follow()
    }

    private fun stop() {
        waiting = false
        followed = now()
        owner.removeCallbacks(look)
    }

    private fun now() = (owner.context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun inUse() = owner.sheetOpen || owner.nativePanel != null || OpenDialogs.any(owner) || OpenWindows.holdsCards(owner) ||
        owner.session?.stateDraws?.fingerOn == true || typing()

    /** A field can keep the focus for days with nobody there: one that stays the same for [STILL] looks isn't typed in. */
    private fun typing(): Boolean {
        val now = (owner.findFocus() as? EditText)?.text?.toString()?.hashCode() ?: return false
        still = if (now == typed) still + 1 else 0
        typed = now
        return still < STILL
    }

    companion object {
        const val LOOK_MS = 1_000L

        /** Two minutes: what's typed stays ([TypedFields]), but a letter typed right then is lost, and in a pop-up all of it. */
        const val STILL = 120
    }
}

/** The dialogs on screen, each a window of its own. Main thread. */
internal object OpenDialogs {
    private val windows: MutableSet<Window> = Collections.newSetFromMap(WeakHashMap())

    fun add(window: Window) { windows += window }

    /**
     * One is in sight over [owner]'s activity. By its parent, which a dialog has from show() on: it's attached only a frame later.
     * One that [OpenWindows] hides keeps its parent.
     */
    fun any(owner: VitroView): Boolean {
        val activity = OpenWindows.activityOf(owner.context)
        return windows.any { w -> OpenWindows.activityOf(w.context) === activity && w.peekDecorView()?.let { it.parent != null && it.visibility == View.VISIBLE } == true }
    }
}
