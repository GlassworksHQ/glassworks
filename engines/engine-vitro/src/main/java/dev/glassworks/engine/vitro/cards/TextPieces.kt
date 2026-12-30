/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter

/** A long text cut in pieces, so that a page lays out what's on screen and not a megabyte at once. */
internal object TextPieces {
    /** A piece's lines, and what one line may hold before it's folded into the next piece. */
    const val LINES = 100
    const val CHARS = 4_000

    /**
     * [text] in pieces of at most [LINES] lines and [CHARS] characters, one under the other. A cut takes the line break or the
     * space it falls on; one in the middle of a longer paragraph starts a new line there.
     */
    fun cut(text: String): List<String> {
        val out = ArrayList<String>()
        var from = 0
        var lines = 0
        var i = 0
        while (i < text.length) {
            val full = i - from >= CHARS
            if (text[i] == '\n' && ++lines == LINES || full && text[i] == ' ' || full && i - from >= 2 * CHARS && !text[i].isLowSurrogate()) {
                out += text.substring(from, i)
                if (text[i] == '\n' || text[i] == ' ') i++
                from = i
                lines = 0
            } else {
                i++
            }
        }
        if (from < text.length || out.isEmpty()) out += text.substring(from)
        return out
    }

    /** CSS's white space: runs of it one space, none at an end; [keepLines]: `pre-line`, a line break is one. */
    fun collapse(text: String, keepLines: Boolean): String {
        val out = StringBuilder(text.length)
        var space = false
        for (c in text) when {
            c == '\n' && keepLines -> { out.append(c); space = false }
            c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C' -> space = true
            else -> {
                if (space && out.isNotEmpty() && out.last() != '\n') out.append(' ')
                space = false
                out.append(c)
            }
        }
        // The last line's own break makes no line more.
        if (keepLines && out.isNotEmpty() && out.last() == '\n') out.setLength(out.length - 1)
        return out.toString()
    }
}

/** Something in a scrolling page that has more to show under what's there. */
internal interface Grows {
    /** What it ends at now, and whether there's more. */
    val end: ViewGroup
    val more: Boolean
    fun grow()
}

/** An attribute's value at the end of its row, a piece at a time ([TextPieces]). */
internal class PiecedValue(override val ctx: VitroCardContext) : FractionalColumn(ctx.context), GroupedRows, Grows {
    private var pieces: List<String> = emptyList()
    private var link = false
    override val end get() = this
    override val more: Boolean get() = childCount < pieces.size

    /** Counts what was asked for: an answer for the value before is dropped. Written on the main thread, read on any. */
    @Volatile var asked = 0

    /** The same text again leaves what's there, and a new one keeps as many pieces as were shown. */
    fun set(new: List<String>, link: Boolean = false) {
        if (new == pieces && link == this.link) return
        val shown = childCount.coerceIn(1, new.size)
        val same = if (link == this.link) pieces.zip(new).takeWhile { (a, b) -> a == b }.size else 0
        pieces = new
        this.link = link
        if (childCount > minOf(same, shown)) removeViews(minOf(same, shown), childCount - minOf(same, shown))
        while (childCount < shown) grow()
        // Beside a text longer than the page its label stays at the top.
        (parent as? LinearLayout)?.gravity = if (new.size > 1) Gravity.TOP else Gravity.CENTER_VERTICAL
    }

    override fun grow() {
        val words = pieces.getOrNull(childCount) ?: return
        line(ctx.pageSize(PageSize.M), if (link) address(words) else text(ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor, Inter.REGULAR, words, end = true))
    }

    private fun address(words: String): TextView =
        AttributeLink.link(text(ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor, Inter.REGULAR, words, end = true, view = LinkCutText(ctx.context)), ctx.theme)
}
