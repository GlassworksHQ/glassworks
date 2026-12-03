package dev.glassworks.engine.vitro.ui

import android.graphics.Paint

/**
 * Where Android's own ellipsis cuts a one-line text (`TextUtils.TruncateAt.END`), as [GeckoTextCut.keep] answers for
 * GeckoView's: [GeckoTextCut.WHOLE], [GeckoTextCut.CLIP] or how many chars stay before the "…". At the paint's own size,
 * in float px, as StaticLayout ellipsizes a line (`calculateEllipsis`): the text fits when its width is at most the box;
 * else it keeps each cluster while the clusters so far and the "…" end at or before the box.
 *
 * GeckoView cuts at app units with its own rounding ([GeckoTextCut]), so the two can keep a character or two apart at
 * the same box. Copying Gecko's cut point exactly cost a measure at 32 times the font size for every cut label on the
 * main thread; since 2026-12-03 Vitro's one-line labels take Android's, and the device parity gate allows two
 * characters ([dev.glassworks.engine.vitro.parity.ParityGates.CUT_SLACK_CHARS], test code). How many lines a text
 * takes and where they break still follow Gecko exactly ([GeckoWrap]): that sets a card's height.
 *
 * Like GeckoView, a box with no room for one visible character before the "…" drops the marker: [GeckoTextCut.CLIP],
 * and the caller draws the text clipped at its box.
 */
internal object NativeCut {
    /**
     * How much of [text] Android keeps on one line [box] device px wide, drawn with [paint]. [width], when known, is
     * [text]'s width in [paint] (`paint.measureText`), so a caller that keeps it measures nothing for a text that fits.
     */
    fun keep(text: CharSequence, paint: Paint, box: Float, width: Float = Float.NaN): Int {
        val n = text.length
        if (n == 0) return GeckoTextCut.WHOLE
        val whole = if (width.isNaN()) paint.measureText(text, 0, n) else width
        if (whole <= box) return GeckoTextCut.WHOLE
        val limit = box - paint.measureText(GeckoTextCut.ELLIPSIS)
        if (limit <= 0f) return GeckoTextCut.CLIP
        val w = FloatArray(n)
        paint.getTextWidths(text, 0, n, w)
        var end = 0
        var x = 0f
        var visible = false
        while (end < n) {
            // A cluster: the char and every char after it with no advance of its own (a surrogate's low half, a mark).
            var next = end + 1
            while (next < n && w[next] == 0f && !Character.isWhitespace(text[next])) next++
            var cw = 0f
            for (i in end until next) cw += w[i]
            if (x + cw > limit) break
            x += cw
            for (i in end until next) if (!Character.isWhitespace(text[i])) visible = true
            end = next
        }
        return if (visible) end else GeckoTextCut.CLIP
    }
}
