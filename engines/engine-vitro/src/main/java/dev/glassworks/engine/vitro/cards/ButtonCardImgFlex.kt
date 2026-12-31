/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import kotlin.math.max
import kotlin.math.min

/**
 * button-card's `#img-cell` child sizing (src/styles.ts:241-269, src/button-card.ts:1624-1635, v7.1.1):
 * - When the card has no fixed height or aspect ratio, `#icon` is `position: relative` inside `#img-cell { display: flex }`
 *   (row axis, default `flex-shrink: 1`): a wider icon shrinks to the cell's inner width (`min-width: auto` = 0); a wider
 *   `img#icon` shrinks down to CSS Flexbox §4.5 `min-width: auto` (`min(naturalWidth, specifiedWidth)` for definite widths,
 *   `0` for `%` widths). When `position: absolute` applies (`fixedCard`), flex-shrink does not apply.
 * - `ha-state-icon#icon` has `max-height: 100%` by default (`styles.ts:258`), overridden by an explicit `max-height` or
 *   `max-height: none`; `img#icon` has no default `max-height`.
 */
internal object ButtonCardImgFlex {
    /** Content width along `#img-cell`'s row axis after flex-shrink (if in-flow). */
    fun rowShrinkWidth(
        desiredContent: Int,
        innerW: Int,
        padLR: Int,
        fixedCard: Boolean,
        showingPicture: Boolean,
        isPercentWidth: Boolean,
        naturalWidthPx: Int,
    ): Int {
        if (fixedCard) return desiredContent
        if (!showingPicture) return min(desiredContent, innerW)
        if (desiredContent + padLR <= innerW) return desiredContent
        val minContent = if (isPercentWidth) 0 else min(desiredContent, naturalWidthPx)
        return min(desiredContent, max(minContent, (innerW - padLR).coerceAtLeast(0)))
    }

    /** Exact-height companion to [rowShrinkWidth]; returns NaN when an in-flow picture shrinks against its intrinsic width. */
    fun exactRowShrinkWidth(iw: Float, inner: Float, fixedCard: Boolean, showingPicture: Boolean): Float {
        if (fixedCard || iw.isNaN() || iw <= inner) return iw
        return if (showingPicture) Float.NaN else inner
    }

    /** Clamps the child's measured height against explicit `max-height`, or `ha-state-icon#icon`'s default `100%`. */
    fun capHeight(
        rawH: Int,
        innerH: Int,
        maxHeight: ButtonCardCss.Length?,
        maxHeightNone: Boolean,
        showingPicture: Boolean,
        px: (Float) -> Int,
        dp: Float,
        baseFontPx: Float,
    ): Int = when {
        maxHeight != null -> min(rawH, px(maxHeight.px(innerH / dp, baseFontPx)))
        !showingPicture && !maxHeightNone -> min(rawH, innerH)
        else -> rawH
    }
}
