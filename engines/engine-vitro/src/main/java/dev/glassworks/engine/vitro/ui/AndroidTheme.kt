/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.res.Configuration
import android.view.View
import android.view.Window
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

    /** Android's mode, as far as the dashboard follows it now. */
    val dark: Boolean
        get() {
            if (!waiting) followed = now()
            return followed
        }

    /** Any change of Android's configuration. */
    fun changed() {
        if (now() == followed) return stop()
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

    private fun inUse() = owner.nativePanel != null || owner.inUse()

    companion object {
        const val LOOK_MS = 1_000L

        /** Two minutes: what's typed stays ([TypedFields]), but a letter typed right then is lost, and in a pop-up all of it. */
        const val STILL_MS = 120_000L
    }
}

/** Somebody is in the middle of something: a sheet or a dialog is open, a finger is on it, or text was typed lately. */
internal fun VitroView.inUse(): Boolean = sheetOpen || OpenDialogs.any(this) || OpenWindows.holdsCards(this) ||
    session?.stateDraws?.fingerOn == true || typedWithin(AndroidTheme.STILL_MS)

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
