/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.text.Layout
import dev.glassworks.engine.vitro.ui.ExactTextClip
import kotlin.math.max
import kotlin.math.min

/**
 * Which characters of a drawn line the device run's dump counts as shown ([VitroDump]), as the web probe counts HA's
 * (lib/devicepage.mjs): a character is shown when the middle of its advance is inside the clip. Its advance, not its
 * ink: a glyph can overhang its advance (the "T" of "Thursday" pokes left of the edge it starts on) without being cut.
 *
 * The web reads GeckoView's advances against an edge in app units. Vitro's clip is whole px, so its right edge gets
 * half a px of slack for the fraction Gecko's box may end at; a view that knows its edge exactly ([ExactTextClip]) gets
 * none. A name cut bare at its box is read at Gecko's advances against its exact edge (`GeckoBareCut`): with the
 * slack, "Hall Lamp" kept a fourth letter whose middle is 0.05 px past the 143.0 edge both engines clip it at (#1305).
 */
internal object ShownChars {
    /** The right edge a character's middle may reach, screen px: [clipRight] with the slack, or the exact edge. */
    fun rightEdge(clipRight: Int, exactRight: Float?): Float =
        exactRight?.let { min(clipRight + SLACK, it) } ?: (clipRight + SLACK)

    /**
     * Where the char at [offset] of [layout]'s [line] starts and ends on screen, left to right: where [exact] says the
     * view draws it ([viewLeft] + its x), else where the layout places it from [originX].
     */
    fun span(layout: Layout, line: Int, offset: Int, originX: Float, viewLeft: Float, exact: ExactTextClip?): Pair<Float, Float> {
        exact?.drawnSpan(offset)?.let { (l, r) -> return viewLeft + l to viewLeft + r }
        val end = layout.getLineEnd(line)
        val gx0 = exact?.drawnX(offset)
        val gx1 = exact?.drawnX(offset + 1)
        val x0 = if (gx0 != null) viewLeft + gx0 else originX + layout.getPrimaryHorizontal(offset)
        val x1 = if (gx0 != null && gx1 != null) viewLeft + gx1
            else if (offset + 1 < end) originX + layout.getPrimaryHorizontal(offset + 1) else originX + layout.getLineRight(line)
        return min(x0, x1) to max(x0, x1)
    }

    /**
     * Whether a character from [l] to [r] is shown between [clipLeft] and [rightEdge] ([rightEdge]'s answer). [reach]
     * moves both edges out (or in, when negative): [EDGE] out and in read the characters on the edge ([VitroDump]'s
     * `outer` and `inner`).
     */
    fun shows(l: Float, r: Float, clipLeft: Int, rightEdge: Float, reach: Float = 0f): Boolean {
        val mid = (l + r) / 2f
        return mid >= clipLeft - SLACK - reach && mid <= rightEdge + reach
    }

    /**
     * How near the edge it's read against a character's middle is on the edge, inside or out, device px (#3079). The
     * engines place a glyph a few hundredths of a px apart: Bubble's "Kitchen Pendant" has its "d" at 111.024 device px
     * on HA's page and 110.963 in Vitro, against a scroll port's edge at 111.0. Such a character reads either way
     * (ParityGates.sameButEdge): sub-px rounding, which the parity bar doesn't chase. The web probe uses the same half
     * device px (lib/devicepage.mjs, `EDGE`).
     */
    const val EDGE = 0.5f

    private const val SLACK = 0.5f
}
