/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.ExactTextClip
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import java.text.Bidi

/**
 * A name an entities row cuts bare at its box, read as GeckoView lays it out ([ExactTextClip]): each char at GeckoView's
 * advances ([GeckoTextCut.advances], app units, kerning included) from where the name starts, and the clip at the box's
 * edge with no slack. The device run's web probe reads HA's cut name by Gecko's range rects, a char shown when its
 * advance's middle is inside `.info`'s padding box (lib/devicepage.mjs); the dump reads Vitro's the same way with this.
 *
 * At 150 px both engines clip a toggle row's name at 143.0 device px from the card's left, and the fourth letter of
 * "Hall Lamp" has its middle 0.05 px past it: 143.05 at Gecko's advances, 143.06 at Android's. The dump gave the row's
 * whole-px clip half a px of slack and read "Hall" against HA's "Hal" (#1305). Here the clip is the edge itself, with
 * no slack, and the advances are Gecko's, not Android's float sums, which can drift from Gecko's rounded ones by a
 * third of a px over a line (#1379) where a letter's middle may sit a hundredth of a px from the edge ("Pati"'s "i" is
 * 0.025 inside). Both screens draw the same pixels there, the letter's stem half cut, so only the reading moves; the
 * glyphs stay where Android draws them (vitro-device-parity.md, "A name cut bare at its box").
 *
 * [left] and [clipRight] are the name's start and its clip's right edge in the row's px. The line is left to right, as
 * [EntityRowView.squeezes] cuts a name bare only then, but it may hold right-to-left text, a Hebrew name in an English
 * dashboard (#2828): its runs go in visual order, a right-to-left one reversed, so the chars at the line's left are the
 * end of that run, as GeckoView draws them ([drawnSpan]).
 *
 * In a right-to-left page ([rtl]) the line is right to left: GeckoView starts it at the box's right edge ([boxRight],
 * its exact edge, which [clipRight] rounds) and cuts it at the left, so the chars that show are its first ones, on the
 * right. Read from the left, a logbook's "דלת" cut bare in a Hebrew page kept "ת" where the strip showed "ד" (#3116).
 */
internal class GeckoBareCut(
    text: CharSequence, paint: android.graphics.Paint, private val left: Int, clipRight: Int, density: Float, rtl: Boolean = false,
    boxRight: Float = clipRight.toFloat(),
) : ExactTextClip {
    /** Each char's left and right edge, device px from the name's start (2 per char), and (last) where the text ends. */
    private val edges: FloatArray = run {
        val au = GeckoTextCut.appUnitsPerDevPx(density)
        val adv = GeckoTextCut.advances(text, paint, au)
        val out = FloatArray(2 * adv.size + 1)
        val bidi = Bidi(text.toString(), if (rtl) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_LEFT_TO_RIGHT)
        val levels = ByteArray(bidi.runCount) { bidi.getRunLevel(it).toByte() }
        val runs = Array<Any>(levels.size) { it }
        Bidi.reorderVisually(levels, 0, runs, 0, runs.size)
        var x = 0L
        for (run in runs) {
            val r = run as Int
            val chars = bidi.getRunStart(r) until bidi.getRunLimit(r)
            for (i in if (levels[r] % 2 == 0) chars else chars.reversed()) {
                out[2 * i] = x.toFloat() / au
                x += adv[i]
                out[2 * i + 1] = x.toFloat() / au
            }
        }
        out[2 * adv.size] = x.toFloat() / au
        // Right to left, the line ends at the box's right edge: every char moves by what's left of the box.
        if (rtl) {
            val by = (boxRight - left) - out[2 * adv.size]
            for (i in out.indices) out[i] += by
        }
        out
    }

    override val textShiftPx: Float get() = 0f

    override val clipRightPx: Float = clipRight.toFloat()

    /** Where the char at [offset] starts on a left-to-right line, its left edge (the text's length: where it ends). */
    override fun drawnX(offset: Int): Float? = edges.getOrNull(2 * offset)?.let { left + it }

    override fun drawnSpan(offset: Int): Pair<Float, Float>? =
        if (offset in 0 until edges.size / 2) left + edges[2 * offset] to left + edges[2 * offset + 1] else null
}
