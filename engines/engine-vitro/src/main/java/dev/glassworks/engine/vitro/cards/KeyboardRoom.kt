/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/** Tells from a dialog's own measures whether the on-screen keyboard takes a part of its window (#4189). */
internal class KeyboardRoom {
    /** The most height there has been at this width: with less, the keyboard is open. */
    private var most = 0
    private var width = 0

    /** Whether a dialog that measures [width] wide with [room] px of height has the keyboard under it. */
    fun taken(width: Int, room: Int): Boolean {
        if (width != this.width) most = 0
        this.width = width
        most = maxOf(most, room)
        return room < most
    }
}
