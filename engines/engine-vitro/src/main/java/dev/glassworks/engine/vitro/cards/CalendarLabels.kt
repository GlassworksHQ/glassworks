/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter

/** Ordinary dates and timed events follow the card. Today and solid event bars keep their contrast colors. */
internal fun calendarLabel(ctx: VitroCardContext, sp: Float, color: Int? = null, weight: Int = Inter.REGULAR, clip: Boolean = false, link: Boolean = false): TextView =
    (if (clip) GeckoCutText(ctx.context).apply { this.clip = true } else if (link) CalendarMoreLink(ctx.context) else TextView(ctx.context)).apply {
        val scaled = ctx.scaledSp(sp)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, scaled)
        setTextColor(color ?: ctx.primaryInk)
        if (color == null) ctx.onColors(this) { setTextColor(ctx.primaryInk) }
        cssTypeface = VitroFonts.typeface(ctx.context, weight, scaled)
        includeFontPadding = false
    }

internal fun calendarNavigation(ctx: VitroCardContext, icon: String, description: String, onClick: () -> Unit): FrameLayout = FrameLayout(ctx.context).apply {
    isClickable = true
    contentDescription = description
    addView(MdiIconView(ctx.context).apply {
        setIcon(icon, ctx.primaryInk)
        ctx.onColors(this) { tintColor = ctx.primaryInk }
    }, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
    applyHaRipple(this, ctx.px(16f).toFloat(), ctx.theme.dark)
    setGuardedClickListener { onClick() }
}

/** The text color that shows on an event's color [bg] (HA's getContrastedColorHex, from 2027.1 with `MIN_WHITE_TEXT_CONTRAST`). */
internal fun calendarContrast(ctx: VitroCardContext, bg: Int): Int {
    val light = HaGraphColors.luminosity(bg)
    val white = HaRelease.has(HaChange.CALENDAR_WHITE_TEXT, ctx.haConfig()) && 1.05 / (light + 0.05) >= 4
    return if (white || light <= 0.179) Color.WHITE else Color.BLACK
}
