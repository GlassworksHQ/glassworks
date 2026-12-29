/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.TextUtils
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.ui.Inter

internal fun addEntitiesTitle(
    ctx: VitroCardContext,
    header: LinearLayout,
    title: String?,
    headerIcon: String?,
    nameLine: Boolean,
): TextView {
    // `.card-header .name`: `white-space: nowrap; overflow: hidden; text-overflow: ellipsis`
    // (hui-entities-card.ts:288-294, frontend 20261125.1), in ha-card's `::slotted(.card-header)` type with its
    // `letter-spacing: -0.012em` (ha-card.ts:39-51; `font: inherit` keeps the spacing). Cut where GeckoView
    // cuts it ([GeckoCutText]): "Living…" at 150 px, where the title without its spacing, 2.5 px wider, kept "Livin…".
    if (headerIcon != null) {
        // `.icon { padding: 0px 18px 0px 8px }` around the 24 px `ha-icon`, in the title's color
        // (`fill: currentcolor`), centered on the line (`vertical-align: middle`).
        header.addView(MdiIconView(ctx.context).apply { tag = CARD_TITLE; setIcon(headerIcon, ctx.titleColor()) },
            LinearLayout.LayoutParams(ctx.span(24f, 48f), ctx.span(24f, 48f)).apply { marginStart = ctx.span(16f, 24f); marginEnd = ctx.span(48f, 66f) })
    }
    val name = cutTextView(ctx.headerText(), ctx.titleSize(), ctx.titleColor(), Inter.REGULAR).apply {
        tag = CARD_TITLE
        text = if (headerIcon != null && title != null) " $title" else title.orEmpty() // `${headerIcon} ${title}`
        (this as? GeckoCutText)?.afterInline = headerIcon != null // the icon shares the title's line box
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setCssLetterSpacing(-0.012f)
        // The `.name` line box is 28.8 px for any script: a Hebrew title made the header 2.8 px taller (#3033).
        ownFontLineHeight()
    }
    header.addView(name, LinearLayout.LayoutParams(0, if (title != null && nameLine) WRAP_CONTENT else 0, 1f))
    return name
}
