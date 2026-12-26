/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

/**
 * The length from [fromCss] to [toCss], both counted from the same edge, in whole px: each end where GeckoView draws it.
 * Lengths side by side made this way end where their sum does. Cut one by one ([VitroCardContext.px]) they lose up to a
 * px each: the 16, 8, 24 and 24 px before a row's name came to 93 px at 1.33x, not 96 (#4528).
 */
internal fun VitroCardContext.span(fromCss: Float, toCss: Float): Int = span(dp, fromCss, toCss)

/** The same for a view that only knows its density, [dp]. */
internal fun span(dp: Float, fromCss: Float, toCss: Float): Int =
    ExactOrigin.roundHalfUp(toCss * dp.toDouble()) - ExactOrigin.roundHalfUp(fromCss * dp.toDouble())
