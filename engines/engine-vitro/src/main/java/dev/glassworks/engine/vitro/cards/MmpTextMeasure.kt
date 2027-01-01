/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.Layout
import android.text.StaticLayout
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * How wide and tall [MiniMediaPlayerCardView]'s texts are, in CSS px, for [MmpLayout]: read from the card's own views as it
 * last filled them. [parts] are the media line's, [short] whether that line is one cut run.
 */
internal class MmpTextMeasure(
    private val ctx: VitroCardContext, private val unit: Float, private val fontCss: Float,
    private val name: TextView, private val media: TextView, private val label: TextView, private val level: TextView,
    private val source: MmpDropdownButton, private val more: MmpAddsView?,
    private val parts: () -> List<String>, private val short: () -> Boolean,
) : MmpLayout.Text {
    private fun w(tv: TextView): Float = tv.paint.measureText(tv.text.toString()) / ctx.dp
    override fun nameWidth() = if (name.visibility == View.VISIBLE) w(name) else 0f
    // The line as one run, its separators included (a short line draws them: [MmpSeparatorSpan]).
    // A short line measures as it draws, its separators' spans included, so the box its width makes holds it whole.
    override fun mediaWidth() = if (media.visibility != View.VISIBLE) 0f
        else if (short()) Layout.getDesiredWidth(media.text, media.paint) / ctx.dp
        else media.paint.measureText(parts().joinToString(" - ")) / ctx.dp
    override fun mediaHeight(width: Float, short: Boolean): Float {
        if (media.visibility != View.VISIBLE || media.text.isEmpty()) return 0f
        val line = fontCss * 1.6f
        if (short) return line
        val px = (width * ctx.dp).toInt().coerceAtLeast(1)
        val plain = parts().joinToString(" - ")
        breakWordLines(plain, media.paint, width * ctx.dp, ctx.dp)?.let { return it.size * line }
        val l = StaticLayout.Builder.obtain(plain, 0, plain.length, media.paint, px)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setIncludePad(false).build()
        return l.lineCount * line
    }
    override fun labelWidth() = w(label)
    override fun levelWidth() = w(level)
    // dropdown.js: the name, then the chevron (0.6 unit), inside the button's 8 px slot margins.
    override fun sourceWidth(): Float = w(source.label) + unit * 0.6f + 16f
    override fun moreHeight(width: Float): Float = more?.takeIf { it.visibility != View.GONE }?.heightCss(width) ?: 0f
}
