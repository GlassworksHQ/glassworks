/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.view.MotionEvent
import android.view.View

/**
 * The page behind what covers it: the photos, a shard's full screen, or the black of a sleeping panel. Nobody sees it, so nobody uses
 * it (#3985). A new touch is dealt with elsewhere ([dev.glassworks.IdleTouch], [BlackoutLayer]); this is for the two ways left:
 *
 * - **A finger already down.** Its touch ends as it's covered, as Android ends one that another view takes: a slider goes back to the
 *   value it had, and a hold, a tap or a drag comes to nothing. What the finger still does until it's lifted reaches nobody.
 * - **TalkBack.** The page [view] isn't in its tree meanwhile, and is again, as it was, before anyone sees it.
 *
 * Main thread.
 */
internal class PageBehind(private val view: () -> View?, private val send: (MotionEvent) -> Unit) {
    /** By the photos or a shard's full screen. */
    var covered = false
        set(value) { if (field != value) { field = value; if (value) end(); hide() } }

    /** By the black, until the finger that woke the panel is up. */
    var dark = false
        set(value) { if (field != value) { field = value; if (value) end(); hide() } }

    /** By the opaque settings menu. */
    var settings = false
        set(value) { if (field != value) { field = value; if (value) end(); hide() } }

    private class Shut(val view: View, val was: Int)
    private var shut: Shut? = null

    /** The gesture under way as its fingers last were, or null. */
    private var gesture: MotionEvent? = null
    private var ended = false
    private var sending = false
    private var endAfter = false

    /** Hides [view] from TalkBack, or shows it again. Also for a page that comes when it's covered already, in an activity started over in the dark. */
    fun hide() {
        val now = view().takeIf { covered || dark || settings }
        if (shut?.view === now) return
        shut?.run { view.importantForAccessibility = was }
        shut = now?.let { v -> Shut(v, v.importantForAccessibility).also { v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS } }
    }

    /** Every touch on the window: [on] takes it further, unless it's what's left of one that ended here. */
    fun touch(ev: MotionEvent, on: () -> Boolean): Boolean {
        val rest = ended && ev.actionMasked != MotionEvent.ACTION_DOWN
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { ended = false; keep(ev) }
            // A finger more or less: Android ends a touch with the fingers it has.
            MotionEvent.ACTION_POINTER_DOWN -> if (!rest) keep(ev)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { ended = false; keep(null) }
        }
        if (rest) return true
        sending = true
        try {
            return on()
        } finally {
            sending = false
            if (endAfter) { endAfter = false; end() }
        }
    }

    private fun keep(ev: MotionEvent?) {
        gesture?.recycle()
        gesture = ev?.let(MotionEvent::obtain)
    }

    private fun end() {
        val last = gesture ?: return
        // A gesture can open a shard's full screen: whoever is dealing with this very event gets to finish.
        if (sending) { endAfter = true; return }
        gesture = null
        ended = true
        last.action = MotionEvent.ACTION_CANCEL
        send(last)
        last.recycle()
    }
}
