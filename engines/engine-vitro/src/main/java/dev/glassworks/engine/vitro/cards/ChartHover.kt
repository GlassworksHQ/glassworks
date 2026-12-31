/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Region
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

private const val RGB = 0xFFFFFF

/** How far from a finger a line is still under it (half of zrender's `pointerSize` on a touch screen), and the circles it looks in. */
private const val REACH = 22
private const val CIRCLE = 4
private const val AROUND = 24

/** The narrowest a line is for a finger (`strokeContainThreshold`). */
private const val THIN = 5f

/** How many parts of a px the shapes are looked at in. */
private const val FINE = 4f

/** How many lines and areas were outlined to find the one under a finger (tests: none where every line is touched already). */
internal var outlinesMade = 0
    private set

internal class HoverEntry(val path: Path, val bounds: RectF, val color: Int)

/**
 * [under], for a chart whose [lit] lines have a point at the time and are touched anyway: only where one of [colors] isn't, as
 * it outlines every line, for each move of a finger too.
 */
internal fun ChartScene.alsoUnder(x: Float, y: Float, colors: Collection<Int>, lit: Collection<Int>): Int? {
    val touched = lit.mapTo(HashSet()) { it and RGB }
    return if (colors.all { it and RGB in touched }) null else under(x, y, colors)
}

/**
 * The color of the line or area of [colors] that a finger at [x], [y] is on, or the nearest to it: ECharts has that series
 * touched as well as those with a point at the time (`toggleHoverEmphasis`, LineView.ts). As zrender finds it (`findHover`,
 * Handler.ts): in wider and wider circles, the topmost at the first place that has one. Null with none that near.
 */
internal fun ChartScene.under(x: Float, y: Float, colors: Collection<Int>): Int? {
    val plot = plot ?: return null
    val ours = colors.mapTo(HashSet()) { it and RGB }
    val entries = hoverCache?.takeIf { it.size == order.size } ?: arrayOfNulls<HoverEntry>(order.size).also { hoverCache = it }
    val side = ((REACH + 1) * 2 * FINE).roundToInt()
    val near = Region(0, 0, side, side)
    val place = Matrix().apply { setTranslate(REACH + 1 - x, REACH + 1 - y); postScale(FINE, FINE) }
    val pad = REACH + 1f
    val minX = x - pad
    val maxX = x + pad
    val minY = y - pad
    val maxY = y + pad
    var pen: Paint? = null
    val transformed = Path()
    val shapes = ArrayList<Pair<Region, Int>>()
    for (idx in order.lastIndex downTo 0) {
        val item = order[idx]
        var entry = entries[idx]
        if (entry == null) {
            entry = when {
                item is ChartScene.Stroke && item.dash == null && item.color and RGB in ours -> {
                    val p = pen ?: Paint().apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.BEVEL; strokeCap = Paint.Cap.BUTT }.also { pen = it }
                    p.strokeWidth = max(item.width, THIN)
                    val outlined = Path()
                    p.getFillPath(item.path, outlined)
                    val b = RectF()
                    @Suppress("DEPRECATION")
                    outlined.computeBounds(b, true)
                    HoverEntry(outlined, b, item.color).also { entries[idx] = it }
                }
                item is ChartScene.Fill && item.color and RGB in ours -> {
                    val b = RectF()
                    @Suppress("DEPRECATION")
                    item.path.computeBounds(b, true)
                    HoverEntry(item.path, b, item.color).also { entries[idx] = it }
                }
                else -> continue
            }
        } else if (entry.color and RGB !in ours) {
            continue
        }
        val b = entry.bounds
        if (b.right < minX || b.left > maxX || b.bottom < minY || b.top > maxY) continue
        transformed.rewind()
        entry.path.transform(place, transformed)
        val region = Region().also { outlinesMade++ }
        if (region.setPath(transformed, near)) shapes += region to entry.color
    }
    if (shapes.isEmpty()) return null
    for (r in 0 until REACH step CIRCLE) for (i in 0 until if (r == 0) 1 else AROUND) {
        val dx = r * cos(2 * PI * i / AROUND).toFloat()
        val dy = r * sin(2 * PI * i / AROUND).toFloat()
        if (!plot.contains(x + dx, y + dy)) continue
        val px = ((REACH + 1 + dx) * FINE).toInt()
        val py = ((REACH + 1 + dy) * FINE).toInt()
        shapes.firstOrNull { it.first.contains(px, py) }?.let { return it.second }
    }
    return null
}
