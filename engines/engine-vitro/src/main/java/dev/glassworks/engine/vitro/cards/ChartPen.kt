/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * Parts are ported to Kotlin from zrender 6.1.0 (https://github.com/ecomfe/zrender), Copyright (c) 2017, Baidu Inc., under the
 * BSD 3-Clause License (LICENSES/BSD-3-Clause.txt): `rebuildPath` of `src/core/PathProxy.ts`. Changed: only what a line
 * chart's path needs, on Android's own.
 */

package dev.glassworks.engine.vitro.cards

import android.graphics.Path
import kotlin.math.abs
import kotlin.math.max

/**
 * What zrender draws of a line or its area, into [path] (`PathProxy.rebuildPath`): a straight piece no wider and no
 * taller than [IGNORED] device px ends where it began, and the next one starts there. A step chart whose steps are that
 * narrow so runs from value to value (half hours in a week's history on a small card, #3925). [dpr]: device px a CSS px.
 */
internal class ChartPen(val path: Path, dpr: Float) {
    private val ignored = IGNORED / max(dpr, 1f)
    private var fromX = 0f
    private var fromY = 0f

    /** The farthest of the ends left out since: the line still gets there when it ends. */
    private var leftX = 0f
    private var leftY = 0f
    private var left = 0f

    fun moveTo(x: Float, y: Float) { finish(); path.moveTo(x, y); from(x, y) }

    fun lineTo(x: Float, y: Float) {
        val dx = abs(x - fromX)
        val dy = abs(y - fromY)
        if (dx > ignored || dy > ignored) {
            path.lineTo(x, y)
            left = 0f
            return from(x, y)
        }
        val d = dx * dx + dy * dy
        if (d > left) { left = d; leftX = x; leftY = y }
    }

    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) { finish(); path.cubicTo(x1, y1, x2, y2, x, y); from(x, y) }

    fun close() { finish(); path.close() }

    fun finish() { if (left > 0f) { path.lineTo(leftX, leftY); left = 0f } }

    private fun from(x: Float, y: Float) { fromX = x; fromY = y }

    private companion object {
        /** LineView's `segmentIgnoreThreshold`. */
        const val IGNORED = 2f
    }
}
