/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.radio.radioText
import dev.glassworks.radio.ui.RadioAnswers.Tech
import dev.glassworks.ui.Glass
import kotlin.math.ceil

/**
 * Zigbee or Thread, inside the choice that's picked on setup's radio step, and in one line what that makes of the panel.
 * Where there's only one of them, just that line. Main thread.
 */
internal class RadioTechChoice(context: Context, private val onPick: (Tech) -> Unit) : LinearLayout(context) {
    private val g = Glass(context)

    /** The two side by side, or one under the other where letters are too large for that. */
    private val pair = object : LinearLayout(context) {
        @Suppress("DEPRECATION") // its replacement is Android 11's
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.RadioGroup"
            val across = orientation == HORIZONTAL
            info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(if (across) 1 else childCount, if (across) childCount else 1, false, AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE))
        }
    }
    private val halves = Tech.entries.associateWith { Half(it) }
    val line = g.text(13.5f, Glass.TX).apply {
        setLineSpacing(0f, 1.1f)
        setPadding(0, 0, 0, g.px(3f)) // for the tails of its letters, as the tile's own line has
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var techs = emptyList<Tech>()

    init {
        orientation = VERTICAL
        addView(pair, LayoutParams(-1, -2))
        addView(line, LayoutParams(-1, -2))
    }

    /** What its line says: what [pick] means, or that one of the two has to be picked. */
    var says = ""
        private set

    fun show(offer: RadioAnswers.Offer, pick: Tech?) {
        if (techs != offer.techs) {
            techs = offer.techs
            pair.removeAllViews()
            if (techs.size > 1) techs.forEach { pair.addView(halves.getValue(it)) }
            pair.visibility = if (techs.size > 1) View.VISIBLE else View.GONE
            line.setPadding(0, if (techs.size > 1) 0 else g.px(6f), 0, g.px(3f)) // alone it comes right under the tile's own line
        }
        for ((tech, half) in halves) half.show(tech == pick, means(offer, tech))
        radioText("radio.setup.protocol").let { if (pair.contentDescription?.toString() != it) pair.contentDescription = it }
        val detail = pick?.let { means(offer, it) }
        says = when {
            detail == null -> radioText("radio.setup.pick")
            techs.size > 1 -> detail
            else -> radioText("radio.setup.only", "protocol" to name(pick), "detail" to detail)
        }
        // Only another text: setup draws its step every couple of seconds, and TalkBack reads what changes.
        if (line.text.toString() != says) line.text = says
    }

    private fun means(offer: RadioAnswers.Offer, tech: Tech): String = when (offer.choice) {
        RadioAnswers.Choice.JOIN -> if (tech == Tech.ZIGBEE) radioText("radio.setup.means.zigbee_router") else radioText("radio.setup.means.thread_router")
        else -> if (tech == Tech.ZIGBEE) radioText("radio.setup.means.zigbee_tcp") else radioText("radio.setup.means.thread")
    }

    /** The tile around it hands its own down when it's picked. In here that's only said of Zigbee or Thread ([Half.show]). */
    override fun setSelected(selected: Boolean) = Unit

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        halves.values.forEach { it.isEnabled = enabled }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val gap = g.px(GAP)
        val beside = (MeasureSpec.getSize(widthMeasureSpec) - gap) / 2 >= halves.values.maxOf { it.needs() }
        val way = if (beside) HORIZONTAL else VERTICAL
        for ((i, half) in techs.takeIf { it.size > 1 }.orEmpty().map(halves::getValue).withIndex()) {
            val was = half.layoutParams as LayoutParams
            val start = if (beside && i > 0) gap else 0
            if (pair.orientation == way && was.width == (if (beside) 0 else -1) && was.marginStart == start) continue
            half.layoutParams = (if (beside) LayoutParams(0, -1, 1f) else LayoutParams(-1, -2)).apply { marginStart = start }
        }
        if (pair.orientation != way) pair.orientation = way
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** One of the two. It's taller than it looks: a finger has 48 dp, also where setup's words are a little smaller. */
    private inner class Half(private val tech: Tech) : TextView(context) {
        private val dot = Dot(g.dp)
        private var on = false
        private var drawn = false
        private var means: String? = null

        init {
            textSize = 15f
            typeface = dev.glassworks.ui.Inter.typeface(context, 600, 15f)
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            minHeight = g.px(TOUCH)
            setPadding(g.px(14f), g.px(14f), g.px(14f), g.px(14f))
            compoundDrawablePadding = g.px(10f)
            setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
            isFocusable = true
            setOnClickListener { if (isEnabled) onPick(tech) }
        }

        /** What it takes to say its name on one line. */
        fun needs() = ceil(paint.measureText(text.toString())).toInt() + compoundPaddingLeft + compoundPaddingRight

        fun show(on: Boolean, means: String?) {
            this.means = means.takeIf { on }
            name(tech).let { if (text.toString() != it) text = it }
            if (drawn && this.on == on) return
            drawn = true
            this.on = on
            isSelected = on
            val ink = if (on) Glass.BG else Glass.TX
            setTextColor(ink)
            dot.show(ink, on)
            // White like Continue when it's picked, else a well in the glass: neither has a color of its own.
            background = InsetDrawable(if (on) g.surface(RADIUS, 0xFFF1F3F7.toInt(), 0) else g.surface(RADIUS, 0x47000000, 0x24FFFFFF), 0, g.px(INSET), 0, g.px(INSET))
            setPadding(g.px(14f), g.px(14f), g.px(14f), g.px(14f)) // the background brings its own
        }

        @Suppress("DEPRECATION") // the replacements are Android 11's and 16's
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.RadioButton"
            info.text = listOfNotNull(text, means).joinToString(", ")
            info.isCheckable = true
            info.isChecked = on
            val at = techs.indexOf(tech).coerceAtLeast(0)
            val across = pair.orientation == HORIZONTAL
            info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(if (across) 0 else at, 1, if (across) at else 0, 1, false, on))
        }
    }

    /** A radio button's ring, full when it's [on]. */
    private class Dot(private val dp: Float) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var on = false
        fun show(color: Int, on: Boolean) { p.color = color; this.on = on; invalidateSelf() }
        override fun getIntrinsicWidth() = (16 * dp).toInt()
        override fun getIntrinsicHeight() = (16 * dp).toInt()
        override fun draw(canvas: Canvas) {
            val x = bounds.exactCenterX()
            val y = bounds.exactCenterY()
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.4f * dp
            canvas.drawCircle(x, y, 7 * dp, p)
            p.style = Paint.Style.FILL
            if (on) canvas.drawCircle(x, y, 3.6f * dp, p)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    companion object {
        fun name(tech: Tech): String = if (tech == Tech.ZIGBEE) radioText("radio.setup.zigbee") else radioText("radio.setup.thread")

        private const val TOUCH = 52f
        private const val INSET = 5f
        private const val RADIUS = 11f
        private const val GAP = 8f
    }
}
