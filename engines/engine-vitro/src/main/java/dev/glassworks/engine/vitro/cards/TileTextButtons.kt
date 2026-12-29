/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.RowSpill
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import kotlin.math.ceil
import kotlin.math.floor

/**
 * One `ha-control-button` with a text in it: [name] is what a screen reader says, when that's more than the [text], and
 * [fill] its color while it can be pressed (`--control-button-background-color`), when it isn't the usual one.
 */
internal class TextButton(val text: String, val name: String, val disabled: Boolean, val fill: Int? = null, val onTap: () -> Unit)

/**
 * HA's `ha-control-button-group` of `ha-control-button`s with a text each, as the card features style them
 * (`card-feature-styles.ts`): 12 px apart and as wide as each other, but none narrower than its longest word (or than
 * the row, if that's less), so a group with too many runs on past its end, over what's next to its card ([RowSpill]).
 * A text that doesn't fit its button wraps.
 */
@SuppressLint("ViewConstructor")
internal class TextButtonGroup(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    private var buttons: List<TextButton> = emptyList()
    private val spill = RowSpill(this)

    init {
        clipChildren = false
    }

    fun at(i: Int): FeatureTextButton = getChildAt(i) as FeatureTextButton

    fun bind(now: List<TextButton>) {
        buttons = now
        while (childCount > now.size) removeViewAt(childCount - 1)
        while (childCount < now.size) {
            val i = childCount
            addView(FeatureTextButton(ctx).apply {
                setGuardedClickListener { if (isEnabled) buttons.getOrNull(i)?.takeIf { !it.disabled }?.onTap?.invoke() }
                // Another button's place since the finger came down (a preset more, "Really open?" timed out): not what was pressed.
                ActionGestures.guardTap(this) { buttons.getOrNull(i)?.name }
            })
        }
        now.forEachIndexed { i, b -> at(i).bind(b) }
    }

    /** `flex: 1` with `width: 100%`: equal shares of the row, but none under its longest word, or under the row where that's less. */
    private fun widths(row: Int): DoubleArray {
        val gap = GAP.toDouble() * ctx.dp
        val least = DoubleArray(childCount) { minOf(at(it).longestWord().toDouble(), row.toDouble()) }
        val out = DoubleArray(childCount) { -1.0 }
        while (true) {
            val open = out.indices.filter { out[it] < 0 }
            if (open.isEmpty()) return out
            val share = ((row - gap * (childCount - 1) - out.filter { it >= 0 }.sum()) / open.size).coerceAtLeast(0.0)
            val tight = open.filter { least[it] > share }
            if (tight.isEmpty()) {
                for (i in open) out[i] = share
                return out
            }
            for (i in tight) out[i] = least[i]
        }
    }

    /** Each button's sides, device px from the row's start side, on the nearest px to their exact place; then its exact middle. */
    private fun spans(row: Int): List<Triple<Int, Int, Double>> {
        val rtl = pageRtl(this)
        var x = 0.0
        return widths(row).map { w ->
            val from = if (rtl) row - x - w else x
            x += w + GAP * ctx.dp
            Triple(ExactOrigin.roundHalfUp(from), ExactOrigin.roundHalfUp(from + w), from + w / 2)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else ctx.px(HEIGHT)
        val spans = spans(w)
        spans.forEachIndexed { i, (l, r) ->
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(r - l, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(w, h)
        spill.set(spans.any { (l, r) -> l < 0 || r > w })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        spill.attached()
    }

    override fun onDetachedFromWindow() {
        spill.detached()
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        spans(r - l).forEachIndexed { i, (from, to, middle) ->
            at(i).middle = (middle - from).toFloat()
            getChildAt(i).layout(from, 0, to, b - t)
        }
    }

    private companion object {
        const val GAP = 12f
        const val HEIGHT = 42f
    }
}

/**
 * A feature's `ha-control-button`: its text at 14 px and medium weight, in lines of 22.4 px, under its fill (`--disabled-color` at 20 %, which
 * the button paints over a plain text), in the middle. [working] shows how what it started goes, as `ha-action-result` does.
 */
@SuppressLint("ViewConstructor")
internal class FeatureTextButton(private val ctx: VitroCardContext) : FrameLayout(ctx.context) {
    private val label: TextView = cssLine(ctx, 14f, ctx.primaryInk, ctx.pageWeight(PageWeight.MEDIUM)).apply {
        maxLines = Int.MAX_VALUE
        ellipsize = null
        cssWrap()
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val fill = ctx.featureShape()
    private var said: String? = null
    private var indicator: View? = null

    /** Whether what the last press started still goes on: another press waits for it. */
    var busy = false
        private set
    private var run = 0

    /** The button's exact middle, device px from its left. */
    var middle = 0f

    init {
        addView(label)
        // `overflow: hidden`, with the button's corners: of two lines the first and last px are cut.
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        background = ctx.featureShape()
        // Over the text, but under what [working] shows.
        addView(View(ctx.context).apply { background = fill }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        featureRipple(ctx)
        isClickable = true
        isFocusable = true
        VitroAccess.role(this, A11yRole.BUTTON)
    }

    private val clip = Path()
    private val box = RectF()

    /** Before Android 13 a view clips to its outline only in corners of one length. */
    override fun draw(canvas: Canvas) {
        val corners = ctx.featureCorners()
        if (corners.even != null) return super.draw(canvas)
        val save = canvas.save()
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.clipPath(corners.path(box, ctx.dp, clip))
        super.draw(canvas)
        canvas.restoreToCount(save)
    }

    fun longestWord(): Float = label.text.split(' ', '\n', '\t').maxOf { CssFlex.width(label, it) }

    fun bind(b: TextButton) {
        isEnabled = !b.disabled
        contentDescription = b.name
        label.setTextColor(if (b.disabled) ctx.featureDisabledText else ctx.primaryInk)
        fill.setColor(inkOpacity(b.fill?.takeIf { !b.disabled } ?: ctx.featureDisabled, 0.2f))
        if (b.text == said) return
        said = b.text
        label.text = b.text
        lineBox(ctx, label, 14f, 1.6f, cumulative = true, gecko = true)
    }

    /** The text as tall as its lines, and as wide as its longest word where a button's rounded width is a fraction less. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        label.measure(MeasureSpec.makeMeasureSpec(maxOf(measuredWidth, ceil(longestWord()).toInt()), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val x = floor((width - label.measuredWidth) / 2f).toInt()
        val y = floor((height - label.measuredHeight) / 2f).toInt()
        label.layout(x, y, x + label.measuredWidth, y + label.measuredHeight)
        if (label.lineCount == 1) label.centerRunAt(middle)
    }

    /** `ha-action-result.run`: a spinner once it takes 150 ms, then a check or the error's octagram for 2 s, over the text. */
    fun working(start: (answered: (Boolean) -> Unit) -> Unit) {
        val mine = ++run
        busy = true
        show(null)
        later(mine, SPINNER_AFTER_MS) { if (busy) show(HaSpinner(ctx, ICON, strokeDp = 2f)) }
        start { ok ->
            if (mine == run && busy) {
                busy = false
                val key = if (ok) "ha-color-on-success-quiet" else "ha-color-on-danger-quiet"
                fun color() = ctx.colorOverride(key) ?: ctx.theme.color(key)
                show(MdiIconView(ctx.context).apply {
                    setIcon(if (ok) "mdi:check-bold" else "mdi:alert-octagram", color())
                    ctx.onColors(this) { tintColor = color() }
                })
                later(mine, RESULT_MS) { show(null) }
            }
        }
    }

    private fun later(mine: Int, ms: Long, what: () -> Unit) {
        postDelayed(guardedRunnable("result") { if (mine == run) what() }, ms)
    }

    private fun show(v: View?) {
        indicator?.let(::removeView)
        indicator = v
        label.alpha = if (v == null) 1f else 0f
        if (v != null) addView(v, LayoutParams(ctx.px(ICON), ctx.px(ICON), Gravity.CENTER))
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        run++
        busy = false
        show(null)
    }

    private companion object {
        const val ICON = 20f
        const val SPINNER_AFTER_MS = 150L
        const val RESULT_MS = 2000L
    }
}
