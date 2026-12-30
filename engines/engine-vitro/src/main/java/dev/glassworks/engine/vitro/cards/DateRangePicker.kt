/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.plainCardColor
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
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
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.DateRangeSelection
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.PageHorizontalScrollView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.endsPress
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Inter
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where the popover opens from its button: below or [above] it, from its inline start, its end or its middle. */
internal class PickerPlacement(val above: Boolean = false, val horizontal: Horizontal = Horizontal.START) {
    enum class Horizontal { START, END, CENTER }

    /** Where it goes in a window [w] by [h]: its left, its top and its height. Device px. */
    internal class Place(val left: Int, val top: Int, val height: Int)

    /**
     * `wa-popover` with `auto-size="vertical"` for a popover [width] by [height] and a button from [left], [top] to
     * [right], [bottom]: on the side asked for, on the other when only that one has the room for all of it, else on the
     * roomier, as tall as fits [pad] from the window's edge. It's kept [inset] inside the window's sides.
     */
    internal fun place(w: Int, h: Int, button: IntArray, width: Int, height: Int, pad: Int, inset: Int, rtl: Boolean): Place {
        val (left, top, right, bottom) = button.toList()
        val below = h - bottom - pad
        val over = top - pad
        val up = when {
            height <= (if (above) over else below) -> above
            height <= (if (above) below else over) -> !above
            else -> over > below
        }
        val tall = min(height, max(0, if (up) over else below))
        val x = when (horizontal) {
            Horizontal.CENTER -> (left + right - width) / 2
            Horizontal.START -> if (rtl) right - width else left
            Horizontal.END -> if (rtl) left else right - width
        }
        return Place(max(inset, min(x, w - inset - width)), if (up) top - tall else bottom, tall)
    }
}

/**
 * HA's date range picker over the page (`ha-date-range-picker`'s popover and sheet around `date-range-picker`): the
 * [presets] by name in a list beside a month to pick a range in. A popover at [anchor], or a sheet from the bottom in a
 * window at most 870 px wide or 500 px tall; at most 450 px wide or 500 px tall, the presets are a row of chips over the
 * month. [onPreset] gets a preset's place
 * in the list, [onRange] the days Select takes; Cancel, a tap outside, Back and a swipe down only close it.
 */
internal class DateRangePicker(
    private val ctx: VitroCardContext,
    private val anchor: View,
    private val placement: PickerPlacement,
    private val presets: List<String>,
    private val days: DateRangeSelection,
    private val onPreset: (Int) -> Unit,
    private val onRange: (LocalDate, LocalDate) -> Unit,
    private val onClosed: () -> Unit,
) {
    private var dialog: Dialog? = null

    /** Not once Back closed it, or its dashboard did, for a tap on a button that was on its way. */
    private val isOpen: Boolean get() = dialog?.isShowing == true

    internal var view: Layer? = null
        private set

    /** False when it can't open. */
    fun show(): Boolean = OpenWindows.canOpen(ctx.context, anchor) && runCatching {
        val root = anchor.rootView
        val width = root.width / ctx.dp
        val short = root.height / ctx.dp <= SHEET_MAX_HEIGHT
        val v = Layer(sheet = short || width <= SHEET_MAX_WIDTH, chips = short || width <= CHIPS_MAX_WIDTH)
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
        OpenWindows.add(OpenWindows.Window(ctx.context, anchor, input = true, dialog = d) { close(now = true) })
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

    /** The window over the page: the backdrop, and the popover or the sheet on it. */
    @SuppressLint("ViewConstructor")
    internal inner class Layer(internal val sheet: Boolean, private val chips: Boolean) : FrameLayout(ctx.context) {
        private val theme = ctx.theme
        private val line = CardSurface.borderPx(1f, ctx.dp)
        private val radius = (if (sheet) DialogCorners.plainSheet(theme) else DialogCorners.popover(theme)) * ctx.dp
        private val shadow = if (sheet) null else DialogShadow(theme.dark, ctx.dp, radius, medium = true)
        private val month = MonthGrid(ctx) { days.tap(it); render() }
        private val heading = pageText(ctx.pageSize(PageSize.M), theme.primaryTextColor, Inter.MEDIUM)
        private val surface: LinearLayout = LinearLayout(ctx.context)
        private val list = LinearLayout(ctx.context)
        private val drag = SheetDrag(this, surface, ctx.dp, ::close)
        private val button = IntArray(4)
        private val mine = IntArray(2)

        init {
            // `::backdrop`'s 10 % black behind the popover; `--ha-dialog-scrim-backdrop-filter: brightness(68%)` behind the sheet.
            setBackgroundColor(if (sheet) 0x52000000 else 0x1A000000)
            isClickable = true
            setOnClickListener { close() }
            VitroAccess.notAControl(this)
            surface.orientation = LinearLayout.VERTICAL
            surface.isClickable = true
            VitroAccess.notAControl(surface)
            surface.background = GradientDrawable().apply {
                setColor(if (sheet) dialogSurface(theme, wide = false, unfiltered = theme.plainCardColor) else theme.plainCardColor)
                if (sheet) cornerRadii = FloatArray(8) { if (it < 4) radius else 0f }
                else {
                    cornerRadius = radius
                    setStroke(line, theme.color("ha-color-border-neutral-quiet"))
                }
            }
            surface.clipToOutline = true
            if (!sheet) {
                surface.setPadding(line, line, line, line)
                // DialogShadow draws none before Android 9; elevation does there.
                if (!Platform.hasHardwareShapeShadows) surface.elevation = 8f * ctx.dp
            }
            val content = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
            if (chips) {
                content.addView(chips(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(20f) })
                content.addView(divider(), LinearLayout.LayoutParams(MATCH_PARENT, line))
                content.addView(range(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            } else {
                content.addView(MirrorLinearLayout(ctx.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(presetList())
                    addView(divider(), LinearLayout.LayoutParams(line, MATCH_PARENT))
                    addView(range(), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            content.addView(divider(), LinearLayout.LayoutParams(MATCH_PARENT, line))
            content.addView(footer(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            surface.addView(ScrollView(ctx.context).apply {
                isVerticalScrollBarEnabled = false
                overScrollMode = OVER_SCROLL_NEVER
                addView(content, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(surface)
            if (sheet) addView(handle(), LayoutParams(ctx.px(40f), ctx.px(4f), Gravity.TOP or Gravity.LEFT))
            render()
        }

        private fun pageText(size: Float, color: Int, weight: Int = Inter.REGULAR): TextView = cssText(ctx, size, color, weight).apply {
            (this as? GeckoCutText)?.pageParagraph = true
            maxLines = 1
        }

        private fun divider() = View(ctx.context).apply { setBackgroundColor(theme.dividerColor) }

        /** `ha-bottom-sheet`'s handle, over the first 16 px of the sheet. */
        private fun handle() = View(ctx.context).apply {
            background = GradientDrawable().apply { cornerRadius = 2f * ctx.dp; setColor(theme.dividerColor) }
        }

        private fun picks(v: View, i: Int) {
            VitroAccess.role(v, A11yRole.BUTTON, presets[i])
            v.setGuardedClickListener { if (isOpen) { close(); onPreset(i) } }
        }

        /** `ha-list-item-button`s, 48 px each with 16 px beside their name. */
        private fun presetList(): View = list.apply {
            orientation = LinearLayout.VERTICAL
            presets.forEachIndexed { i, name ->
                addView(pageText(ctx.pageSize(PageSize.M), theme.primaryTextColor).apply {
                    text = name
                    gravity = Gravity.CENTER_VERTICAL or if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
                    applyHaRipple(this, 4f * ctx.dp, theme.dark)
                    picks(this, i)
                }, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(48f)))
            }
        }

        /** `ha-filter-chip`s in one row that scrolls, 12 px around it. */
        private fun chips(): View = PageHorizontalScrollView(ctx.context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            addView(MirrorLinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(ctx.px(12f), ctx.px(12f), ctx.px(12f), ctx.px(12f))
                presets.forEachIndexed { i, name ->
                    addView(pageText(ctx.pageSize(PageSize.S), theme.primaryTextColor, Inter.MEDIUM).apply {
                        text = name
                        gravity = Gravity.CENTER
                        setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
                        background = GradientDrawable().apply { cornerRadius = 8f * ctx.dp; setStroke(line, theme.dividerColor) }
                        applyHaRipple(this, 8f * ctx.dp, theme.dark)
                        picks(this, i)
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(32f)).apply { if (i > 0) marginStart = ctx.px(8f) })
                }
            })
        }

        /** The month: its name between the arrows, with the button that goes to today, and its days. */
        private fun range(): View = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(12f), ctx.px(12f), ctx.px(12f), ctx.px(12f))
            minimumHeight = ctx.px(380f)
            val rtl = pageRtl(this)
            addView(MirrorLinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                fun arrow(icon: String, key: String, months: Int) = addView(pickerButton(ctx, icon, HaText.ui(key)) { days.turn(months); render() }, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
                arrow(if (rtl) "mdi:chevron-right" else "mdi:chevron-left", "ui.common.previous", -1)
                addView(heading.apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = ctx.px(48f) })
                addView(pickerButton(ctx, "mdi:calendar-today", HaText.ui("ui.dialogs.date-picker.today")) { days.showToday(); render() }, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
                arrow(if (rtl) "mdi:chevron-left" else "mdi:chevron-right", "ui.common.next", 1)
            }, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(48f)))
            addView(month, LinearLayout.LayoutParams(ctx.px(280f), ctx.px(294f)).apply { topMargin = ctx.px(14f); gravity = Gravity.CENTER_HORIZONTAL })
        }

        private fun footer(): View = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.RIGHT
            setPadding(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f))
            fun add(accent: Boolean, key: String, run: () -> Unit) = addView(HaButton(ctx, accent).apply {
                setLabel(HaText.ui(key))
                setGuardedClickListener { run() }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(40f)))
            add(accent = false, "ui.common.cancel") { close() }
            add(accent = true, "ui.components.date-range-picker.select") { if (isOpen) { close(); onRange(days.first, days.last) } }
        }

        private fun render() {
            heading.text = HaFormat.formatDateMonthYear(noon(days.month.atDay(1)))
            lineBox(ctx, heading, ctx.pageSize(PageSize.M), 1.6f, gecko = true)
            month.show(days.month, monthWeeks(days.month, days.firstWeekday), days.browserToday, days.first, days.last, beside = true)
        }

        /** The popover's width, and its list's: 30 % of it, or the longest name when nothing is cut for it. */
        private fun popoverWidth(): Pair<Int, Int> {
            val least = ctx.px(140f)
            val names = (0 until list.childCount).maxOf { i -> (list.getChildAt(i) as TextView).let { ceil(it.paint.measureText(it.text.toString())).toInt() + it.paddingLeft + it.paddingRight } }
            val inner = max(least, names) + line + ctx.px(324f)
            return inner + 2 * line to max(least, (inner * 0.3f).roundToInt())
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val h = b - t
            fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
            if (sheet) {
                if (!chips) (list.layoutParams as LinearLayout.LayoutParams).width = max(ctx.px(140f), (w * 0.3f).roundToInt())
                // `min(90vh, calc(100vh - 48px))`.
                surface.measure(exactly(w), MeasureSpec.makeMeasureSpec(max(0, min((h * 0.9f).roundToInt(), h - ctx.px(48f))), MeasureSpec.AT_MOST))
                surface.layout(0, h - surface.measuredHeight, w, h)
                val handle = getChildAt(1)
                handle.measure(exactly(ctx.px(40f)), exactly(ctx.px(4f)))
                val top = surface.top + ctx.px(6f)
                handle.layout((w - handle.measuredWidth) / 2, top, (w + handle.measuredWidth) / 2, top + handle.measuredHeight)
                return
            }
            val (width, names) = popoverWidth()
            (list.layoutParams as LinearLayout.LayoutParams).width = names
            surface.measure(exactly(width), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            // The popover's window and the card's need not start at the same place.
            getLocationOnScreen(mine)
            val at = IntArray(2)
            if (anchor.isAttachedToWindow) {
                anchor.getLocationOnScreen(at)
                button[0] = at[0] - mine[0]
                button[1] = at[1] - mine[1]
                button[2] = button[0] + anchor.width
                button[3] = button[1] + anchor.height
            }
            val place = placement.place(w, h, button, width, surface.measuredHeight, ctx.px(16f), ctx.px(8f), pageRtl(this))
            if (place.height < surface.measuredHeight) surface.measure(exactly(width), exactly(place.height))
            surface.layout(place.left, place.top, place.left + width, place.top + place.height)
        }

        override fun dispatchDraw(canvas: Canvas) {
            shadow?.draw(canvas, surface)
            super.dispatchDraw(canvas)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent) = (sheet && drag.trackSwipe(ev)) || super.onInterceptTouchEvent(ev)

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
            animate().alpha(1f).setDuration(if (sheet) SHEET_MS else POPOVER_MS).start()
            if (sheet) {
                surface.translationY = resources.displayHeightPx.toFloat()
                surface.animate().translationY(0f).setDuration(SHEET_MS).setInterpolator(HaMotion.decelerate()).start()
            }
        }

        fun leave(end: () -> Unit) {
            if (sheet) surface.animate().translationY(surface.height.toFloat()).setDuration(SHEET_MS).setInterpolator(HaMotion.accelerate()).start()
            animate().alpha(0f).setDuration(if (sheet) SHEET_MS else POPOVER_MS).withEndAction(end).start()
        }
    }

    internal companion object {
        /** `(max-width: 870px)` and `(max-height: 500px)`: the sheet instead of the popover (ha-date-range-picker.ts). */
        private const val SHEET_MAX_WIDTH = 870f
        private const val SHEET_MAX_HEIGHT = 500f

        /** `(max-width: 450px)`, or as short: the chips instead of the list (mobile-aware-mixin.ts, date-range-picker.ts). */
        private const val CHIPS_MAX_WIDTH = 450f

        /** `ha-bottom-sheet`'s 300 ms and `wa-popover`'s 100 ms. */
        private const val SHEET_MS = 300L
        private const val POPOVER_MS = 100L
    }
}
