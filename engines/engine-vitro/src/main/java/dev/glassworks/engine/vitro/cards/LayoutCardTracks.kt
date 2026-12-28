/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.theme.CssLength

/**
 * CSS Grid Level 1 track parsing (`grid-template-columns`) and sizing (§11.5–§11.8) shared by
 * [LayoutCardView.GridRow] and [LayoutCardAreaGrid].
 */
internal object LayoutCardTracks {
    /**
     * The column widths (dp) of a grid [widthDp] wide with [tracks] and [gap], as CSS Grid sizes them
     * (css-grid-1 §11.5–§11.8). A fixed track takes its size. A flexible one (`fr`) starts at its minimum: a
     * fixed one (`minmax(200px, 1fr)`), or for an `auto` minimum ([LayoutCardView.Track.autoMin]: a bare `1fr`) the
     * largest minimum contribution of the cards in it ([items]). An `auto` track ([LayoutCardView.Track.autoMax])
     * starts at its items' min-content, grows toward its items' max-content ([LayoutCardView.GridItem.maxContentDp])
     * in §11.6, and shares any leftover free space equally in §11.8 when no flexible (`fr`) track exists.
     */
    fun trackSizes(
        tracks: List<LayoutCardView.Track>,
        gap: Float,
        widthDp: Float,
        items: List<LayoutCardView.GridItem>,
    ): FloatArray {
        val n = tracks.size
        val base = FloatArray(n) { if (tracks[it].fr > 0f) tracks[it].minDp else tracks[it].fixedDp }
        fun grows(i: Int) = tracks[i].fr > 0f && tracks[i].autoMin
        for (item in items) {
            // An explicit minimum replaces the automatic one (min-width isn't auto).
            val min = if (item.explicitMinDp > 0f) item.explicitMinDp else item.minContentDp
            if (item.span != 1 || item.first >= n) continue
            val t = tracks[item.first]
            if (grows(item.first) || (t.autoMin && t.autoMax)) base[item.first] = maxOf(base[item.first], min)
            // `minmax(auto, 200px)`: the automatic minimum is clamped by the fixed maximum.
            else if (t.autoMin && t.maxDp > 0f) base[item.first] = maxOf(base[item.first], minOf(min, t.maxDp))
        }
        // §11.5 step 3: a card spanning tracks with no flexible one raises the base sizes of those with an `auto`
        // minimum, by span (fewest first). Its automatic minimum is clamped to the sum of the tracks' fixed maxima
        // (§6.6) when every spanned track has one; what the tracks lack goes to them equally.
        fun fixedMax(i: Int) = if (tracks[i].maxDp > 0f) tracks[i].maxDp else tracks[i].fixedDp
        val spanNoFr = items.filter { it.span > 1 && it.first + it.span <= n }.sortedBy { it.span }
        for (item in spanNoFr) {
            val spanned = item.first until item.first + item.span
            if (spanned.any { tracks[it].fr > 0f }) continue
            val auto = spanned.filter { tracks[it].autoMin && (tracks[it].maxDp > 0f || tracks[it].autoMax) }
            if (auto.isEmpty()) continue
            val gaps = gap * (item.span - 1)
            val allBounded = spanned.all { !tracks[it].autoMax }
            val min = if (item.explicitMinDp > 0f) item.explicitMinDp
                else if (allBounded) minOf(item.minContentDp, spanned.sumOf { fixedMax(it).toDouble() }.toFloat() + gaps)
                else item.minContentDp
            var lack = min - (spanned.sumOf { base[it].toDouble() }.toFloat() + gaps)
            while (lack > 1e-3f) {
                val open = auto.filter { !tracks[it].autoMax && base[it] < tracks[it].maxDp }.ifEmpty { auto }
                val share = lack / open.size
                for (i in open) {
                    val add = if (!tracks[i].autoMax && base[i] < tracks[i].maxDp) minOf(share, tracks[i].maxDp - base[i]) else share
                    base[i] += add
                    lack -= add
                }
            }
        }
        for (item in items) {
            val first = item.first
            val span = item.span
            if (span < 2 || first + span > n || item.explicitMinDp <= 0f) continue
            val flex = (first until first + span).filter(::grows)
            val lack = item.explicitMinDp - ((first until first + span).sumOf { base[it].toDouble() }.toFloat() + gap * (span - 1))
            if (flex.isEmpty() || lack <= 0f) continue
            val factors = flex.sumOf { tracks[it].fr.toDouble() }.toFloat()
            for (i in flex) base[i] += lack * tracks[i].fr / factors
        }
        val space = widthDp - gap * (n - 1)
        // §11.5 growth limits: fixed maxDp, or max-content for `auto` tracks.
        val limit = FloatArray(n) { if (tracks[it].fr == 0f && tracks[it].maxDp > 0f) maxOf(base[it], tracks[it].maxDp) else base[it] }
        for (item in items) {
            if (item.span != 1 || item.first >= n || !tracks[item.first].autoMax) continue
            val maxC = maxOf(item.maxContentDp, if (item.explicitMinDp > 0f) item.explicitMinDp else item.minContentDp)
            limit[item.first] = maxOf(limit[item.first], maxC)
        }
        for (item in spanNoFr) {
            val spanned = item.first until item.first + item.span
            if (spanned.any { tracks[it].fr > 0f }) continue
            val auto = spanned.filter { tracks[it].autoMax }
            if (auto.isEmpty()) continue
            val maxC = maxOf(item.maxContentDp, if (item.explicitMinDp > 0f) item.explicitMinDp else item.minContentDp)
            val lack = maxC - (spanned.sumOf { limit[it].toDouble() }.toFloat() + gap * (item.span - 1))
            if (lack > 1e-3f) {
                val share = lack / auto.size
                for (i in auto) limit[i] += share
            }
        }
        // §11.6: the free width goes equally to the tracks below their growth limits, each frozen at its limit.
        var free = space - base.sum()
        while (free > 1e-3f) {
            val open = (0 until n).filter { base[it] < limit[it] }
            if (open.isEmpty()) break
            val share = free / open.size
            for (i in open) {
                val add = minOf(share, limit[i] - base[i])
                base[i] += add
                free -= add
            }
        }
        val flexible = BooleanArray(n) { tracks[it].fr > 0f }
        var fr = 0f
        while (flexible.any { it }) {
            val leftover = space - (0 until n).filter { !flexible[it] }.sumOf { base[it].toDouble() }.toFloat()
            val factors = (0 until n).filter { flexible[it] }.sumOf { tracks[it].fr.toDouble() }.toFloat().coerceAtLeast(1f)
            fr = leftover / factors
            val tooSmall = (0 until n).filter { flexible[it] && fr * tracks[it].fr < base[it] }
            if (tooSmall.isEmpty()) break
            tooSmall.forEach { flexible[it] = false }
        }
        val out = FloatArray(n) { if (flexible[it]) maxOf(base[it], fr * tracks[it].fr) else base[it] }
        // §11.8: stretch `auto` tracks equally to fill remaining free space when no flexible track took it.
        if (tracks.none { it.fr > 0f }) {
            val autoTracks = (0 until n).filter { tracks[it].autoMax }
            val extra = space - out.sum()
            if (autoTracks.isNotEmpty() && extra > 1e-3f) {
                val add = extra / autoTracks.size
                for (i in autoTracks) out[i] += add
            }
        }
        return out
    }

    /** CSS `grid-template-columns` as tracks: `1fr 2fr`, `200px 1fr`, `auto`, `repeat(3, 1fr)`, `repeat(auto-fill, minmax(200px, 1fr))`. */
    fun parseColumns(
        template: String,
        widthDp: Float,
        gapDp: Float = 0f,
        emFontDp: Float = CssLength.HA_ROOT_FONT_PX,
    ): List<LayoutCardView.Track> {
        val out = ArrayList<LayoutCardView.Track>()
        for (tok in splitTop(template.trim())) {
            val repeat = Regex("""^repeat\(\s*([^,]+)\s*,\s*(.+)\)$""", RegexOption.IGNORE_CASE).find(tok)
            if (repeat != null) {
                val count = repeat.groupValues[1].trim()
                val inner = splitTop(repeat.groupValues[2].trim()).map { parseTrack(it, widthDp, emFontDp) }
                val n = count.toIntOrNull() ?: run {
                    val minDp = inner.sumOf { t -> (t.maxDp.takeIf { it > 0f } ?: t.minDp.takeIf { it > 0f } ?: t.fixedDp.takeIf { it > 0f } ?: 100f).toDouble() } +
                        gapDp * (inner.size - 1)
                    ((widthDp + gapDp) / (minDp + gapDp)).toInt().coerceAtLeast(1)
                }
                repeat(n.coerceIn(1, 24)) { out += inner }
            } else {
                out += parseTrack(tok, widthDp, emFontDp)
            }
        }
        return out
    }

    private fun parseTrack(tok: String, widthDp: Float, emFontDp: Float): LayoutCardView.Track {
        Regex("""^minmax\(\s*([^,]+)\s*,\s*(.+)\)$""", RegexOption.IGNORE_CASE).find(tok)?.let { m ->
            val lo = parseTrack(m.groupValues[1].trim(), widthDp, emFontDp)
            val hi = parseTrack(m.groupValues[2].trim(), widthDp, emFontDp)
            return when {
                hi.fr > 0f -> LayoutCardView.Track(hi.fr, 0f, lo.fixedDp, autoMin = lo.autoMin)
                hi.autoMax -> LayoutCardView.Track(0f, lo.fixedDp, autoMin = lo.autoMin, autoMax = true)
                hi.fixedDp > 0f && lo.autoMin -> LayoutCardView.Track(0f, 0f, autoMin = true, maxDp = hi.fixedDp)
                hi.fixedDp > lo.fixedDp -> LayoutCardView.Track(0f, lo.fixedDp, maxDp = hi.fixedDp)
                hi.fixedDp > 0f -> LayoutCardView.Track(0f, lo.fixedDp)
                else -> lo
            }
        }
        if (tok.equals("auto", ignoreCase = true)) return LayoutCardView.Track(0f, 0f, autoMin = true, autoMax = true)
        val fr = Regex("""^(\d+(?:\.\d+)?)fr$""").find(tok)?.groupValues?.get(1)?.toFloatOrNull()
        if (fr != null) return LayoutCardView.Track(fr, 0f, autoMin = true)
        if (Regex("""^0(?:\.0+)?$""").matches(tok)) return LayoutCardView.Track(0f, 0f)
        val px = Regex("""^(\d+(?:\.\d+)?)px$""").find(tok)?.groupValues?.get(1)?.toFloatOrNull()
        if (px != null) return LayoutCardView.Track(0f, px)
        val em = Regex("""^(\d+(?:\.\d+)?)em$""").find(tok)?.groupValues?.get(1)?.toFloatOrNull()
        if (em != null) return LayoutCardView.Track(0f, em * emFontDp)
        val pct = Regex("""^(\d+(?:\.\d+)?)%$""").find(tok)?.groupValues?.get(1)?.toFloatOrNull()
        if (pct != null) return LayoutCardView.Track(0f, widthDp * pct / 100f)
        return LayoutCardView.Track(1f, 0f, autoMin = true)
    }

    private fun splitTop(s: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var depth = 0
        for (c in s) {
            when {
                c == '(' -> { depth++; cur.append(c) }
                c == ')' -> { depth--; cur.append(c) }
                (c.isWhitespace() || c == ',') && depth == 0 -> { if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() } }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }
}
