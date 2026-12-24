/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.view.WindowInsets
import android.widget.FrameLayout
import dev.glassworks.platform.Platform

/**
 * Keeps what's in it between Android's bars, clear of the cutout and above the keyboard. From Android 15 an app draws
 * under all of them; before, the window already keeps clear and there's nothing left to add. The views inside never
 * hear of the insets, so none of them keeps clear a second time: Vitro does so by itself, Home Assistant's own pages
 * in the browser engine don't.
 */
internal class InsetFrame(context: Context) : FrameLayout(context) {
    override fun dispatchApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val (left, top, right, bottom) = Platform.safeAreaInsets(insets, rootView)
        setPadding(left, top, right, maxOf(bottom, Platform.imeBottom(insets)))
        return insets
    }
}
