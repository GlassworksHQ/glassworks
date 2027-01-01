/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.ImageView

/** hui-image's `fit_mode` (`hui-image.ts:294-339`, `485-516`): `cover` (default), `contain`, or `fill`. */
internal fun scaleTypeFor(fitMode: String?): ImageView.ScaleType = when (fitMode) {
    "contain" -> ImageView.ScaleType.FIT_CENTER
    "fill" -> ImageView.ScaleType.FIT_XY
    else -> ImageView.ScaleType.CENTER_CROP
}

/** Whether [fitMode] is one of CSS's: Home Assistant's `object-fit` drops any other, as if none was set. */
internal fun isFitMode(fitMode: String?) = fitMode == "cover" || fitMode == "contain" || fitMode == "fill"

/**
 * A picture's fit in its box, which has [ownShape] or another. In one of its own it fills the box's whole px, as GeckoView
 * has it, whatever its [fitMode]: cropped to them, its far edges were up to half a px off (#2207).
 */
internal fun ImageView.fitBox(ownShape: Boolean, fitMode: String?) {
    val fit = if (ownShape) ImageView.ScaleType.FIT_XY else scaleTypeFor(fitMode)
    if (scaleType != fit) scaleType = fit
}
