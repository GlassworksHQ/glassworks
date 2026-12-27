/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

/**
 * The panel's screen, for someone looking after it from the Manage page: a picture of it, and a way to tell which panel
 * on the wall it is. Any thread may call it.
 *
 * What a picture never holds: the panel's own settings menu, its setup, a code or a QR code. Those prove that someone
 * stands at the panel, so a browser that could read them off a picture would pass for that person.
 */
interface PanelScreen {
    /** The screen as it is now, its longer side at most [maxSide] px. [done] is called once, on any thread. */
    fun picture(maxSide: Int, done: (Shot) -> Unit)

    /** Wakes the screen and shows [name] across it for a few seconds; null, or why it can't. */
    fun identify(name: String): String?

    /**
     * Says on the panel that [who] controls it from a browser ([ManageRemote]), until called with null; [stop] is for the
     * person at the panel. Null, or why the panel can't say so.
     */
    fun controlled(who: String?, stop: () -> Unit): String? = manageText("manage.screen.none")

    /**
     * As [controlled], for someone who only looks at the screen as it changes ([ManageRemote]): it says so until [controlled] is
     * called with null. The panel's screen is neither woken nor kept on for it, and no touch lands.
     */
    fun watched(who: String, stop: () -> Unit): String? = manageText("manage.screen.none")

    /** Plays [gesture] on the screen as a finger would; [done] once it's over, with null or why not. */
    fun touch(gesture: ManageRemote.Gesture, done: (String?) -> Unit) = done(manageText("manage.screen.none"))

    /** What a panel's edge gestures and buttons do. */
    enum class Key { BACK, HOME, WAKE }

    fun press(key: Key, done: (String?) -> Unit) = done(manageText("manage.screen.none"))

    sealed class Shot {
        /** [asleep]: the screen is dark now, and this is what it shows once it wakes. */
        class Picture(val jpeg: ByteArray, val width: Int, val height: Int, val asleep: Boolean) : Shot()

        /** The panel shows something a picture leaves out: its settings, its setup or a QR code. */
        object Private : Shot()

        /** Another app is in front of the dashboard, or there's nothing on screen to picture yet. */
        object Nothing : Shot()
    }

    companion object {
        /** The longer side of a full picture, and of a small one for a list. */
        const val FULL = 1280
        const val SMALL = 640

        /** How long whoever asked for a picture waits for it: a slow panel may need seconds to draw itself. */
        const val WAIT_MS = 8_000L

        /** How long [identify] stays up, and the longest name it draws. */
        const val IDENTIFY_MS = 12_000L
        const val MAX_NAME = 60
    }
}

/**
 * What the update service knows, for the fleet's list: [version] is newer than the one that runs, or none is. [tap]: Android
 * asks someone at the screen before it installs.
 */
class PanelUpdate(val version: String?, val installing: Boolean, val tap: Boolean = false)
