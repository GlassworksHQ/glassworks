/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.abs

/**
 * HA can report separate spans (even separate rows) where Vitro has a single TextView. Its box
 * and paint describe the whole, not the piece. Locate the piece by HA's box relative to the slot,
 * then compare the actual strokes. The word check has already accounted for each occurrence.
 */
internal object FragmentInk {
    class Result(val checked: Int, val fadedColors: Int, val colors: Int, val problems: List<String>)

    fun measure(pairs: List<ParityGates.TextPair>, web: CutInk.Side, vitro: CutInk.Side, density: Float): Result {
        var checked = 0
        var colors = 0
        var faded = 0
        val problems = mutableListOf<String>()
        for (pair in pairs) {
            if (pair.problems.isNotEmpty() || ParityGates.samePairedText(pair)) continue
            val crop = locate(pair, web, vitro, density) ?: continue
            val paint = DeviceTextColor.check(listOf(crop), web, vitro)
            colors += paint.checked
            faded += paint.faded
            val (a, b) = ParityGates.pairedProfiles(crop, web.px, web.w, web.h, vitro.px, vitro.w, vitro.h, density, emptyList(), emptyList()) ?: (null to null)
            if (a == null || b == null || a.mass <= 0 || a.unjudged != null || b.unjudged != null) {
                problems += paint.problems
                continue
            }
            checked++
            if (paint.problems.isNotEmpty() && !sameStroke(web, a, vitro, b)) problems += paint.problems
            val label = pair.web.visible
            val dy = b.top - vitro.y - (a.top - web.y)
            val bottom = dy + b.height - a.height
            val dx = b.left - vitro.x - (a.left - web.x) - cutShift(pair, web, vitro)
            val right = dx + b.width - a.width
            val limit = ParityGates.MAX_TEXT_SIDEWAYS_PX
            val reason = when {
                b.mass <= 0 -> "missing ink"
                maxOf(abs(dy), abs(bottom)) > ParityGates.MAX_TEXT_ROWS_CSS * density -> "ink top $dy, bottom $bottom px"
                a.left >= 0 && b.left >= 0 && (minOf(dx, right) > limit || maxOf(dx, right) < -limit) -> "ink left $dx, right $right px"
                abs(b.width - a.width) > ParityGates.widthSlackCss(density) * density &&
                    abs(b.width.toDouble() / a.width - 1) > ParityGates.widthTolerance(density) -> "ink width ${b.width} px, expected ${a.width}"
                abs(b.weight / a.weight - 1) > ParityGates.weightTolerance(label, density) -> "ink weight ${Math.round(100 * b.weight / a.weight)}% of the web's"
                else -> null
            }
            if (reason != null) problems += "text fragment “${label.take(40)}”: $reason"
        }
        return Result(checked, faded, colors, problems)
    }

    private fun cut(p: ParityGates.TextPair) = '…' in p.web.visible || p.vitro?.visible?.contains('…') == true

    private fun rtl(run: ParityGates.Run) = when (run.visible.firstOrNull { it.isLetter() }?.directionality) {
        CharDirectionality.RIGHT_TO_LEFT, CharDirectionality.RIGHT_TO_LEFT_ARABIC -> true
        else -> false
    }

    // A cut within the existing slack can shorten a centered or end-aligned line. Remove only
    // the change in advance around a shared anchor. The measured translation still counts.
    private fun cutShift(p: ParityGates.TextPair, web: CutInk.Side, vitro: CutInk.Side): Int {
        if (!cut(p)) return 0
        val a = p.web.weighBox ?: p.web.box ?: return 0
        val b = p.vitro?.let { it.weighBox ?: it.box } ?: return 0
        val left = b[0] - vitro.x - (a[0] - web.x)
        val advance = b[2] - a[2]
        val anchor = listOf(0, advance / 2, advance).minBy { abs(left + it) }
        if (abs(left + anchor) > ParityGates.MAX_TEXT_SIDEWAYS_PX) return 0
        return if (rtl(p.web)) advance - anchor else -anchor
    }

    private fun locate(p: ParityGates.TextPair, web: CutInk.Side, vitro: CutInk.Side, density: Float): ParityGates.TextPair? {
        val run = p.web
        val (start, y, w, h) = run.weighBox ?: run.box ?: return null
        val other = p.vitro?.let { it.weighBox ?: it.box } ?: return null
        // Leave the ellipsis and the unmatched suffix out. The shared prefix starts on the right in RTL.
        val width = if (cut(p)) minOf(w, other[2]) - (density * run.size).toInt() else w
        val x = if (cut(p) && rtl(run)) start + w - width else start
        if (width < 3 || h < 3 || x < 0 || y < 0 || x + width > web.w || y + h > web.h) return null
        val left = x - web.x + vitro.x + cutShift(p, web, vitro)
        val top = y - web.y + vitro.y
        // Select the crop with the closest pixels inside the existing placement limits. Retain its
        // absolute position so a shift cannot be subtracted from the subsequent placement check.
        var best = Double.MAX_VALUE
        var found: IntArray? = null
        val vertical = (density * ParityGates.MAX_TEXT_ROWS_CSS).toInt()
        val horizontal = ParityGates.MAX_TEXT_SIDEWAYS_PX
        for (dy in -vertical..vertical) for (dx in -horizontal..horizontal) {
            val l = left + dx
            val t = top + dy
            if (l < 0 || t < 0 || l + width > vitro.w || t + h > vitro.h) continue
            var diff = 0.0
            for (j in 0 until h) for (i in 0 until width) {
                diff += ParityGates.distance(web.px[(y + j) * web.w + x + i], vitro.px[(t + j) * vitro.w + l + i])
            }
            if (diff < best) {
                best = diff
                found = intArrayOf(l, t, width, h)
            }
        }
        val a = run.copy(box = intArrayOf(x, y, width, h), weighBox = null)
        val b = a.copy(box = found ?: return null)
        return ParityGates.TextPair(a, b, emptyList())
    }

    // A single thin stroke can straddle two columns. Subpixel placement redistributes the
    // color between them. Compare their sum in each channel on every row, with the same limit.
    private fun sameStroke(web: CutInk.Side, a: ParityGates.Profile, vitro: CutInk.Side, b: ParityGates.Profile): Boolean {
        if (a.width != 2 || b.width != 2 || a.left < 0 || b.left < 0 || a.height != b.height) return false
        fun sum(side: CutInk.Side, profile: ParityGates.Profile, y: Int, channel: Int): Int {
            val i = (profile.top + y) * side.w + profile.left
            return (side.px[i] shr channel and 255) + (side.px[i + 1] shr channel and 255)
        }
        return (0 until a.height).all { row ->
            listOf(16, 8, 0).all { abs(sum(web, a, row, it) - sum(vitro, b, row, it)) <= DeviceTextColor.LIMIT }
        }
    }
}
