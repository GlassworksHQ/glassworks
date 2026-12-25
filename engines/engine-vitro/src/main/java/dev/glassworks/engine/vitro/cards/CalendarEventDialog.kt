/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssNoOptionalLigatures
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.optionalLigaturesMatter
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.displayHeightDp
import dev.glassworks.engine.vitro.ui.displayWidthDp
import dev.glassworks.engine.vitro.ui.displayWidthPx
import dev.glassworks.ui.Inter
import java.util.Calendar
import kotlin.math.min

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

    /**
     * The dialog: `min(580px, 95vw)` wide, centered and at most the window less 80 px tall, or the whole window where
     * that's 450 px wide or 500 px tall at most (`ha-dialog`'s standard type). Under a 68 px header (the close button, the
     * title on one line), the calendar icon and the lines beside it, then the calendar's own row, 24 px beside and under
     * it all, and the 28 px of the empty footer. Measured in Firefox on HA's own page.
     */
    @SuppressLint("ViewConstructor")
    private class Details(private val ctx: VitroCardContext, event: CalendarEvent, color: Int, private val onClose: () -> Unit) : FrameLayout(ctx.context) {
        private val theme = ctx.theme
        private val whole = resources.let { it.displayWidthDp <= 450 || it.displayHeightDp <= 500 }
        private val radius = if (whole) 0f else DialogCorners.dialog(theme) * ctx.dp
        private val scrim = MoreInfoScrim(theme.vars, wide = true)
        private val shadow = DialogShadow(theme.dark, ctx.dp, radius, dialogSurface(theme))
        private var fade: android.animation.ValueAnimator? = null

        private val panel: LinearLayout = object : LinearLayout(ctx.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val offered = MeasureSpec.getSize(heightMeasureSpec)
                super.onMeasure(widthMeasureSpec, if (whole) MeasureSpec.makeMeasureSpec(offered, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec((offered - ctx.px(80f)).coerceAtLeast(0), MeasureSpec.AT_MOST))
            }
        }

        init {
            background = scrim
            isClickable = true
            setOnClickListener { onClose() }
            VitroAccess.notAControl(this)
            panel.orientation = LinearLayout.VERTICAL
            panel.isClickable = true
            VitroAccess.notAControl(panel)
            panel.background = GradientDrawable().apply {
                setColor(dialogSurface(theme))
                cornerRadius = radius
            }
            panel.clipToOutline = true
            panel.contentDescription = event.summary
            panel.addView(header(event.summary), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            val body = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.px(24f), 0, ctx.px(24f), ctx.px(24f))
                addView(details(event), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                calendar(event.calendarId, color)?.let { addView(it, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ctx.px(40f)).apply { topMargin = ctx.px(24f) }) }
            }
            val scroll = ScrollView(ctx.context).apply {
                isVerticalScrollBarEnabled = false
                addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            panel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f).apply { bottomMargin = ctx.px(28f) })
            val width = resources.displayWidthPx
            addView(panel, LayoutParams(if (whole) LayoutParams.MATCH_PARENT else min(ctx.px(580f), (width * 0.95f).toInt()), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }

        /** A row that runs from the page's inline start. */
        private inner class Row : LinearLayout(ctx.context) {
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                mirrorChildren(this)
            }
        }

        private fun header(title: String): View = Row().apply {
            gravity = Gravity.CENTER_VERTICAL
            val side = ctx.px(if (resources.let { it.displayWidthDp >= 450 && it.displayHeightDp >= 500 }) 8f else 4f)
            setPadding(side, ctx.px(10f), side, ctx.px(10f))
            minimumHeight = ctx.px(68f)
            addView(FrameLayout(ctx.context).apply {
                addView(MdiIconView(ctx.context).apply { setIcon("mdi:close", theme.primaryTextColor) }, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                applyHaRipple(this, 999f * ctx.dp, theme.dark)
                VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.common.close"))
                setOnClickListener { onClose() }
            }, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
            addView(cssText(ctx, 20f, theme.primaryTextColor, Inter.MEDIUM).apply {
                (this as? GeckoCutText)?.pageParagraph = true
                text = title
                maxLines = 1
                // `text-overflow` is on a box around it (`ha-dialog-header`), so it's cut with no "…".
                (this as? GeckoCutText)?.clip = true
                gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
                lineBox(ctx, this, 20f, 1.2f, gecko = true)
            }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                // The box that cuts it ends 8 px before the header's padding; the text's own ends 4 px sooner.
                leftMargin = ctx.px(4f)
                rightMargin = ctx.px(8f)
            })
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

        /** 14 px on the font's own line height (`line-height: normal`). */
        private fun line(s: String, color: Int = theme.primaryTextColor): TextView = TextView(ctx.context).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f * theme.fontScale)
            setTextColor(color)
            cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, 14f)
            includeFontPadding = false
            cssWrap()
            transformationMethod = PageParagraph
            gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            // Its lines break where GeckoView's do, which keeps the letters of "fl" and "fi" apart (#2809).
            if (optionalLigaturesMatter(s, typeface)) cssNoOptionalLigatures()
            text = s
            val fm = paint.fontMetrics
            lineBox(ctx, this, 14f, CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, textSize)[0] / textSize, gecko = true)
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

        override fun dispatchDraw(canvas: Canvas) {
            if (!whole) shadow.draw(canvas, panel)
            super.dispatchDraw(canvas)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_ESCAPE) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP) onClose()
            return true
        }

        fun playEnter() {
            panel.alpha = 0f
            panel.scaleX = ENTER_SCALE
            panel.scaleY = ENTER_SCALE
            scrim.progress = 0
            panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(MOVE_MS).setInterpolator(HaMotion.decelerate()).start()
            animateScrim(255)
        }

        fun playExit(end: () -> Unit) {
            panel.animate().cancel()
            panel.animate().alpha(0f).scaleX(ENTER_SCALE).scaleY(ENTER_SCALE).setDuration(MOVE_MS).setInterpolator(HaMotion.accelerate()).withEndAction(end).start()
            animateScrim(0)
        }

        private fun animateScrim(to: Int) {
            fade?.cancel()
            fade = android.animation.ValueAnimator.ofInt(scrim.progress, to).apply {
                duration = MOVE_MS
                interpolator = if (to == 0) scrim.exit else scrim.enter
                addUpdateListener { scrim.progress = it.animatedValue as Int }
                start()
            }
        }
    }
}

private const val ENTER_SCALE = 0.94f

/** `--ha-dialog-show-duration` and `--ha-dialog-hide-duration`. */
private const val MOVE_MS = 200L
