/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

/**
 * A text view placed by its baseline on a CSS line box it doesn't lay out itself: its own line is the font's, and the
 * CSS line is [cssLineHeightPx] tall (device px). The device parity run's dump (`VitroDump`, androidTest) weighs a one-line
 * run in its line box when that line is well under the font's glyph box and its size, as the web probe does, and reads
 * the line's height here, since the view's layout can't say it. The calendar's "+N" link is 11 px text on a 12 px line
 * (over 0.9 of its size, so both sides weigh its glyph box).
 */
internal interface CssLineHeight {
    val cssLineHeightPx: Float
}
