/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.displayHeightDp
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.displayWidthDp
import dev.glassworks.engine.vitro.ui.endsPress
import dev.glassworks.ui.Inter
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What `ha-dialog-date-picker` holds while it's open: the [day] chosen, none at first without a value, and its [month]. */
internal class DatePick(day: LocalDate?, val today: LocalDate) {
    var day: LocalDate? = day
        private set
    var month: YearMonth = YearMonth.from(day ?: today)
        private set

    /** `min`: HA's date field takes none before 1970. */
    val canGoBack: Boolean get() = month > FIRST

    fun pick(day: LocalDate) { this.day = day }

    fun turn(months: Long) { month = maxOf(FIRST, month.plusMonths(months)) }

    /** The Today button chooses today, and shows it. */
    fun pickToday() {
        day = today
        month = YearMonth.from(today)
    }

    private companion object {
        val FIRST: YearMonth = YearMonth.of(1970, 1)
    }
}

/**
 * HA's date picker for one day (`ha-dialog-date-picker`, frontend 20261125.5, which `ha-date-input` opens without an
 * anchor): the day in words over a month to choose it in ([MonthGrid]), with Cancel and OK. A 320 px dialog in the middle
 * of the window, or a sheet from the bottom in one at most 870 px wide or 500 px tall, where the month scrolls between
 * the title and the buttons. With an [anchor] (its box on the screen) the dialog stands beside that instead, as
 * `ha-adaptive-popover` does ([popoverTop]), over a lighter page. [onPick] gets the day OK takes: today when none was chosen.
 */
internal class DatePickerDialog(
    ctx: VitroCardContext,
    value: LocalDate?,
    private val onPick: (LocalDate) -> Unit,
    private val onClear: (() -> Unit)? = null,
    private val anchor: Rect? = null,
    private val onClosed: () -> Unit = {},
) {
    private val ctx = ctx.forDialog()
    private val pick = DatePick(value, Instant.ofEpochMilli(ctx.now()).atZone(ZoneId.of(HaLocale.timeZone().id)).toLocalDate())
    private val panelToday = Instant.ofEpochMilli(ctx.now()).atZone(ZoneId.systemDefault()).toLocalDate()
    private val firstWeekday = DayOfWeek.of(HaFormat.firstWeekdayIndex().let { if (it == 0) 7 else it })
    private var dialog: Dialog? = null

    /** Not once Back closed it, or its dashboard did, for a tap on a button that was on its way. */
    private val isOpen: Boolean get() = dialog?.isShowing == true

    internal var view: Layer? = null
        private set

    /** False when it can't open. */
    fun show(): Boolean = OpenWindows.canOpen(ctx.context) && runCatching {
        val screen = ctx.context.resources
        val v = Layer(wide = screen.displayWidthDp > SHEET_MAX_WIDTH && screen.displayHeightDp > SHEET_MAX_HEIGHT)
        val d = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar)
        d.setContentView(v)
        d.window?.let { w ->
            w.setLayout(MATCH_PARENT, MATCH_PARENT)
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        d.showPanelDialog(ctx.context)
        dialog = d
        view = v
        v.enter()
        OpenWindows.add(OpenWindows.Window(ctx.context, input = true, dialog = d) { close(now = true) })
    }.isSuccess

    fun close(now: Boolean = false) {
        val d = dialog ?: return
        val v = view
        dialog = null
        view = null
        onClosed()
        // Always: a hidden one says it isn't showing.
        val dismiss = { runCatching { d.dismiss() }; Unit }
        if (now || v == null || !v.isLaidOut || !AnimatorScale.animating(ctx.context)) dismiss() else v.leave(dismiss)
    }

    /** The window over the page: the scrim, and the dialog or the sheet on it. */
    @SuppressLint("ViewConstructor")
    internal inner class Layer(internal val wide: Boolean) : FrameLayout(ctx.context) {
        private val theme = ctx.theme
        private val scrim = MoreInfoScrim(theme.vars, wide)
        private val popover = anchor.takeIf { wide }
        private val mine = IntArray(2)
        private val radius = (if (wide) DialogCorners.dialog(theme) else DialogCorners.sheet(theme)) * ctx.dp
        private val shadow = if (wide) DialogShadow(theme.dark, ctx.dp, radius) else null
        private val panel = LinearLayout(ctx.context)
        private val drag = SheetDrag(this, panel, ctx.dp, ::close)
        private val year = pageText(ctx.pageSize(PageSize.M), theme.secondaryTextColor)
        private val title = pageText(ctx.pageSize(PageSize.XL), theme.primaryTextColor, Inter.MEDIUM)
        private val heading = pageText(ctx.pageSize(PageSize.M), theme.primaryTextColor, Inter.MEDIUM).apply { gravity = Gravity.CENTER }
        internal val month = MonthGrid(ctx) { pick.pick(it); render() }
        private val back: View

        /** Close, the month before and after, Today, Cancel and OK, by HA's name for each (tests). */
        internal val buttons = LinkedHashMap<String, View>()

        init {
            // wa-popover's own backdrop: black at 10 %.
            background = if (popover == null) scrim else ColorDrawable(0x1A000000)
            isClickable = true
            setOnClickListener { close() }
            VitroAccess.notAControl(this)
            panel.apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                VitroAccess.notAControl(this)
                background = GradientDrawable().apply {
                    setColor(dialogSurface(theme, wide))
                    cornerRadii = FloatArray(8) { if (wide || it < 4) radius else 0f }
                }
                clipToOutline = true
                // The popover's border is there, in no color.
                if (popover != null) ctx.px(1f).let { setPadding(it, it, it, it) }
            }
            back = round(if (pageRtl(this)) "mdi:chevron-right" else "mdi:chevron-left", "ui.common.previous") { pick.turn(-1); render() }
            panel.addView(header(), LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(68f)))
            panel.addView(ScrollView(ctx.context).apply {
                isVerticalScrollBarEnabled = false
                overScrollMode = OVER_SCROLL_NEVER
                addView(calendar(), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
            panel.addView(footer(), LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(68f)))
            addView(panel)
            if (!wide) addView(View(ctx.context).apply {
                background = GradientDrawable().apply { cornerRadius = 2f * ctx.dp; setColor(theme.dividerColor) }
            })
            render()
        }

        private fun pageText(size: Float, color: Int, weight: Int = Inter.REGULAR): TextView = cssText(ctx, size, color, weight).apply {
            (this as? GeckoCutText)?.pageParagraph = true
            maxLines = 1
        }

        private fun round(icon: String, key: String, run: () -> Unit): View =
            pickerButton(ctx, icon, HaText.ui(key), run).also { buttons[key] = it }

        /** `ha-dialog-header`: Close, then the year over the day (`header-subtitle-position="above"`). */
        private fun header(): View = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val side = ctx.px(if (wide) 8f else 4f)
            setPadding(side, 0, side + ctx.px(8f), 0)
            addView(round("mdi:close", "ui.common.close", ::close), LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
            addView(LinearLayout(ctx.context).apply {
                orientation = LinearLayout.VERTICAL
                val start = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
                addView(year.apply { gravity = start }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(title.apply { gravity = start }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = ctx.px(4f) })
            onClear?.let { clear ->
                addView(round("mdi:backspace", "ui.dialogs.date-picker.clear") { if (isOpen) { close(); clear() } }, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
            }
        }

        /** A line, and the month: its name between the arrows, with the button that goes to today, over its days. */
        private fun calendar(): View = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            addView(View(ctx.context).apply { setBackgroundColor(theme.color("ha-color-border-neutral-quiet")) },
                LinearLayout.LayoutParams(MATCH_PARENT, CardSurface.borderPx(1f, ctx.dp)).apply { topMargin = ctx.px(16f); bottomMargin = ctx.px(16f) })
            addView(MirrorLinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                fun button(v: View) = addView(v, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
                button(back)
                addView(heading, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = ctx.px(48f) })
                button(round("mdi:calendar-today", "ui.dialogs.date-picker.today") { pick.pickToday(); render() })
                button(round(if (pageRtl(this)) "mdi:chevron-left" else "mdi:chevron-right", "ui.common.next") { pick.turn(1); render() })
            }, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(48f)))
            addView(month, LinearLayout.LayoutParams(ctx.px(280f), ctx.px(294f)).apply { topMargin = ctx.px(14f); gravity = Gravity.CENTER_HORIZONTAL })
        }

        /** `ha-dialog-footer`: Cancel and OK at the end, 12 px apart. */
        private fun footer(): View = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.RIGHT
            setPadding(ctx.px(16f), ctx.px(12f), ctx.px(16f), ctx.px(16f))
            fun add(accent: Boolean, key: String, run: () -> Unit) = addView(HaButton(ctx, accent).apply {
                setFooterLabel(HaText.ui(key))
                setGuardedClickListener { run() }
                buttons[key] = this
            }, LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(40f)).apply { if (accent) marginStart = ctx.px(12f) })
            add(accent = false, "ui.common.cancel") { close() }
            add(accent = true, "ui.common.ok") { if (isOpen) { close(); onPick(pick.day ?: pick.today) } }
        }

        private fun render() {
            val day = pick.day
            year.visibility = if (day == null) View.GONE else View.VISIBLE
            if (day != null) {
                year.text = HaFormat.formatDateYear(noon(day))
                lineBox(ctx, year, ctx.pageSize(PageSize.M), 1.6f, gecko = true)
            }
            title.text = if (day == null) HaText.ui("ui.dialogs.date-picker.title") else HaFormat.formatDateShort(noon(day))
            lineBox(ctx, title, ctx.pageSize(PageSize.XL), 1.2f, gecko = true)
            heading.text = HaFormat.formatDateMonthYear(noon(pick.month.atDay(1)))
            lineBox(ctx, heading, ctx.pageSize(PageSize.M), 1.6f, gecko = true)
            back.isEnabled = pick.canGoBack
            back.alpha = if (pick.canGoBack) 1f else 0.5f
            month.show(pick.month, monthWeeks(pick.month, firstWeekday), panelToday, day)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val h = b - t
            fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
            // The dialog: `min(320px, 95vw)`, at most the window less 80 px. The sheet: `min(90vh, 100vh - 48px)`.
            val width = if (wide) min(ctx.px(320f), (w * 0.95f).toInt()) else w
            val most = if (wide) h - ctx.px(80f) else min((h * 0.9f).roundToInt(), h - ctx.px(48f))
            panel.measure(exactly(width), MeasureSpec.makeMeasureSpec(max(0, most), MeasureSpec.AT_MOST))
            // This window may start under a status bar or beside a cutout.
            val popover = popover?.let { on -> getLocationOnScreen(mine); Rect(on).apply { offset(-mine[0], -mine[1]) } }
            val top = when {
                popover != null -> popoverTop(popover.top, popover.bottom, panel.measuredHeight, h, ctx.px(8f), ctx.px(16f))
                wide -> (h - panel.measuredHeight) / 2
                else -> h - panel.measuredHeight
            }
            // Centered on the anchor, 8 px or more from the window's sides.
            val left = popover?.let { min(max(it.centerX() - width / 2, ctx.px(8f)), w - width - ctx.px(8f)) } ?: ((w - width) / 2)
            panel.layout(left, top, left + width, top + panel.measuredHeight)
            // ha-bottom-sheet's handle, 40 x 4 px in the sheet's first 16.
            if (!wide) getChildAt(1).let { it.layout((w - ctx.px(40f)) / 2, top + ctx.px(6f), (w + ctx.px(40f)) / 2, top + ctx.px(6f) + ctx.px(4f)) }
        }

        override fun dispatchDraw(canvas: Canvas) {
            shadow?.draw(canvas, panel)
            super.dispatchDraw(canvas)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent) = (!wide && drag.trackSwipe(ev)) || super.onInterceptTouchEvent(ev)

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!drag.swipeDragging) return super.onTouchEvent(event)
            drag.trackSwipe(event)
            return true
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_ESCAPE) return super.dispatchKeyEvent(event)
            if (endsPress(event)) close()
            return true
        }

        override fun onConfigurationChanged(newConfig: Configuration?) {
            super.onConfigurationChanged(newConfig)
            close()
        }

        fun enter() {
            alpha = 0f
            animate().alpha(1f).setDuration(scrim.durationMs).setInterpolator(scrim.enter).start()
            if (!wide) {
                panel.translationY = resources.displayHeightPx.toFloat()
                panel.animate().translationY(0f).setDuration(scrim.durationMs).setInterpolator(HaMotion.decelerate()).start()
            }
        }

        fun leave(end: () -> Unit) {
            if (!wide) panel.animate().translationY(panel.height.toFloat()).setDuration(scrim.durationMs).setInterpolator(HaMotion.accelerate()).start()
            animate().alpha(0f).setDuration(scrim.durationMs).setInterpolator(scrim.exit).withEndAction(end).start()
        }
    }

    internal companion object {
        /**
         * Where a popover [height] tall stands for an anchor from [top] to [bottom] in a window [window] tall: [gap] under it, else
         * over it, else on the side where less of it is cut off, but never closer to the window's top than [edge].
         */
        fun popoverTop(top: Int, bottom: Int, height: Int, window: Int, gap: Int, edge: Int): Int {
            val under = bottom + gap
            val over = top - gap - height
            val cut = under + height - window
            return if (cut <= 0 || over < 0 && cut < -over) under else max(edge, over)
        }

        /** `ha-adaptive-dialog`: a sheet at `(max-width: 870px)` or `(max-height: 500px)`. */
        const val SHEET_MAX_WIDTH = 870
        const val SHEET_MAX_HEIGHT = 500
    }
}
