/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.graphics.Bitmap
import android.graphics.Rect
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The device run's one allowed difference: a card, or an icon or line in it, drawn exactly as HA draws it but one device
 * px up, down, left or right. Two engines round the same fraction to neighbouring pixels, nobody sees it on a panel, and
 * it still moved enough of a small icon's ink to fail the ink gate. The report gives such a card its own status
 * (`shifted`), so the list of them stays in sight. [MAX_PX] 0 makes the run strict again.
 *
 * Only the gates a move alone can fail are excused ([CHECKS]), and each is read again with the moved parts back in HA's
 * place. Text, line count, width, size, color and overflow still have to pass as drawn.
 */
object PixelShift {
    /** How far a part of a card may sit from HA's, device px. The one setting: 0 fails every shift, as before 2026-12-22. */
    const val MAX_PX = 1

    /** The gates a shift alone can fail. */
    val CHECKS = setOf("ink", "shape", "weight")

    /** Differing pixels this close, CSS px, belong to the same icon or line. */
    private const val JOIN_CSS = 2.0

    /** The most of a part's differing pixels the move may leave unexplained: where the engines antialias an edge apart. */
    private const val MAX_UNEXPLAINED = 0.10

    /** The most ink a part may gain or lose overall, of what differs. A move does neither; a clipped edge only loses. */
    private const val MAX_UNBALANCED = 0.20

    /** An icon's side, CSS px: strokes this close can be one icon's. An edge shorter than [EDGE_CSS] is a corner's antialiasing. */
    private const val ICON_CSS = 24f
    private const val EDGE_CSS = 6f

    /** A part of a card and where Vitro draws it from HA's place, device px. [box]: x, y, w, h in the crop. */
    data class Move(val dx: Int, val dy: Int, val box: IntArray) {
        override fun toString() = when {
            dy < 0 -> "${-dy} px up"
            dy > 0 -> "$dy px down"
            dx < 0 -> "${-dx} px left"
            else -> "$dx px right"
        }
    }

    /** [vitro]: Vitro's crop with every moved part back in HA's place. What didn't only move stays as Vitro drew it. */
    class Result(val vitro: IntArray, val moves: List<Move>)

    /** An accepted card: its [gates] once the [moves] are undone, and what the report says of them. */
    data class Accepted(val gates: DeviceParityReportTest.Gates, val moves: List<Move>) {
        val px: Int get() = moves.maxOf { maxOf(abs(it.dx), abs(it.dy)) }
        override fun toString() = "drawn " + moves.map { it.toString() }.distinct().joinToString()
    }

    /** One card as the ink and shape gates read it: both sides' [w] x [h] crops, device px, and what those gates leave out. */
    class Crop(
        val web: IntArray, val vitro: IntArray, val w: Int, val h: Int, val density: Float,
        /** Left out of the pixels and the region color, CSS px. */
        val unread: List<Rect>,
        /** The text boxes and masks (x, y, w, h, device px), and the ink gate's mask over them. */
        val leftOut: List<IntArray>, val inkMask: BooleanArray,
    )

    /**
     * [gates] once the one-px moves are undone, when a move is all that failed them: null when another gate fails too, when
     * nothing only moved, or when the card still isn't HA's with its parts back in place. [weigh] weighs the card's texts
     * again with each line that sits one px off back in HA's place, and says which lines those are.
     */
    fun judge(gates: DeviceParityReportTest.Gates, crop: Crop, maxPx: Int = MAX_PX, weigh: () -> Accepted? = { null }): Accepted? {
        val failing = gates.checks()
        if (maxPx < 1 || failing.isEmpty() || !CHECKS.containsAll(failing)) return null
        val texts = if ("weight" in failing) weigh() ?: return null else null
        val read = texts?.gates ?: gates
        val lines = texts?.moves.orEmpty()
        if (read.checks().isEmpty()) return Accepted(read, lines)
        val (w, h) = crop.w to crop.h
        val undone = undo(crop.web, crop.vitro, w, h, crop.density, ParityGates.boxMask(crop.leftOut, w, h, 1.0, 1.0), maxPx) ?: return null
        val sw = max(1, (w / crop.density).roundToInt()); val sh = max(1, (h / crop.density).roundToInt())
        val a = Bitmap.createBitmap(crop.web, w, h, Bitmap.Config.ARGB_8888); val b = Bitmap.createBitmap(undone.vitro, w, h, Bitmap.Config.ARGB_8888)
        val pixel = ParityDiff.compare(a, b, sw, sh, crop.unread)
        val back = read.copy(
            pixel = pixel.tolerant, region = pixel.region,
            ink = ParityGates.inkShare(ParityDiff.downsample(a, sw, sh), ParityDiff.downsample(b, sw, sh), pixel.differs, sw, crop.inkMask).share,
            ssim = ParityGates.worstSsim(crop.web, undone.vitro, w, h, crop.density, crop.leftOut).ssim,
        )
        pixel.image.recycle(); a.recycle(); b.recycle()
        return Accepted(back, undone.moves + lines).takeIf { back.checks().isEmpty() }
    }

    /** How far [p]'s line sits from HA's place in its slot ([web], [vitro]), when that's one px along one side: else null. */
    fun lineMove(p: ParityGates.TextPair, web: IntArray, vitro: IntArray): Move? {
        val a = p.web.box ?: return null
        val b = p.vitro?.box ?: return null
        val dx = (b[0] - vitro[0]) - (a[0] - web[0]); val dy = (b[1] - vitro[1]) - (a[1] - web[1])
        return if (abs(dx) + abs(dy) == 1) Move(dx, dy, a) else null
    }

    /**
     * Draws [p]'s line, which Vitro drew [move] off, back in HA's place on Vitro's screen [px] ([w] x [h]), and returns the
     * pair with its box there. A pixel both sides already agree on stays: a picture over the text didn't move with it.
     */
    fun putBack(
        p: ParityGates.TextPair, move: Move, web: IntArray, ww: Int, wh: Int, webSlot: IntArray, vitroSlot: IntArray, px: IntArray, w: Int, h: Int,
    ): ParityGates.TextPair {
        val v = requireNotNull(p.vitro)
        fun back(b: IntArray?) = b?.let { intArrayOf(it[0] - move.dx, it[1] - move.dy, it[2], it[3]) }
        val box = requireNotNull(back(v.box))
        val drawn = px.copyOf()
        for (y in box[1] until box[1] + box[3]) for (x in box[0] until box[0] + box[2]) {
            val wx = x - vitroSlot[0] + webSlot[0]; val wy = y - vitroSlot[1] + webSlot[1]
            if (x !in 0 until w || y !in 0 until h || x + move.dx !in 0 until w || y + move.dy !in 0 until h || wx !in 0 until ww || wy !in 0 until wh) continue
            if (!same(web[wy * ww + wx], drawn[y * w + x])) px[y * w + x] = drawn[(y + move.dy) * w + x + move.dx]
        }
        return p.copy(vitro = v.copy(box = box, weighBox = back(v.weighBox)))
    }

    /** One group of differing pixels under one candidate move. */
    private class Part(val px: IntArray, val box: IntArray, val dx: Int, val dy: Int, val signed: Long, val total: Long)

    /**
     * Undoes the moves of up to [maxPx] device px between [web] and [vitro] (the same [w] x [h] crop), leaving [masked]
     * pixels alone, or null when no part of the card only moved.
     */
    fun undo(web: IntArray, vitro: IntArray, w: Int, h: Int, density: Float, masked: BooleanArray, maxPx: Int = MAX_PX): Result? {
        val steps = (1..maxPx).flatMap { n -> listOf(0 to -n, 0 to n, -n to 0, n to 0) }
        if (steps.isEmpty()) return null
        val parts = clusters(BooleanArray(web.size) { !masked[it] && !same(web[it], vitro[it]) }, w, h, ceil(JOIN_CSS * density).toInt())
        // Each part under the moves that explain it. A filled shape's top and bottom edges are two parts, each of which
        // only gains or only loses: they count together, or not at all.
        val moved = LinkedHashSet<Part>()
        val oneSided = ArrayList<Part>()
        val sides = ArrayList<Part>()
        for (px in parts) {
            val fits = steps.mapNotNull { (dx, dy) -> explained(web, vitro, w, h, px, dx, dy) }
            val whole = fits.firstOrNull { balanced(it.signed, it.total) }
            if (whole == null) oneSided += fits else if (frameEdge(web, vitro, w, h, whole)) sides += whole else moved += whole
        }
        // A shape's edges that each only gain or only lose, next to each other in an icon or across a filled shape. What's
        // left without its other edge grew or was cut, so the card isn't only moved.
        for (step in steps) {
            val open = oneSided.filter { it.dx == step.first && it.dy == step.second && it !in moved }.toMutableList()
            while (open.isNotEmpty()) {
                val shape = arrayListOf(open.removeAt(0))
                var n = 0
                while (n < shape.size) { val near = open.filter { oneShape(shape[n], it, ICON_CSS * density) }; open -= near.toSet(); shape += near; n++ }
                if (balanced(shape.sumOf { it.signed }, shape.sumOf { it.total })) moved += shape
            }
        }
        for (p in sides) if (sides.any { it !== p && it.dx == p.dx && it.dy == p.dy && oneShape(p, it, 0f) }) moved += p else return null
        if (oneSided.any { p -> moved.none { it.px === p.px } && max(p.box[2], p.box[3]) > EDGE_CSS * density }) return null
        if (moved.isEmpty()) return null
        val out = vitro.copyOf()
        for (p in moved) for (i in p.px) out[i] = web[i]
        return Result(out, moved.map { Move(it.dx, it.dy, it.box) })
    }

    /**
     * Whether [p] is one side of a frame whose other sides stay: a long line that a still stroke meets at both its ends. It
     * only moved when the opposite side did too, else the frame is a px taller or wider.
     */
    private fun frameEdge(web: IntArray, vitro: IntArray, w: Int, h: Int, p: Part): Boolean {
        val k = if (p.dx == 0) 0 else 1
        if (p.box[k + 2] < 8 * p.box[3 - k]) return false
        fun at(px: IntArray, along: Int, across: Int): Int? {
            val x = if (k == 0) along else across; val y = if (k == 0) across else along
            return if (x in 0 until w && y in 0 until h) px[y * w + x] else null
        }
        fun stroke(end: Int, across: Int): Boolean = (end - 3..end + 3).any { c ->
            val v = at(web, c, across); val u = at(vitro, c, across); val l = at(web, c - 4, across); val r = at(web, c + 4, across)
            v != null && u != null && l != null && r != null && same(v, u) && !same(v, l) && !same(v, r)
        }
        val from = p.box[k]; val to = p.box[k] + p.box[k + 2] - 1
        return listOf(p.box[1 - k] - 4, p.box[1 - k] + p.box[3 - k] + 3).any { stroke(from, it) && stroke(to, it) }
    }

    private fun balanced(signed: Long, total: Long) = abs(signed) <= MAX_UNBALANCED * total

    /**
     * Whether [a] and [b] can be edges of one shape that moved the same way: over each other along the move, close by
     * ([near], an icon's strokes) or over nearly the same span (a card's top and bottom border).
     */
    private fun oneShape(a: Part, b: Part, near: Float): Boolean {
        val k = if (a.dx == 0) 0 else 1
        val over = minOf(a.box[k] + a.box[k + 2], b.box[k] + b.box[k + 2]) - maxOf(a.box[k], b.box[k])
        val gap = maxOf(a.box[1 - k], b.box[1 - k]) - minOf(a.box[1 - k] + a.box[3 - k], b.box[1 - k] + b.box[3 - k])
        return over >= 0.9 * maxOf(a.box[k + 2], b.box[k + 2]) || (gap <= near && over >= 0.5 * minOf(a.box[k + 2], b.box[k + 2]))
    }

    /**
     * The part [px] when Vitro's pixels, taken from ([dx], [dy]) away, are HA's, and HA's taken from the other way are
     * Vitro's. Both, or a dot only one side draws would pass: the other side's blank matches the blank beside it.
     */
    private fun explained(web: IntArray, vitro: IntArray, w: Int, h: Int, px: IntArray, dx: Int, dy: Int): Part? {
        var missed = 0
        var signed = 0L; var total = 0L
        var x0 = w; var y0 = h; var x1 = 0; var y1 = 0
        for (i in px) {
            val x = i % w; val y = i / w
            x0 = minOf(x0, x); y0 = minOf(y0, y); x1 = maxOf(x1, x); y1 = maxOf(y1, y)
            for (s in intArrayOf(16, 8, 0)) {
                val d = ((web[i] shr s) and 0xff) - ((vitro[i] shr s) and 0xff)
                signed += d; total += abs(d)
            }
            val inside = x - dx in 0 until w && x + dx in 0 until w && y - dy in 0 until h && y + dy in 0 until h
            if (!inside || !same(web[i], vitro[i + dy * w + dx]) || !same(vitro[i], web[i - dy * w - dx])) missed++
        }
        return if (missed > px.size * MAX_UNEXPLAINED) null else Part(px, intArrayOf(x0, y0, x1 - x0 + 1, y1 - y0 + 1), dx, dy, signed, total)
    }

    /** Whether [web]'s slot, before rounding, and [vitro]'s box (px) are the same size: less than a device px apart each way. */
    fun sameSize(web: JSONObject, dpr: Double, vitro: IntArray): Boolean =
        abs(web.getDouble("w") * dpr - vitro[2]) < 1 && abs(web.getDouble("h") * dpr - vitro[3]) < 1

    /**
     * Whether each text line sits within [MAX_PX] of HA's, from its slot's corner. The ink and shape gates leave text
     * boxes out, so a line further off would otherwise go unsaid on a card accepted for its icon.
     */
    fun textsInPlace(pairs: List<ParityGates.TextPair>, web: IntArray, vitro: IntArray): Boolean =
        // HA can draw a line in several runs ("Open", "·", "100%") where Vitro has one: together they're the line.
        pairs.filter { it.vitro?.box != null && it.web.box != null }.groupBy { requireNotNull(it.vitro?.box).toList() }.all { (b, runs) ->
            val boxes = runs.map { requireNotNull(it.web.box) }
            (0..1).all { k ->
                val from = boxes.minOf { it[k] }; val to = boxes.maxOf { it[k] + it[k + 2] }
                val start = (b[k] - vitro[k]) - (from - web[k])
                minOf(abs(start), abs(start + b[k + 2] - (to - from))) <= MAX_PX
            }
        }

    /** The groups of true pixels no more than [reach] px apart. */
    private fun clusters(on: BooleanArray, w: Int, h: Int, reach: Int): List<IntArray> {
        val left = on.copyOf()
        val out = ArrayList<IntArray>()
        for (start in on.indices) {
            if (!left[start]) continue
            left[start] = false
            val group = arrayListOf(start)
            var n = 0
            while (n < group.size) {
                val i = group[n++]
                for (y in maxOf(0, i / w - reach)..minOf(h - 1, i / w + reach)) for (x in maxOf(0, i % w - reach)..minOf(w - 1, i % w + reach)) {
                    val j = y * w + x
                    if (left[j]) { left[j] = false; group += j }
                }
            }
            out += group.toIntArray()
        }
        return out
    }

    private fun same(a: Int, b: Int) = ParityGates.yiq(a, b) <= ParityDiff.MAX_DELTA
}
