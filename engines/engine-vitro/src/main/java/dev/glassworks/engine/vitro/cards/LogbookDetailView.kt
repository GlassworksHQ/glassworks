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
import android.text.TextUtils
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
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.nextChevron
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.displayHeightDp
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.displayWidthDp
import dev.glassworks.engine.vitro.ui.displayWidthPx
import dev.glassworks.ui.Inter
import kotlin.math.max
import kotlin.math.min

/**
 * The detail's scrim and panel: `ha-adaptive-dialog`, a dialog `min(580px, 95vw)` wide in the middle of a window more than
 * 870 px wide and 500 px tall, else a bottom sheet the window's width that a finger drags down. In it two
 * `ha-grouped-list`s, 16 px apart.
 */
@SuppressLint("ViewConstructor")
internal class LogbookDetailView(
    private val ctx: VitroCardContext,
    private val entry: LogbookEntry,
    private val users: () -> HaLogbook.Users,
    private val onClose: () -> Unit,
    private val onEntity: (String) -> Unit,
    private val onTrace: (String) -> Unit,
    private val picture: (String) -> View?,
) : FrameLayout(ctx.context) {
    private val theme = ctx.theme
    internal val wide = resources.let { it.displayWidthDp > 870 && it.displayHeightDp > 500 }
    private val scrim = MoreInfoScrim(theme.vars, wide)
    private val shadow = if (wide) DialogShadow(theme.dark, ctx.dp, DialogCorners.dialog(theme) * ctx.dp, dialogSurface(theme)) else null
    private var fade: ValueAnimator? = null
    internal val panel = CappedColumn(ctx)
    private val content = FractionalColumn(ctx.context)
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
                setColor(dialogSurface(theme))
                cornerRadii = if (wide) FloatArray(8) { radius } else floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
            clipToOutline = true
            contentDescription = HaText.ui("ui.dialogs.logbook_detail.title")
            if (!wide) handle = GradientDrawable().apply { cornerRadius = 8f * ctx.dp; setColor(theme.dividerColor) }
            addView(headerChromeView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(ScrollView(ctx.context).apply {
                isVerticalScrollBarEnabled = false
                content.setPadding(ctx.px(24f), 0, ctx.px(24f), ctx.px(24f))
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
        if (warn) content.addView(HaAlert(ctx, "warning").apply { bind(HaText.ui("ui.components.logbook.retrieval_error")) }, below())
        if (steps == null && !waiting) return
        content.line(14f, text(14f, theme.secondaryTextColor, Inter.MEDIUM, HaText.ui("ui.dialogs.logbook_detail.what_happened")), below().apply {
            // `margin-inline-start`: from the page's own side.
            if (pageRtl(this@LogbookDetailView)) rightMargin = ctx.px(13f) else leftMargin = ctx.px(13f)
            bottomMargin = ctx.px(4f)
        })
        val list = frame()
        when {
            steps == null -> list.addView(FrameLayout(ctx.context).apply {
                addView(HaSpinner(ctx, 48f), LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(114f)))
            steps.isEmpty() -> list.addView(text(14f, theme.secondaryTextColor, Inter.REGULAR, HaText.ui("ui.dialogs.logbook_detail.no_known_cause")).apply {
                val pad = ctx.px(12f)
                setPadding(pad, pad, pad, pad)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            else -> steps.forEachIndexed { i, s -> list.step(s, first = i == 0) }
        }
        content.list(list)
    }

    /** [tv], its lines as tall as CSS has them: 22.4 px at 14, 19.2 at 12, unrounded until they're placed. */
    private fun FractionalColumn.line(size: Float, tv: TextView, lp: LinearLayout.LayoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) {
        addView(tv, lp)
        exactHeight(tv) { size * LINE * ctx.dp * theme.fontScale * tv.lineCount }
    }

    private fun FractionalColumn.list(list: FractionalColumn) {
        addView(list, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        exactHeight(list) { list.exactHeight }
    }

    /** [row], padded [padBlock] above and below what's tallest in it, and at least [minHeight]. [holder] is what stands in the list for it. */
    private fun FractionalColumn.row(row: LinearLayout, minHeight: Float, padBlock: Float, holder: View = row) {
        addView(holder, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        exactHeight(holder) {
            val tallest = (0 until row.childCount).maxOf { i -> row.getChildAt(i).let { (it as? FractionalColumn)?.exactHeight ?: it.measuredHeight.toFloat() } }
            max(minHeight * ctx.dp, 2 * padBlock * ctx.dp + tallest)
        }
    }

    private fun below() = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(16f) }

    private fun text(size: Float, color: Int, weight: Int, words: String, cut: Boolean = false, end: Boolean = false): TextView = cssText(ctx, size, color, weight, exactEllipsis = cut).apply {
        (this as? GeckoCutText)?.pageParagraph = true
        text = words
        if (cut) { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        gravity = if (pageRtl(this) != end) Gravity.RIGHT else Gravity.LEFT
        lineBox(ctx, this, size, LINE, gecko = true)
    }

    private fun header(): View = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val side = ctx.px(if (resources.let { it.displayWidthDp >= 450 && it.displayHeightDp >= 500 }) 8f else 4f)
        setPadding(side, ctx.px(10f), side, ctx.px(10f))
        minimumHeight = ctx.px(68f)
        addView(FrameLayout(ctx.context).apply {
            addView(icon("mdi:close", theme.primaryTextColor), LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            applyHaRipple(this, 999f * ctx.dp, theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.common.close"))
            setGuardedClickListener { onClose() }
        }, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
        addView(cssText(ctx, 20f, theme.primaryTextColor, Inter.MEDIUM).apply {
            (this as? GeckoCutText)?.pageParagraph = true
            text = HaText.ui("ui.dialogs.logbook_detail.title")
            maxLines = 1
            (this as? GeckoCutText)?.clip = true
            gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            lineBox(ctx, this, 20f, 1.2f, gecko = true)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = ctx.px(4f); rightMargin = ctx.px(8f) })
    }

    private fun icon(name: String, color: Int) = MdiIconView(ctx.context).apply {
        setIcon(name, color)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** `ha-grouped-list`'s `.base`: a 1 px border around the rows, its corners the cards'. */
    private fun frame() = FractionalColumn(ctx.context).apply {
        val corner = (theme.vars["ha-card-border-radius"]?.removeSuffix("px")?.toFloatOrNull() ?: 12f) * ctx.dp
        background = GradientDrawable().apply { cornerRadius = corner; setStroke(line, theme.dividerColor); setColor(Color.TRANSPARENT) }
        clipToOutline = true
        setPadding(line, line, line, line)
    }

    /** A border's or a divider's 1 px, a whole device px or more of it as a page draws it. */
    private val line = CardSurface.borderPx(1f, ctx.dp)

    private fun factList(f: LogbookDetailWords.Facts, settled: Boolean): FractionalColumn = frame().apply {
        row(subject(f), minHeight = 56f, padBlock = 12f)
        // Until it's known what the state was before, the line isn't there: it would change while somebody reads it.
        if (f.state != null) { if (settled) fact("ui.dialogs.logbook_detail.state", state(f)) } else if (f.event != null) fact("ui.dialogs.logbook_detail.event", text(14f, theme.primaryTextColor, Inter.REGULAR, f.event, end = true))
        val whenMs = (entry.whenSec * 1000).toLong()
        fact("ui.dialogs.logbook_detail.time", FractionalColumn(ctx.context).apply {
            line(14f, text(14f, theme.primaryTextColor, Inter.REGULAR, HaFormat.formatDateTimeWithSeconds(whenMs), end = true).apply { fontFeatureSettings = "tnum" })
            line(12f, text(12f, theme.secondaryTextColor, Inter.REGULAR, "", end = true).also { ago = it; sayAgo(it) })
        })
    }

    /** `<ha-relative-time capitalize>`, written again each minute. */
    private fun sayAgo(v: TextView) {
        v.text = HaFormat.capitalize(HaFormat.relativeTime((entry.whenSec * 1000).toLong(), ctx.now()))
        lineBox(ctx, v, 12f, LINE, gecko = true)
    }

    /** `ha-list-item-value`: the label in what the value leaves, the value at most 60 % and at the row's end. */
    private fun FractionalColumn.fact(label: String, value: View) {
        addView(View(ctx.context).apply { setBackgroundColor(theme.dividerColor) }, LinearLayout.LayoutParams(MATCH_PARENT, line))
        val row = object : MirrorLinearLayout(ctx.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val inner = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                value.measure(MeasureSpec.makeMeasureSpec((inner * 0.6f).toInt(), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                value.layoutParams.width = value.measuredWidth
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.px(40f)
            setPadding(ctx.px(12f), ctx.px(8f), ctx.px(12f), ctx.px(8f))
            addView(text(14f, theme.secondaryTextColor, Inter.REGULAR, HaText.ui(label)), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = ctx.px(16f) })
            addView(value, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        row(row, minHeight = 40f, padBlock = 8f)
    }

    /** "Off → On": what it was in the secondary color, the arrow the page's way in the disabled one, 4 px either side. */
    private fun state(f: LogbookDetailWords.Facts): View = text(14f, theme.primaryTextColor, Inter.MEDIUM, "", end = true).apply {
        text = SpannableStringBuilder().apply {
            f.before?.let {
                append(it)
                setSpan(ForegroundColorSpan(theme.secondaryTextColor), 0, length, 0)
                setSpan(MdTypefaceSpan(VitroFonts.typeface(ctx.context, Inter.REGULAR, 14f)), 0, length, 0)
                val at = length
                append(if (HaFrontend.isRtl(HaLocale.current.language)) "\u2190" else "\u2192")
                setSpan(PaddedSpan(ctx.px(4f), theme.color("disabled-color")), at, length, 0)
            }
            append(f.state)
        }
        lineBox(ctx, this, 14f, LINE, gecko = true)
    }

    /** `_renderSubjectRow`: the icon, the name and where it is, and a chevron where it opens. */
    private fun subject(f: LogbookDetailWords.Facts): LinearLayout = row(f.entityId, minHeight = 56f, padBlock = 12f) {
        val s = f.entityId?.let { ctx.store[it] }
        val name = when {
            HaLogbook.category(entry) == "automation" -> runIcon(entry)
            s != null -> MdiIcons.resolveIconName(entry.icon, HaLogbook.historicState(s, entry.state))
            else -> entry.icon ?: "mdi:puzzle"
        }
        addView(FrameLayout(ctx.context).apply { addView(icon(name, theme.secondaryTextColor), LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER)) }, LinearLayout.LayoutParams(ctx.px(32f), ctx.px(32f)))
        addView(names(f.name, f.context, null, cutContext = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = ctx.px(12f) })
    }

    private fun runIcon(e: LogbookEntry) = if (e.domain == "script" || e.entityId?.startsWith("script.") == true) "mdi:script-text" else "mdi:robot"

    private fun names(name: String, secondary: String?, trace: String?, cutContext: Boolean = false) = FractionalColumn(ctx.context).apply {
        line(14f, text(14f, theme.primaryTextColor, Inter.MEDIUM, name, cut = true))
        if (!secondary.isNullOrEmpty()) line(12f, text(12f, theme.secondaryTextColor, Inter.REGULAR, secondary, cut = cutContext))
        if (trace != null) line(12f, text(12f, theme.primaryColor, Inter.REGULAR, HaText.ui("ui.components.logbook.view_trace")).apply {
            VitroAccess.role(this, A11yRole.BUTTON)
            setGuardedClickListener { onTrace(trace) }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = if (pageRtl(this@LogbookDetailView)) Gravity.RIGHT else Gravity.LEFT })
    }

    /** A row of a list: a button with a chevron where it opens [entityId], else text. */
    private fun row(entityId: String?, minHeight: Float, padBlock: Float, fill: LinearLayout.() -> Unit): LinearLayout = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ctx.px(minHeight)
        setPadding(ctx.px(12f), ctx.px(padBlock), ctx.px(12f), ctx.px(padBlock))
        fill()
        if (entityId == null) return@apply
        addView(icon(nextChevron(this), theme.secondaryTextColor), LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply { leftMargin = ctx.px(12f) })
        applyHaRipple(this, 0f, theme.dark)
        VitroAccess.role(this, A11yRole.BUTTON)
        setGuardedClickListener { onEntity(entityId) }
    }

    /** `.chain-row`: its 32 px node, its words, and its state over its time at the end. A caret from the row before points at the node. */
    private fun FractionalColumn.step(s: LogbookDetailWords.Step, first: Boolean) {
        val row = row(s.entityId, minHeight = 56f, padBlock = 8f) {
            addView(node(s), LinearLayout.LayoutParams(ctx.px(32f), ctx.px(32f)))
            addView(names(s.name, s.secondary, s.trace), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = ctx.px(12f) })
            if (s.state != null || s.whenSec != null) addView(FractionalColumn(ctx.context).apply {
                s.state?.let { line(14f, text(14f, theme.primaryTextColor, Inter.REGULAR, it, end = true)) }
                s.whenSec?.let {
                    line(12f, text(12f, theme.secondaryTextColor, Inter.REGULAR, HaFormat.formatTimeWithMilliseconds((it * 1000).toLong()), end = true).apply { fontFeatureSettings = "tnum" })
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = ctx.px(12f) })
        }
        val holder = if (first) row else LogbookCaret(ctx, theme.dividerColor).apply { addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        row(row, minHeight = 56f, padBlock = 8f, holder)
    }

    /** `.chain-node`: a round (a run's square, 8 px at the corners) in its color at 15 %, the 18 px icon in it; a person's is their badge. */
    private fun node(s: LogbookDetailWords.Step): View {
        val c = s.cause
        if (c != null && c.type == "user" && HaLogbook.causeIcon(c, ctx.haConfig()) == null) {
            return logbookUserBadge(ctx, c.name, c.userId?.let { HaLogbook.userPicture(it, users()) { id -> ctx.store[id] } }, 14f)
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
        /** `--ha-line-height-normal`. */
        const val LINE = 1.6f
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
