/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import java.util.Calendar

/**
 * What HA shows when an event is tapped (`dialog-calendar-event-detail.ts`): its title, when it is, how it repeats,
 * whether it's tentative, where, its description, and its calendar. Read-only: HA's Edit and Delete buttons, for a
 * calendar that allows them, aren't here. The card that opened it closes it when it goes ([close]).
 */
internal class CalendarEventDialog(private val ctx: VitroCardContext, private val event: CalendarEvent, private val color: Int) {
    private var dialog: Dialog? = null
    private var view: Details? = null

    fun show() {
        if (!OpenWindows.canOpen(ctx.context)) return
        runCatching {
            val d = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar)
            val v = Details(ctx.forDialog(), event, color, onClose = ::close)
            d.setContentView(v)
            d.window?.let { w ->
                w.keepPanelFullscreen(ctx.context)
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
            d.show()
            v.playEnter()
            dialog = d
            view = v
            OpenWindows.add(OpenWindows.Window(ctx.context, dialog = d) { dialog = null })
        }
    }

    /** Closes it as HA's dialog closes. */
    fun close() {
        val d = dialog ?: return
        dialog = null
        view?.playExit { runCatching { if (d.isShowing) d.dismiss() } }
    }

    companion object {
        /**
         * `_formatDateRange`: "November 12, 2026 10:00 AM - 2:30 PM" for an event within one day, the date alone for a whole
         * day, else both ends, an all-day event's last day being the one before its end.
         */
        fun dates(e: CalendarEvent): String {
            val zone = HaLocale.timeZone()
            val last = if (e.allDay) Calendar.getInstance(zone).apply { timeInMillis = e.endMs; add(Calendar.DAY_OF_MONTH, -1) }.timeInMillis else e.endMs
            val day = HaFormat.formatDate(e.startMs)
            fun said(ms: Long) = if (e.allDay) HaFormat.formatDate(ms) else HaFormat.formatDateTime(ms)
            return when {
                day != HaFormat.formatDate(last) -> "${said(e.startMs)} - ${said(last)}"
                e.allDay -> day
                else -> "$day ${HaFormat.formatTime(e.startMs)} - ${HaFormat.formatTime(last)}"
            }
        }
    }

    /** In an [HaDialogView]: the calendar icon and the lines beside it, then the calendar's own row. Its footer is empty. */
    @SuppressLint("ViewConstructor")
    private class Details(ctx: VitroCardContext, event: CalendarEvent, color: Int, onClose: () -> Unit) : HaDialogView(ctx, event.summary, 580f, onClose) {
        init {
            fill(footer = null) {
                addView(details(event), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                calendar(event.calendarId, color)?.let { addView(it, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ctx.px(40f)).apply { topMargin = ctx.px(24f) }) }
            }
        }

        /** `.field`: the icon, 40 px with 8 after it, and beside it each line HA breaks (`<br>`) or puts in a block. */
        private fun details(e: CalendarEvent): View = Row().apply {
            addView(FrameLayout(ctx.context).apply {
                addView(MdiIconView(ctx.context).apply { setIcon("mdi:calendar-clock", theme.primaryTextColor) }, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER_HORIZONTAL))
            }, LinearLayout.LayoutParams(ctx.px(40f), ctx.px(24f)).apply { rightMargin = ctx.px(8f) })
            val lines = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
            lines.addView(line(dates(e)))
            e.rrule?.let { lines.addView(line(CalendarRecurrence.text(it))) }
            if (e.tentative) lines.addView(line(HaText.ui("ui.components.calendar.event.tentative")))
            e.location?.let { lines.addView(line(it)) }
            e.description?.let { d ->
                lines.addView(line(""))
                lines.addView(line(d, theme.secondaryTextColor).apply { maxWidth = ctx.px(300f) }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    gravity = if (pageRtl(this@Details)) Gravity.RIGHT else Gravity.LEFT
                })
            }
            addView(lines, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }

        /** `<state-info in-dialog>`: the calendar's icon in the event's color, its name and when it last changed. */
        private fun calendar(id: String, color: Int): View? {
            val s = ctx.store[id] ?: return null
            return Row().apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(FrameLayout(ctx.context).apply {
                    addView(MdiIconView(ctx.context).apply { setIcon(MdiIcons.resolveIconName(null, s), color) }, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                }, LinearLayout.LayoutParams(ctx.px(40f), ctx.px(40f)))
                addView(LinearLayout(ctx.context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(line(HaDisplay.registry[id]?.name ?: s.displayName).apply { maxLines = 1; lineBox(ctx, this, 14f, 1.2f, gecko = true) })
                    addView(line(HaFormat.capitalize(HaFormat.relativeTime((s.lastChanged * 1000).toLong(), ctx.now())), theme.secondaryTextColor))
                }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = ctx.px(8f); rightMargin = ctx.px(8f) })
            }
        }
    }
}
