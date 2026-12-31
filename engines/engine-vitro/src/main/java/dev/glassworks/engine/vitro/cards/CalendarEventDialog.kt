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
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.i18n.Catalog
import java.lang.ref.WeakReference
import java.util.Calendar

private val T = Catalog("vitro")

/**
 * What HA shows when an event is tapped (`dialog-calendar-event-detail.ts`): its title, when it is, how it repeats,
 * whether it's tentative, where, its description, and its calendar. Changes go through HA's Calendar page.
 * The card that opened it closes it when it goes ([close]).
 */
internal class CalendarEventDialog(
    private val ctx: VitroCardContext, private val event: CalendarEvent, private val color: Int,
    private val frontend: (() -> Unit)? = null,
) {
    private var dialog: Dialog? = null
    private var view: Details? = null

    fun show() {
        if (!OpenWindows.canOpen(ctx.context)) return
        runCatching {
            val d = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar)
            val v = Details(ctx.forDialog(), event, color, frontend, onClose = ::close)
            d.setContentView(v)
            d.window?.let { w ->
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
            d.showPanelDialog(ctx.context)
            v.playEnter()
            dialog = d
            view = v
            last = WeakReference(this)
            OpenWindows.add(OpenWindows.Window(ctx.context, dialog = d) { dialog = null })
        }
    }

    /** The dialog's window and content while it's open (parity captures). */
    internal val window: Window? get() = dialog?.window
    internal val shown: HaDialogView? get() = view.takeIf { dialog != null }

    /** Closes it as HA's dialog closes. */
    fun close() {
        val d = dialog ?: return
        dialog = null
        view?.playExit { runCatching { if (d.isShowing) d.dismiss() } }
    }

    companion object {
        private var last: WeakReference<CalendarEventDialog>? = null

        /** The details that are open now (parity captures). */
        internal val open: CalendarEventDialog? get() = last?.get()?.takeIf { it.dialog?.isShowing == true }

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

    @SuppressLint("ViewConstructor")
    private class Details(ctx: VitroCardContext, event: CalendarEvent, color: Int, private val frontend: (() -> Unit)?, onClose: () -> Unit) : HaDialogView(ctx, event.title, 580f, onClose) {
        init {
            val id = event.calendarId
            val user = handoffUser(id)
            fill(footer = user?.let { editButton(id, it, onClose) }) {
                addView(details(event), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                calendar(id, color)?.let { addView(it, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ctx.px(40f)).apply { topMargin = ctx.px(24f) }) }
                if (user != null) {
                    val name = HaDisplay.registry[id]?.name ?: ctx.store[id]?.displayName ?: id
                    addView(line(T("vitro.calendar.opens", "calendar" to name), theme.secondaryTextColor).apply {
                        setPadding(0, ctx.px(12f), 0, 0)
                    })
                }
            }
        }

        // ha-full-calendar checks UPDATE and DELETE independently of CREATE. The current user API
        // doesn't include per-calendar write rights. HA checks those when the user submits a change.
        private fun handoffUser(id: String): String? {
            val state = ctx.store[id] ?: return null
            if (state.state == "unavailable" || HaDisplay.registry[id]?.hidden == true) return null
            val features = (state.attributes["supported_features"] as? Number)?.toInt() ?: return null
            val canUpdate = features and 4 != 0
            val canDelete = features and 2 != 0
            if (!canUpdate && !canDelete) return null
            return (ctx.haUser().opt("id") as? String)?.takeIf { it.isNotBlank() }
        }

        private fun editButton(id: String, user: String, close: () -> Unit): View = MirrorLinearLayout(ctx.context).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(ctx.px(16f), ctx.px(12f), ctx.px(16f), ctx.px(16f))
            addView(HaButton(ctx, accent = true).apply {
                setFooterLabel(if (frontend != null) T("vitro.calendar.open") else T("vitro.calendar.edit"))
                setGuardedClickListener {
                    if (handoffUser(id) != user) return@setGuardedClickListener
                    close()
                    // HA's Calendar panel has no event, date or calendar selection in its URL.
                    (frontend ?: ctx.session.openCalendarPage).invoke()
                }
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctx.px(40f)))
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
                // `<br>` alone: a line as tall as the others, which one with no text isn't.
                lines.addView(line("\u00A0").apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO })
                lines.addView(line(d, theme.secondaryTextColor).apply { maxWidth = ctx.px(300f) }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    gravity = if (pageRtl(this@Details)) Gravity.RIGHT else Gravity.LEFT
                })
            }
            addView(lines, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }

        /** `<state-info in-dialog>`: the calendar's icon in the event's color, its name and when it last changed. A tap on that says when it was last updated too. */
        private fun calendar(id: String, color: Int): View? {
            val s = ctx.store[id] ?: return null
            return Row().apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(FrameLayout(ctx.context).apply {
                    addView(MdiIconView(ctx.context).apply { setIcon(MdiIcons.resolveIconName(null, s), color) }, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                }, LinearLayout.LayoutParams(ctx.px(40f), ctx.px(40f)))
                addView(LinearLayout(ctx.context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(line(HaDisplay.registry[id]?.name ?: s.displayName).apply { maxLines = 1; lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.2f, gecko = true) })
                    addView(line(HaFormat.capitalize(HaFormat.relativeTime((s.lastChanged * 1000).toLong(), ctx.now())), theme.secondaryTextColor).also {
                        StateTimesTip(ctx, it).bind(s)
                        // This window isn't the page's, which gives its controls their role and focus by itself.
                        VitroAccess.role(it, A11yRole.BUTTON)
                    })
                }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = ctx.px(8f); rightMargin = ctx.px(8f) })
            }
        }
    }
}
