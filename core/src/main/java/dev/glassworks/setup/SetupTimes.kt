/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

/** How long the panel's setup waits before it says something else, all in one place. */
object SetupTimes {
    /** A join to a network that takes longer than this says how long it may be. */
    const val JOIN_LONG_MS = 10_000L

    /** Looking for Home Assistant for this long, it says that it's still at it. */
    const val FIND_STILL_MS = 6_000L

    /** Where a look can't find anything new, as without Wi-Fi, one that somebody asks for lasts this long all the same. */
    const val FIND_NO_USE_MS = 1_800L

    /** After this long it says that there's none, and offers to take an address. It goes on looking all the same. */
    const val FIND_NOTHING_MS = 12_000L

    /** A phone that opened the sign-in code has this long, as Home Assistant's own link has ([dev.glassworks.auth.StateStore]). */
    const val PHONE_MS = 10 * 60_000L
}
