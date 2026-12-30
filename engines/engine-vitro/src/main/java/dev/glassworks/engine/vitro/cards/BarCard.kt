/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindHoldGesture
import dev.glassworks.engine.vitro.ui.cssNoOptionalLigatures
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.styleVars

/**
 * Native `custom:bar-card` 3.2.0, drawn from its source (`src/bar-card.ts` and `src/styles.ts` at the 3.2.0 tag): an
 * `ha-card` with its `header`, then `#states.card-content` (16 px padding, its top 0 and 8 px up under a header), one
 * `bar-card-row` per [BarCardModel.columns] bars, 8 px apart. A bar (`bar-card-card`, a flex row) is the 40 px icon
 * box, the indicator, the name and the value around or inside its 40 px tall background: the bar's color at
 * `brightness(0.5)` and 25 % opacity, and the fill a hard stop at the value's percent. The corners are
 * `--bar-card-border-radius`, else `--ha-card-border-radius`, which HA 2026.12 no longer declares: square, unless a
 * theme sets one. Text is the page's 14 px on 22.4 px lines, 4 px around each run. What the values and colors are is
 * `target`, `width`, `stack` and `entity_row` aren't drawn (the compat rule sends them to the island).
 */
class BarCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    private val model = BarCardModel(config.raw)

    /** One bar's views, for live updates (and tests). */
    internal class Row(
        val bar: JSONObject,
        val animSpeedMs: Long,
        val card: BarCardFlex,
        val fill: BarFillView,
        val nameView: TextView?,
        val valueView: TextView?,
        val minView: TextView?,
        val maxView: TextView?,
        val indicatorView: TextView?,
        val iconView: MdiIconView?,
        val warning: TextView,
    ) {
        val isUp: Boolean get() = fill.vertical
        val animEnabled: Boolean get() = animSpeedMs > 0L

        /** `_stateArray[index]`: the value drawn last, for the indicator and change animation. */
        var previous: Any? = BarCardModel.Js.Undefined

        /** `_animationState[index]`: +1 increase, -1 decrease, 0 none yet (persists across unchanged updates). */
        var animationDir: Int = 0
    }

    internal val rows = ArrayList<Row>()
    private val rowViews = ArrayList<Pair<android.view.ViewGroup, List<Row>>>()
    // The page's variables as HA declares them (HA's own, the theme's, the card's): not Vitro's stand-in defaults, as
    // HA 2026.12 declares no `--ha-card-border-radius`, so bar-card's `var(--ha-card-border-radius)` is unset there.
    private val vars: Map<String, String> = CssVariables.page(ctx.styleVars(), ctx.theme)
    private val textColor = ctx.theme.primaryTextColor
    private val radiusPx: Float = css("var(--bar-card-border-radius, var(--ha-card-border-radius))")
        ?.let { ThemeResolver.parseDimensionDp(it, 0f) * ctx.dp } ?: 0f
    private val iconColor: Int = css("var(--icon-color, var(--paper-item-icon-color))")?.let { ButtonCardCss.color(it, vars) } ?: textColor
    /** The state each bar's entity had when the bars were last drawn: bar-card renders only when one changes. */
    private val drawnStates = HashMap<String, EntityState?>()
    /** How an entity's state is read (the store; tests stand a state landing mid-render in). */
    internal var readState: (String) -> EntityState? = { ctx.store[it] }
    private var drawn = false
    internal var animTicking = false
        private set
    private val animTick = object : Runnable {
        override fun run() {
            if (!animTicking) return
            val now = ctx.now()
            var any = false
            for (r in rows) {
                if (r.card.visibility == VISIBLE && r.fill.isAnimating) {
                    r.fill.advance(now)
                    any = true
                }
            }
            if (any && animTicking) ctx.main.postDelayed(this, ANIM_FRAME_MS) else animTicking = false
        }
    }

    // Nothing between a bar and the card clips (`#states` and its rows set no `overflow`): a name wrapped taller
    // than its bar runs out of it, above and below, as HA's does ("Li…", "R…", "T…" on a 24 px bar at w150).
    private val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }

    /** The title's 28.8 CSS px lines and the bars' 22.4 ones, where a bar is as tall as its text (#3469). */
    override val exactHeightPx: Float
        get() {
            val line = 1.6f * 14f * ctx.dp * ctx.theme.fontScale
            return paddingTop + paddingBottom + col.exactColumnPx { c ->
                when (c) {
                    is TextView -> c.exactTextPx(1.2f * c.textSize)
                    is LinearLayout -> c.exactColumnPx { (it as? BarCardFlex)?.exactLinePx(line) }
                    else -> null
                }
            }
        }

    init {
        val title = config.raw.opt("title")
        val header = BarCardModel.Js.truthy(title)
        if (header) col.addView(header(BarCardModel.Js.text(BarCardModel.Js.lit(title))), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val states = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(ctx.px(16f), if (header) 0 else ctx.px(16f), ctx.px(16f), ctx.px(16f))
        }
        col.addView(states, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (header) topMargin = -ctx.px(8f) })
        val groups = model.rows
        groups.forEachIndexed { r, indices ->
            // `bar-card-row`: a flex row (`align-items: stretch`) of `bar-card-card`s, each `flex-basis: 100%`, so they
            // share the row and shrink alike down to their min-content widths.
            val row = BarCardFlex(ctx.context)
            val built = indices.map { buildBar(model.bars[it]) }
            built.forEach { b ->
                row.addView(b.card, flexLp(BarCardFlex.Basis.PERCENT, 1f, align = BarCardFlex.Align.STRETCH))
                // bar-card's warning is a div: `bar-card-row > div { flex-basis: 100% }`, its longest word its least
                // width (so `sensor.…` runs past the card, as in HA), and `margin-bottom: 8px` inline.
                row.addView(b.warning, flexLp(BarCardFlex.Basis.PERCENT, 1f, align = BarCardFlex.Align.STRETCH).apply { bottomMargin = ctx.px(8f) })
            }
            rows += built
            rowViews += row to built
            // `#states > * { margin-bottom: 8px }`, none on the last row, shown or not.
            states.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (r < groups.size - 1) bottomMargin = ctx.px(8f) })
        }
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        model.bars.mapNotNull { it.opt("entity") as? String }.distinct().forEach { e -> observe(e) { render() } }
        render()
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        if (snapBars()) super.measureCard(widthMeasureSpec, heightMeasureSpec)
        if (!growsUp) return
        val room = measuredHeight - paddingTop - paddingBottom
        if (grown) { grow(false); super.measureCard(widthMeasureSpec, heightMeasureSpec) }
        if (col.measuredHeight < room) { grow(true); super.measureCard(widthMeasureSpec, heightMeasureSpec) }
    }

    /** `#states { flex-grow: 1 }`, which bar-card takes away from a card whose own `direction` isn't `up`. */
    private val growsUp = config.raw.opt("direction") == "up"
    private var grown = false

    /** In a space taller than the card, its rows share what's left (`bar-card-row { flex-grow: 1 }`), and each bar grows with its row. */
    private fun grow(on: Boolean) {
        grown = on
        val states = col.getChildAt(col.childCount - 1)
        val rows = rowViews.map { it.first }
        col.layoutParams.height = if (on) MATCH_PARENT else WRAP_CONTENT
        for (v in rows + states) (v.layoutParams as LinearLayout.LayoutParams).weight = if (on) 1f else 0f
        for (v in rows + states + col) v.forceLayout()
    }

    /**
     * Bars a fraction of a px tall (25 CSS px at 1.5x) each end where their exact edge rounds down the card, as GeckoView
     * draws them: 38, 37, 38 and 37 px, where each rounded by itself is 38. Whether one changed.
     */
    private fun snapBars(): Boolean {
        var changed = false
        val title = col.getChildAt(0) as? TextView
        var top = paddingTop + if (title == null) 16f * ctx.dp else title.exactTextPx(1.2f * title.textSize) - 8f * ctx.dp
        for ((row, bars) in rowViews) {
            if (row.visibility == GONE) continue
            val line = (row as BarCardFlex).exactLinePx(1.6f * 14f * ctx.dp * ctx.theme.fontScale)
            for (bar in bars) {
                if (bar.isUp) continue
                val lp = (bar.fill.parent as View).layoutParams as BarCardFlex.Lp
                // In a row its text or its icon makes taller, a bar starts at that row's whole top.
                val px = if (lp.exactHeight < line - 0.01f) Math.round(lp.exactHeight) else Math.round(top + lp.exactHeight) - Math.round(top)
                if (lp.height != px) { lp.height = px; changed = true }
            }
            top += line + 8f * ctx.dp
        }
        return changed
    }

    /** ha-card's `h1.card-header`: 24 px on 28.8 px lines, 20 / 16 / 24 px around it. A blank title has no line. */
    private fun header(title: String): View {
        if (title.isEmpty()) return View(ctx.context).apply { minimumHeight = ((20f + 24f) * ctx.dp).roundToInt() }
        return cssBlockText(ctx.headerText(), ctx.titleSize(), ctx.titleColor(textColor)).apply {
            tag = CARD_TITLE
            text = title
            setCssLetterSpacing(-0.012f)
            setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(24f))
            lineBox(ctx, this, ctx.titleSize(), 1.2f, gecko = true)
        }
    }

    private fun css(raw: String): String? = ThemeResolver.resolveValue(raw, vars, 0).trim().takeIf { it.isNotEmpty() && !CssVarCalls.contains(it) }

    /**
     * The page's 14 px text. Roboto's optional "ff"/"ffi" ligatures stay off, as GeckoView sets these runs ("Office" is
     * 5.4 % wider there, w324 to w672 bar-card-values on the device run), as it does a glance card's lines.
     */
    private fun text14(): TextView = cssText(ctx, 14f, textColor).apply { cssNoOptionalLigatures() }

    /** `bar-card-min`, `bar-card-max`, `bar-card-divider`: 10 px at 50 % opacity. */
    private fun text10(): TextView = cssText(ctx, ctx.fixedTextSize(10f), textColor).apply {
        alpha = 0.5f
        cssNoOptionalLigatures()
    }

    private fun flexLp(
        basis: BarCardFlex.Basis,
        value: Float = 0f,
        min: BarCardFlex.Min = BarCardFlex.Min.CONTENT,
        align: BarCardFlex.Align = BarCardFlex.Align.CENTER,
        height: Int = WRAP_CONTENT,
    ) = BarCardFlex.Lp(WRAP_CONTENT, height).apply {
        this.basis = basis
        basisValue = value
        this.min = min
        this.align = align
    }

    /** `bar-card-name`'s text ([BarNameView]): the page's 14 px on 22.4 px lines, its words wrapped and each line cut. */
    private fun nameView(): BarNameView = BarNameView(ctx.context) { lineBox(ctx, it, 14f, 1.6f, cumulative = true) }.apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f * ctx.theme.fontScale)
        setTextColor(textColor)
        cssTypeface = dev.glassworks.engine.vitro.ui.VitroFonts.typeface(ctx.context, dev.glassworks.ui.Inter.REGULAR, 14f)
        includeFontPadding = false
        cssNoOptionalLigatures()
    }

    /** A text run's box: `margin: 4px`, at its max-content width, shrinking to [min]. */
    private fun textLp(min: BarCardFlex.Min) = flexLp(BarCardFlex.Basis.CONTENT, min = min).apply { setMargins(ctx.px(4f), ctx.px(4f), ctx.px(4f), ctx.px(4f)) }

    /**
     * `bar-card-value`: `margin: 4px`, with `.value-direction-right { margin-left: auto }` or
     * `.value-direction-up { margin-top: auto }` when [pushToEnd] is true (always for outside; inside only when
     * `positions.minmax != "inside"`, since `bar-card-min` carries the auto margin then).
     */
    private fun valueLp(isUp: Boolean, pushToEnd: Boolean) = textLp(BarCardFlex.Min.CONTENT).apply {
        if (pushToEnd) {
            if (isUp) {
                autoTop = true
                topMargin = 0
            } else {
                autoStart = true
                leftMargin = 0
            }
        }
    }

    /** `bar-card-min` / `bar-card-max` (`margin: 2px`) and `bar-card-divider` (`margin: 2px 0`). */
    private fun minMaxLp(isUp: Boolean, auto: Boolean, divider: Boolean = false) =
        flexLp(BarCardFlex.Basis.CONTENT, min = BarCardFlex.Min.CONTENT).apply {
            val m = ctx.px(2f)
            setMargins(if (divider) 0 else m, m, if (divider) 0 else m, m)
            if (auto) {
                if (isUp) {
                    autoTop = true
                    topMargin = 0
                } else {
                    autoStart = true
                    leftMargin = 0
                }
            }
        }

    private fun buildBar(bar: JSONObject): Row {
        val positions = bar.optJSONObject("positions") ?: JSONObject()
        fun pos(key: String) = positions.opt(key) as? String
        val isUp = bar.opt("direction") == "up"
        val animObj = bar.optJSONObject("animation")
        val animEnabled = animObj?.opt("state") == "on"
        val animSpeedMs = if (animEnabled) {
            BarCardModel.Js.num(animObj?.opt("speed")).takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000.0).roundToInt().toLong().coerceAtLeast(1L) } ?: 0L
        } else 0L
        val entity = bar.opt("entity") as? String
        val card = BarCardFlex(ctx.context, if (isUp) BarCardFlex.Direction.COLUMN_REVERSE else BarCardFlex.Direction.ROW).apply {
            isClickable = true
            // custom-card-helpers' handleAction: the configured action, else more-info. bar-card 3.2.0 never fires
            // `double_tap` (its actionHandler checks `options.hasDoubleTap`, while the card passes `hasDoubleClick`),
            // so `double_tap_action` is ignored and every tap runs `tap_action` immediately.
            fun action(key: String) = bar.optJSONObject(key)?.let { ActionConfig.parse(it) } ?: ActionConfig("more-info")
            // Not as bar-card does: its own old table sends `valve.turn_on` or `button.turn_off`, which do nothing. Whoever puts
            // `toggle` on a valve or a button wants it to work, so it sends HA's current commands (#3758).
            setGuardedClickListener { ctx.performAction(action("tap_action"), entity) }
            // bar-card's action handler fires `hold` whenever the press is held (its `hasHold` is never read), and
            // handleAction runs `hold_action`, else more-info: a held switch bar opens More Info, never its tap.
            // `hold_action: none` still takes the press (handleAction runs it as nothing), so a held bar never toggles.
            val hold = action("hold_action")
            if (hold.action == "none") bindHoldGesture { } else bindHoldAction(ctx, hold, entity)
        }
        val heightPx = (barHeightCss(bar.opt("height")) * ctx.dp).roundToInt()
        val icon = MdiIconView(ctx.context).takeIf { pos("icon") == "outside" || pos("icon") == "inside" }
        val indicator = indicatorView().takeIf { pos("indicator") == "outside" || pos("indicator") == "inside" }
        // `bar-card-name`: `overflow: hidden; text-overflow: ellipsis`, so its least width is 0 and a word cut by it ends
        // in "…"; its words wrap. `bar-card-value`: `white-space: nowrap`, so it never shrinks under its text.
        val name = nameView().takeIf { pos("name") == "outside" || pos("name") == "inside" }
        // The value takes the page's paragraph: "% 74" in a right-to-left page.
        val value = text14().takeIf { pos("value") == "outside" || pos("value") == "inside" }?.apply {
            maxLines = 1
            (this as? GeckoCutText)?.pageParagraph = true
        }
        val showMinMax = pos("minmax") == "outside" || pos("minmax") == "inside"
        val minView = text10().takeIf { showMinMax }
        val dividerView = text10().takeIf { showMinMax }?.apply {
            text = "/"
            lineBox(ctx, this, ctx.fixedTextSize(10f), 1.6f)
        }
        val maxView = text10().takeIf { showMinMax }
        // `backgroundMargin`: 0 for `direction: up`; else 13 px to the left only with icon outside, name not outside and value shown.
        val margin = if (!isUp && pos("icon") == "outside" && pos("name") != "outside" && pos("value") != "off") ctx.px(13f) else 0

        // `bar-card-iconbar`: 40 x 40 (`width: 40px`), shrinking to its 24 px icon at most; centered on its line.
        fun iconBox() = FrameLayout(ctx.context).apply {
            clipChildren = false
            addView(icon!!, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        } to flexLp(BarCardFlex.Basis.FIXED, ctx.px(40f).toFloat(), BarCardFlex.Min.FIXED, height = ctx.px(40f)).apply { minPx = ctx.px(24f) }
        // `bar-card-indicator`: `height: 16px; align-self: center`, a 16 px box whose line hangs below it. Its cross size
        // is the box's, so a 24 px bar's line stays 24 px: the text is laid over the box, unclipped, from its top.
        fun indicatorLp(outside: Boolean) = flexLp(BarCardFlex.Basis.FIXED, ctx.px(16f).toFloat(), height = ctx.px(16f)).apply {
            // `.indicator-direction-right`: `margin-right: -16px; left: -6px`, horizontal outside only.
            if (outside && !isUp) rightMargin = -ctx.px(16f)
        }
        fun indicatorBox(outside: Boolean) = FrameLayout(ctx.context).apply {
            clipChildren = false
            addView(indicator!!, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            if (outside && !isUp) translationX = -6f * ctx.dp
        }

        if (pos("icon") == "outside") iconBox().let { (v, p) -> card.addView(v, p) }
        if (pos("indicator") == "outside") card.addView(indicatorBox(true), indicatorLp(true))
        if (pos("name") == "outside") card.addView(name!!, textLp(BarCardFlex.Min.ZERO))
        val fill = BarFillView(ctx.context, radiusPx, vertical = isUp)
        val background = FrameLayout(ctx.context).apply {
            clipChildren = false
            addView(fill, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            // `bar-card-contentbar`: horizontal row (`direction: right`) or vertical column (`direction: up`).
            val content = BarCardFlex(ctx.context, if (isUp) BarCardFlex.Direction.COLUMN else BarCardFlex.Direction.ROW)
            if (pos("icon") == "inside") iconBox().let { (v, p) -> content.addView(v, p) }
            if (pos("indicator") == "inside") content.addView(indicatorBox(false), indicatorLp(false))
            if (pos("name") == "inside") content.addView(name!!, textLp(BarCardFlex.Min.ZERO))
            if (pos("minmax") == "inside") {
                content.addView(minView!!, minMaxLp(isUp, auto = true))
                content.addView(dividerView!!, minMaxLp(isUp, auto = false, divider = true))
                content.addView(maxView!!, minMaxLp(isUp, auto = false))
            }
            if (pos("value") == "inside") content.addView(value!!, valueLp(isUp, pushToEnd = pos("minmax") != "inside"))
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        // Horizontal: `flex-grow: 1` from 0 width, explicit height (`Align.START`). Vertical (`column-reverse`): stretches
        // across the column (`Align.STRETCH`), grows vertically (`grow = 1f`) from its explicit `height`.
        card.addView(
            background,
            flexLp(BarCardFlex.Basis.FIXED, 0f, BarCardFlex.Min.ZERO, if (isUp) BarCardFlex.Align.STRETCH else BarCardFlex.Align.START, heightPx).apply {
                grow = 1f
                leftMargin = margin
                exactHeight = barHeightCss(bar.opt("height")) * ctx.dp
            },
        )
        if (pos("minmax") == "outside") {
            card.addView(minView!!, minMaxLp(isUp, auto = false))
            card.addView(dividerView!!, minMaxLp(isUp, auto = false, divider = true))
            card.addView(maxView!!, minMaxLp(isUp, auto = false))
        }
        if (pos("value") == "outside") card.addView(value!!, valueLp(isUp, pushToEnd = true))
        val warning = cssBlockText(ctx, 14f, Color.BLACK).apply {
            setBackgroundColor(0xFFFCE588.toInt())
            setPadding(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f))
            text = "Entity not available: ${BarCardModel.Js.lit(bar.opt("entity"))}"
            cssNoOptionalLigatures()
            lineBox(ctx, this, 14f, 1.6f, cumulative = true)
            visibility = GONE
        }
        return Row(bar, animSpeedMs, card, fill, name, value, minView, maxView, indicator, icon, warning)
    }

    private fun indicatorView(): TextView = cssText(ctx, 14f, textColor).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        maxLines = 1
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** One render of every bar, as `_createBarArray` runs: only when a bar's entity has a new state object. */
    private fun render() {
        // Each entity read once, every bar drawn from that: a state landing between two reads (the socket's thread)
        // would give two bars of one entity two readings, and the next render, seeing the later one, would skip them.
        val snapshot = HashMap<String, EntityState?>()
        for (r in rows) (r.bar.opt("entity") as? String)?.let { e -> if (e !in snapshot) snapshot[e] = readState(e) }
        val changed = !drawn || snapshot.any { (e, s) -> s !== drawnStates[e] }
        if (!changed) return
        drawn = true
        drawnStates.clear()
        drawnStates.putAll(snapshot)
        for ((_, group) in rowViews) {
            for (r in group) {
                val e = r.bar.opt("entity") as? String
                val s = e?.let { snapshot[it] }
                if (s == null) {
                    r.card.visibility = GONE
                    r.warning.visibility = VISIBLE
                    continue
                }
                r.warning.visibility = GONE
                val out = BarCardModel.render(r.bar, s, r.previous)
                if (out.hidden) {
                    r.card.visibility = GONE
                    continue
                }
                r.card.visibility = VISIBLE
                bind(r, out)
                r.previous = out.value
            }
            // `bar-card-card { margin-right: 8px }`, none on the row's last element (a warning is a div, not a bar).
            val shown = group.flatMap { listOf(it.card, it.warning) }.filter { it.visibility == VISIBLE }
            group.forEach { (it.card.layoutParams as BarCardFlex.Lp).rightMargin = if (it.card === shown.lastOrNull()) 0 else ctx.px(8f) }
        }
        // `bar-card-row:empty { display: none }`.
        for ((row, group) in rowViews) row.visibility = if (group.any { it.card.visibility == VISIBLE || it.warning.visibility == VISIBLE }) VISIBLE else GONE
        updateAnimation()
        requestLayout()
    }

    /**
     * `--bar-color` as the page computes it: a color, a theme `var()`, or `currentColor`, which `background`
     * and the indicator's `color` resolve to the text color the bar inherits (the card's). Null: no fill.
     */
    internal fun barColor(css: String): Int? {
        val v = ThemeResolver.resolveValue(css, vars, 0).trim()
        if (v.equals("currentcolor", ignoreCase = true)) return textColor
        return ButtonCardCss.color(css, vars)
    }

    private fun bind(r: Row, out: BarCardModel.Render) {
        val color = barColor(out.color)
        if (out.changeDirection != 0) r.animationDir = out.changeDirection
        val animDir = if (r.animEnabled && r.animSpeedMs > 0L) r.animationDir else 0
        r.fill.update(out.percent, color, animDir, r.animSpeedMs, ctx.now())
        r.nameView?.let { (it as BarNameView).full = out.name }
        r.valueView?.let { it.text = out.valueText; lineBox(ctx, it, 14f, 1.6f) }
        r.minView?.let { it.text = out.minText; lineBox(ctx, it, ctx.fixedTextSize(10f), 1.6f) }
        r.maxView?.let { it.text = out.maxText; lineBox(ctx, it, ctx.fixedTextSize(10f), 1.6f) }
        r.indicatorView?.let {
            it.text = out.indicator
            it.setTextColor(brightness(color ?: textColor, 0.75f))
            lineBox(ctx, it, 14f, 1.6f)
        }
        r.iconView?.setIcon(out.icon.replaceFirst("hass:", "mdi:"), iconColor)
        r.card.contentDescription = listOf(out.name, out.valueText).filter { it.isNotEmpty() }.joinToString(", ")
    }

    private fun setAnimating(on: Boolean) {
        if (on == animTicking) return
        animTicking = on
        ctx.main.removeCallbacks(animTick)
        if (on) ctx.main.postDelayed(animTick, ANIM_FRAME_MS)
    }

    private fun updateAnimation() {
        val hasActive = isAttachedToWindow && isShown && !paused && failure == null &&
            rows.any { it.card.visibility == VISIBLE && it.fill.isAnimating }
        val allow = hasActive && AnimatorScale.animating(ctx.context)
        for (r in rows) r.fill.setAnimationVisible(allow && r.card.visibility == VISIBLE)
        setAnimating(allow)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimation()
    }

    override fun onDetachedFromWindow() {
        setAnimating(false)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnimation()
    }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        updateAnimation()
    }

    override fun onCardFailed() {
        setAnimating(false)
    }

    companion object {
        /** Throttled frame interval for change animation (~12.5 fps): smooth on a 5 s sweep, low CPU cost on panels. */
        const val ANIM_FRAME_MS = 80L
        /** `filter: brightness(f)`: each channel scaled, alpha kept. */
        fun brightness(c: Int, f: Float): Int = Color.argb(
            Color.alpha(c), (Color.red(c) * f).roundToInt().coerceIn(0, 255),
            (Color.green(c) * f).roundToInt().coerceIn(0, 255), (Color.blue(c) * f).roundToInt().coerceIn(0, 255),
        )

        /** The tallest bar drawn, CSS px: far past any screen, and well inside a MeasureSpec at any density. */
        const val MAX_HEIGHT_CSS = 100_000f

        /** The bar's height, CSS px: 40 by default, a number or `Npx` as the compat rule lets through. */
        fun barHeightCss(raw: Any?): Float {
            if (!BarCardModel.Js.truthy(raw)) return 40f
            val v = if (raw is Number) raw.toFloat() else BarCardModel.Js.lit(raw).trim().removeSuffix("px").trim().toFloatOrNull() ?: 40f
            // A length the browser can't lay out at its size (1e40, a 40-digit `px`) is clamped, as a layout engine
            // clamps it; never NaN or Infinity, which would throw in roundToInt or overflow a MeasureSpec.
            return if (v.isNaN()) 40f else v.coerceIn(0f, MAX_HEIGHT_CSS)
        }
    }
}

/**
 * A bar-card bar: `bar-card-backgroundbar` (the color at `brightness(0.5)` and `opacity: 0.25`), optional
 * `bar-card-animationbar` (`brightness(0.75)`, sweeping ease-out between the bar edge and 100 % on change), and
 * `bar-card-currentbar` (horizontal `to right`, or vertical `to top` for `direction: up`), all clipped to the same
 * rounded corners with zero per-frame allocations.
 */
internal class BarFillView(context: Context, private val radiusPx: Float, val vertical: Boolean = false) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private val round = RoundClip(this)
    private val corners = CssCorners.of(radiusPx)

    /** `--bar-percent`; NaN or infinite draws no fill, as CSS drops the gradient. */
    var percent = 0.0
        private set

    /** `--bar-color`, or null where it doesn't resolve to a color (nothing is drawn, as with an invalid `background`). */
    var fillColor: Int? = null
        private set

    /** Active change-animation direction: +1 increase, -1 decrease, 0 off. */
    var animDirection = 0
        private set

    /** Animation cycle duration in ms (0 when disabled). */
    var animSpeedMs = 0L
        private set

    private var animStartMs = 0L
    private var animNowMs = 0L
    private var animVisible = false

    val isAnimating: Boolean get() = animDirection != 0 && animSpeedMs > 0L && fillColor != null && percent.isFinite()

    fun update(percent: Double, color: Int?, animDir: Int = 0, speedMs: Long = 0L, nowMs: Long = 0L) {
        val dirChanged = animDir != animDirection || speedMs != animSpeedMs
        val changed = percent != this.percent || color != fillColor || dirChanged
        if (!changed) return
        this.percent = percent
        fillColor = color
        if (dirChanged) {
            animDirection = animDir
            animSpeedMs = speedMs
            animStartMs = nowMs
            animNowMs = nowMs
        }
        invalidate()
    }

    fun setAnimationVisible(visible: Boolean) {
        if (animVisible == visible) return
        animVisible = visible
        invalidate()
    }

    fun advance(nowMs: Long) {
        if (nowMs == animNowMs) return
        animNowMs = nowMs
        invalidate()
    }

    /** Current eased animation progress in `[0, 1]` (exposed for unit tests). */
    internal fun currentAnimationEase(): Float {
        if (!isAnimating) return 0f
        val u = ((animNowMs - animStartMs).coerceAtLeast(0L) % animSpeedMs).toFloat() / animSpeedMs.toFloat()
        return cssEaseOut(u)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val color = fillColor ?: return
        if (w <= 0f || h <= 0f) return
        canvas.save()
        rect.set(0f, 0f, w, h)
        paint.color = BarCardView.brightness(color, 0.5f).let { Color.argb((Color.alpha(it) * 0.25f).roundToInt(), Color.red(it), Color.green(it), Color.blue(it)) }
        round.fill(canvas, corners, 1f, paint)
        val hasFill = percent.isFinite() && percent > 0.0
        val drawAnim = animVisible && isAnimating
        if (drawAnim) {
            val e = currentAnimationEase()
            val barFrac = (percent / 100.0).coerceIn(0.0, 1.0).toFloat()
            val animBase = BarCardView.brightness(color, 0.75f)
            val alphaFrac = if (animDirection > 0) 0.5f * (1f - e) else 0.5f * e
            paint.color = Color.argb((Color.alpha(animBase) * alphaFrac).roundToInt().coerceIn(0, 255), Color.red(animBase), Color.green(animBase), Color.blue(animBase))
            if (vertical) {
                val topFrac = if (animDirection > 0) (1f - barFrac) * (1f - e) else 0.01f + ((1f - barFrac) - 0.01f) * e
                rect.set(0f, h * topFrac.coerceIn(0f, 1f), w, h)
            } else {
                val edge = if (animDirection > 0) barFrac + (1f - barFrac) * e else 1f - (1f - barFrac) * e
                rect.set(0f, 0f, w * edge.coerceIn(0f, 1f), h)
            }
            canvas.drawRect(rect, paint)
        }
        if (hasFill) {
            paint.color = color
            val frac = (percent / 100.0).coerceAtMost(1.0).toFloat()
            if (vertical) rect.set(0f, h * (1f - frac), w, h)
            else rect.set(0f, 0f, w * frac, h)
            canvas.drawRect(rect, paint)
        }
        canvas.restore()
    }

    companion object {
        /** CSS `ease-out` (`cubic-bezier(0, 0, 0.58, 1)`), 4 Newton iterations, allocation-free. */
        internal fun cssEaseOut(x: Float): Float {
            if (x <= 0f) return 0f
            if (x >= 1f) return 1f
            // x(t) = 3*(1-t)*t^2*0.58 + t^3 = 1.74*t^2 - 0.74*t^3; dx/dt = 3.48*t - 2.22*t^2
            var t = x
            repeat(4) {
                val fx = (1.74f - 0.74f * t) * t * t - x
                val df = (3.48f - 2.22f * t) * t
                if (df > 1e-5f) t = (t - fx / df).coerceIn(0f, 1f)
            }
            return (3f - 2f * t) * t * t
        }
    }
}

internal object BarCardSpec : CardSpec(
    type = "custom:bar-card",
    build = { BarCardView(ctx, card) },
    // getCardSize (bar-card.ts l. 559-567): the rows plus one, or the bars' height in 50 px units per row plus one.
    masonry = MasonrySize.Live { BarCardModel(raw).cardSize() },
    // `ha-card { height: 100% }` (styles.ts).
    fullHeight = true,
    // `height: ${barHeight}` with `px` added to a number only: text without a unit isn't a CSS height, and the bar
    // then stretches to its row, which Vitro doesn't draw.
    optionCheck = {
        val items = listOf(raw) + ((raw.opt("entities") as? org.json.JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? JSONObject } } ?: emptyList())
        if (items.any { (it.opt("height") as? String)?.trim()?.endsWith("px") == false }) reasons += "bar-card's `height` as text without `px` isn't a CSS height"
    },
)
