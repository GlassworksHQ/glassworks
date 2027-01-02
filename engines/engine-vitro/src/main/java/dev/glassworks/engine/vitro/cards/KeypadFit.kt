/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/**
 * How large a code dialog's keypad is, CSS px: its round keys ([key]), how far apart they start ([across], [down]) and the room
 * [below] the keypad.
 *
 * Home Assistant's is one size, and on a low page it scrolls: at 480 x 480 the row with 0 and Submit is cut off. Here it gets smaller
 * until all of it shows ([of]). Where it fits, it's Home Assistant's ([FULL]).
 */
internal data class KeypadFit(val key: Float, val across: Float, val down: Float, val below: Float) {
    companion object {
        private const val PITCH = 80f
        private const val KEY = 56f
        private const val BELOW = 24f

        /** No key gets smaller than a finger needs. */
        const val KEY_MIN = 44f

        /** The gaps close this far before the keys get smaller, and further only once those are at [KEY_MIN]. */
        const val GAP_MIN = 8f

        val FULL = KeypadFit(KEY, PITCH, PITCH, BELOW)

        /**
         * The keypad of [columns] x [rows] in [width] x [height], the room under it included. The gaps close first, then the keys get
         * smaller, then the room below goes and what's left of the gaps. A page too low for that too (under 280 px) scrolls, as
         * Home Assistant's does.
         */
        fun of(columns: Int, rows: Int, width: Float, height: Float): KeypadFit {
            val below = (height - rows * (KEY_MIN + GAP_MIN)).coerceIn(0f, BELOW)
            val across = (width / columns).coerceIn(KEY_MIN, PITCH)
            val down = ((height - below) / rows).coerceIn(KEY_MIN, PITCH)
            val key = (minOf(across, down) - GAP_MIN).coerceIn(KEY_MIN, KEY)
            return KeypadFit(key, across, down, below)
        }
    }
}
