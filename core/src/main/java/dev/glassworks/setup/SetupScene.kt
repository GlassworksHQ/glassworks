/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.graphics.Bitmap
import android.view.View
import dev.glassworks.pane.SetupHost

/**
 * The setup screen's words and buttons, for a part of setup that draws one scene of its own at a time ([WifiHere],
 * [HomeSearch]). What a draw doesn't set isn't there. Main thread.
 */
internal interface SetupScene {
    fun title(text: String)
    fun body(text: String)

    /** The line under it all: what went wrong ([bad]), or just news. */
    fun line(text: String, bad: Boolean)
    fun content(view: View)

    /** The panel looks for something, or waits for it: rings go out from the stack meanwhile. */
    fun seeks()

    /** This didn't work, and the words are about that: the light goes low, and a rose dot stands before them unless they say it themselves ([dot]). */
    fun trouble(dot: Boolean = true)

    /** The one white button. */
    fun go(text: String, tap: () -> Unit)

    /** Buttons that are only their words: the first, and one more after it. */
    fun quiet(text: String, tap: () -> Unit)
    fun quieter(text: String, tap: () -> Unit)

    /** What to do about what the [line] says: right under it, where there's a keyboard to cover the buttons. */
    fun remedy(text: String, tap: () -> Unit) = quiet(text, tap)
    fun more(title: String, items: List<SetupMore.Item>)

    /** Draws the step again: something changed here, and nothing new came from outside. */
    fun again()
}

/** What this app's own steps may do on the stage beside their words. A pane's [dev.glassworks.pane.SetupHost] is one of these. */
internal interface StageHost : SetupHost {
    /** During a draw: the stack holds up [picture], the dashboard called [name]. */
    fun hold(picture: Bitmap, name: String)

    /** A band of light crosses what it holds: something about it changed. */
    fun sweep()
}

/** A step of this app with more than one scene: the arrow goes back through them before it leaves the step. */
internal interface ScenesOfItsOwn {
    val canGoBack: Boolean
    fun back()

    /** Setup is off the screen: the pictures it made go. */
    fun letGo()
}
