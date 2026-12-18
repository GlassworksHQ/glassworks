/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.BoringLayout
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.IconHost
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Inter
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import dev.glassworks.engine.vitro.ui.GeckoMarkerRun
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.NativeCut
import dev.glassworks.engine.vitro.ui.ExactTextClip
import dev.glassworks.engine.vitro.ui.cssTypeface

/**
 * A plain entities-card row, `hui-generic-entity-row` with a toggle or its state at the end, as one view: it draws the
 * state badge's icon, the name and the state itself, and holds a real child only for the toggle ([switch]), which takes
 * its own taps and TalkBack focus. It's what the row of four views (a LinearLayout around an icon, two TextViews and the
 * toggle or the state) drew, pixel for pixel, made with one view instead of four: a TextView is the costliest view to
 * make, and Clarity's heavy view had 253 rows of them (`HeavyViewMeasure`). Rows with a control, cover buttons or a
 * secondary line keep their views ([EntitiesCardView]).
 *
 * It lays out as that LinearLayout did (`CENTER_VERTICAL`, 16 px side padding, at least 40 px tall): the 24 px icon
 * 8 px in with 24 px after it, the name taking what's left (`weight 1`) with 8 px after it, then the end as wide as it
 * wants, up to the row. Its texts are laid out as the TextViews laid theirs (one line, the name ellipsized at its end,
 * [RowText]). A name too narrow for its first letter and the ellipsis isn't ellipsized: it shows its first letters
 * across its box and the 8 px after it, cut, as GeckoView draws `.info` (`text-overflow: ellipsis` drops a marker that
 * would hide every character) and as Chrome draws a name squeezed to nothing ([squeezes]). The end isn't clipped to the
 * row's padding: a state wider than what's left runs on past it, as HA's row overflows (`EntityRowLayout`). A new
 * state that keeps the row's height lays out and draws this row alone, never the card.
 *
 * TalkBack reads the row as its name, and the state after it ([contentDescription]); the toggle is read on its own.
 */
internal class EntityRowView(
    private val ctx: VitroCardContext,
    paint: TextPaint,
    /** The toggle at the row's end, or null for a row that shows its state. */
    val switch: HaSwitchView?,
    /** Dynamic toggle rows may show text; flex-slotted `DOMAINS_INPUT_ROW` attribute rows left-align state. */
    allowStateWithSwitch: Boolean = false,
    private val stateAlignStart: Boolean = false,
    private val badgeInsetAu: Int = SpecialRows.badgeIconInsetAu(paint, ctx.dp),
) : ViewGroup(ctx.context), IconHost, FractionalHeight {
    private val name = RowText(paint, Layout.Alignment.ALIGN_NORMAL, ellipsize = true, density = ctx.context.resources.displayMetrics.density)
    private val state: RowText? = if (switch == null || allowStateWithSwitch) RowText(paint, if (stateAlignStart) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE, false) else null
    private var badgePicture: EntityRowSupport.RowBadgePicture? = null
    private val showingSwitch: Boolean get() = switch != null && switch.visibility != GONE

    private val padStart = ctx.px(16f)
    private val padEnd = ctx.px(16f)
    private val minRowHeight = ctx.px(40f)
    private val iconSize = ctx.px(24f)
    private val iconMarginStart = ctx.px(8f)
    private val iconMarginEnd = ctx.px(24f)
    private val nameMarginEnd = ctx.px(8f)

    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var iconName = "home"
    private var iconPath: Path? = null
    private var iconTint = 0

    // Where each part sits, in this view's coordinates: set by [place].
    private var iconLeft = 0
    private var iconTop = 0
    private var pictureTop = 0
    private var nameLeft = 0
    private var nameWidth = 0
    private var nameTop = 0
    private var endLeft = 0
    private var endWidth = 0
    private var endTop = 0
    private var nameHeight = 0
    private var endHeight = 0

    /** The name had no room for a letter and the ellipsis: drawn whole (no ellipsis) across the 8 px after it, clipped. */
    private var squeezed = false

    /** The width [place] last laid the row out for, or -1. */
    private var placedFor = -1

    /**
     * The tallest a text may be: the height the row was measured within, when its parent bounds it (a TextView sized
     * to its text is never taller than what it's given), else no limit.
     */
    private var textCap = Int.MAX_VALUE

    /** The height spec the row was last measured with ([commit] checks a new text against it). */
    private var lastHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

    init {
        setWillNotDraw(false)
        // Real padding, as the LinearLayout had. Nothing is clipped to it: HA's `.row` lets its end overflow.
        setPaddingRelative(padStart, 0, padEnd, 0)
        clipToPadding = false
        if (switch != null) addView(switch)
    }

    /** The name as shown. */
    val nameText: CharSequence get() = name.text

    /** The state as shown, or null for a row showing a toggle. */
    val stateText: CharSequence? get() = if (showingSwitch) null else state?.text

    /** The icon's name as last set (`mdi:` prefix and all), and its color. */
    val icon: String get() = iconName
    val iconColor: Int get() = iconTint

    /** Where the icon is drawn, in the row (tests). */
    internal fun iconBounds(): android.graphics.Rect {
        if (placedFor != width) place(width)
        return android.graphics.Rect(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize)
    }

    /** Whether the name was squeezed out by the end (tests). */
    internal val nameSqueezed: Boolean get() = squeezed

    /**
     * A text the row draws: its words, its layout, where the layout sits in the row, px, and the box it's clipped to from
     * there, [clipWidth] x [clipHeight] ([RowText.draw]) (tests, the parity harness).
     */
    internal class DrawnText(
        val text: CharSequence, val layout: Layout, val left: Int, val top: Int, val paint: TextPaint,
        val clipWidth: Int, val clipHeight: Int,
        /**
         * How far below its place in [layout] each line is drawn, px: a state that wraps is drawn a line every
         * 22.4 CSS px ([RowText.drawLines]), where its layout stacks them at the font's own height.
         */
        val lineShift: (Int) -> Float = { 0f },
        /**
         * For a name cut bare at its box ([squeezes]): where GeckoView lays its chars out and where its clip ends, for
         * reading which letters show ([GeckoBareCut]). Null for a text read where Android lays it out.
         */
        val exact: ExactTextClip? = null,
    )

    /** The name and the state as drawn, once laid out. */
    internal fun drawnTexts(): List<DrawnText> {
        if (placedFor != width) place(width)
        return listOfNotNull(
            name.laidOut()?.let {
                DrawnText(name.text, it, nameLeft, nameTop, it.paint, nameShown, nameHeight,
                    exact = if (squeezed) GeckoBareCut(it.text, it.paint, nameLeft, nameLeft + nameShown, ctx.dp) else null)
            },
            if (!showingSwitch) state?.laidOut()?.let { l ->
                val shift = if (stateWraps) state.lineShift(stateLinePx()) else { _: Int -> 0f }
                DrawnText(state.text, l, endLeft, endTop, l.paint, endWidth, endHeight, shift)
            } else null,
        )
    }

    /** How wide the name is drawn: a squeezed name keeps its 8 px, as the TextView was laid out that wide from where it starts. */
    private val nameShown: Int get() = if (squeezed) nameWidth + nameMarginEnd else nameWidth

    fun setIcon(name: String, color: Int) {
        val mayBeStandIn = MdiIcons.isLoading
        val path = MdiIcons.pathFor(name)
        if (mayBeStandIn) MdiIcons.redrawWhenReady(this)
        if (path === iconPath && name == iconName && color == iconTint) return
        iconName = name
        iconPath = path
        iconTint = color
        invalidate()
    }

    fun setPicture(url: String?, square: Boolean) {
        if (url == null && badgePicture == null) return
        (badgePicture ?: EntityRowSupport.RowBadgePicture(this).also { badgePicture = it }).bind(ctx, url, square)
    }

    /** Shows or hides [switch] on a dynamic toggle row; callers call [commit] afterward. */
    fun setSwitchVisible(shown: Boolean) {
        val sw = switch ?: return
        val want = if (shown) VISIBLE else GONE
        if (sw.visibility != want) {
            sw.visibility = want
            textSets++
        }
    }

    override fun reloadIcon() {
        iconPath = MdiIcons.pathFor(iconName)
        invalidate()
    }

    /** How many times a new name or state was set (tests: a TextView's setText, counted). */
    internal var textSets = 0
        private set

    /**
     * What TalkBack reads for the row when its drawn name is empty (`name: ""`): the entity's own name, so the row
     * still has one. A change needs [commit], as a new name does.
     */
    var spokenName: CharSequence = ""
        set(v) {
            if (TextUtils.equals(field, v)) return
            field = v
            textSets++
        }

    /** The row's name for TalkBack and its toggle's label: the drawn one, else [spokenName]. */
    val accessibleName: CharSequence get() = name.text.ifEmpty { spokenName }

    /** Sets the name; returns whether it changed (the row then needs [commit]). */
    fun setName(text: CharSequence): Boolean = name.set(text).also { if (it) textSets++ }

    /** Sets the state; returns whether it changed (the row then needs [commit]). */
    fun setState(text: CharSequence): Boolean = (state?.set(text) ?: false).also { if (it) textSets++ }

    /**
     * After a change of text: lays the row out again, on its own when it keeps its height (a new state is a new width
     * for the name and the state, never for the row), else asks its parent.
     */
    fun commit() {
        val labels = describe()
        if (!TextUtils.equals(contentDescription, labels)) contentDescription = labels
        if (!isLaidOut || isLayoutRequested || width == 0) {
            requestLayout()
            invalidate()
            return
        }
        // Against the size the parent gave it: a row held shorter than its text stays that height, and lays out alone.
        if (resolveSize(rowHeight(width), lastHeightSpec) != height) {
            requestLayout()
        } else {
            placedFor = -1
            place(width)
        }
        invalidate()
    }

    /** What TalkBack reads: the name, then the state for a row that shows one. */
    private fun describe(): CharSequence {
        val st = if (showingSwitch) null else state?.text
        return if (st.isNullOrEmpty()) accessibleName else "$accessibleName, $st"
    }

    private val rtl: Boolean get() = layoutDirection == LAYOUT_DIRECTION_RTL

    /**
     * The name's paragraph direction. HA's `hui-generic-entity-row` sets no `dir` on it, so in a left-to-right page it is
     * left to right whatever its first letter: a Hebrew name starts by the icon, as GeckoView draws it (#2828). The rule
     * is [GeckoCutText][dev.glassworks.engine.vitro.ui.GeckoCutText]'s, which the row of views drew: left to right where
     * the first strong letter is right to left (where that view shows a mark), else the first strong letter's. In a
     * right-to-left page (HA's language, or a row laid out right to left) it stays the first strong letter's.
     */
    private fun textDir(): TextDirectionHeuristic = when {
        rtl -> TextDirectionHeuristics.FIRSTSTRONG_RTL
        !dev.glassworks.engine.vitro.ui.pageRtl(this) &&
            dev.glassworks.engine.vitro.ui.directionMark(this, rtl = false, text = name.text) != null -> TextDirectionHeuristics.LTR
        else -> TextDirectionHeuristics.FIRSTSTRONG_LTR
    }
    /** The state's paragraph direction: its first strong letter's, as its TextView took it (#2828 changes names only). */
    private fun stateDir(): TextDirectionHeuristic =
        if (!stateAlignStart && (rtl || ctx.context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL != 0)) TextDirectionHeuristics.LTR
        else if (rtl) TextDirectionHeuristics.FIRSTSTRONG_RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR

    /**
     * The end's height: the toggle's, the state's line, or for a state that wraps its lines, each [STATE_LINE_CSS] tall
     * (`.state` inherits the card's 22.4 px line height: a two-line "Armed away" makes a 44.8 px row, a three-line
     * "2 days ago" one 67.2 px tall).
     */
    private fun endHeight(): Int {
        if (showingSwitch) return switch!!.measuredHeight
        val st = state!!
        return if (stateWraps) Math.round(st.lineCount * stateLinePx()) else st.height(stateDir())
    }

    private fun stateLinePx(): Float = STATE_LINE_CSS * ctx.dp * ctx.theme.fontScale

    /**
     * The row's height in the card's column ([FractionalColumn]): a wrapped state's lines unrounded when they make the
     * row (67.2 device px for two at 1.5, 100.8 for three: the device run's `entities-timestamp` at 150), else its px.
     */
    override fun fractionalHeight(): Float {
        val st = if (showingSwitch) null else state
        if (st == null || !stateWraps) return measuredHeight.toFloat()
        val exact = st.lineCount * stateLinePx()
        return if (abs(exact - measuredHeight) < 1f) exact else measuredHeight.toFloat()
    }

    /**
     * How far the row's unrounded top lies below the whole px it was laid out at, app units, in a card's column
     * ([placeAt]); null elsewhere.
     */
    private var exactAu: Int? = null

    /**
     * The row is a flex row whose `.info` and state are centered on their 1.6 lines: GeckoView snaps each baseline to
     * the device px nearest its place from the row's unrounded top ([GeckoSnap.centeredBaseline]), 37.5 px into a
     * 40 px row in Inter, 37.0 in Roboto. Centered in the rounded row, an Inter row whose top rounds down drew its
     * text a px high (the device run's `entities-special-rows-theme-primary`: the conditional row's "Porch Lamp", its
     * row 388.5 px down, its baseline at 426.0 where Vitro drew 425).
     *
     * Only the tops move with it: a row already placed at its width with the texts it has keeps its layouts and moves
     * its parts up or down ([placeVertically]). The column's first layout gives every row its offset right after the
     * row's own layout placed it, and placed each row a second time, its texts cut again ([place]).
     */
    override fun placeAt(exactTop: Float, top: Int) {
        val e = GeckoSnap.au(exactTop, ctx.dp) - top * GeckoSnap.perPx(ctx.dp)
        if (e == exactAu) return
        exactAu = e
        if (placedFor == width && placedTexts == textSets) {
            if (placeVertically()) invalidate()
            return
        }
        placedFor = -1
        place(width)
        invalidate()
    }

    /** How many times [place] laid the row out across (tests). */
    internal var places = 0
        private set

    /** [textSets] when [place] last ran: a row whose texts changed since is placed again, whatever its width. */
    private var placedTexts = -1

    /**
     * Where the state box ends up and how its text wraps, for a row [w] px wide: `hui-generic-entity-row`'s flex row of
     * the 40 px badge, `.info` (`flex: 1 1 30%` with 24 px of padding, no minimum: it clips its text) and the
     * state's `div` (its text's width to start with, `min-width: auto`: it shrinks, wrapping at its blanks, down to
     * its widest word). When the three don't fit, the shrink is shared by their flex bases, so the state gives up
     * `over × state / (30 % + state)` unless that goes below its widest word, which then keeps the width and `.info`
     * takes the rest. A state of one word keeps its width, and so does one that fits.
     */
    private fun fitState(w: Int) {
        if (showingSwitch) {
            endWidth = switch!!.measuredWidth
            stateWraps = false
            return
        }
        val dir = stateDir()
        val st = state!!
        st.alignment = if (stateAlignStart || (rtl && dir === TextDirectionHeuristics.LTR)) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE
        val content = (w - padStart - padEnd).coerceAtLeast(0)
        val full = st.desiredWidth(dir)
        val widest = st.minContentWidth()
        val width = EntityRowSupport.shrinkEndWidth(content, ctx.dp, full, widest)
        endWidth = width
        st.layOut(width, dir, ellipsize = false)
        // Lines that break at blanks. A word longer than the row is cut in the layout (the row clips it) and stays one line.
        stateWraps = st.lineCount > 1 && width >= widest
    }

    /** The state wraps at its blanks over more than one line ([fitState]). */
    private var stateWraps = false

    /**
     * The row's height, as LinearLayout found it: the tallest child, or for the texts (aligned by their baselines) the
     * deepest ascent and descent together, and at least 40 px.
     */
    private fun rowHeight(w: Int): Int {
        fitState(w)
        val dir = textDir()
        var ascent = name.baseline(dir)
        var descent = name.height(dir) - ascent
        var tallest = max(iconSize, name.height(dir))
        if (!showingSwitch && state != null) {
            val sdir = stateDir()
            ascent = max(ascent, state.baseline(sdir)); descent = max(descent, state.height(sdir) - state.baseline(sdir))
        }
        tallest = max(tallest, endHeight())
        return max(minRowHeight, max(tallest, ascent + descent))
    }

    /** The toggle's touch target, a little larger than it ([SwitchTouchTarget]). */
    private val switchTarget = SwitchTouchTarget()

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean =
        switchTarget.dispatch(this, ev) ?: super.dispatchTouchEvent(ev)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        lastHeightSpec = heightMeasureSpec
        textCap = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(heightMeasureSpec)
        switch?.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        placedFor = -1
        setMeasuredDimension(w, resolveSize(rowHeight(w), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        placedFor = -1
        place(r - l)
    }

    /**
     * LinearLayout's horizontal pass for these children: the end measured first, as wide as it wants up to the row
     * inside its padding, then the name given what's left (never less than nothing), placed from the start edge in
     * order (icon, name, end); for a right-to-left row in reverse, against the right edge (START is the right there),
     * so an end too wide for the row pushes the icon past the left edge, not the right. Each child centered vertically.
     */
    private fun place(w: Int) {
        if (placedFor == w) return
        placedFor = w
        placedTexts = textSets
        places++
        val dir = textDir()
        fitState(w)
        val used = padStart + padEnd + iconMarginStart + iconSize + iconMarginEnd + nameMarginEnd + endWidth
        nameWidth = (w - used).coerceAtLeast(0)
        // [squeezes], with the name's cut made once for its width and kept for its layout ([RowText.cutKeep]).
        squeezed = when {
            name.text.isEmpty() -> false
            nameWidth <= 0 -> true
            rtl -> false
            else -> name.cutsBare(nameWidth, dir)
        }
        // A squeezed name is laid out on one unbounded line (no ellipsis), as `setHorizontallyScrolling` lays it out.
        name.layOut(if (squeezed) VERY_WIDE else nameWidth, dir, ellipsize = !squeezed)
        if (!rtl) {
            iconLeft = paddingLeft + iconMarginStart
            nameLeft = iconLeft + iconSize + iconMarginEnd
            endLeft = nameLeft + nameWidth + nameMarginEnd
        } else {
            // In reverse: the end, the name (its end margin on its left), then the icon, the whole run ending at the
            // right padding (LinearLayout's `childLeft = paddingLeft + width - totalLength` for START in RTL).
            endLeft = paddingLeft + w - (used + nameWidth)
            nameLeft = endLeft + endWidth + nameMarginEnd
            iconLeft = nameLeft + nameWidth + iconMarginEnd
        }
        placeVertically()
    }

    /**
     * [place]'s vertical half: each part centered in the row, or on GeckoView's baselines in a card's column ([placeAt]),
     * and the toggle laid out there. Returns whether anything moved.
     */
    private fun placeVertically(): Boolean {
        val dir = textDir()
        val wasIcon = iconTop
        val wasPicture = pictureTop
        val wasName = nameTop
        val wasEnd = endTop
        val wasNameHeight = nameHeight
        val wasEndHeight = endHeight
        val h = height.takeIf { it > 0 } ?: measuredHeight
        iconTop = (h - iconSize) / 2
        pictureTop = iconTop - (minRowHeight - iconSize) / 2
        nameHeight = minOf(name.height(dir), textCap)
        nameTop = (h - nameHeight) / 2
        endHeight = if (showingSwitch) switch!!.measuredHeight else minOf(endHeight(), textCap)
        endTop = (h - endHeight) / 2
        exactAu?.let { e ->
            // In a card's column: the name and a one-line state on the baseline Gecko snaps from the row's unrounded
            // top ([placeAt]), as `EntityRowLayout` puts its TextViews.
            val box = GeckoSnap.au(fractionalHeight(), ctx.dp)
            fun baseline(t: RowText) = GeckoSnap.centeredBaseline(e, box, GeckoSnap.lineAu(t.paint, ctx.dp), t.paint, dp = ctx.dp)
            // A picture fills the badge. Snap the inline SVG only after adding its inset to the exact badge top.
            val badge = e + (box - GeckoSnap.au(40f * ctx.dp, ctx.dp)) / 2
            pictureTop = GeckoSnap.snap(badge, ctx.dp)
            iconTop = GeckoSnap.snap(badge + badgeInsetAu, ctx.dp)
            if (showingSwitch) endTop = GeckoSnap.centeredTop(e, box, switch!!.measuredHeight, ctx.dp)
            if (name.laidOut()?.lineCount == 1) nameTop = baseline(name) - name.baseline(dir)
            // A state drawn as one line: one that fits, or a word too long for the row, cut (the TextView's one line).
            if (!showingSwitch && state != null && !stateWraps && state.laidOut() != null) endTop = baseline(state) - state.baseline(stateDir())
        }
        if (showingSwitch) switch!!.layout(endLeft, endTop, endLeft + endWidth, endTop + switch.measuredHeight)
        return wasIcon != iconTop || wasPicture != pictureTop || wasName != nameTop || wasEnd != endTop ||
            wasNameHeight != nameHeight || wasEndHeight != endHeight
    }

    override fun onDraw(canvas: Canvas) {
        if (placedFor != width) place(width)
        drawIcon(canvas)
        name.draw(canvas, nameLeft, nameTop, nameShown, nameHeight)
        if (!showingSwitch) state?.let { if (stateWraps) it.drawLines(canvas, endLeft, endTop, endWidth, endHeight, stateLinePx()) else it.draw(canvas, endLeft, endTop, endWidth, endHeight) }
    }

    /** As [dev.glassworks.engine.vitro.ui.MdiIconView] draws its glyph in its 24 px box, or the 40 px entity picture. */
    private fun drawIcon(canvas: Canvas) {
        if (badgePicture?.draw(canvas, iconLeft - iconMarginStart, pictureTop, minRowHeight) == true) return
        val src = iconPath ?: MdiIcons.pathFor(iconName).also { iconPath = it }
        val side = iconSize.coerceAtLeast(1).toFloat()
        iconPaint.color = iconTint
        canvas.save()
        canvas.translate(iconLeft.toFloat(), iconTop.toFloat())
        canvas.drawPath(MdiIcons.placed(src, side / 24f, 0f, 0f), iconPaint)
        canvas.restore()
    }

    /**
     * One line of text, laid out as a TextView with `maxLines = 1` lays it out (`TextView.makeSingleLayout`): a
     * [BoringLayout] for text that fits and needs no bidi, else a [StaticLayout] of one line, ellipsized at its end
     * when [ellipsize] (the name). Its line spacing takes fallback fonts' heights into account where a TextView's does
     * (Android 9 and up, and from Android 13 for the boring layout too). An ellipsized left-to-right name is cut by
     * Android's own ellipsis ([NativeCut]) and laid out as one boring line of the kept characters and the "…".
     */
    private class RowText(val paint: TextPaint, var alignment: Layout.Alignment, private val ellipsize: Boolean, private val density: Float = 1f) {
        /**
         * Android 13's BoringLayout calls, with fallback fonts' line heights, in a class of their own: Android 10's
         * verifier can't find them, and one inline here would have it verify RowText again at every start
         * (docs/research/art-start-path.md, StartPathVerifyTest).
         */
        private object Api33 {
            fun isBoring(text: CharSequence, paint: TextPaint, dir: TextDirectionHeuristic): BoringLayout.Metrics? =
                BoringLayout.isBoring(text, paint, dir, true, null)

            fun make(text: CharSequence, paint: TextPaint, width: Int, alignment: Layout.Alignment, m: BoringLayout.Metrics): Layout =
                BoringLayout.make(text, paint, width, alignment, m, false, null, 0, true)
        }

        var text: CharSequence = ""
            private set

        /**
         * What the layout is made of: [text], with U+202F before AM/PM turned into a plain space for wrapping
         * ([HaFormat.blankBeforeUnit] already writes U+00A0 before units so "21.4\u00A0°C" stays together).
         */
        private var layoutText: CharSequence = ""
        private var desired = -1

        /** [minContentWidth] of [layoutText], made once per text (the paint doesn't change), or -1 until asked. */
        private var minContent = -1
        private var layout: Layout? = null
        private var laidWidth = -1
        private var laidEllipsized = false
        private var laidDir: TextDirectionHeuristic? = null; private var laidAlign: Layout.Alignment? = null

        /**
         * The text's one-line metrics when it's "boring" (no bidi; `BoringLayout.isBoring`), for the direction
         * [boringDir]: its width, height and baseline without a layout, as a TextView reads them.
         */
        private var boring: BoringLayout.Metrics? = null
        private var boringDir: TextDirectionHeuristic? = null

        /** A layout of the whole line, for its height and baseline, when the text isn't boring. */
        private var probe: Layout? = null
        private var probeDir: TextDirectionHeuristic? = null

        fun set(t: CharSequence): Boolean {
            if (TextUtils.equals(text, t)) return false
            text = t
            relayoutText()
            desired = -1
            minContent = -1
            layout = null
            boringDir = null
            probe = null
            keptFor = -1
            plain = Float.NaN
            return true
        }

        /** The width [kept] was found for, or -1. */
        private var keptFor = -1
        private var kept = GeckoTextCut.WHOLE

        /** [text]'s width in [paint], spans left out, once per text (NaN until asked). */
        private var plain = Float.NaN

        private fun plainWidth(): Float {
            if (plain.isNaN()) {
                // The boring metrics a measure already found give it free: their width is rounded up, which for a whole
                // px box fits exactly where the float width does ([cutKeep]'s boxes are whole px, as a TextView's
                // BoringLayout decides). Only for the very text with no spans, whose width BoringLayout and measureText
                // agree on.
                val m = boring.takeIf { boringDir != null && layoutText === text && text !is Spanned }
                plain = m?.width?.toFloat() ?: paint.measureText(text, 0, text.length)
            }
            return plain
        }

        /**
         * `NativeCut.keep(text, paint, width)`, made once per text and width: the row asks it whether the name is
         * squeezed and again to lay the name out ([place], [cutLine]), at every layout. A name that fits is
         * [GeckoTextCut.WHOLE] by its width alone, measured once per text.
         */
        fun cutKeep(width: Int): Int {
            if (keptFor == width) return kept
            kept = NativeCut.keep(text, paint, width.toFloat(), plainWidth())
            keptFor = width
            return kept
        }

        private fun relayoutText() {
            // HaFormat's ICU tables hold U+202F before AM/PM; keep numeric separators ("1\u202F249\u00A0W") non-breaking.
            layoutText = if (!ellipsize && text.indexOf('\u202F') >= 0) text.toString().replace(EntityRowSupport.AMPM_NNBSP, " ") else text
        }

        /**
         * The width of the widest unbreakable run, what `min-width: auto` gives a flex item that wraps (the state's
         * `div`): the text broken at its blanks, never at a no-break space, and after a slash where GeckoView's line
         * breaker breaks too ([breaksAfterSlash]). So "27.6 Mbit/s", its blank a no-break space, wraps as "27.6 Mbit/"
         * over "s" in a narrow row, as HA's does, and "6.5 L/100km" as "6.5 L/" over "100km", where "1/2" stays whole.
         * Measured once per text: every measure of the row asks for it ([fitState]).
         */
        fun minContentWidth(): Int {
            if (minContent < 0) minContent = widestRun()
            return minContent
        }

        private fun widestRun(): Int {
            val t = layoutText
            var widest = 0f
            var start = 0
            for (i in 0..t.length) {
                if (i == t.length || Character.isWhitespace(t[i])) {
                    if (i > start) widest = max(widest, Layout.getDesiredWidth(t, start, i, paint))
                    start = i + 1
                } else if (breaksAfterSlash(t, i)) {
                    widest = max(widest, Layout.getDesiredWidth(t, start, i + 1, paint))
                    start = i + 1
                }
            }
            return ceil(widest.toDouble()).toInt()
        }

        /** How many lines the laid-out text has (1 before a layout). */
        val lineCount: Int get() = layout?.lineCount ?: 1

        /** A line's own height, as Android lays the text out. */
        fun naturalLine(dir: TextDirectionHeuristic): Int = layout?.let { it.getLineBottom(0) - it.getLineTop(0) } ?: height(dir)

        /** [text]'s boring metrics for [dir], or null when a TextView would lay it out with a StaticLayout. */
        private fun boring(dir: TextDirectionHeuristic): BoringLayout.Metrics? {
            if (boringDir === dir) return boring
            boring = when {
                // Android 13's TextView asks with its direction and fallback fonts' line heights.
                Platform.hasBoringFallbackLineSpacing -> Api33.isBoring(layoutText, paint, dir)
                // Before it, the hidden form TextView uses refuses text its direction makes right-to-left first.
                dir.isRtl(layoutText, 0, layoutText.length) -> null
                else -> BoringLayout.isBoring(layoutText, paint)
            }
            boringDir = dir
            desired = -1
            return boring
        }

        /** The width the text wants, rounded up, as a TextView sized to its text takes. */
        fun desiredWidth(dir: TextDirectionHeuristic): Int {
            if (desired < 0) desired = boring(dir)?.width ?: ceil(Layout.getDesiredWidth(layoutText, paint).toDouble()).toInt()
            return desired
        }

        private fun probe(dir: TextDirectionHeuristic): Layout {
            probe?.takeIf { probeDir === dir }?.let { return it }
            return make(desiredWidth(dir).coerceAtLeast(1), dir, false).also { probe = it; probeDir = dir }
        }

        /** The line's height: its layout's, once laid out, else its boring metrics', else a layout of the whole line. */
        fun height(dir: TextDirectionHeuristic): Int {
            layout?.takeIf { laidDir === dir }?.let { return it.getLineTop(1) }
            boring(dir)?.let { return it.descent - it.ascent }
            return probe(dir).getLineTop(1)
        }

        fun baseline(dir: TextDirectionHeuristic): Int {
            layout?.takeIf { laidDir === dir }?.let { return it.getLineBaseline(0) }
            boring(dir)?.let { return -it.ascent }
            return probe(dir).getLineBaseline(0)
        }

        fun laidOut(): Layout? = layout

        fun layOut(width: Int, dir: TextDirectionHeuristic, ellipsize: Boolean) {
            val e = ellipsize && this.ellipsize
            if (layout != null && laidWidth == width && laidEllipsized == e && laidDir === dir && laidAlign == alignment) return
            layout = make(width, dir, e); laidWidth = width; laidEllipsized = e; laidDir = dir; laidAlign = alignment
        }

        private fun make(width: Int, dir: TextDirectionHeuristic, ellipsize: Boolean): Layout {
            val w = width.coerceAtLeast(0)
            if (ellipsize) cutLine(w, dir)?.let { return it }
            boring(dir)?.let { m ->
                if (m.width <= w) {
                    return if (Platform.hasBoringFallbackLineSpacing) {
                        Api33.make(layoutText, paint, w, alignment, m)
                    } else {
                        BoringLayout.make(layoutText, paint, w, alignment, 1f, 0f, m, false)
                    }
                }
            }
            val b = StaticLayout.Builder.obtain(layoutText, 0, layoutText.length, paint, w)
                .setAlignment(alignment)
                .setTextDirection(dir)
                .setLineSpacing(0f, 1f)
                .setIncludePad(false)
                .setBreakStrategy(if (ellipsize) Layout.BREAK_STRATEGY_HIGH_QUALITY else Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            // Ellipsized to one line; else as many as it takes, the first shown (TextView's layout without ellipsis).
            if (ellipsize) b.setEllipsize(TextUtils.TruncateAt.END).setEllipsizedWidth(w).setMaxLines(1)
            if (Platform.hasFallbackLineSpacing) b.setUseLineSpacingFromFallbacks(true)
            return b.build()
        }

        /**
         * The line cut [width] px wide ([cutKeep]), when it's left to right and boring: the whole text where it fits by
         * its float width (Android's ceiled one may not), else the characters Android's ellipsis keeps and the "…", on one
         * line that isn't ellipsized again. Null for Android's own layout: right to left, not boring, or no character
         * kept (the row then draws the name [squeezes]).
         */
        private fun cutLine(width: Int, dir: TextDirectionHeuristic): Layout? {
            if (dir.isRtl(text, 0, text.length)) return null
            val keep = cutKeep(width)
            if (keep == GeckoTextCut.CLIP) return null
            if (keep != GeckoTextCut.WHOLE && GeckoTextCut.hasRtl(text)) return visualCutLine(width, dir)
            if (keep != GeckoTextCut.WHOLE && EntityRowSupport.ellipsisKerns(text, keep, paint)) {
                val shown = SpannableStringBuilder(text, 0, keep).append(GeckoTextCut.ELLIPSIS).apply {
                    setSpan(GeckoMarkerRun(), keep, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                val w = ceil(Layout.getDesiredWidth(shown, paint).toDouble()).toInt().coerceAtLeast(width.coerceAtLeast(1))
                return StaticLayout.Builder.obtain(shown, 0, shown.length, paint, w).setAlignment(alignment).setTextDirection(dir)
                    .setLineSpacing(0f, 1f).setIncludePad(false).apply { if (Platform.hasFallbackLineSpacing) setUseLineSpacingFromFallbacks(true) }.build()
            }
            val shown: CharSequence = if (keep == GeckoTextCut.WHOLE) text else SpannableStringBuilder(text, 0, keep).append(GeckoTextCut.ELLIPSIS)
            val m = (if (keep == GeckoTextCut.WHOLE && layoutText === text) boring(dir)
                else if (Platform.hasBoringFallbackLineSpacing) Api33.isBoring(shown, paint, dir) else BoringLayout.isBoring(shown, paint)) ?: return null
            return if (Platform.hasBoringFallbackLineSpacing) Api33.make(shown, paint, width, alignment, m)
                else BoringLayout.make(shown, paint, width, alignment, 1f, 0f, m, false)
        }

        /**
         * A left-to-right line with right-to-left text, cut as Gecko cuts it (#3045): the clusters that fit from the
         * left ([GeckoTextCut.ltrPrefix]), for a Hebrew name its last letters, then the "…". Null when none with ink
         * fits (the row then draws the name [squeezes]).
         */
        /**
         * Whether the row clips its name bare ([squeezes]): no character fits before the "…" in [width] px. A
         * left-to-right line with right-to-left text asks [GeckoTextCut.ltrCut], whose cut [visualCutLine] draws.
         */
        fun cutsBare(width: Int, dir: TextDirectionHeuristic): Boolean {
            val keep = cutKeep(width)
            if (keep == GeckoTextCut.WHOLE || dir.isRtl(text, 0, text.length) || !GeckoTextCut.hasRtl(text)) return keep == GeckoTextCut.CLIP
            return GeckoTextCut.ltrCut(text, paint, width.toFloat(), density, keep, GeckoTextCut.CLIP).first == GeckoTextCut.CLIP
        }

        private fun visualCutLine(width: Int, dir: TextDirectionHeuristic): Layout? {
            val prefix = GeckoTextCut.ltrCut(text, paint, width.toFloat(), density, cutKeep(width), GeckoTextCut.CLIP).second ?: return null
            val shown = SpannableStringBuilder(prefix).append(GeckoTextCut.ELLIPSIS).apply {
                setSpan(GeckoMarkerRun(), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val w = ceil(Layout.getDesiredWidth(shown, paint).toDouble()).toInt().coerceAtLeast(width.coerceAtLeast(1))
            return StaticLayout.Builder.obtain(shown, 0, shown.length, paint, w).setAlignment(alignment).setTextDirection(dir)
                .setLineSpacing(0f, 1f).setIncludePad(false).apply { if (Platform.hasFallbackLineSpacing) setUseLineSpacingFromFallbacks(true) }.build()
        }

        /**
         * Draws a wrapped text's lines [pitch] px apart (the block's line height), each centered in its line box where
         * Android's own lines are [naturalLine] tall, clipped to [width] x [height] from ([left], [top]).
         */
        fun drawLines(canvas: Canvas, left: Int, top: Int, width: Int, height: Int, pitch: Float) {
            val l = layout ?: return
            val shift = lineShift(pitch)
            canvas.save()
            canvas.clipRect(left, top, left + width, top + height)
            for (i in 0 until l.lineCount) {
                canvas.save()
                canvas.translate(left.toFloat(), top + shift(i))
                canvas.clipRect(0f, l.getLineTop(i).toFloat(), width.toFloat(), l.getLineBottom(i).toFloat())
                l.draw(canvas)
                canvas.restore()
            }
            canvas.restore()
        }

        /**
         * How far [drawLines] draws each line below its place in the layout, px, for lines [pitch] px apart: each line's
         * box grows to the pitch, half the growth above it.
         */
        fun lineShift(pitch: Float): (Int) -> Float {
            val l = layout ?: return { 0f }
            val extra = pitch - (l.getLineBottom(0) - l.getLineTop(0))
            return { i -> (i + 0.5f) * extra }
        }

        /** Draws the line at ([left], [top]), clipped to [width] x [height], as a TextView clips to itself. */
        fun draw(canvas: Canvas, left: Int, top: Int, width: Int, height: Int) {
            val l = layout ?: return
            canvas.save()
            canvas.clipRect(left, top, left + width, top + height)
            canvas.translate(left.toFloat(), top.toFloat())
            l.draw(canvas)
            canvas.restore()
        }
    }

    companion object {
        /**
         * Whether plain rows are drawn as one view. Tests turn it off to draw the row of views it replaced, which it
         * must match pixel for pixel (`EntityRowViewTest`); the rows with a control or a secondary line always are.
         */
        internal var enabled = true

        /**
         * Whether a name [text] laid out [width] px wide is drawn without its ellipsis, cut instead: when it doesn't fit
         * and its first character and the ellipsis don't fit either, by Android's own widths ([NativeCut],
         * [GeckoTextCut.CLIP]). GeckoView's `text-overflow: ellipsis` drops a
         * marker that would leave no character before it, and the line is clipped at `.info`'s padding box, 8 px past
         * its content (device parity run: "Kitc" under the toggle, "Go" before a Run button, at 150 px). Chrome draws
         * a name squeezed to nothing the same way. A right-to-left row keeps its ellipsis, but for that last case:
         * its unbounded line would sit at the far end of its box.
         */
        internal fun squeezes(text: CharSequence, paint: android.graphics.Paint, width: Int, rtl: Boolean): Boolean {
            if (text.isEmpty()) return false
            if (width <= 0) return true
            if (rtl) return false
            return NativeCut.keep(text, paint, width.toFloat()) == GeckoTextCut.CLIP
        }

        /**
         * A line may break after [t]'s char [i], a slash (`SY`), as UAX #14 rev. 53 has it ([RowText.minContentWidth]):
         * - before a letter, as nothing holds a letter to the `SY` before it, but a Hebrew one (LB21b, `SY × HL`);
         * - before a digit only when no number comes before the slash: LB25 holds `NU (SY | IS)* × NU`, so "1/2" and
         *   "1.5/2" stay whole, where "L/100km" and "kWh/100km" break after the slash. (Older revisions held every
         *   `SY × NU`; Android 6's ICU may still hold "L/100km", but the line Vitro must match is GeckoView's.)
         */
        internal fun breaksAfterSlash(t: CharSequence, i: Int): Boolean {
            if (t[i] != '/' || i + 1 >= t.length) return false
            val next = Character.codePointAt(t, i + 1)
            if (Character.isDigit(next)) return !numberBefore(t, i)
            // Hebrew's letters by their blocks (Character.UnicodeScript is API 24: the engine runs from 23).
            return Character.isLetter(next) && next !in 0x0590..0x05FF && next !in 0xFB1D..0xFB4F
        }

        /** Whether a digit comes before [t]'s char [i] with only slashes (`SY`) and `IS` punctuation between them. */
        private fun numberBefore(t: CharSequence, i: Int): Boolean {
            var j = i
            while (j > 0 && t[j - 1] in "/.,:;") j--
            return j > 0 && Character.isDigit(Character.codePointBefore(t, j))
        }

        /** The line height `.state` has in an entities row, CSS px (the card's 1.6 × 14 px). */
        private const val STATE_LINE_CSS = 22.4f

        /** `TextView.VERY_WIDE`: the width a horizontally scrolling TextView lays its line out at. */
        private const val VERY_WIDE = 1024 * 1024

        /**
         * The paint a row's name and state are drawn with: 14 px of the theme's primary text color in its regular
         * weight, sized and set up as a TextView sets up its own. One for every row of a card.
         */
        fun paint(ctx: VitroCardContext): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            val dm = ctx.context.resources.displayMetrics
            density = dm.density
            val sp = ctx.scaledSp(14f)
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, dm)
            cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, sp)
            color = ctx.theme.primaryTextColor
        }
    }
}

/**
 * A name an entities row cuts bare at its box, read as GeckoView lays it out ([ExactTextClip]): each char at GeckoView's
 * advances ([GeckoTextCut.advances], app units, kerning included) from where the name starts, and the clip at the box's
 * edge with no slack. The device run's web probe reads HA's cut name by Gecko's range rects, a char shown when its
 * advance's middle is inside `.info`'s padding box (lib/devicepage.mjs); the dump reads Vitro's the same way with this.
 *
 * At 150 px both engines clip a toggle row's name at 143.0 device px from the card's left, and the fourth letter of
 * "Hall Lamp" has its middle 0.05 px past it: 143.05 at Gecko's advances, 143.06 at Android's. The dump gave the row's
 * whole-px clip half a px of slack and read "Hall" against HA's "Hal" (#1305). Here the clip is the edge itself, with
 * no slack, and the advances are Gecko's, not Android's float sums, which can drift from Gecko's rounded ones by a
 * third of a px over a line (#1379) where a letter's middle may sit a hundredth of a px from the edge ("Pati"'s "i" is
 * 0.025 inside). Both screens draw the same pixels there, the letter's stem half cut, so only the reading moves; the
 * glyphs stay where Android draws them (vitro-device-parity.md, "A name cut bare at its box").
 *
 * [left] and [clipRight] are the name's start and its clip's right edge in the row's px; left to right only, as
 * [EntityRowView.squeezes] cuts a name bare only then.
 */
internal class GeckoBareCut(
    text: CharSequence, paint: android.graphics.Paint, private val left: Int, clipRight: Int, density: Float,
) : ExactTextClip {
    /** Where each char starts, device px from the name's start, and (last) where the text ends. */
    private val starts: FloatArray = run {
        val au = GeckoTextCut.appUnitsPerDevPx(density)
        val adv = GeckoTextCut.advances(text, paint, au)
        val out = FloatArray(adv.size + 1)
        var x = 0L
        for (i in adv.indices) {
            out[i] = x.toFloat() / au
            x += adv[i]
        }
        out[adv.size] = x.toFloat() / au
        out
    }

    override val textShiftPx: Float get() = 0f

    override val clipRightPx: Float = clipRight.toFloat()

    override fun drawnX(offset: Int): Float? = starts.getOrNull(offset)?.let { left + it }
}
