/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/**
 * `hui-generic-entity-row`'s flex shrink for [natural] button widths (px, their end margins totalling [margins]):
 * the row is [rowPx] wide with a [density]-scaled 40 px badge and a `.info` of 24 px padding around a 30 % basis,
 * and each button gives up its share of the overflow by its own width, unless that goes under its [least] width,
 * where it stops and the others share the rest.
 */
internal fun entityRowFlexShrink(density: Float, rowPx: Float, natural: List<Float>, least: List<Float>, margins: Float): List<Float> {
    val basis = 0.3f * rowPx
    val fixed = 40f * density + 24f * density + margins + basis
    val target = natural.toMutableList()
    val frozen = BooleanArray(natural.size)
    repeat(natural.size + 1) {
        val live = natural.indices.filter { !frozen[it] }
        val liveBase = live.sumOf { natural[it].toDouble() }.toFloat() + basis
        val used = fixed + natural.indices.sumOf { (if (frozen[it]) target[it] else natural[it]).toDouble() }.toFloat()
        val over = used - rowPx
        if (over <= 0f) return target
        var violated = false
        for (i in live) {
            target[i] = natural[i] - over * natural[i] / liveBase
            if (target[i] < least[i]) {
                target[i] = least[i]
                frozen[i] = true
                violated = true
            }
        }
        if (!violated) return target
    }
    return target
}
