/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import android.view.View
import android.view.ViewGroup

/**
 * A view with something on it for the person in front of the panel alone: an entity's details, with what may be a token among
 * its attributes. While one is on screen nobody takes a picture of the page: not Manage's, and not one the panel would show
 * behind a notification ([PageCapture]). `PagePictureGuardTest` finds a new place that takes one and doesn't ask.
 *
 * It has to be in the activity's own window, where it's looked for. A dialog's window is in no picture today, as each copies
 * or draws that one window alone; a picture of more than that has to look in the others too.
 */
interface ShowsPrivate {
    companion object {
        /** Whether one of them can be seen in [root], also as it fades out. Main thread. */
        fun on(root: View?): Boolean = root != null && root.isShown && seen(root)

        private fun seen(v: View): Boolean =
            v.visibility == View.VISIBLE && (v is ShowsPrivate || v is ViewGroup && (0 until v.childCount).any { seen(v.getChildAt(it)) })
    }
}
