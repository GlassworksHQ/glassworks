/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.WindowInsets
import dev.glassworks.platform.Platform

/**
 * HA's `--safe-area-inset-*` (`env(safe-area-inset-*)`), in device px: what the window's visible system bars and its
 * display cutout still cover once the frame has taken its share (the insets the view is given, not the window's).
 * Physical sides, as HA's CSS reads them (`--safe-area-inset-left` even right to left).
 */
internal data class SafeArea(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object {
        val NONE = SafeArea(0, 0, 0, 0)

        /**
         * The safe area [insets] leave [view] (Platform.safeAreaInsets: the system bars and the cutout, the larger;
         * not the bars its window's legacy immersive flags hide).
         */
        fun of(insets: WindowInsets, view: View): SafeArea {
            val (left, top, right, bottom) = Platform.safeAreaInsets(insets, view.rootView)
            return SafeArea(left, top, right, bottom)
        }
    }
}
