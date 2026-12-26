/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs

/**
 * One line that HA draws as several texts and Vitro as one ("Open", "·" and "75%" against "Open · 75%"), put together as
 * a pair whose words are the same, so its place, width and weight are measured as any other text's (#4409). The text gates only
 * measure a pair with the same words, and the ink and shape gates leave every text's box out, so nothing measured these.
 */
internal object JoinedTexts {
    /** HA's pieces are on one line when their middles are at most this share of the taller one apart ("→" has a taller box). */
    private const val SAME_LINE = 0.25

    /** Two reported colors more than this many levels apart in a channel are told ([Lines.colors]). */
    private const val MAX_COLOR = 16

    /** What to measure: [pairs] and the web's [runs], the pieces of a line gone from both and the line in their place. */
    class Lines(val pairs: List<ParityGates.TextPair>, val runs: List<ParityGates.Run>) {
        /**
         * The joined lines both sides report in another color, for the report's notes: a line's weight is read against each
         * side's own color, so it says nothing of this. Told, not failed: HA's page reports the tint a button lays over its
         * text and Vitro doesn't (194 against 225, the pixels the same).
         */
        val colors: List<String> get() = pairs.mapNotNull { p ->
            val a = p.web.color ?: return@mapNotNull null
            val b = p.vitro?.color ?: return@mapNotNull null
            val apart = listOf(16, 8, 0).maxOf { abs((a shr it and 0xff) - (b shr it and 0xff)) }
            if (p.web !in joined || apart <= MAX_COLOR) null
            else "color reported otherwise: “${p.web.visible.take(40)}” web ${hex(a)}, Vitro ${hex(b)}"
        }

        internal var joined: Set<ParityGates.Run> = emptySet()
    }

    /**
     * [pairs] with one pair for each one-line Vitro run that several web runs, or one with other white space, make up whole.
     * The pieces stay as they are where one is missing, cut or faded, or of another size or color (a line's weight is read
     * against one color), and where they aren't on one line. Their font weights may differ: the ink says whether Vitro's do.
     */
    fun of(pairs: List<ParityGates.TextPair>, webRuns: List<ParityGates.Run>): Lines {
        val byVitro = IdentityHashMap<ParityGates.Run, MutableList<ParityGates.Run>>()
        for (p in pairs) {
            val v = p.vitro ?: continue
            if (p.web === v || p.problems.isNotEmpty() || ParityGates.samePairedText(p)) continue
            byVitro.getOrPut(v) { ArrayList() } += p.web
        }
        val line = IdentityHashMap<ParityGates.Run, ParityGates.Run>()
        for ((v, pieces) in byVitro) join(pieces, v)?.let { joined -> pieces.forEach { line[it] = joined } }
        if (line.isEmpty()) return Lines(pairs, webRuns)
        val done = Collections.newSetFromMap(IdentityHashMap<ParityGates.Run, Boolean>())
        return Lines(
            pairs.mapNotNull { p -> line[p.web]?.let { if (done.add(it)) ParityGates.TextPair(it, p.vitro, emptyList()) else null } ?: p.takeIf { p.web !in line } },
            webRuns.filter { it !in line } + done,
        ).apply { joined = done }
    }

    private fun join(pieces: List<ParityGates.Run>, vitro: ParityGates.Run): ParityGates.Run? {
        if (vitro.box == null || vitro.lines != 1 || '…' in vitro.visible) return null
        val boxes = pieces.map { it.box ?: return null }
        val first = pieces[0]
        if (pieces.any { it.lines != 1 || it.faded || '…' in it.visible || it.color != first.color || abs(it.size - first.size) > 0.05 }) return null
        val middles = boxes.map { it[1] + it[3] / 2.0 }
        if (middles.max() - middles.min() > SAME_LINE * boxes.maxOf { it[3] }) return null
        // The pieces are Vitro's line in reading order: the web's texts come in the page's order, which is how a line reads,
        // right to left too, wherever each piece then stands.
        if (pieces.joinToString("") { letters(it.visible) } != letters(vitro.visible)) return null
        val left = boxes.minOf { it[0] }
        val top = boxes.minOf { it[1] }
        val box = intArrayOf(left, top, boxes.maxOf { it[0] + it[2] } - left, boxes.maxOf { it[1] + it[3] } - top)
        return ParityGates.Run(vitro.visible, vitro.visible, 1, box, first.size, pieces.maxOf { it.weight }, first.color)
    }

    private fun hex(color: Int) = "#%06x".format(color and 0xffffff)

    private fun letters(s: String): String = s.filterNot { it.isWhitespace() || it == '\u00A0' || it == '\u200B' || it == '\u061C' || it in '\u200E'..'\u200F' || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
}
