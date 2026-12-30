/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.PopupWindow
import dev.glassworks.engine.showForPanel
import dev.glassworks.engine.updateForPanel
import android.widget.Space
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter

/**
 * The tooltip of the [time] in a More Info row or an event's details (`state-info`'s `ha-tooltip`, frontend 20261125.5, #3700): when the entity
 * last changed and was last updated. A tap on the time shows it over the time, or under it where there's no room, and a
 * tap anywhere hides it. Main thread.
 */
internal class StateTimesTip(private val ctx: VitroCardContext, private val time: TextView) {
    private val changed = words()
    private val updated = words()
    private var popup: PopupWindow? = null
    private var state: EntityState? = null

    private val showing: Boolean get() = popup?.isShowing == true

    init {
        time.isClickable = true
        time.setOnGuardedClick { if (showing) close() else open() }
        time.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = close()
        })
    }

    private fun words() = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor, Inter.MEDIUM).apply { maxLines = 1 }

    fun bind(s: EntityState?) {
        state = s
        fun ago(seconds: Double?) = seconds?.takeIf { it > 0.0 }?.let { HaFormat.capitalize(HaFormat.relativeTime((it * 1000).toLong(), ctx.now())) }.orEmpty()
        changed.text = ago(s?.lastChanged)
        updated.text = ago(s?.lastUpdated)
        if (time.text.isEmpty()) close() else popup?.let(::fit)
    }

    private fun row(key: String, value: TextView): View {
        val name = words().apply { text = HaText.ui(key) + ":" }
        (value.parent as? LinearLayout)?.removeView(value)
        return LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            // `justify-content: space-between`, never touching.
            val gap = Space(ctx.context).apply { minimumWidth = ctx.px(4f) } to LinearLayout.LayoutParams(ctx.px(4f), 1, 1f)
            val parts = listOf(name to LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT), gap, value to LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            for ((v, lp) in if (pageRtl(this)) parts.asReversed() else parts) addView(v, lp)
        }
    }

    private fun open() {
        if (state == null || time.text.isEmpty() || !OpenWindows.canOpen(ctx.context, time)) return
        val box = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = ctx.px(8f)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(ctx.theme.color("ha-color-surface-default"))
                cornerRadius = 8f * ctx.dp
            }
            addView(row("ui.dialogs.more_info_control.last_changed", changed), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(4f) })
            addView(row("ui.dialogs.more_info_control.last_updated", updated), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val (x, y) = spot(box)
        // Kept on the screen by [place]; a window that's going takes no popup.
        runCatching {
            popup = PopupWindow(box, box.measuredWidth, box.measuredHeight, true).apply {
                asksForInput(time.context)
                isOutsideTouchable = true
                elevation = 4f * ctx.dp
                setOnDismissListener { popup = null }
                showForPanel(time.context) { showAtLocation(time, Gravity.TOP or Gravity.LEFT, x, y) }
                OpenWindows.add(OpenWindows.Window(ctx.context, time, showing = ::isShowing, close = ::dismiss))
            }
        }
    }

    /** Its texts changed while it's up: "Now" becomes "1 minute ago", which needs more room. */
    private fun fit(shown: PopupWindow) {
        val box = shown.contentView ?: return
        val (x, y) = spot(box)
        if (box.measuredWidth != shown.width || box.measuredHeight != shown.height) {
            runCatching { shown.updateForPanel(time.context, x, y, box.measuredWidth, box.measuredHeight) }
        }
    }

    /** Where [box] goes, measured for the texts it has now. */
    private fun spot(box: View): Pair<Int, Int> {
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        box.measure(any, any)
        val at = IntArray(2).also(time::getLocationInWindow)
        val root = time.rootView
        // The text's own middle: its view reaches to the end of the row.
        val textW = time.paint.measureText(time.text.toString()).coerceAtMost(time.width.toFloat())
        val middle = if (pageRtl(time)) at[0] + time.width - textW / 2 else at[0] + textW / 2
        return place(middle.toInt(), at[1], time.height, box.measuredWidth, box.measuredHeight, root.width, root.height, ctx.px(8f))
    }

    fun close() {
        popup?.let { runCatching { it.dismiss() } }
        popup = null
    }

    companion object {
        /** Where a tip [w] by [h] goes for a text around [middle] at [top], [height] tall: [gap] over it, else under it, on the screen. */
        fun place(middle: Int, top: Int, height: Int, w: Int, h: Int, screenW: Int, screenH: Int, gap: Int): Pair<Int, Int> {
            val over = top - gap - h
            val y = if (over >= 0) over else top + height + gap
            return (middle - w / 2).coerceIn(0, maxOf(0, screenW - w)) to y.coerceIn(0, maxOf(0, screenH - h))
        }
    }
}
