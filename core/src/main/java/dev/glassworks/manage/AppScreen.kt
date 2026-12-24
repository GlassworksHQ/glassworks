/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * The app's [PanelScreen]: the activity gives it the picture ([picture]) while it's there, the service the overlay that
 * says which panel this is ([show]). Neither there: it says so.
 */
class AppScreen : PanelScreen {
    /** Draws the screen now. Main thread. */
    @Volatile var picture: ((maxSide: Int, done: (PanelScreen.Shot) -> Unit) -> Unit)? = null

    /** Shows a name across the screen; null, or why it can't. Any thread. */
    @Volatile var show: ((name: String) -> String?)? = null

    /** Says who controls the panel, or stops saying it; null, or why it can't. Any thread. */
    @Volatile var banner: ((who: String?, stop: () -> Unit) -> String?)? = null

    /** What the activity does with a browser's touch. Main thread. */
    interface Hands {
        fun touch(gesture: ManageRemote.Gesture, done: (String?) -> Unit)
        fun press(key: PanelScreen.Key, done: (String?) -> Unit)
    }

    @Volatile var hands: Hands? = null

    override fun controlled(who: String?, stop: () -> Unit): String? {
        val banner = banner ?: return manageText("manage.screen.none")
        return banner(who, stop)
    }

    override fun touch(gesture: ManageRemote.Gesture, done: (String?) -> Unit) = withHands(done) { it.touch(gesture, done) }

    override fun press(key: PanelScreen.Key, done: (String?) -> Unit) = withHands(done) { it.press(key, done) }

    private fun withHands(done: (String?) -> Unit, act: (Hands) -> Unit) {
        Handler(Looper.getMainLooper()).post { hands?.let(act) ?: done(manageText("manage.screen.none")) }
    }

    override fun picture(maxSide: Int, done: (PanelScreen.Shot) -> Unit) {
        val asked = SystemClock.uptimeMillis()
        Handler(Looper.getMainLooper()).post {
            // Read here, not before: the activity may go while this waits its turn. A busy panel that gets to it only once
            // nobody waits any more has better things to do.
            val take = picture
            if (take == null || SystemClock.uptimeMillis() - asked > PanelScreen.WAIT_MS) done(PanelScreen.Shot.Nothing) else take(maxSide, done)
        }
    }

    override fun identify(name: String): String? {
        val show = show ?: return manageText("manage.screen.none")
        return show(name)
    }
}
