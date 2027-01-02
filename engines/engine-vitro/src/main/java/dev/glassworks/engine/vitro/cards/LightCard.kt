/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.icons.IconSets
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.actionOr
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.AdjustableAccess
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GeckoWrap
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.clickLeavesField
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.guardedRunnable

/**
 * Native HA `light` card (`hui-light-card`): full width; an `ha-control-circular-slider` (brightness, in the primary
 * color) as wide as the card leaves it, 100 to 200 px, around a light button 60% of it with the entity's icon (no dial
 * for a light that doesn't dim), the ⋮
 * more-info button top right, and under them a line that is hidden but while a drag shows the brightness, or the state
 * while unavailable or unknown, and the name, 16.8 px, pulled up 56 px over the controls. The light button runs
 * `tap_action` (toggle by default) and `hold_action` (more-info); the name has none.
 */
class LightCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight, CssMinContent {
    /** `hui-light-card`: `#controls` (16 px padding) around `#slider` (`min-width: 100px`, `max-width: 200px`), or the name if wider. */
    override fun minContentWidthPx(): Int {
        if (col.visibility == GONE) return 0
        val nameMin = if (nameView.visibility == GONE) 0 else kotlin.math.ceil(PlantReadingsRow.minContent(nameView)).toInt() + ctx.px(32f)
        return maxOf(ctx.px(132f), nameMin) + paddingLeft + paddingRight
    }

    override fun minContentExactPx(): Float {
        if (col.visibility == GONE) return 0f
        val nameMin = if (nameView.visibility == GONE) 0f else kotlin.math.ceil(PlantReadingsRow.minContent(nameView)) + 32f * ctx.dp
        return maxOf(132f * ctx.dp, nameMin) + paddingLeft + paddingRight
    }

    override fun maxContentWidthPx(): Int {
        if (col.visibility == GONE) return 0
        val nameMax = if (nameView.visibility == GONE) 0 else kotlin.math.ceil(nameView.paint.measureText(nameText.toString())).toInt() + ctx.px(32f)
        return maxOf(ctx.px(232f), nameMax) + paddingLeft + paddingRight
    }
    // hui-light-card uses 1.2rem for both lines. HA's 14 px root stays fixed when --ha-font-size-m changes.
    private val labelLinePx = 1.6f * 16.8f * ctx.dp
    // The name starts where the brightness line ends. Carry its fraction through wrapped lines too.
    private val nameOrigin = labelLinePx - labelLinePx.roundToInt()
    private val nameView = extLabel(ctx, 16.8f, ctx.cardInk).apply {
        gravity = Gravity.CENTER
        minHeight = (nameOrigin + labelLinePx).roundToInt()
        cssWrap()
    }
    private val labels: LinearLayout
    private val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }

    override val exactHeightPx: Float
        get() {
            val dialPx = (ExactOrigin.exactWidthOf(this) ?: measuredWidth.toFloat()) - paddingLeft - paddingRight - 2 * 16f * ctx.dp
            return paddingTop + paddingBottom + col.exactColumnPx { c ->
                // The dial is as wide as its cell leaves it, to a fraction of a px, between its two bounds.
                if (c !== labels) return@exactColumnPx 2 * 16f * ctx.dp + dialPx.coerceIn(100f * ctx.dp, 200f * ctx.dp)
                labels.exactColumnPx { if (it === brightnessView) labelLinePx else nameView.exactTextPx(labelLinePx) }
            }
        }

    /** The name as set (with its line boxes), and the lines [fitName] last made of it for a box of [nameBox] px. */
    private var nameText: CharSequence = ""
    private var nameBox = -1
    private val brightnessView = extLabel(ctx, 16.8f, ctx.cardInk).apply {
        gravity = Gravity.CENTER
        minHeight = labelLinePx.roundToInt()
    }
    // `--control-circular-slider-background: var(--slider-track-color)` (hui-light-card.ts), which is `--scrollbar-thumb-color`
    // where a theme doesn't say otherwise.
    private val dial = BrightnessDialView(ctx.context, ctx.theme.activeColor("light"), ctx.theme.color("slider-track-color"), ctx.iconInk, ctx.theme.primaryColor).apply {
        minSide = ctx.px(100f)
        maxSide = ctx.px(200f)
    }
    private val hideBrightness = guardedRunnable("tick") { if (showsBrightness) brightnessView.visibility = INVISIBLE }
    private var showsBrightness = false

    init {
        // #controls: 16 px around the slider, which sizes itself to the width left ([BrightnessDialView.onMeasure]).
        // `#controls` is a centered flex row and `#slider` keeps its `min-width: 100px`: in a card too narrow for it the
        // dial overflows both sides evenly, over the padding, and only `ha-card { overflow: hidden }` cuts it.
        col.addView(FrameLayout(ctx.context).apply {
            setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f))
            clipToPadding = false
            addView(dial, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // #info: margin-top -56 px, 16 px padding, the brightness then the name. A word of the name wider than the
        // block runs on over the padding, to the card's edge.
        labels = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipToPadding = false
            setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f))
            addView(brightnessView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(nameView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        col.addView(labels, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = -ctx.px(56f) })
        // `.content`: `height: 100%; display: flex; flex-direction: column; justify-content: center`, in an `ha-card` of
        // `height: 100%` (hui-light-card.ts, frontend 20261125.1). A card made taller than its content, as a horizontal
        // stack stretches it to the tallest of its row (a "Sofa" beside a two-line "Dining table"), has the dial and the
        // name centered in it, half the difference lower, where Vitro had them at the top.
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        val eid = config.entity
        ctx.onColors(this) {
            nameView.setTextColor(ctx.cardInk)
            brightnessView.setTextColor(ctx.cardInk)
            dial.recolor(lightButtonColor(eid?.let { ctx.store[it] }))
        }
        // The more-info button: a 48 px ⋮ in the secondary text color, top right.
        addView(FrameLayout(ctx.context).apply {
            isClickable = true
            contentDescription = HaText.ui("ui.panel.lovelace.editor.action-editor.actions.more-info")
            addView(MdiIconView(ctx.context).apply {
                setIcon("mdi:dots-vertical", ctx.secondaryInk)
                ctx.onColors(this) { tintColor = ctx.secondaryInk }
            }, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            setGuardedClickListener { eid?.let(ctx.openMoreInfo) }
            applyHaRipple(this, ctx.px(24f).toFloat(), ctx.theme.dark)
        }, LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.TOP or Gravity.END))

        // hui-light-card: the center button runs `tap_action` (toggle unless configured); the name and brightness
        // under it take no taps (the ⋮ button opens More Info).
        val tap = config.raw.actionOr("tap_action", "toggle")
        if (eid != null) {
            dial.onToggle = { ctx.performAction(tap, eid) }
            // The same button's hold (`hold_action`, more-info unless configured) and double tap, timed by the dial as
            // HA's action handler times them: the dial reads its own touch, for the brightness ring around it.
            val hold = config.raw.actionOr("hold_action", "more-info")
            dial.onHold = if (hold.action == "none") null else ({ ctx.performAction(hold, eid) })
            dial.onDoubleTap = ActionConfig.doubleTap(config.raw)?.let { d -> { ctx.performAction(d, eid) } }
            dial.onBrightness = { pct -> setBrightness(eid, pct) }
            var lastDragPct: Int? = null
            dial.onDragging = { pct ->
                showDragBrightness(pct)
                // A key preview ends its label with null. Canceling sends null again after restoring HA's value.
                if (pct == null || pct != lastDragPct) {
                    lastDragPct = pct
                    describeDial(ctx.store[eid])
                }
            }
            // hui-light-card: hui-warning instead of the card while the light doesn't exist.
            observe(eid) { s -> if (!showEntityNotFound(eid, s)) render(s) }
        } else {
            render(null)
        }
    }

    /** HA's slider runs 1–100 and sends `brightness_pct`: a drag to its start dims the light, it never turns it off. */
    private fun setBrightness(eid: String, pct: Int) {
        val value = pct.coerceIn(1, 100)
        val bri = (value * 255.0 / 100).roundToInt().coerceIn(1, 255)
        val current = ctx.store[eid]
        // An unavailable light takes no write (an unknown one does, #3666): a release can land before the render that disables the dial.
        if (current?.state == "unavailable") return
        ctx.callOptimistic(
            current?.let { it.copy(state = "on", attributes = it.attributes + ("brightness" to bri)) },
            "light", "turn_on", JSONObject().put("entity_id", eid).put("brightness_pct", value),
        )
    }

    /** HA's `.brightness` line: "<value> %" while a drag is under way, gone half a second after it ends. */
    private fun showDragBrightness(pct: Int?) {
        if (!showsBrightness) return
        removeCallbacks(hideBrightness)
        if (pct != null) {
            val label = "${pct.coerceIn(1, 100)} %"
            if (brightnessView.text.toString() != label) brightnessView.text = label
            if (brightnessView.visibility != VISIBLE) brightnessView.visibility = VISIBLE
        } else {
            postDelayed(hideBrightness, 500)
        }
    }

    private fun render(s: EntityState?) {
        val name = (config.name(s) ?: s?.displayName ?: config.entity.orEmpty()).orNoLine()
        if (nameText.toString() != name) {
            nameView.text = name
            // Every line of a wrapped name on HA's 1.6 line height.
            lineBox(ctx, nameView, 16.8f / ctx.theme.fontScale, 1.6f, cumulative = true, origin = nameOrigin)
            nameText = nameView.text
            nameBox = -1
        }
        // `name: ""` (or `" "`): #info holds the brightness alone, no line for the name.
        val nameShown = if (name.isEmpty()) GONE else VISIBLE
        if (nameView.visibility != nameShown) nameView.visibility = nameShown
        val on = s?.state == "on"
        val unavailable = s?.state == "unavailable"
        val pct = s?.brightnessPct
        // HA's line above the name: the state while unavailable or unknown, else the brightness, hidden (its place
        // kept) but while a drag shows it.
        val wasShowing = showsBrightness
        showsBrightness = s != null && !s.isUnavailable
        if (showsBrightness && wasShowing) {
            // Still available: a drag's percentage (and its half-second linger) stays through HA's updates.
        } else {
            removeCallbacks(hideBrightness)
            brightnessView.text = if (showsBrightness) "" else s?.formattedState() ?: ""
            brightnessView.visibility = if (showsBrightness) INVISIBLE else VISIBLE
        }
        val bHeight = if (showsBrightness) labelLinePx.roundToInt() else WRAP_CONTENT
        (brightnessView.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            if (lp.height != bHeight) {
                lp.height = bHeight
                brightnessView.requestLayout()
            }
        }
        val dims = s != null && lightSupportsBrightness(s)
        dial.update(on, if (on && pct != null) BrightnessDialView.fractionOf(pct) else 0f, MdiIcons.resolveIconName(config.icon, s), lightButtonColor(s), dims, enabled = !unavailable)
        describeDial(s)
    }

    // A column rounds the dial's width independently of the labels' height. Their errors can add up
    // to more than one pixel, even at this card's natural height (three columns in 1069 px).
    override var exactAtPx: Int = -1
        private set

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            fitName(w - paddingLeft - paddingRight - labels.paddingLeft - labels.paddingRight)
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        exactAtPx = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) measuredHeight else -1
    }

    /**
     * Lays the name out in `#info`'s content box, [box] px wide, as CSS does: `white-space: normal` breaks a line
     * between words only, so a word wider than the box stays whole, and `text-align: center` centers only the lines
     * that fit; a line that overflows is start-aligned (CSS Text 3, `text-align`) and runs on to the card's edge
     * (`ha-card { overflow: hidden }`), where Android would break it inside the word ("Din" / "ing" in a 71 px card).
     * The lines break where GeckoView breaks them ([GeckoWrap.breakLines]). A name whose words all fit keeps Android's
     * own centered layout, which breaks it at the same spaces.
     */
    private fun fitName(box: Int) {
        if (box == nameBox) return
        nameBox = box
        val lp = nameView.layoutParams as? LinearLayout.LayoutParams ?: return
        val whole = nameText
        val paint = nameView.paint
        // The widest word: the name's own lines only add breaks where the words already break.
        val longest = PlantReadingsRow.minContent(nameView)
        if (box <= 0 || whole.isEmpty() || longest <= box) {
            if (nameView.text !== whole) nameView.text = whole
            nameView.contentDescription = null
            nameView.gravity = Gravity.CENTER
            if (lp.width != MATCH_PARENT || lp.gravity != -1) { lp.width = MATCH_PARENT; lp.gravity = -1; nameView.layoutParams = lp }
            return
        }
        val density = resources.displayMetrics.density
        val text = GeckoWrap.collapse(whole, preLine = false)
        val au = GeckoTextCut.appUnitsPerDevPx(density)
        val adv = GeckoTextCut.advances(text, paint, au)
        val lines = GeckoWrap.breakLines(text, adv, GeckoTextCut.toAppUnits(box.toFloat(), au), preLine = false, nowrap = false)
        val built = android.text.SpannableStringBuilder()
        var widest = box.toFloat()
        for ((i, line) in lines.withIndex()) {
            if (i > 0) built.append('\n')
            val start = built.length
            built.append(text, line.start, line.end)
            val w = android.text.Layout.getDesiredWidth(built, start, built.length, paint)
            val fitsAu = (line.start until line.end).sumOf { adv[it].toLong() } <= GeckoTextCut.toAppUnits(box.toFloat(), au)
            if (fitsAu) {
                // Centered in the content box: the view is wider than it, so the line's own start margin centers it.
                // Exclusive at both ends, so the "\n" and the lines appended after it don't join it and add it to theirs.
                val margin = ((box - w) / 2f).roundToInt().coerceAtLeast(0)
                if (margin > 0) built.setSpan(android.text.style.LeadingMarginSpan.Standard(margin), start, built.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                widest = kotlin.math.max(widest, w)
            }
        }
        // The line boxes the name was given, over every line.
        for (span in GeckoWrap.wholeSpans(whole)) built.setSpan(span, 0, built.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        nameView.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        nameView.text = built
        nameView.contentDescription = whole.toString()
        // As wide as its widest line (one px over, so Android never wraps it again), from the content box's start.
        val width = kotlin.math.ceil(widest).toInt() + 1
        if (lp.width != width || lp.gravity != Gravity.START) { lp.width = width; lp.gravity = Gravity.START; nameView.layoutParams = lp }
    }

    /** What TalkBack reads for the dial: the brightness an edit under way shows (a drag, a held key), else HA's. */
    private fun describeDial(s: EntityState?) {
        val on = s?.state == "on"
        val pct = dial.editPercent ?: s?.brightnessPct
        val dims = s != null && lightSupportsBrightness(s)
        val value = when {
            s == null || s.isUnavailable -> s?.formattedState() ?: "–"
            !on && dial.editPercent == null -> s.formattedState()
            dims && pct != null -> "${HaText.ui("ui.card.light.brightness")} ${HaFormat.formatNumber(pct)}${HaFormat.blankBeforePercent(HaLocale.current)}%"
            else -> s.formattedState()
        }
        // One target for both the named center button and the slider. Keep the full name even when it wraps or clips.
        dial.contentDescription = if (nameText.isBlank()) value else "$nameText, $value"
    }

    override fun onPausedChanged(paused: Boolean) {
        if (paused) dial.releaseCachedLayers()
    }

    /**
     * HA's light button color: `rgb_color` while on, else `--state-light-active-color`, through `stateColorBrightness`
     * (dimmer with the brightness); the state icon color while off; HA's disabled button color while unavailable.
     */
    private fun lightButtonColor(s: EntityState?): Int = when {
        // ha-button's disabled plain button sets its own color inside .state-unavailable.
        s?.state == "unavailable" -> inkOpacity(
            ctx.colorOverride("ha-color-on-disabled-quiet") ?: ctx.theme.color("ha-color-on-disabled-quiet"), 0.5f,
        )
        s?.state == "on" -> stateColorBrightness(s, rgbColor(s) ?: ctx.colorOverride("state-light-active-color") ?: ctx.theme.activeColor("light"))
        else -> ctx.iconInk
    }

    companion object {
        private val BRIGHTNESS_MODES = setOf("hs", "xy", "rgb", "rgbw", "rgbww", "color_temp", "brightness", "white")

        /** HA's `lightSupportsBrightness`: a supported color mode that dims. No modes: no dial. */
        fun lightSupportsBrightness(s: EntityState): Boolean =
            (s.attributes["supported_color_modes"] as? List<*>)?.any { it?.toString() in BRIGHTNESS_MODES } == true

        /** `rgb_color` as HA's light card reads it, if the light reports one. */
        fun rgbColor(s: EntityState): Int? {
            val c = (s.attributes["rgb_color"] as? List<*>)?.take(3)?.map { (it as? Number)?.toInt() } ?: return null
            return if (c.size == 3 && c.all { it != null }) LightColor.pack(c[0]!!, c[1]!!, c[2]!!) else null
        }

        /**
         * A disabled `ha-icon-button`: `--ha-color-on-disabled-quiet` (neutral-40 dark, neutral-80 light) at half
         * opacity, as HA's unavailable light button draws (measured: #3d3d3d on the dark card).
         */
        fun disabledButtonColor(theme: dev.glassworks.engine.vitro.theme.ResolvedTheme): Int {
            val c = theme.color("ha-color-on-disabled-quiet")
            return inkOpacity(c, 0.5f)
        }
    }
}

/**
 * HA's `ha-control-circular-slider` for a light (320-unit geometry): a 270° track (radius 145, stroke 24) in the
 * disabled color, the brightness arc in the primary color (`--control-circular-slider-color`), a white handle
 * (radius 9) in a 3-unit ring of the primary color; the light button's icon (118 px of 200) centered, in the color
 * the card gives. Without [dims] (a light that doesn't dim) only the icon. Disabled (unavailable), the track alone,
 * and neither a drag nor a tap does anything. Drag the ring to set brightness, tap the icon to toggle, hold it for
 * the hold action.
 */
internal class BrightnessDialView(
    context: Context,
    private val activeColor: Int,
    internal val trackColor: Int,
    private val offIconColor: Int,
    private val handleRingColor: Int,
) : View(context), DragControl {
    /** The button in the middle turns the light on and off ([onTouchEvent]). */
    override fun fingerAt(x: Float, y: Float) = when {
        !enabled -> null
        hypot(x - width / 2f, y - height / 2f) <= 0.3f * size -> DragControl.Finger.TAPS
        else -> DragControl.Finger.SLIDES
    }

    private val dp = resources.displayMetrics.density
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val oval = RectF()
    private var basePath: Path = MdiIcons.pathFor("lightbulb")
    private var on = false
    private var fraction = 0f
    private var tint: Int? = null

    /** A style answer can arrive while the user is dragging the ring. Leave the preview alone. */
    fun recolor(color: Int) {
        if (tint == color) return
        tint = color
        invalidate()
    }

    private var dims = true
    private var enabled = true
    private var dragFraction: Float? = null

    /**
     * The brightness last sent, shown and stepped from until the next [update] (the optimistic render, or HA's value
     * again if the write is turned down): a second TalkBack step before that render goes on from it.
     */
    private var sentFraction: Float? = null
    private var touchMode = TOUCH_NONE
    /**
     * Whether the press on the light button is held (HA's hold time, [ActionGestures.HOLD_MS]): its release runs the
     * hold and isn't also a tap.
     */
    private var held = false

    /** The press on the light button moved past HA's touch slop or off the button: its release runs nothing. */
    private var toggleCancelled = false
    private var toggleDownX = 0f
    private var toggleDownY = 0f
    private val holdCheck = guardedRunnable("touch") {
        if (touchMode == TOUCH_TOGGLE && onHold != null) {
            held = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
    }

    var onToggle: (() -> Unit)? = null

    /** The light button's hold, run on release as HA runs it (and by TalkBack's long press); null with none. */
    var onHold: (() -> Unit)? = null
        set(value) {
            field = value
            setOnLongClickListener(value?.let { run -> OnLongClickListener { v -> if (enabled) { v.clickLeavesField(); run() }; true } })
            isLongClickable = value != null
        }

    /** The light button's double tap: with one, a tap waits for a second ([ActionGestures.tapped]). */
    var onDoubleTap: (() -> Unit)? = null
    var onBrightness: ((Int) -> Unit)? = null

    /**
     * The brightness under a drag, in percent, as it moves; null when it ends. A key edit tells it each step, then null
     * (HA's `value-changing` per keydown: the percentage shows, and goes half a second after the last one).
     */
    var onDragging: ((Int?) -> Unit)? = null

    /** The brightness an edit under way shows (a drag or a held key), in percent; null with none. */
    val editPercent: Int? get() = dragFraction?.let { percentAt(it) }

    /**
     * [iconColor] is the light button's color; without one, the active color while on (or dragged up), else the
     * state icon color.
     */
    fun update(isOn: Boolean, frac: Float, iconName: String, iconColor: Int? = null, dimmable: Boolean = true, enabled: Boolean = true) {
        on = isOn
        fraction = frac.coerceIn(0f, 1f)
        basePath = MdiIcons.pathFor(iconName)
        if (basePath.isEmpty) IconSets.await(this, iconName)
        tint = iconColor
        dims = dimmable
        if (!enabled && touchMode != TOUCH_NONE) {
            // The light went unavailable mid-gesture: the whole gesture ends (no MOVE or UP of it acts later, no hold
            // fires), and the dial waits for a fresh press.
            touchMode = TOUCH_NONE
            removeCallbacks(holdCheck)
            // It tells the card once the preview is gone, so the card describes what HA reports, not the dropped drag.
            ring.stop()
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        if (!enabled) {
            dragFraction = null
            // A key edit under way ends too: its release must not send (an off light's fallback would turn it on at 1 %).
            access.cancel()
        }
        this.enabled = enabled
        isEnabled = enabled
        sentFraction = null
        if (dragFraction == null) invalidate()
    }

    /**
     * hui-light-card's `#slider` (hui-light-card.ts, its styles): `width: 100%` of `#controls`, between `min-width: 100px`
     * and `max-width: 200px`, and the slider in it is square. In a 150 px card that's 118 px, and the card is 83 px
     * shorter than at 200. A width the parent leaves open (UNSPECIFIED) gets the 200 px maximum. [minSide] and [maxSide]
     * are those bounds in the card's px (`ctx.px`); without them, the display's density.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val min = minSide ?: (100f * dp).roundToInt()
        val max = maxSide ?: (200f * dp).roundToInt()
        val side = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) max
            else MeasureSpec.getSize(widthMeasureSpec).coerceIn(min, max)
        setMeasuredDimension(side, side)
    }

    var minSide: Int? = null
    var maxSide: Int? = null

    /** The dial's size in px (the view is square). */
    private val size: Float get() = minOf(width, height).toFloat()
    private val radius: Float get() = size * 145f / 320f

    private val cacheHost = LightDialCacheHost(this)

    /** Releases any transient drag layer when the hosting card is hidden or paused. */
    fun releaseCachedLayers() = cacheHost.releaseCache()

    private fun drawTrack(canvas: Canvas) {
        if (dims) {
            arcPaint.color = trackColor
            canvas.drawArc(oval, START_ANGLE, SWEEP, false, arcPaint)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val u = size / 320f
        val lit = on || (dragFraction ?: sentFraction ?: 0f) > 0f
        val iconColor = tint ?: if (lit) activeColor else offIconColor
        if (dims) {
            val r = radius
            oval.set(cx - r, cy - r, cx + r, cy + r)
            arcPaint.strokeWidth = 24f * u
        }
        val iconRev = MdiIcons.pathRevision
        val icon = cacheHost.placedIcon(basePath, iconRev, width, height, size, cx, cy)
        val composite = cacheHost.canComposite(canvas, cx, cy, radius - 12f * u - 1f)
        if (composite) {
            cacheHost.drawStatic(canvas, width, height, dims, trackColor, iconColor, basePath, iconRev) {
                drawTrack(it)
                fillPaint.color = iconColor
                it.drawPath(icon, fillPaint)
            }
        } else drawTrack(canvas)
        if (dims && enabled) {
            val r = radius
            val shown = dragFraction ?: sentFraction ?: if (on) fraction else 0f
            if (shown > 0f) {
                arcPaint.color = handleRingColor
                canvas.drawArc(oval, START_ANGLE, SWEEP * shown, false, arcPaint)
            }
            val a = Math.toRadians((START_ANGLE + SWEEP * shown).toDouble())
            val hx = cx + r * cos(a).toFloat()
            val hy = cy + r * sin(a).toFloat()
            fillPaint.color = handleRingColor
            canvas.drawCircle(hx, hy, 11.6f * u, fillPaint)
            fillPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawCircle(hx, hy, 8.8f * u, fillPaint)
        }
        if (!composite) {
            fillPaint.color = iconColor
            canvas.drawPath(icon, fillPaint)
        }
    }

    private fun fractionAt(x: Float, y: Float): Float {
        val deg = Math.toDegrees(atan2((y - height / 2f).toDouble(), (x - width / 2f).toDouble())).toFloat()
        val rel = ((deg - START_ANGLE) % 360f + 360f) % 360f
        val clamped = if (rel > SWEEP) (if (rel > SWEEP + (360f - SWEEP) / 2f) 0f else SWEEP) else rel
        return clamped / SWEEP
    }

    private val ring by lazy(LazyThreadSafetyMode.NONE) { RingTouch(this, dp, rests = true, ::turn, ::drop, ::letGo) }

    /** How far ([x], [y]) is from the middle of the thumb as it's drawn, px. */
    private fun fromThumb(x: Float, y: Float): Float {
        val a = Math.toRadians((START_ANGLE + SWEEP * (dragFraction ?: sentFraction ?: if (on) fraction else 0f)).toDouble())
        return hypot(x - width / 2f - radius * cos(a).toFloat(), y - height / 2f - radius * sin(a).toFloat())
    }

    private fun turn(x: Float, y: Float) {
        cacheHost.setMoving(true)
        val next = fractionAt(x, y)
        if (next == dragFraction) return
        dragFraction = next
        onDragging?.invoke(dragPercent())
        invalidate()
    }

    private fun drop(x: Float, y: Float) {
        cacheHost.setMoving(false)
        val pct = percentAt(fractionAt(x, y))
        onDragging?.invoke(null)
        // Before the call: a render it triggers at once clears it.
        sentFraction = fractionOf(pct)
        dragFraction = null
        onBrightness?.invoke(pct)
        invalidate()
        // TalkBack reads the brightness the drag left, as it does a SeekBar's.
        VitroAccess.valueChanged(this)
    }

    /** Nothing was sent: the preview goes first, so the card describes HA's brightness again. */
    private fun letGo() {
        cacheHost.setMoving(false)
        dragFraction = null
        onDragging?.invoke(null)
        invalidate()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isShown) cacheHost.releaseCache()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) cacheHost.releaseCache()
    }

    override fun onDetachedFromWindow() {
        cacheHost.releaseAll()
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val d = hypot(event.x - width / 2f, event.y - height / 2f)
        // `.light-button { width: 60% }`, round and over the slider.
        val button = 0.3f * size
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchMode = when {
                    !enabled -> TOUCH_NONE
                    d <= button -> TOUCH_TOGGLE
                    dims && RingTouch.holds(fromThumb(event.x, event.y), size, dp) -> TOUCH_DRAG
                    else -> TOUCH_NONE
                }
                if (touchMode == TOUCH_NONE) return false
                if (touchMode == TOUCH_DRAG) {
                    ring.start(event, sets = RingTouch.sets(fromThumb(event.x, event.y), size))
                    return true
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                held = false
                toggleCancelled = false
                toggleDownX = event.x
                toggleDownY = event.y
                // The light button's hold, timed as HA times it (its release runs it).
                postDelayed(holdCheck, ActionGestures.HOLD_MS)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (touchMode == TOUCH_DRAG) {
                ring.on(event)
            } else if (touchMode == TOUCH_TOGGLE &&
                (d > button || hypot(event.x - toggleDownX, event.y - toggleDownY) > ActionGestures.TOUCH_SLOP_PX * resources.displayMetrics.density)
            ) {
                // HA's action handler on the button: a finger that moves past its slop (or off the button) is a drag,
                // held or not, and its release runs nothing.
                removeCallbacks(holdCheck)
                held = false
                toggleCancelled = true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(holdCheck)
                // A hold runs on release. One path for a tap, a keyboard and TalkBack: performClick toggles; with a
                // double tap, a touch's tap waits for a second one first.
                if (touchMode == TOUCH_DRAG) ring.on(event)
                else if (touchMode == TOUCH_TOGGLE && !toggleCancelled) {
                    if (held) { if (enabled) onHold?.invoke() }
                    else if (d <= button) ActionGestures.tapped(this, onDoubleTap?.let { dt -> { if (enabled) dt() } }) { performClick() }
                }
                touchMode = TOUCH_NONE
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(holdCheck)
                ring.on(event)
                touchMode = TOUCH_NONE
            }
            else -> if (touchMode == TOUCH_DRAG) ring.on(event)
        }
        return true
    }

    private fun dragPercent(): Int? = dragFraction?.let(::percentAt)

    init {
        isClickable = true
        isFocusable = true
    }

    override fun performClick(): Boolean {
        super.performClick()
        // HA's light button is disabled while the light is unavailable.
        if (enabled) onToggle?.invoke()
        return true
    }

    /**
     * TalkBack and keys, for a light that dims: HA's `role="slider"` (0–100 %), whose click still toggles. A key edit
     * is sent when its key comes up, as a drag is when it's let go; TalkBack's steps are sent at once. An on/off light
     * stays a button.
     */
    private val access = AdjustableAccess(
        min = { 1 }, max = { 100 }, step = { 1 },
        value = { percentAt(dragFraction ?: sentFraction ?: fraction) },
        preview = { v ->
            dragFraction = fractionOf(v)
            invalidate()
            onDragging?.invoke(v)
            onDragging?.invoke(null)
            VitroAccess.valueChanged(this)
        },
        commit = { v ->
            dragFraction = null
            // Before the call: a render it triggers at once clears it.
            sentFraction = fractionOf(v)
            onBrightness?.invoke(v)
            invalidate()
        },
        // A cancelled key or focus gone mid-edit: back to HA's brightness, nothing sent.
        restore = {
            dragFraction = null
            invalidate()
            // The card describes HA's brightness again.
            onDragging?.invoke(null)
        },
    )

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (dims && enabled) access.onInitialize(info) else info.className = A11yRole.BUTTON.className
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean =
        (if (dims && enabled) access.perform(action, arguments) else null) ?: super.performAccessibilityAction(action, arguments)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        (dims && enabled && access.keyDown(keyCode)) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        access.keyUp(event) || super.onKeyUp(keyCode, event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) access.cancel()
    }

    companion object {
        private const val START_ANGLE = 135f
        private const val SWEEP = 270f
        private const val TOUCH_NONE = 0
        private const val TOUCH_TOGGLE = 1
        private const val TOUCH_DRAG = 2

        /**
         * HA's light slider runs 1–100 (`ha-control-circular-slider` min 1, max 100): the arc's start is 1 %, its end
         * 100 %, so a quarter sweep is 26 %. Touch, the handle, keys and TalkBack all map through these.
         */
        fun percentAt(fraction: Float): Int = (1f + fraction.coerceIn(0f, 1f) * 99f).roundToInt().coerceIn(1, 100)

        fun fractionOf(percent: Int): Float = (percent.coerceIn(1, 100) - 1) / 99f
    }
}

// ---------------------------------------------------------------------------------------------
// alarm-panel
// ---------------------------------------------------------------------------------------------

internal object LightCardSpec : CardSpec(
    type = "light",
    build = { LightCardView(ctx, card) },
    masonry = MasonrySize.Static { 5 },
    // Measured in HA: the light card spans the section's width.
    gridDefaults = { HaGridSize(12, null) },
    fullHeight = true,
    configError = { inDomain("light", message = "Specify an entity from within the light domain") },
)
