/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.app.Instrumentation
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector

/** The windows this app has in front of its activity: a list or a dialog that a card opened. */
object AppWindows {
    /**
     * Presses Back in the one that has the focus, which closes it, as the key does at the panel. [activity] is the
     * activity's own window. [done] gets whether there was one, on any thread. Main thread.
     */
    fun back(activity: View, done: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // Android gives the key to the window in front, and only if that's this app's own; it can't be sent from here.
            Thread({ done(runCatching { Instrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK) }.isSuccess) }, "glassworks-back").start()
            return
        }
        val front = WindowInspector.getGlobalWindowViews().lastOrNull { it !== activity && it.isShown && it.hasWindowFocus() && ofActivity(it) }
        front?.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        front?.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        done(front != null)
    }

    /** An activity's dialog or popup, not an overlay over every app: a panel's code or a question of its own isn't closed from here. */
    private fun ofActivity(root: View) =
        (root.layoutParams as? WindowManager.LayoutParams)?.type in WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW..WindowManager.LayoutParams.LAST_SUB_WINDOW
}
