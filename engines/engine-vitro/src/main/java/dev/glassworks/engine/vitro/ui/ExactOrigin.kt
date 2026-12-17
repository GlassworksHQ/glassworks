/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.widget.LinearLayout
import kotlin.math.floor

/**
 * Where GeckoView draws what's inside a card that starts between device pixels (#2843). Skeleton: Vitro's placement
 * today, which rounds the card's origin and each offset in it apart.
 */
internal object ExactOrigin {
    /** Layout params that carry their child's origin fraction, set by the parent that places it. */
    interface Carrier {
        var originFraction: Float
    }

    fun roundHalfUp(x: Double): Int = floor(x + 0.5).toInt()

    fun fraction(exact: Double): Float = 0f

    fun snap(f: Float, offsetPx: Double): Int = roundHalfUp(offsetPx)

    fun of(view: View): Float = 0f

    fun place(parent: View, child: View, exactOffsetPx: Double): Int = roundHalfUp(exactOffsetPx)

    fun alignTile(card: CardSurface, content: View, anchor: View?, borderDp: Float, padDp: Float) = Unit
}

/** A [HorizontalStackRow]'s child params: a [LinearLayout.LayoutParams] that carries the child's origin fraction. */
internal class CarrierParams : LinearLayout.LayoutParams, ExactOrigin.Carrier {
    override var originFraction = 0f

    constructor(width: Int, height: Int) : super(width, height)
    constructor(source: android.view.ViewGroup.LayoutParams) : super(source)
    constructor(source: LinearLayout.LayoutParams) : super(source)
}
