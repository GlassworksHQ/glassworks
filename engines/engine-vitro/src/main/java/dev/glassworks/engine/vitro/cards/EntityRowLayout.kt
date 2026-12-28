/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.NativeCut
import dev.glassworks.engine.vitro.ui.LocalRelayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.needsElegantFace
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.span
import kotlin.math.min
import kotlin.math.roundToInt

/** Keep the end padding for a bare clip only if no cluster fits at the visual start. */
private fun TextView.clipsBare(width: Int): Boolean {
    if (!rtlByHand(this)) return EntityRowView.squeezes(text, paint, width, pageRtl(this))
    if (width <= 0 || text.isEmpty()) return text.isNotEmpty()
    if (NativeCut.keep(text, paint, width.toFloat()) == GeckoTextCut.WHOLE) return false
    return RowTextCut.prefix(text, paint, width, resources.displayMetrics.density, rtl = true) == null
}

/**
 * `hui-generic-entity-row`'s `.info` with a `.secondary` line, as HA's page lays it out: a 44.78 px box with the name's
 * 16 px line 3 px down and the secondary's 6.39 px under it (line boxes that grow with the theme's text size). Each
 * line is centered where HA's is, at fractional positions. The box includes `.info`'s [endPad] (its 8 px end padding):
 * the lines are laid out inside it, but a line too narrow for its first letter and the ellipsis is drawn without one,
 * cut, as GeckoView draws it ([EntityRowView.squeezes]): the name across the padding (`.info` clips there), the
 * secondary line at its own box (`.info > *` clips it).
 */
internal class TwoLineLabels(
    private val ctx: VitroCardContext,
    private val first: TextView,
    private val second: TextView,
    private val endPad: Int,
) : ViewGroup(ctx.context) {
    init {
        addView(first)
        addView(second)
    }

    private val bodyCss: Float get() = ctx.pageCssPx(PageSize.M)
    private val lineScale: Float get() = bodyCss / PageSize.M.css

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val content = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(0)
        // The same row can survive a profile language change.
        second.gravity = (if (pageRtl(this)) Gravity.RIGHT else Gravity.START) or Gravity.CENTER_VERTICAL
        val shown = content + endPad
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for ((v, box) in listOf(first to shown, second to content)) {
            val squeezed = v.clipsBare(content)
            if (v is GeckoCutText) {
                if (squeezed) {
                    v.clip = true
                } else if (v.clip) {
                    v.clip = false
                    v.ellipsize = TextUtils.TruncateAt.END
                }
            } else {
                // Only a change is set: each asks for a layout again.
                val ellipsize = if (squeezed) null else TextUtils.TruncateAt.END
                if (v.ellipsize != ellipsize) v.ellipsize = ellipsize
                v.setHorizontallyScrolling(squeezed)
            }
            v.measure(MeasureSpec.makeMeasureSpec(if (squeezed) box else content, MeasureSpec.EXACTLY), unspecified)
        }
        setMeasuredDimension(content, ((3f + 16f + 6.39f + 16f + 3.39f) * lineScale * ctx.dp).roundToInt())
    }

    /**
     * The box's height as GeckoView stacks it, unrounded, in px: two `1.6 * --ha-font-size-m` line boxes (`44.8` CSS
     * px at the default 14 px, `64.0` at 20 px; 67.2 device px at 1.5: the device run's `entities-secondary-info` has
     * its rows' names exactly 79.2 px apart, the row and the 8 px gap). Chromium makes it 44.78 at 14 px.
     */
    val exactHeight: Float get() = 2f * 1.6f * bodyCss * ctx.dp

    /**
     * Puts the two lines on the baselines GeckoView draws them at, from the row's unrounded top [exactAu] (app units
     * from this box's top) in a row [boxAu] tall: `.info` is two lines of half its height each (22.4 px at the default
     * text size), centered in the row, and each baseline is snapped to the nearest device px ([GeckoSnap]). In
     * `entities-secondary-info` the rows are 79.2 px apart, so their tops' fractions run .0 .2 .4 .6 .8: the web's
     * secondary lines sit 57.4 px under each top and its names 23.8, and three secondaries ("Off" twice,
     * "switch.coffee_maker") and a name ("Desk lamp") snapped to the other px than this box's centering in whole px.
     */
    fun snap(exactAu: Int, boxAu: Int) {
        val dp = ctx.dp
        val info = GeckoSnap.au(exactHeight, dp)
        val lineAu = info / 2
        val lineTop = exactAu + (boxAu - info) / 2
        if (first.layout != null) first.baselineAt(GeckoSnap.snap(lineTop + GeckoSnap.baselineInLine(first.paint, lineAu, dp), dp))
        if (second.layout != null) second.baselineAt(GeckoSnap.snap(lineTop + lineAu + GeckoSnap.baselineInLine(second.paint, lineAu, dp), dp))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // From the start edge: the end padding is on the left of a right-to-left row, as in a right-to-left page ([pageRtl]).
        val rtl = pageRtl(this)
        fun place(v: View, centerCss: Float) {
            val top = (centerCss * ctx.dp - v.measuredHeight / 2f).roundToInt()
            val left = if (rtl) (r - l) - v.measuredWidth else 0
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        }
        val scale = lineScale
        place(first, (3f + 8f) * scale)
        place(second, (3f + 16f + 6.39f + 8f) * scale)
    }
}

/**
 * An entities-card row as hui-generic-entity-row lays it out. Its `.info` (`flex: 1 1 30%`) shrinks down to its
 * padding when the controls need the room, and the controls run on past the row: nothing is clipped to the row's
 * padding. A name too narrow for its first letter and the ellipsis is drawn whole across its box and the 8 px
 * [endPadPx] after it, clipped, with no ellipsis, as GeckoView draws it ([EntityRowView.squeezes]).
 */
internal class EntityRowLayout(
    context: Context,
    private val endPadPx: Int,
    private val bodyCssPx: Float,
    private val badgeInsetAu: Int,
) : LinearLayout(context), FractionalHeight {
    var name: TextView? = null

    /** Give a one-line fallback run room for descenders below the primary font box. Ordinary names
     * keep their natural height so LinearLayout centers them like the single-view row. */
    fun bindName(view: TextView, label: CharSequence) {
        if (TextUtils.equals(view.text, label)) return
        if (view === name) {
            val tall = label.needsElegantFace()
            val target = if (tall) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
            if (view.layoutParams.height != target) {
                view.gravity = if (tall) Gravity.CENTER_VERTICAL else Gravity.TOP
                view.layoutParams = view.layoutParams.apply { height = target }
            }
        }
        view.text = label
    }

    /** Gives the place of [labels] (the name's box) to [control], or gives it back: a row whose entity decides that. */
    fun hideName(hide: Boolean, labels: View, control: View) {
        if ((labels.visibility == View.GONE) == hide) return
        val dp = resources.displayMetrics.density
        labels.visibility = if (hide) View.GONE else View.VISIBLE
        getChildAt(0).layoutParams = (getChildAt(0).layoutParams as LayoutParams).apply { marginEnd = span(dp, 48f, if (hide) 56f else 72f) }
        control.layoutParams = (control.layoutParams as LayoutParams).apply {
            width = if (hide) 0 else ViewGroup.LayoutParams.WRAP_CONTENT
            weight = if (hide) 1f else 0f
        }
    }

    /** The toggle's touch target, a little larger than it ([SwitchTouchTarget]). */
    private val switchTarget = SwitchTouchTarget()

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        switchTarget.dispatch(this, ev) ?: super.dispatchTouchEvent(ev)

    /** A row that is a control alone ([EntityRowControls.Control.alone]). */
    fun takesNoTap() {
        alone = true
        background = null
        isClickable = false
        isFocusable = false
    }

    private var alone = false

    /**
     * On a row that is a control alone, one wider than the badge leaves it keeps to the row's end: the badge gives way down
     * to its icon's 24 px, the icon in its middle, and what's still too wide runs out of the row's start.
     */
    private fun giveWay() {
        val control = getChildAt(childCount - 1) ?: return
        val over = control.right - (width - paddingRight)
        if (!alone || over <= 0) return
        val gives = min(over, (16f * resources.displayMetrics.density).roundToInt())
        control.offsetLeftAndRight(-over)
        getChildAt(0).offsetLeftAndRight(-(gives / 2 + over - gives))
    }

    /** It draws nothing and is 0 px tall, with the card's gap around it all the same. */
    var empty = false
        set(v) {
            if (field == v) return
            field = v
            importantForAccessibility = if (v) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
            requestLayout()
        }

    /** The state at the row's end, for a row that shows it as text. */
    var value: TextView? = null

    /**
     * How far the row's unrounded top lies below the whole px it was laid out at, app units, in a card's column
     * ([placeAt]); null elsewhere. Kept for a row that lays itself out again alone ([updateContent]).
     */
    private var exactAu: Int? = null

    /**
     * The row is a flex row whose `.info`, state and buttons are centered on their 1.6 lines: GeckoView snaps each
     * baseline to the device px nearest its place from the row's unrounded top, as [EntityRowView] puts its own
     * ([GeckoSnap.centeredBaseline]); two lines with a secondary one are stacked from it ([TwoLineLabels.snap]).
     */
    override fun placeAt(exactTop: Float, top: Int) {
        val dp = resources.displayMetrics.density
        exactAu = GeckoSnap.au(exactTop, dp) - top * GeckoSnap.perPx(dp)
        snapTexts()
    }

    private fun snapTexts() {
        val e = exactAu ?: return
        val dp = resources.displayMetrics.density
        val box = GeckoSnap.au(fractionalHeight(), dp)
        fun centered(t: TextView) = GeckoSnap.centeredBaseline(e, box, GeckoSnap.lineAu(t.paint, dp), t.paint, dp)
        for (t in listOfNotNull(name, value)) if (t.visibility == VISIBLE && t.layout != null && t.layout.lineCount == 1) t.baselineAt(centered(t))
        // The state badge's icon and the toggle at the px nearest their unrounded tops, as [EntityRowView] puts its own.
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c is MdiIconView && c.visibility != GONE && c.height > 0) {
                val badge = e + (box - GeckoSnap.au(40f * dp, dp)) / 2
                pictureTop = GeckoSnap.snap(badge, dp)
                c.offsetTopAndBottom(GeckoSnap.snap(badge + badgeInsetAu, dp) - c.top)
            } else if ((c is HaSwitchView || c is EntityTogglePair) && c.visibility != GONE && c.height > 0) {
                c.offsetTopAndBottom(GeckoSnap.centeredTop(e, box, c.height, dp) - c.top)
            }
            if (c is SnapsInRow && c.visibility != GONE) c.snapIn(this, e, box)
            for (tv in EntityRowSupport.affixTextViews(c)) if (tv.visibility == VISIBLE && tv.layout != null) tv.baselineAt(centered(tv) - c.top)
        }
        // hui-event-entity-row's `.when` over `.what`: their 1.6 lines stacked and centered in the row together, each
        // text's first baseline snapped as GeckoView snaps it. Laid out from their own boxes' tops, both drew 4-5 device
        // px low (#3101), and a text that wraps (a narrow card, a long event type) kept that until #3136.
        (wrapEnd as? EventEndBox)?.shownLines?.takeIf { lines -> lines.all { it.layout != null } }?.let { lines ->
            val lineAu = GeckoSnap.lineAu(lines.first().paint, dp)
            var lineTop = e + (box - lineAu * lines.sumOf { it.layout.lineCount }) / 2
            for (tv in lines) {
                val baseline = GeckoSnap.snap(lineTop + GeckoSnap.baselineInLine(tv.paint, lineAu, dp), dp) - GeckoSnap.topIn(tv.parent as View, this)
                tv.offsetTopAndBottom(baseline - (tv.top + tv.baseline))
                lineTop += lineAu * tv.layout.lineCount
            }
        }
        labels?.let { if (it.visibility == VISIBLE) it.snap(e - it.top * GeckoSnap.perPx(dp), box) }
        fun walk(v: View) {
            if (v is RowButtonLabel) {
                if (v.visibility == VISIBLE && v.layout != null) v.baselineAt(centered(v) - GeckoSnap.topIn(v.parent as View, this))
                return
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        for (i in 0 until childCount) walk(getChildAt(i))
    }

    /** The name and its secondary line, when the row has one: the row is then as tall as they are, unrounded. */
    var labels: TwoLineLabels? = null

    var wrapEnd: View? = null

    /** The control's current CSS height. A number can switch between a box and a slider while the card is open. */
    var controlHeightDp: (() -> Float)? = null

    /** What the row needs, independent of the rounded height the column last assigned it. */
    private fun contentHeight(): Float {
        val dp = resources.displayMetrics.density
        val minimum = maxOf(40f, controlHeightDp?.invoke() ?: 0f) * dp
        val endH = EntityRowSupport.endExactHeight(wrapEnd, dp, bodyCssPx)
        return maxOf(minimum, labels?.takeIf { it.visibility != GONE }?.exactHeight ?: 0f, endH)
    }

    override fun fractionalHeight(): Float {
        val snaps = (0 until childCount).firstNotNullOfOrNull { (getChildAt(it) as? SnapsInRow)?.exactRowHeight } ?: 0f
        val exact = maxOf(contentHeight(), snaps)
        // A taller child keeps its own height. An input's field and padding can each lose a fraction.
        return if (measuredHeight - exact < 1f && exact - measuredHeight < 2f) exact else measuredHeight.toFloat()
    }

    /**
     * Whether what's inside is clipped at the row's end edge (inside its padding), as HA clips a block host with
     * `overflow: clip visible`: only sideways, so a thumb or a box may still reach past the row above and below.
     */
    var clipsEnd = false
        set(v) {
            field = v
            // Only that edge: a number's field runs out of its box's start over the name, and a slider's thumb past
            // the row above and below, inside the column.
            clipChildren = !v
        }

    private var badgePicture: RowBadgePicture? = null
    private var pictureTop = 0

    fun setPicture(ctx: VitroCardContext, url: String?, entityId: String) {
        if (url == null && badgePicture == null) return
        // The icon (child 0) gives way to a picture loading or shown, and comes back when there's none to draw.
        (badgePicture ?: RowBadgePicture(this) {
            getChildAt(0)?.visibility = if (badgePicture?.hidesIcon == true) INVISIBLE else VISIBLE
        }.also { badgePicture = it }).bind(ctx, url, entityId)
    }

    /** An entity's picture fills the 40 px badge, which starts 8 px before the icon: its size and its left edge, px. */
    internal val pictureSize = span(resources.displayMetrics.density, 16f, 56f)
    private val beforeIcon = span(resources.displayMetrics.density, 16f, 24f)
    internal fun pictureLeft(icon: View): Int = if (pageRtl(this)) icon.right + beforeIcon - pictureSize else icon.left - beforeIcon

    override fun dispatchDraw(canvas: Canvas) {
        if (empty) return
        val drawPic: () -> Unit = {
            badgePicture?.let { pic ->
                val icon = getChildAt(0)
                if (icon != null) {
                    // Until a column places the row, LinearLayout has already centered the icon.
                    val top = if (exactAu == null) icon.top - (pictureSize - icon.height) / 2 else pictureTop
                    pic.draw(canvas, pictureLeft(icon), top, pictureSize)
                }
            }
        }
        if (!clipsEnd) { super.dispatchDraw(canvas); drawPic(); return }
        canvas.save()
        if (pageRtl(this)) {
            canvas.clipRect(paddingLeft.toFloat(), -1e5f, 1e5f, 1e5f)
        } else {
            canvas.clipRect(-1e5f, -1e5f, (width - paddingRight).toFloat(), 1e5f)
        }
        super.dispatchDraw(canvas)
        drawPic()
        canvas.restore()
    }

    /** The row's width inside its padding, as last measured: what HA's flex row shares between a name and a slider. */
    var contentWidth: Int = 0
        private set

    /** Null while LinearLayout's constructor runs (it asks for a layout before this class is set up). */
    private var local: LocalRelayout? = null

    init {
        local = LocalRelayout(this)
        clipToPadding = false
    }

    /**
     * Runs [update], a state change to what's inside the row (its icon, texts, control): a value whose width changes
     * lays out this row again, not the dashboard, as long as the row keeps its height ([LocalRelayout]).
     */
    fun updateContent(update: () -> Unit) {
        val l = local
        val before = contentHeight()
        if (l == null) update() else l.run(update)
        // LocalRelayout measures at the assigned height. A shorter state can need fewer lines inside that same box.
        if (before != contentHeight()) requestLayout()
    }

    override fun requestLayout() {
        if (local?.take() != true) super.requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        local?.onMeasure(widthMeasureSpec, heightMeasureSpec)
        contentWidth = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        val dp = resources.displayMetrics.density
        wrapEnd?.let { EntityRowSupport.applyEndWrap(it, contentWidth, dp, bodyCssPx) }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val endH = EntityRowSupport.endExactHeight(wrapEnd, dp, bodyCssPx)
        if (endH > measuredHeight) setMeasuredDimension(measuredWidth, endH.roundToInt())
        if (empty) setMeasuredDimension(measuredWidth, 0)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        squeezeName()
        labels?.let { lb ->
            if (lb.visibility != GONE) {
                val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
                lb.layout(if (rtl) lb.left - endPadPx else lb.left, lb.top, if (rtl) lb.right else lb.right + endPadPx, lb.bottom)
            }
        }
        giveWay()
        // The flex row runs from the right in a right-to-left page (#3104): Android laid it out left to right, the name's
        // box and its end padding included, so the whole row turns over at once.
        mirrorChildren(this)
        // Laid out alone or by the column: the texts go back on Gecko's baselines from the last exact top.
        snapTexts()
    }

    private fun squeezeName() {
        val n = name ?: return
        val boxWidth = n.width
        val squeezed = n.clipsBare(boxWidth)
        if (n is GeckoCutText) {
            if (squeezed) {
                n.clip = true
                val shown = boxWidth + endPadPx
                n.measure(MeasureSpec.makeMeasureSpec(shown, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(n.height, MeasureSpec.EXACTLY))
                n.layout(n.left, n.top, n.left + shown, n.bottom)
            } else if (n.clip) {
                n.clip = false
                n.ellipsize = TextUtils.TruncateAt.END
            }
            return
        }
        // Each change asks for one more layout; the next pass finds it already set.
        n.ellipsize = if (squeezed) null else TextUtils.TruncateAt.END
        n.setHorizontallyScrolling(squeezed)
        if (squeezed) {
            val shown = boxWidth + endPadPx
            n.measure(MeasureSpec.makeMeasureSpec(shown, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(n.height, MeasureSpec.EXACTLY))
            n.layout(n.left, n.top, n.left + shown, n.bottom)
        }
    }
}

/**
 * A control's slot in hui-generic-entity-row (its domains are HA's `DOMAINS_INPUT_ROW`) stops every touch on it: one on a
 * disabled button, or between two, is never a press on the row.
 */
internal fun View.keepsTouchesFromRow() {
    if (isClickable) return
    isClickable = true
    VitroAccess.notAControl(this)
}

/**
 * An `ha-button`'s label in an entity row ([EntityRowControls]'s plain buttons): its line is centered in the row, as
 * the name's is, and the row puts its baseline where GeckoView snaps it from the row's unrounded top (`EntityRowLayout`,
 * [GeckoSnap]): a script's "Run" in a two-line row (`entities-secondary-info`) was a px high.
 */
internal class RowButtonLabel(context: Context) : GeckoCutText(context)
