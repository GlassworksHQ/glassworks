/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.nextChevron
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.displayHeightDp
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.displayWidthDp
import dev.glassworks.engine.vitro.ui.displayWidthPx
import dev.glassworks.ui.Inter
import kotlin.math.min

/**
 * The detail's scrim and panel: `ha-adaptive-dialog`, a dialog `min(580px, 95vw)` wide in the middle of a window more than
 * 870 px wide and 500 px tall, else a bottom sheet the window's width that a finger drags down. In it two
 * `ha-grouped-list`s, 16 px apart.
 */
@SuppressLint("ViewConstructor")
internal class LogbookDetailView(
    override val ctx: VitroCardContext,
    private val entry: LogbookEntry,
    private val users: () -> HaLogbook.Users,
    private val onClose: () -> Unit,
    private val onEntity: (String) -> Unit,
    private val onTrace: (String) -> Unit,
    private val picture: (String) -> View?,
) : FrameLayout(ctx.context), GroupedRows {
    private val theme = ctx.theme
    private val titleSize = ctx.pageSize(PageSize.XL)
    // ha-dialog-header has 10 px on each side of the taller of the close button and the title line.
    private val headerCss = 20f + maxOf(48f, 1.2f * titleSize * theme.fontScale)
    private val bodySize = ctx.pageSize(PageSize.M)
    private val subSize = ctx.pageSize(PageSize.S)
    internal val wide = resources.let { it.displayWidthDp > 870 && it.displayHeightDp > 500 }
    private val scrim = MoreInfoScrim(theme.vars, wide)
    private val shadow = if (wide) DialogShadow(theme.dark, ctx.dp, DialogCorners.dialog(theme) * ctx.dp) else null
    private var fade: ValueAnimator? = null
    internal val panel = CappedColumn(ctx)
    private val content = DialogColumn(ctx.context)
    private val drag = if (wide) null else SheetDrag(this, panel, ctx.dp, onClose)
    private var ago: TextView? = null

    /** The header bar (`ha-dialog-header`), for device-parity chrome checks. */
    internal val headerChromeView: View = header()
    private val tick = object : Runnable {
        override fun run() {
            ago?.let(::sayAgo)
            ctx.main.postDelayed(this, MINUTE_MS)
        }
    }

    init {
        background = scrim
        isClickable = true
        setOnClickListener { onClose() }
        VitroAccess.notAControl(this)
        val radius = (if (wide) DialogCorners.dialog(theme) else DialogCorners.sheet(theme)) * ctx.dp
        panel.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            VitroAccess.notAControl(this)
            background = GradientDrawable().apply {
                setColor(dialogSurface(theme, wide))
                cornerRadii = if (wide) FloatArray(8) { radius } else floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
            clipToOutline = true
            contentDescription = HaText.ui("ui.dialogs.logbook_detail.title")
            if (!wide) handle = GradientDrawable().apply { cornerRadius = 8f * ctx.dp; setColor(theme.dividerColor) }
            addView(headerChromeView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(ScrollView(ctx.context).apply {
                isVerticalScrollBarEnabled = false
                content.setPadding(ctx.span(0f, 24f), 0, ctx.span(0f, 24f), ctx.span(headerCss, headerCss + 24f))
                addView(content, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        }
        if (wide) {
            panel.capBelow = ctx.px(80f)
            addView(panel, LayoutParams(min(ctx.px(580f), (resources.displayWidthPx * 0.95f).toInt()), WRAP_CONTENT, Gravity.CENTER))
        } else {
            panel.capFraction = 0.9f
            panel.capBelow = ctx.px(48f)
            addView(panel, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        }
        ctx.main.postDelayed(tick, MINUTE_MS)
    }

    fun stop() = ctx.main.removeCallbacks(tick)

    /** What the lists were last built of: the same again leaves them, and a finger or TalkBack's focus on a row, alone. */
    private var drawn: List<Any?>? = null

    /** An entity's icon or a person's picture came: the next [show] builds the lists anew. */
    fun redraw() {
        drawn = null
    }

    /** [settled]: the state before is known, or won't be, so the state line can stand. [steps] null while [waiting], or when they took too long. */
    fun show(facts: LogbookDetailWords.Facts, settled: Boolean, steps: List<LogbookDetailWords.Step>?, warn: Boolean, waiting: Boolean) {
        val now = listOf(facts, settled, steps, warn, waiting)
        if (now == drawn) return
        drawn = now
        content.removeAllViews()
        content.list(factList(facts, settled))
        if (warn) {
            val alert = HaAlert(ctx, "warning").apply { bind(HaText.ui("ui.components.logbook.retrieval_error")) }
            content.addView(alert, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            content.cssMarginAbove(ctx, alert, 16f)
        }
        if (steps == null && !waiting) return
        content.heading(HaText.ui("ui.dialogs.logbook_detail.what_happened"), on = this, top = 16f)
        val list = frame(DialogColumn(ctx.context))
        when {
            steps == null -> list.addView(FrameLayout(ctx.context).apply {
                addView(HaSpinner(ctx, 48f), LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(114f)))
            steps.isEmpty() -> list.addView(text(bodySize, theme.secondaryTextColor, Inter.REGULAR, HaText.ui("ui.dialogs.logbook_detail.no_known_cause")).apply {
                val pad = ctx.span(0f, 12f)
                setPadding(pad, pad, pad, pad)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            else -> steps.forEachIndexed { i, s -> list.step(s, first = i == 0) }
        }
        content.list(list)
        content.cssMarginAbove(ctx, list, 4f)
    }

    private fun header(): View = DialogHeader(ctx).apply {
        addClose(FrameLayout(ctx.context).apply {
            addView(icon("mdi:close", theme.primaryTextColor), LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            applyHaRipple(this, 999f * ctx.dp, theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.common.close"))
            setGuardedClickListener { onClose() }
        })
        addTitle(cssText(ctx, titleSize, theme.primaryTextColor, Inter.MEDIUM).apply {
            (this as? GeckoCutText)?.pageParagraph = true
            text = HaText.ui("ui.dialogs.logbook_detail.title")
            maxLines = 1
            (this as? GeckoCutText)?.clip = true
            gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            lineBox(ctx, this, titleSize, 1.2f, gecko = true)
        })
    }

    private fun icon(name: String, color: Int) = MdiIconView(ctx.context).apply {
        setIcon(name, color)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun factList(f: LogbookDetailWords.Facts, settled: Boolean): FractionalColumn = frame(DialogColumn(ctx.context)).apply {
        row(subject(f), minHeight = 56f, padBlock = 12f)
        // Until it's known what the state was before, the line isn't there: it would change while somebody reads it.
        if (f.state != null) { if (settled) fact(HaText.ui("ui.dialogs.logbook_detail.state"), state(f)) } else if (f.event != null) fact(HaText.ui("ui.dialogs.logbook_detail.event"), text(bodySize, theme.primaryTextColor, Inter.REGULAR, f.event, end = true))
        val whenMs = (entry.whenSec * 1000).toLong()
        fact(HaText.ui("ui.dialogs.logbook_detail.time"), FractionalColumn(ctx.context).apply {
            line(bodySize, text(bodySize, theme.primaryTextColor, Inter.REGULAR, HaFormat.formatDateTimeWithSeconds(whenMs), end = true).apply { fontFeatureSettings = "tnum" })
            line(subSize, text(subSize, theme.secondaryTextColor, Inter.REGULAR, "", end = true).also { ago = it; sayAgo(it) })
        })
    }

    /** `<ha-relative-time capitalize>`, written again each minute. */
    private fun sayAgo(v: TextView) {
        v.text = HaFormat.capitalize(HaFormat.relativeTime((entry.whenSec * 1000).toLong(), ctx.now()))
        lineBox(ctx, v, subSize, GroupedRows.LINE, gecko = true)
    }

    /** "Off → On": what it was in the secondary color, the arrow the page's way in the disabled one, 4 px either side. */
    private fun state(f: LogbookDetailWords.Facts): View = text(bodySize, theme.primaryTextColor, Inter.MEDIUM, "", end = true).apply {
        text = SpannableStringBuilder().apply {
            f.before?.let {
                append(it)
                setSpan(ForegroundColorSpan(theme.secondaryTextColor), 0, length, 0)
                setSpan(MdTypefaceSpan(ctx, PageFont.of(Inter.REGULAR), ctx.pageCssPx(PageSize.M)), 0, length, 0)
                val at = length
                append(if (HaFrontend.isRtl(HaLocale.current.language)) "\u2190" else "\u2192")
                setSpan(PaddedSpan(ctx.span(0f, 4f), theme.color("disabled-color")), at, length, 0)
            }
            append(f.state)
        }
        lineBox(ctx, this, bodySize, GroupedRows.LINE, gecko = true)
    }

    /** `_renderSubjectRow`: the icon, the name and where it is, and a chevron where it opens. */
    private fun subject(f: LogbookDetailWords.Facts): LinearLayout = row(f.entityId, minHeight = 56f, padBlock = 12f) {
        val s = f.entityId?.let { ctx.store[it] }
        val name = when {
            HaLogbook.category(entry) == "automation" -> runIcon(entry)
            s != null -> MdiIcons.resolveIconName(entry.icon, HaLogbook.historicState(s, entry.state))
            else -> entry.icon ?: "mdi:puzzle"
        }
        addView(FrameLayout(ctx.context).apply { addView(icon(name, theme.secondaryTextColor), LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER)) }, LinearLayout.LayoutParams(ctx.span(36f, 68f), ctx.span(0f, 32f)))
        addView(names(f.name, f.context, null, cutContext = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = ctx.span(68f, 80f) })
    }

    private fun runIcon(e: LogbookEntry) = if (e.domain == "script" || e.entityId?.startsWith("script.") == true) "mdi:script-text" else "mdi:robot"

    private fun names(name: String, secondary: String?, trace: String?, cutContext: Boolean = false) = FractionalColumn(ctx.context).apply {
        line(bodySize, text(bodySize, theme.primaryTextColor, Inter.MEDIUM, name, cut = true))
        if (!secondary.isNullOrEmpty()) line(subSize, text(subSize, theme.secondaryTextColor, Inter.REGULAR, secondary, cut = cutContext))
        if (trace != null) line(subSize, text(subSize, theme.primaryColor, Inter.REGULAR, HaText.ui("ui.components.logbook.view_trace")).apply {
            VitroAccess.role(this, A11yRole.BUTTON)
            setGuardedClickListener { onTrace(trace) }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = if (pageRtl(this@LogbookDetailView)) Gravity.RIGHT else Gravity.LEFT })
    }

    /** A row of a list: a button with a chevron where it opens [entityId], else text. */
    private fun row(entityId: String?, minHeight: Float, padBlock: Float, fill: LinearLayout.() -> Unit): LinearLayout = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ctx.span(0f, minHeight)
        // Round the pair together so the measured row still agrees with its fractional height.
        // Count the horizontal edges from the panel, after its 24 px inset and the whole-pixel frame.
        val pad = ctx.span(24f, 36f)
        setPadding(pad, ctx.span(0f, padBlock), pad, ctx.span(padBlock, 2 * padBlock))
        fill()
        if (entityId == null) return@apply
        addView(icon(nextChevron(this), theme.secondaryTextColor), LinearLayout.LayoutParams(ctx.span(48f, 72f), ctx.span(0f, 24f)).apply { leftMargin = ctx.span(36f, 48f) })
        applyHaRipple(this, 0f, theme.dark)
        VitroAccess.role(this, A11yRole.BUTTON)
        setGuardedClickListener { onEntity(entityId) }
    }

    /** `.chain-row`: its 32 px node, its words, and its state over its time at the end. A caret from the row before points at the node. */
    private fun FractionalColumn.step(s: LogbookDetailWords.Step, first: Boolean) {
        val row = row(s.entityId, minHeight = 56f, padBlock = 8f) {
            addView(node(s), LinearLayout.LayoutParams(ctx.span(36f, 68f), ctx.span(0f, 32f)))
            addView(names(s.name, s.secondary, s.trace), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = ctx.span(68f, 80f) })
            if (s.state != null || s.whenSec != null) addView(FractionalColumn(ctx.context).apply {
                s.state?.let { line(bodySize, text(bodySize, theme.primaryTextColor, Inter.REGULAR, it, end = true)) }
                s.whenSec?.let {
                    line(subSize, text(subSize, theme.secondaryTextColor, Inter.REGULAR, HaFormat.formatTimeWithMilliseconds((it * 1000).toLong()), end = true).apply { fontFeatureSettings = "tnum" })
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = ctx.span(0f, 12f) })
        }
        val holder = if (first) row else LogbookCaret(ctx, theme.dividerColor).apply { addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        row(row, minHeight = 56f, padBlock = 8f, holder)
    }

    /** Exact screen top and height of an uncapped panel; null while scrolling (capped). */
    private fun uncappedPanel(containerHeight: Int): Pair<Float, Float>? {
        if (content.childCount == 0) return null
        val exact = (headerCss + 24f) * ctx.dp + content.exactHeight - content.paddingBottom
        val free = containerHeight - exact
        return when {
            wide && free >= 80f * ctx.dp -> free / 2 to exact
            !wide && free >= maxOf(containerHeight * 0.1f, 48f * ctx.dp) -> free to exact
            else -> null
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (content.childCount > 0 && content.exactWidth != panel.measuredWidth) {
            FractionalColumn.forceMeasure(panel)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        val (start, exact) = uncappedPanel(measuredHeight) ?: return
        val snappedHeight = Math.round(start + exact) - Math.round(start)
        if (panel.measuredHeight != snappedHeight) {
            panel.measure(
                MeasureSpec.makeMeasureSpec(panel.measuredWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(snappedHeight, MeasureSpec.EXACTLY),
            )
        }
    }

    /** Carry the fractions lost when both the panel top and the header height snapped to pixels.
     * A capped panel keeps its actual screen position while scrolling. */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val uncapped = uncappedPanel(height)
        val start = uncapped?.first ?: panel.top.toFloat()
        if (uncapped != null) {
            val snappedTop = Math.round(start)
            if (panel.top != snappedTop) panel.offsetTopAndBottom(snappedTop - panel.top)
        }
        content.placeFrom(start - panel.top + headerCss * ctx.dp - headerChromeView.height) { child, y, _ ->
            when (child) {
                is DialogColumn -> child.placeFrom(y - child.top, ::placeRow)
                is TextView -> placeLine(child, y)
            }
        }
    }

    private fun placeRow(holder: View, y: Float, height: Float) {
        val row = if (holder is LogbookCaret) holder.getChildAt(0) else holder
        if (row !is LinearLayout || row is FractionalColumn) return
        val middle = y - holder.top + height / 2
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            when (child) {
                is TextView -> placeLine(child, middle - child.textSize * GroupedRows.LINE * child.lineCount / 2)
                is FractionalColumn -> {
                    var top = middle - child.exactHeight / 2
                    child.offsetTopAndBottom(Math.round(top) - child.top)
                    for (j in 0 until child.childCount) {
                        val label = child.getChildAt(j) as TextView
                        placeLine(label, top - child.top)
                        top += label.textSize * GroupedRows.LINE * label.lineCount
                    }
                }
                else -> {
                    val size = (if (i == 0) 32f else 24f) * ctx.dp
                    child.layout(child.left, Math.round(middle - size / 2), child.right, Math.round(middle + size / 2))
                }
            }
        }
    }

    private fun placeLine(label: TextView, top: Float) {
        val dp = ctx.dp
        val above = GeckoSnap.baselineInLine(label.paint, GeckoSnap.lineAu(label.paint, dp), dp)
        val baseline = GeckoSnap.snap(GeckoSnap.au(top, dp) + above, dp)
        label.offsetTopAndBottom(baseline - label.drawnBaseline - label.top)
    }

    /** `.chain-node`: a round (a run's square, 8 px at the corners) in its color at 15 %, the 18 px icon in it; a person's is their badge. */
    private fun node(s: LogbookDetailWords.Step): View {
        val c = s.cause
        if (c != null && c.type == "user" && HaLogbook.causeIcon(c, ctx.haConfig()) == null) {
            return logbookUserBadge(ctx, c.name, c.userId?.let { HaLogbook.userPicture(it, users()) { id -> ctx.store[id] } }, bodySize)
        }
        val color = when {
            s.run -> theme.vars["logbook-category-automation-color"]?.let { ThemeResolver.parseColor(it) } ?: theme.color("light-blue-color")
            s.historic != null -> HaStateColor.of(ctx, s.historic)
            else -> null
        } ?: theme.secondaryTextColor
        val name = when {
            s.historic != null -> MdiIcons.resolveIconName(s.row?.icon, s.historic)
            s.row != null && s.run -> runIcon(s.row)
            c != null -> HaLogbook.causeIcon(c, ctx.haConfig()) ?: "mdi:puzzle"
            else -> s.row?.icon ?: "mdi:puzzle"
        }
        return FrameLayout(ctx.context).apply {
            background = GradientDrawable().apply { cornerRadius = (if (s.run) 8f else 16f) * ctx.dp; setColor(mixed(color, theme.plainCardColor, 0.15f)) }
            // An integration without an icon has its picture.
            val inner = if (name == HaLogbook.PICTURE) BrandBadge(ctx, c?.brandDomain?.let(picture), 18f, 14f) else icon(name, color)
            if (inner !is BrandBadge) return@apply addView(inner, LayoutParams(ctx.px(18f), ctx.px(18f), Gravity.CENTER))
            // Its half pixels go up, as Gecko rounds them: a centered child's are cut off, which put it a px high and left.
            fun centered(size: Float) = Math.round((32f * ctx.dp - size) / 2f)
            addView(inner, LayoutParams(ctx.px(18f), inner.heightPx, Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = centered(18f * ctx.dp)
                topMargin = centered(inner.heightAu / GeckoSnap.perPx(ctx.dp).toFloat())
            })
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        shadow?.draw(canvas, panel)
        super.dispatchDraw(canvas)
    }

    /** From the start of the exit: a finger must not take the sheet back, nor press anything in it. */
    private var leaving = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (leaving) return true
        val d = drag ?: return super.dispatchTouchEvent(ev)
        val was = d.swipeDragging
        if (!d.trackSwipe(ev)) return super.dispatchTouchEvent(ev)
        if (!was) super.dispatchTouchEvent(MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL })
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_ESCAPE) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) onClose()
        return true
    }

    /** A dialog fades in from 94 % of its size, a sheet comes up from the bottom. */
    fun playEnter() {
        scrim.progress = 0
        if (wide) {
            panel.alpha = 0f
            panel.scaleX = ENTER_SCALE
            panel.scaleY = ENTER_SCALE
        } else {
            panel.translationY = resources.displayHeightPx.toFloat()
        }
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f).setDuration(ENTER_MS).setInterpolator(HaMotion.decelerate()).start()
        fadeScrim(255, ENTER_MS)
    }

    /** [end] runs once, however the animation ends: cut short too, or never drawn as the screen is off. */
    fun playExit(end: () -> Unit) {
        leaving = true
        var ended = false
        val once = Runnable {
            if (ended) return@Runnable
            ended = true
            end()
        }
        ctx.main.postDelayed(once, 2 * EXIT_MS)
        panel.animate().cancel()
        val out = panel.animate().setDuration(EXIT_MS).setInterpolator(HaMotion.accelerate()).setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) = once.run()
        })
        if (wide) out.alpha(0f).scaleX(ENTER_SCALE).scaleY(ENTER_SCALE) else out.translationY(panel.height.toFloat())
        out.start()
        fadeScrim(0, EXIT_MS)
    }

    private fun fadeScrim(to: Int, duration: Long) {
        fade?.cancel()
        fade = ValueAnimator.ofInt(scrim.progress, to).apply {
            this.duration = duration
            interpolator = if (to == 0) scrim.exit else scrim.enter
            addUpdateListener { scrim.progress = it.animatedValue as Int }
            start()
        }
    }

    private companion object {
        const val MINUTE_MS = 60_000L
        const val ENTER_SCALE = 0.94f
        const val ENTER_MS = 200L
        const val EXIT_MS = 180L

        /** [top] at [a] of its strength on [under]. */
        fun mixed(top: Int, under: Int, a: Float): Int {
            fun mix(t: Int, u: Int) = (t * a + u * (1 - a)).toInt()
            return Color.rgb(mix(Color.red(top), Color.red(under)), mix(Color.green(top), Color.green(under)), mix(Color.blue(top), Color.blue(under)))
        }
    }
}

/** `.chain-row + .chain-row::before`: a 10 by 6 px caret in the divider color, 3 px over the row's top and in the middle of its node. */
@SuppressLint("ViewConstructor")
private class LogbookCaret(private val ctx: VitroCardContext, color: Int) : FrameLayout(ctx.context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val caret = Path()

    init {
        clipChildren = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        (parent as? ViewGroup)?.clipChildren = false
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val dp = ctx.dp
        val from = (12f + 11f) * dp
        val left = if (pageRtl(this)) width - from - 10f * dp else from
        caret.rewind()
        caret.moveTo(left, -3f * dp)
        caret.lineTo(left + 10f * dp, -3f * dp)
        caret.lineTo(left + 5f * dp, 3f * dp)
        caret.close()
        canvas.drawPath(caret, paint)
    }
}
