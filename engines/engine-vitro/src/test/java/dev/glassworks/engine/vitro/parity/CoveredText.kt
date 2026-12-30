/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.abs

/**
 * A text that an opaque shape hides whole on both sides (each reader's `covered`: HiddenText.kt, lib/devicepage.mjs):
 * what its box holds is the shape's ink, so its weight and color say nothing about it. It still has to be there on both
 * sides, the same words at the same place, or it's judged like any other.
 */
object CoveredText {
    /** How far the two boxes may sit apart, each in its own card, device px. */
    const val MAX_APART_PX = 2

    /** Whether [pair] is hidden on both sides. [webSlot] and [vitroSlot]: each side's card, screen px. */
    fun hidden(pair: ParityGates.TextPair, webSlot: IntArray, vitroSlot: IntArray): Boolean {
        val w = pair.web
        val v = pair.vitro ?: return false
        if (!w.covered || !v.covered || pair.problems.isNotEmpty() || !ParityGates.samePairedText(pair)) return false
        val a = w.box ?: return false
        val b = v.box ?: return false
        return (0..1).all { abs((a[it] - webSlot[it]) - (b[it] - vitroSlot[it])) <= MAX_APART_PX } && (2..3).all { abs(a[it] - b[it]) <= MAX_APART_PX }
    }
}
