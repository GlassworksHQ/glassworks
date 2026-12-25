/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

/**
 * How much of the welcome a device draws, from all of it down. [WelcomeGlass] picks the first one whose dearest moment
 * fits a frame, before anything moves; below the last there is the plain one, without 3D graphics.
 */
enum class WelcomeLevel(
    /** The picture's size against the screen's while things fly. Before and after, when little moves, it's whole. */
    val scale: Float,
    val splinters: Int,
    val specks: Int,
    /** Steps along each ray of light, 0 without. */
    val rays: Int,
    /** The rings part the colors of what's behind them. */
    val split: Boolean,
    /** The wide halo, over the near one. */
    val wide: Boolean,
) {
    FULL(1f, WelcomeMotion.SPLINTERS, WelcomeMotion.DUST, 16, true, true),
    GOOD(0.75f, WelcomeMotion.SPLINTERS, 200, 10, true, true),
    LEAN(0.6f, 32, 120, 6, false, true),
    BARE(0.5f, 12, 60, 0, false, false),
}
