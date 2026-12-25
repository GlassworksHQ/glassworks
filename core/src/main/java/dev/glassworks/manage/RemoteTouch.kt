/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View

/** What stands on the panel's screen as a browser wants to touch it. */
class RemoteView(
    /** The panel says who is in control. */
    val inControl: Boolean,
    /** Something of the panel's own for the person in front of it: its menu, setup, a QR code. */
    val ownPrivate: Boolean,
    /** Something private on the page ([dev.glassworks.engine.ShowsPrivate]). */
    val pagePrivate: Boolean,
    val lit: Boolean,
    /** The app's own window is what a touch reaches. */
    val front: Boolean,
) {
    /**
     * Why [key] or, with none, a touch does nothing now; null when it's played. Whoever opened something private on the page
     * from afar can leave it with Back, unseen: that alone.
     */
    fun refuses(key: PanelScreen.Key? = null): String? = when {
        !inControl -> manageText("manage.remote.ended")
        ownPrivate || pagePrivate && key != PanelScreen.Key.BACK -> manageText("manage.remote.private")
        !lit -> manageText("manage.remote.dark")
        !front -> manageText("manage.remote.covered")
        else -> null
    }
}

/**
 * Plays a browser's gesture on the panel ([ManageRemote]) as a finger would make it, at its own pace, so a hold is a hold
 * and a swipe is a swipe. It goes to the activity's layers, so it lands on what the picture shows there. Main thread.
 *
 * A real finger always wins: [finger] ends the gesture under way, and none starts until [FINGER_MS] after it lifts.
 */
class RemoteTouch(
    private val target: View,
    /** Why the panel takes no touch now, or null when it does. Asked again before each step. */
    private val refused: () -> String?,
    private val now: () -> Long = SystemClock::uptimeMillis,
) {
    private val main = Handler(Looper.getMainLooper())
    /** A finger is on the screen now, and when the last one lifted. */
    private var fingerOn = false
    private var liftedAt: Long? = null

    /** The gesture under way: how to end it early. */
    private var cancel: ((String) -> Unit)? = null

    /** Someone touches the screen itself ([down]), or lets go. */
    fun finger(down: Boolean) {
        fingerOn = down
        if (down) cancel?.invoke(manageText("manage.remote.finger")) else liftedAt = now()
    }

    /** The browser's control is over: the gesture under way ends as if the finger had slipped off, pressing nothing. */
    fun release() { cancel?.invoke(manageText("manage.remote.ended")) }

    fun play(g: ManageRemote.Gesture, done: (String?) -> Unit) {
        val why = refused() ?: manageText("manage.remote.finger").takeIf { cancel != null || fingerOn || liftedAt?.let { now() - it < FINGER_MS } == true }
        if (why != null) return done(why)
        val start = now()
        val w = (target.width - 1).coerceAtLeast(0)
        val h = (target.height - 1).coerceAtLeast(0)
        fun send(action: Int, p: ManageRemote.Gesture.Point) {
            val e = MotionEvent.obtain(start, now(), action, p.x * w, p.y * h, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            try { target.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        var last = g.points.first()
        val token = Any()
        fun end(answer: String?) {
            main.removeCallbacksAndMessages(token)
            cancel = null
            done(answer)
        }
        fun stop(answer: String) {
            // Its end is cleared first: a cancelled touch may open something that looks here again.
            cancel = null
            send(MotionEvent.ACTION_CANCEL, last)
            end(answer)
        }
        cancel = ::stop
        send(MotionEvent.ACTION_DOWN, last)
        for (p in g.points.drop(1)) main.postAtTime({
            val no = refused()
            if (no != null) stop(no) else { last = p; send(MotionEvent.ACTION_MOVE, p) }
        }, token, start + p.atMs)
        // A tap still takes a moment, as a finger's does.
        // The lift is what presses a button: not if the panel has stopped taking touches meanwhile.
        main.postAtTime({ refused()?.let(::stop) ?: run { send(MotionEvent.ACTION_UP, last); end(null) } }, token, start + g.points.last().atMs.coerceAtLeast(TAP_MS))
    }

    private companion object {
        const val FINGER_MS = 3_000L
        const val TAP_MS = 60L
    }
}
