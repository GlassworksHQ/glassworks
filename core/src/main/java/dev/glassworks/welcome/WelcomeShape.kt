/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import kotlin.math.min

/**
 * Where the welcome's mark, title and button stand on one shape of screen: the middle of each as a part of its height,
 * [unit] the mark's unit and [size] the title's, in dp at the size it was drawn for. [lines]: the name has a line of its own.
 */
enum class WelcomeShape(private val width: Float, private val height: Float, val mark: Float, val unit: Float, val title: Float, val size: Float, val button: Float, val lines: Boolean) {
    WIDE(960f, 480f, 158f / 480f, 1.86f, 312f / 480f, 52f, 398f / 480f, false),
    SQUARE(560f, 560f, 196f / 560f, 2f, 368f / 560f, 46f, 458f / 560f, false),
    TALL(390f, 760f, 280f / 760f, 2.2f, 474f / 760f, 46f, 654f / 760f, true);

    /** How large everything is on a screen of [w] by [h] dp. */
    fun scale(w: Float, h: Float) = min(w / width, h / height)

    companion object {
        /** Wide where setup's own steps have the stack beside the words ([dev.glassworks.setup.SetupOverlay]). */
        fun of(w: Float, h: Float) = if (w >= h * 1.2f) WIDE else if (h > w * 1.2f) TALL else SQUARE
    }
}
