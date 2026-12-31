/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.Layout
import android.widget.TextView
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.ceil

/** A wrapping grid item's min-content width excludes the spaces at each possible line break. */
internal fun TextView.buttonMinContentWidth(): Int {
    val value = text
    val breaks = BreakIterator.getLineInstance(Locale.ROOT).apply { setText(value.toString()) }
    var start = breaks.first()
    var end = breaks.next()
    var widest = 0f
    while (end != BreakIterator.DONE) {
        var ink = end
        while (ink > start && value[ink - 1] in " \t\n\r\u000C") ink--
        if (ink > start) widest = maxOf(widest, Layout.getDesiredWidth(value, start, ink, paint))
        start = end
        end = breaks.next()
    }
    return ceil(widest).toInt()
}

/**
 * True when [text] has no interior line-break opportunity in CSS / Android: rejects explicit break characters
 * (`java.text.BreakIterator` misses `/` in `"a/b/c"` compared to UAX #14 / Minikin) and any interior break from
 * [BreakIterator.getLineInstance] (spaces, hyphens, CJK, Thai, etc.).
 */
internal fun TextView.isUnbreakableWord(): Boolean {
    val value = text
    if (value.isEmpty() || value.any { it == '\n' || it == '\r' || it == '/' || it == '\u200B' || it == '\u00AD' }) return false
    val breaks = BreakIterator.getLineInstance(Locale.ROOT).apply { setText(value.toString()) }
    breaks.first()
    val next = breaks.next()
    return next == value.length || next == BreakIterator.DONE
}
