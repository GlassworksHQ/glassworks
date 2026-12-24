/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One line of a CSS `display: flex` row with `flex-wrap: nowrap`, as bar-card 3.2.0 lays out its `bar-card-row`,
 * `bar-card-card` and `bar-card-contentbar`: each item's flex base size ([Lp.basis]), grown by `flex-grow` into spare
 * room or, without any, given to a `margin-left: auto`, and shrunk by `flex-shrink` × base size when the line is too
 * narrow, never under its automatic minimum ([Lp.min]: `min-width: auto` is the item's min-content width, 0 for an item
 * with `overflow: hidden`), freezing items at their minimum as CSS Flexbox §9.7 does. What doesn't fit then overflows
 * the line, unclipped, as it does in the browser. Cross axis: an item is centered (`align-self: center`), at the top
 * (an explicit height under `align-items: stretch`), or stretched to the line.
 */
internal class BarCardFlex(context: Context, val direction: Direction = Direction.ROW) : ViewGroup(context) {
    enum class Direction { ROW, COLUMN, COLUMN_REVERSE }
    enum class Basis { CONTENT, FIXED, PERCENT }
    enum class Min { ZERO, CONTENT, FIXED }
    enum class Align { CENTER, START, STRETCH }

    class Lp(width: Int, height: Int) : MarginLayoutParams(width, height) {
        var basis = Basis.CONTENT
        /** [Basis.FIXED]'s size, px, or [Basis.PERCENT]'s fraction of the line. */
        var basisValue = 0f
        var grow = 0f
        var shrink = 1f
        var min = Min.CONTENT
        var minPx = 0
        var align = Align.CENTER
        /** `margin-left: auto`: takes the horizontal line's spare room when nothing grows. */
        var autoStart = false
        /** `margin-top: auto`: takes the vertical column's spare room when nothing grows. */
        var autoTop = false
        /** A fixed [height] before rounding, px. */
        var exactHeight = Float.NaN
    }

    init {
        clipChildren = false
        clipToPadding = false
    }

    override fun generateDefaultLayoutParams() = Lp(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun checkLayoutParams(p: LayoutParams?) = p is Lp
    override fun generateLayoutParams(p: LayoutParams?) = Lp(p?.width ?: LayoutParams.WRAP_CONTENT, p?.height ?: LayoutParams.WRAP_CONTENT)

    private val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

    /** A child's max-content and min-content widths, px. */
    private fun intrinsic(v: View): Pair<Int, Int> = when (v) {
        is BarCardFlex -> v.maxContent() to v.minContent()
        // `overflow: hidden`: its least width is 0, whatever its text.
        is BarNameView -> v.maxContentWidth() to 0
        is TextView -> {
            v.measure(unspecified, unspecified)
            val full = v.measuredWidth
            val words = if (v.maxLines == 1) full else v.text.toString().split(Regex("\\s+")).filter { it.isNotEmpty() }
                .maxOfOrNull { kotlin.math.ceil(v.paint.measureText(it).toDouble()).toInt() + v.paddingLeft + v.paddingRight } ?: (v.paddingLeft + v.paddingRight)
            full to words
        }
        else -> {
            val lp = v.layoutParams
            v.measure(if (lp != null && lp.width >= 0) MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY) else unspecified, unspecified)
            v.measuredWidth to v.measuredWidth
        }
    }

    private fun shown() = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }

    /** The line's max-content width: every item at its own max-content (or fixed) size, with its margins. */
    fun maxContent(): Int {
        val widths = shown().map { v ->
            val lp = v.layoutParams as Lp
            val size = when (lp.basis) { Basis.FIXED -> lp.basisValue.roundToInt(); else -> intrinsic(v).first }
            size + lp.leftMargin + lp.rightMargin
        }
        val body = if (direction == Direction.ROW) widths.sum() else (widths.maxOrNull() ?: 0)
        return paddingLeft + paddingRight + body
    }

    /** The line's min-content width: each item's min-content contribution (a fixed width is its own), with its margins. */
    fun minContent(): Int {
        val widths = shown().map { v ->
            val lp = v.layoutParams as Lp
            val size = when {
                lp.basis == Basis.FIXED -> lp.basisValue.roundToInt()
                lp.min == Min.ZERO -> 0
                lp.min == Min.FIXED -> lp.minPx
                else -> intrinsic(v).second
            }
            size + lp.leftMargin + lp.rightMargin
        }
        val body = if (direction == Direction.ROW) widths.sum() else (widths.maxOrNull() ?: 0)
        return paddingLeft + paddingRight + body
    }

    private var targets = IntArray(0)
    private var autoSpace = 0
    private var autoTopSpace = 0
    /** The items' widths before rounding, px, as Gecko lays them out (in app units, not whole px). */
    private var exactTargets = FloatArray(0)
    private var exactAuto = 0f

    /**
     * The line's own width before its parent rounded it, px, while that is within a px of the width it was given: Gecko
     * lays nested boxes out at fractions of a px, so a 54.33 px card holds a 14.33 px bar, not Vitro's 14.
     */
    var exactWidth: Float? = null

    /** Where each item starts before rounding, px from the line's own exact start, by item (read by [exactShiftOf]). */
    private val exactLefts = HashMap<View, Float>()

    /**
     * How far [child]'s exact start (Gecko's, at fractions of a px) is from its whole-px [View.getLeft] in this line,
     * plus this line's own shift in the lines around it: what a text cut bare at its box needs to read its letters as
     * the web probe reads HA's ([BarNameView], [dev.glassworks.engine.vitro.ui.ExactTextClip]).
     */
    fun exactShiftOf(child: View): Float {
        val own = exactLefts[child]?.let { it - child.left } ?: 0f
        var p = parent
        var through: View = this
        while (p is View) {
            if (p is BarCardFlex) return own + p.exactShiftOf(through)
            through = p
            p = p.parent
        }
        return own
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (direction != Direction.ROW) {
            measureColumn(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val items = shown()
        val w = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> maxContent()
            else -> MeasureSpec.getSize(widthMeasureSpec)
        }
        // Gecko's fraction of the width given, while it is the same width (a stale one is a px or more off). It moves
        // only the reading ([exactShiftOf], a bare-cut name): the boxes drawn come from the whole px given, so a card
        // measured at 81 px with an exact 81.5 never lays a child out to 82.
        val exactW = exactWidth?.takeIf { MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY && kotlin.math.abs(it - w) < 1f } ?: w.toFloat()
        val n = items.size
        val intrinsics = items.map { v ->
            val lp = v.layoutParams as Lp
            if (lp.basis == Basis.CONTENT || lp.min == Min.CONTENT) intrinsic(v) else 0 to 0
        }
        val (target, auto) = resolve(items, intrinsics, (w - paddingLeft - paddingRight).toFloat())
        autoSpace = auto.roundToInt()
        // Whole px by rounding each item's far edge, not its width: eight 12.5 px bars fill 100 px, not 104.
        var edge = 0f
        var last = 0
        targets = IntArray(n) { i ->
            edge += target[i].coerceAtLeast(0f)
            val e = edge.roundToInt()
            (e - last).also { last = e }
        }
        val (exact, exactAutoSpace) = if (exactW == w.toFloat()) target to auto else resolve(items, intrinsics, exactW - paddingLeft - paddingRight)
        exactTargets = FloatArray(n) { exact[it].coerceAtLeast(0f) }
        exactAuto = exactAutoSpace
        // Each item's exact width, for a line or a bare-cut name inside it.
        for ((i, v) in items.withIndex()) giveExact(v, exactTargets[i])
        // Cross sizes: the items not stretched first, then the line's height.
        var line = 0
        val exactH = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        for ((i, v) in items.withIndex()) {
            val lp = v.layoutParams as Lp
            if (lp.align == Align.STRETCH && lp.height < 0) continue
            val hs = if (lp.height >= 0) MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY) else unspecified
            v.measure(MeasureSpec.makeMeasureSpec(targets[i], MeasureSpec.EXACTLY), hs)
            line = max(line, v.measuredHeight + lp.topMargin + lp.bottomMargin)
        }
        if (exactH) line = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
        else for ((i, v) in items.withIndex()) {
            val lp = v.layoutParams as Lp
            if (lp.align == Align.STRETCH && lp.height < 0) {
                v.measure(MeasureSpec.makeMeasureSpec(targets[i], MeasureSpec.EXACTLY), unspecified)
                line = max(line, v.measuredHeight + lp.topMargin + lp.bottomMargin)
            }
        }
        for ((i, v) in items.withIndex()) {
            val lp = v.layoutParams as Lp
            if (lp.align == Align.STRETCH && lp.height < 0) {
                v.measure(MeasureSpec.makeMeasureSpec(targets[i], MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(max(0, line - lp.topMargin - lp.bottomMargin), MeasureSpec.EXACTLY))
            }
        }
        setMeasuredDimension(w, if (exactH) MeasureSpec.getSize(heightMeasureSpec) else line + paddingTop + paddingBottom)
    }

    /**
     * Vertical flexbox (`flex-direction: column` for `bar-card-contentbar`, `column-reverse` for `bar-card-card`
     * under `direction: up`): cross axis is horizontal (`align-items: stretch` or `center`), main axis is vertical
     * with `flex-grow` taking spare height first and `margin-top: auto` ([Lp.autoTop]) taking any left over.
     */
    private fun measureColumn(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val items = shown()
        val w = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> maxContent()
            else -> MeasureSpec.getSize(widthMeasureSpec)
        }
        val availW = (w - paddingLeft - paddingRight).coerceAtLeast(0)
        val exactH = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        var usedH = 0
        for (v in items) {
            val lp = v.layoutParams as Lp
            val cw = (availW - lp.leftMargin - lp.rightMargin).coerceAtLeast(0)
            val ws = when {
                lp.align == Align.STRETCH -> MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY)
                lp.basis == Basis.FIXED && lp.basisValue > 0f -> MeasureSpec.makeMeasureSpec(lp.basisValue.roundToInt(), MeasureSpec.EXACTLY)
                v is BarNameView -> {
                    val natural = v.maxContentWidth()
                    MeasureSpec.makeMeasureSpec(minOf(natural, cw), MeasureSpec.EXACTLY)
                }
                v is TextView && v.maxLines == 1 -> unspecified
                else -> MeasureSpec.makeMeasureSpec(cw, MeasureSpec.AT_MOST)
            }
            val hs = if (lp.height >= 0) MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY) else unspecified
            v.measure(ws, hs)
            usedH += v.measuredHeight + lp.topMargin + lp.bottomMargin
        }
        autoTopSpace = 0
        val outH = if (exactH) MeasureSpec.getSize(heightMeasureSpec) else usedH + paddingTop + paddingBottom
        if (exactH) {
            val freeH = (outH - paddingTop - paddingBottom) - usedH
            if (freeH > 0) {
                val growSum = items.sumOf { (it.layoutParams as Lp).grow.toDouble() }.toFloat()
                if (growSum > 0f) {
                    for (v in items) {
                        val lp = v.layoutParams as Lp
                        if (lp.grow <= 0f) continue
                        val extra = (freeH * lp.grow / growSum).roundToInt()
                        val targetH = (v.measuredHeight + extra).coerceAtLeast(0)
                        v.measure(MeasureSpec.makeMeasureSpec(v.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(targetH, MeasureSpec.EXACTLY))
                    }
                } else {
                    val autos = items.count { (it.layoutParams as Lp).autoTop }
                    if (autos > 0) autoTopSpace = freeH / autos
                }
            } else if (freeH < 0) {
                // CSS Flexbox §9.7 vertical shrink: shrink by flex-shrink × base height, freezing items at their
                // minimum (0 for overflow:hidden items like bar-card-name, natural height for overflow:visible items).
                val n = items.size
                val base = FloatArray(n) { items[it].measuredHeight.toFloat() }
                val min = FloatArray(n) { i ->
                    val lp = items[i].layoutParams as Lp
                    when (lp.min) {
                        Min.ZERO -> 0f
                        Min.FIXED -> minOf(base[i], lp.minPx.toFloat())
                        Min.CONTENT -> base[i]
                    }
                }
                val margins = FloatArray(n) { i ->
                    val lp = items[i].layoutParams as Lp
                    (lp.topMargin + lp.bottomMargin).toFloat()
                }
                val avail = (outH - paddingTop - paddingBottom).toFloat()
                val target = FloatArray(n) { max(base[it], min[it]) }
                val frozen = BooleanArray(n) { (items[it].layoutParams as Lp).shrink == 0f || base[it] <= min[it] }
                while (true) {
                    val used = (0 until n).sumOf { (if (frozen[it]) target[it] else base[it]).toDouble() + margins[it] }.toFloat()
                    val remaining = avail - used
                    val scaledSum = (0 until n).filter { !frozen[it] }.sumOf { ((items[it].layoutParams as Lp).shrink * base[it]).toDouble() }.toFloat()
                    if (scaledSum <= 0f) break
                    var violation = false
                    for (i in 0 until n) if (!frozen[i]) target[i] = base[i] + remaining * (items[i].layoutParams as Lp).shrink * base[i] / scaledSum
                    for (i in 0 until n) if (!frozen[i] && target[i] < min[i]) {
                        target[i] = min[i]
                        frozen[i] = true
                        violation = true
                    }
                    if (!violation) break
                }
                for (i in 0 until n) {
                    val v = items[i]
                    val targetH = target[i].roundToInt().coerceAtLeast(0)
                    if (targetH != v.measuredHeight) {
                        v.measure(
                            MeasureSpec.makeMeasureSpec(v.measuredWidth, MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(targetH, MeasureSpec.EXACTLY),
                        )
                    }
                }
            }
        }
        setMeasuredDimension(w, outH)
    }

    /** This line's height with each text's lines [linePx] device px, unrounded, whatever height it's stretched to (#3469). */
    fun exactLinePx(linePx: Float): Float {
        var acc = 0f
        for (v in shown()) {
            val lp = v.layoutParams as Lp
            val own = when {
                lp.height >= 0 -> if (lp.exactHeight.isNaN()) lp.height.toFloat() else lp.exactHeight
                v is BarCardFlex -> v.exactLinePx(linePx)
                v is TextView -> v.exactTextPx(1.6f * v.textSize)
                else -> v.measuredHeight.toFloat()
            }
            val itemH = own + lp.topMargin + lp.bottomMargin
            acc = if (direction == Direction.ROW) max(acc, itemH) else acc + itemH
        }
        return acc + paddingTop + paddingBottom
    }

    /**
     * The items' main sizes in a line [avail] px wide, before rounding (CSS Flexbox §9.7), and the space each
     * `margin-left: auto` takes when nothing grows.
     */
    private fun resolve(items: List<View>, intrinsics: List<Pair<Int, Int>>, avail: Float): Pair<FloatArray, Float> {
        val n = items.size
        val base = FloatArray(n)
        val min = FloatArray(n)
        val margins = FloatArray(n)
        for ((i, v) in items.withIndex()) {
            val lp = v.layoutParams as Lp
            val (maxC, minC) = intrinsics[i]
            base[i] = when (lp.basis) {
                Basis.CONTENT -> maxC.toFloat()
                Basis.FIXED -> lp.basisValue
                Basis.PERCENT -> avail * lp.basisValue
            }
            // An explicit width caps the automatic minimum (`min(specified, content)`).
            min[i] = when (lp.min) {
                Min.ZERO -> 0f
                Min.FIXED -> lp.minPx.toFloat()
                Min.CONTENT -> if (lp.basis == Basis.FIXED) minOf(lp.basisValue, minC.toFloat()) else minC.toFloat()
            }
            margins[i] = (lp.leftMargin + lp.rightMargin).toFloat()
        }
        val target = FloatArray(n) { max(base[it], min[it]) }
        val free = avail - (0 until n).sumOf { (target[it] + margins[it]).toDouble() }.toFloat()
        var auto = 0f
        if (free > 0f) {
            val growSum = items.sumOf { (it.layoutParams as Lp).grow.toDouble() }.toFloat()
            if (growSum > 0f) {
                for ((i, v) in items.withIndex()) target[i] += free * (v.layoutParams as Lp).grow / growSum
            } else {
                val autos = items.count { (it.layoutParams as Lp).autoStart }
                if (autos > 0) auto = free / autos
            }
        } else if (free < 0f) {
            // §9.7: shrink by flex-shrink × base size, freezing items at their minimum, until none is under it.
            val frozen = BooleanArray(n) { (items[it].layoutParams as Lp).shrink == 0f || base[it] < min[it] }
            while (true) {
                val used = (0 until n).sumOf { (if (frozen[it]) target[it] else base[it]).toDouble() + margins[it] }.toFloat()
                val remaining = avail - used
                val scaledSum = (0 until n).filter { !frozen[it] }.sumOf { ((items[it].layoutParams as Lp).shrink * base[it]).toDouble() }.toFloat()
                if (scaledSum <= 0f) break
                var violation = false
                for (i in 0 until n) if (!frozen[i]) target[i] = base[i] + remaining * (items[i].layoutParams as Lp).shrink * base[i] / scaledSum
                for (i in 0 until n) if (!frozen[i] && target[i] < min[i]) {
                    target[i] = min[i]
                    frozen[i] = true
                    violation = true
                }
                if (!violation) break
            }
        }
        return target to auto
    }

    /**
     * Whether any laid-out item runs past an edge (left, right, top or bottom) of its card
     * ([dev.glassworks.engine.vitro.ui.CardSurface]), not just past this line: a name overflowing its 24 px bar or a
     * contentbar's items running past a narrow first-column bar while staying inside the card keep the card's layer.
     */
    private fun pastCard(items: List<View>): Boolean {
        if (items.isEmpty()) return false
        var ox = 0f
        var oy = 0f
        var c: View = this
        val card: dev.glassworks.engine.vitro.ui.CardSurface
        while (true) {
            ox += c.left + c.translationX
            oy += c.top + c.translationY
            val p = c.parent
            if (p is dev.glassworks.engine.vitro.ui.CardSurface) {
                card = p
                break
            }
            c = p as? View ?: return false
        }
        val maxRight = card.width + 0.5f
        val maxBottom = card.height + 0.5f
        return items.any { v ->
            val l = ox + v.left + v.translationX
            val t = oy + v.top + v.translationY
            l < -0.5f || l + v.width > maxRight || t < -0.5f || t + v.height > maxBottom
        }
    }

    /** [v]'s width before rounding: to a line inside it (directly, or filling a box that holds it) or a name. */
    private fun giveExact(v: View, width: Float) {
        when (v) {
            is BarCardFlex -> v.exactWidth = width
            is BarNameView -> v.exactWidth = width
            is ViewGroup -> for (k in 0 until v.childCount) {
                val c = v.getChildAt(k)
                if (c is BarCardFlex && c.layoutParams?.width == LayoutParams.MATCH_PARENT) c.exactWidth = width
            }
        }
    }

    private val spill = CardSpill(this)
    private val observedAncestors = ArrayList<View>(0)
    private val ancestorLayout = OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        if (l != ol || t != ot || r != or || b != ob) updateSpill()
    }

    private fun observeAncestors() {
        unobserveAncestors()
        var p = parent
        while (p is View) {
            observedAncestors += p
            p.addOnLayoutChangeListener(ancestorLayout)
            if (p is dev.glassworks.engine.vitro.ui.CardSurface) break
            p = p.parent
        }
    }

    private fun unobserveAncestors() {
        for (v in observedAncestors) v.removeOnLayoutChangeListener(ancestorLayout)
        observedAncestors.clear()
    }

    private fun visibleInCard(): Boolean {
        var c: View = this
        while (true) {
            if (c.visibility != VISIBLE) return false
            val p = c.parent
            if (p is dev.glassworks.engine.vitro.ui.CardSurface) return p.visibility == VISIBLE
            c = p as? View ?: return false
        }
    }

    private fun updateSpill() {
        if (!visibleInCard()) return
        if (pastCard(shown())) spill.spill() else spill.unspill()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observeAncestors()
    }

    override fun onDetachedFromWindow() {
        unobserveAncestors()
        spill.unspill()
        super.onDetachedFromWindow()
    }

    /** Whether hiding let this line's spill go, so showing it again must lay it out again ([onVisibilityChanged]). */
    private var releasedByHide = false

    /**
     * A line that stops showing (its bar hidden by a severity range, or anything above it gone) no longer lays out, so
     * it lets its spill go. Shown again, it asks for a layout: Android lays out only the view whose visibility changed
     * and its ancestors, and a line whose measure specs haven't changed would come from the measure cache with no
     * onLayout, so its content would stay clipped at the card's edge.
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            if (spill.spilled) {
                spill.unspill()
                releasedByHide = true
            }
        } else if (releasedByHide) {
            releasedByHide = false
            requestLayout()
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (direction != Direction.ROW) {
            layoutColumn(r - l, b - t)
            return
        }
        val items = shown()
        val line = (b - t) - paddingTop - paddingBottom
        // `flex-direction: row` starts at inline-start: from the right under RTL. Margins stay physical (bar-card's
        // `margin-left: auto`, `margin: 0 0 0 13px`), so the auto margin is still the item's left one.
        val rtl = pageRtl(this)
        var x = if (rtl) (r - l) - paddingRight else paddingLeft
        // The same walk at Gecko's fractions (left to right only: RTL lines keep whole px).
        var ex = paddingLeft.toFloat()
        exactLefts.clear()
        for ((i, v) in items.withIndex()) {
            val lp = v.layoutParams as Lp
            val w = targets.getOrElse(i) { v.measuredWidth }
            val auto = if (lp.autoStart) autoSpace else 0
            val h = v.measuredHeight
            val y = paddingTop + when (lp.align) {
                Align.CENTER -> lp.topMargin + (line - lp.topMargin - lp.bottomMargin - h) / 2
                Align.START, Align.STRETCH -> lp.topMargin
            }
            val left = if (rtl) x - lp.rightMargin - w else x + lp.leftMargin + auto
            if (!rtl) {
                val ew = exactTargets.getOrElse(i) { w.toFloat() }
                val el = ex + lp.leftMargin + (if (lp.autoStart) exactAuto else 0f)
                exactLefts[v] = el
                ex = el + ew + lp.rightMargin
            }
            v.layout(left, y, left + w, y + h)
            x = if (rtl) left - lp.leftMargin - auto else left + w + lp.rightMargin
        }
        // Items past the card's own edges show past it (`ha-card` doesn't clip): "unavailable" in a 150 px bar, a
        // warning's entity id longer than the card, or a name wrapped taller than the card's padding. Content that
        // overflows its bar but stays inside the card keeps the card's clip and hardware layer.
        if (observedAncestors.isEmpty() && parent is View) observeAncestors()
        if (pastCard(items)) spill.spill() else spill.unspill()
    }

    private fun layoutColumn(width: Int, height: Int) {
        val items = shown()
        val availW = width - paddingLeft - paddingRight
        exactLefts.clear()
        if (direction == Direction.COLUMN) {
            var y = paddingTop
            for (v in items) {
                val lp = v.layoutParams as Lp
                val auto = if (lp.autoTop) autoTopSpace else 0
                val top = y + lp.topMargin + auto
                val w = v.measuredWidth
                val left = paddingLeft + when (lp.align) {
                    Align.CENTER -> lp.leftMargin + (availW - lp.leftMargin - lp.rightMargin - w) / 2
                    Align.START, Align.STRETCH -> lp.leftMargin
                }
                v.layout(left, top, left + w, top + v.measuredHeight)
                y = top + v.measuredHeight + lp.bottomMargin
            }
        } else {
            // `flex-direction: column-reverse`: first DOM child at the bottom, last at the top.
            var y = height - paddingBottom
            for (v in items) {
                val lp = v.layoutParams as Lp
                val auto = if (lp.autoTop) autoTopSpace else 0
                val bottom = y - lp.bottomMargin
                val top = bottom - v.measuredHeight
                val w = v.measuredWidth
                val left = paddingLeft + when (lp.align) {
                    Align.CENTER -> lp.leftMargin + (availW - lp.leftMargin - lp.rightMargin - w) / 2
                    Align.START, Align.STRETCH -> lp.leftMargin
                }
                v.layout(left, top, left + w, bottom)
                y = top - lp.topMargin - auto
            }
        }
        if (observedAncestors.isEmpty() && parent is View) observeAncestors()
        if (pastCard(items)) spill.spill() else spill.unspill()
    }
}

/**
 * `bar-card-name`: `overflow: hidden; text-overflow: ellipsis` without `nowrap`. Its words wrap at spaces only (a word
 * is never broken), and each line too wide for the box ends in "…" where GeckoView cuts it ([GeckoTextCut]): "Living
 * Room Temperature" in a 20 px box is "Li…", "R…", "T…". Measured with no width it is its text on one line, its
 * max-content width, for the flex line's sizing.
 */
internal class BarNameView(context: Context, private val relayout: (TextView) -> Unit) : TextView(context), dev.glassworks.engine.vitro.ui.ExactTextClip {
    /** The box's width before rounding, px (its flex line's), or null. */
    var exactWidth: Float? = null

    /** Whether the name is one line cut bare at its box: no room for a letter and the "…" ([lines]'s CLIP). */
    private var bare = false

    /**
     * A name cut bare at its box, read as GeckoView lays it out ([dev.glassworks.engine.vitro.ui.ExactTextClip]): its
     * letters at Gecko's advances from where the box starts at Gecko's fractions of a px, and the clip at its exact
     * edge. A 4.4 px box in a 54.33 px card (bar-card-positions' "Porch" at w150) shows "P" in HA, its middle a
     * twentieth of a px inside; Vitro's whole-px boxes start half a px later and read none. The glyphs stay where
     * Android draws them; only the reading moves, as for an entities row's squeezed name (GeckoBareCut).
     */
    private fun exactStart(): Float? {
        if (!bare || pageRtl(this)) return null
        val line = parent as? BarCardFlex ?: return null
        return line.exactShiftOf(this) + paddingLeft
    }

    override val textShiftPx: Float get() = 0f

    override val clipRightPx: Float?
        get() {
            val start = exactStart() ?: return null
            val w = exactWidth?.takeIf { kotlin.math.abs(it - width) < 1f } ?: width.toFloat()
            return start + w - paddingLeft - paddingRight
        }

    override fun drawnX(offset: Int): Float? {
        val start = exactStart() ?: return null
        val density = resources.displayMetrics.density
        val au = dev.glassworks.engine.vitro.ui.GeckoTextCut.appUnitsPerDevPx(density)
        val adv = dev.glassworks.engine.vitro.ui.GeckoTextCut.advances(text, paint, au)
        if (offset < 0 || offset > adv.size) return null
        var x = 0L
        for (i in 0 until offset) x += adv[i]
        return start + x.toFloat() / au
    }

    init {
        // Each line is cut here, never wrapped again by the layout: what is still too wide is clipped at the box.
        setHorizontallyScrolling(true)
        // `text-align: left`, physical: a wrapped name stays left under RTL too; top-aligned so vertical flex shrink
        // clips from the bottom as CSS `overflow: hidden` does.
        gravity = android.view.Gravity.LEFT or android.view.Gravity.TOP
    }

    var full: String = ""
        set(value) {
            if (field == value) return
            field = value
            // The whole name until a layout cuts it to its box (and for what reads the text before one).
            shown = value
            setText(value)
            relayout(this)
        }
    private var shown: String? = null

    /** The lines [full] takes in [avail] px, each cut with "…" where it doesn't fit. */
    internal fun lines(avail: Float): List<String> {
        val words = full.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        var line = ""
        for (w in words) {
            val joined = if (line.isEmpty()) w else "$line $w"
            if (line.isEmpty() || paint.measureText(joined) <= avail) line = joined else { out += line; line = w }
        }
        if (line.isNotEmpty()) out += line
        val density = resources.displayMetrics.density
        return out.map { l ->
            when (val keep = dev.glassworks.engine.vitro.ui.GeckoTextCut.keep(l, paint, avail, density)) {
                dev.glassworks.engine.vitro.ui.GeckoTextCut.WHOLE -> l
                // No room for a character and the "…": GeckoView shows the text clipped at the box, unmarked.
                dev.glassworks.engine.vitro.ui.GeckoTextCut.CLIP -> l
                else -> l.substring(0, keep).trimEnd() + "…"
            }
        }
    }

    /** The name on one line, px: its max-content width, which the flex line sizes it from. */
    fun maxContentWidth(): Int = kotlin.math.ceil(paint.measureText(full).toDouble()).toInt() + paddingLeft + paddingRight

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Asked with no width (a max-content query): answered from the whole name, the text shown left as it is. A
        // query that put the whole name back could be followed by a layout with no new measure (a parent measuring
        // inside its own layout defers the name's request), which showed "Black" clipped where HA shows "Bl…".
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            setMeasuredDimension(maxContentWidth(), measuredHeight)
            return
        }
        val box = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).toFloat()
        val cut = lines(box)
        bare = cut.size == 1 && cut[0] == full &&
            dev.glassworks.engine.vitro.ui.GeckoTextCut.keep(full, paint, box, resources.displayMetrics.density) == dev.glassworks.engine.vitro.ui.GeckoTextCut.CLIP
        val text = cut.joinToString("\n")
        if (text != shown) {
            shown = text
            setText(text)
            relayout(this)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
