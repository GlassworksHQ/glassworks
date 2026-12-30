/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

/**
 * How much of the welcome a device draws, from all of it down. Before anything moves, [WelcomeChoice] picks a starting
 * level from `FULL` (and `BARE` if needed) and rules out chips that are hopeless; during playback, [WelcomeGlass] steps
 * down on sustained slow frames (skipping a level when far over budget), and gives up to the plain scene only
 * when playback is clearly slow with no level left to step down to. Every level has the burst, the flash and the glow.
 */
enum class WelcomeLevel(
    /** The picture's size against the screen's while things fly. Before and after, when little moves, it's whole. */
    val scale: Float,
    val splinters: Int,
    val specks: Int,
    /** The rings part the colors of what's behind them. */
    val split: Boolean,
) {
    FULL(1f, WelcomeMotion.SPLINTERS, WelcomeMotion.DUST, true),
    GOOD(0.75f, WelcomeMotion.SPLINTERS, 200, true),
    LEAN(0.6f, 32, 120, false),
    BARE(0.5f, 12, 60, false),
}
