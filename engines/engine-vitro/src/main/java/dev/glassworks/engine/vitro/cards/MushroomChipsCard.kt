/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.holds
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
import dev.glassworks.engine.vitro.ui.SpillsPastEdges
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.showRelativeOr
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.HaWeatherSvg
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import java.util.Locale
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.FollowsViewport

/**
 * Native Tier 2 fast-path for `custom:mushroom-chips-card`: entity, template, weather, light, alarm-control-panel, action,
 * menu, back and spacer chips. Template chips render `content`, `icon` and `icon_color` live through `render_template`;
 * `conditional` chips (`conditions` + `chip`) show and hide with the entities they reference. Like Mushroom, a
 * chip's own `visibility` is ignored; its `card_mod` sets its own `--chip-*` variables ([chipStyle]). The card is Mushroom's bare `ha-card` around a wrapping flex
 * row (`gap: --chip-spacing`, `alignment` start / end / center / justify); each chip follows [ChipStyle]. Mushroom
 * makes `alignment` a class (`align-<value>`) that only end, center and justify style, so any other value is start.
 */
class MushroomChipsCardView(private val ctx: VitroCardContext, config: CardConfig) : ViewGroup(ctx.context), SpillsPastEdges, FollowsViewport, ExactHeight, LaysOutFromOriginY {
    private val subscriptions = ArrayList<() -> Unit>()

    /** Every subscription as a way to make it again: a view that is detached and attached again listens again. */
    private val binders = ArrayList<() -> (() -> Unit)>()

    private val screenRefreshes = ArrayList<() -> Unit>()

    /** Conditional chips whose rules read the clock or the user: re-checked on a timer while attached. */
    private val timedRefreshes = ArrayList<() -> Unit>()

    /** The chips' conditions with `time` rules: the next check also comes just after their next bound. */
    private val timedConditions = ArrayList<VisibilityCondition>()

    /**
     * Re-checks [timedRefreshes] while the card is shown. Hidden (a cached view behind another, HA's frontend in front,
     * the screen off) it waits, and as it shows the chips are checked at once if a check came due meanwhile, before
     * they draw ([onVisibilityChanged]). Guarded ([runGuarded]): a rule that throws shows the error card and ends the
     * tick, never the app.
     */
    private val timedTick: PausableTimer = PausableTimer(ctx.main) {
        if (runGuarded("tick") { timedRefreshes.forEach { it() } }) timedTick.schedule(nextTimedCheck())
    }

    /** Whether the next timed check is posted (tests: nothing is while the card isn't shown). */
    internal val timedTickPosted: Boolean get() = timedTick.isPosted

    internal fun pulseForTests(chip: View): MushroomPulse? = (chip as? ChipView)?.pulse

    private fun nextTimedCheck(): Long =
        minOf(TIMED_CHECK_MS, VisibilityCondition.msUntilNextTimeBound(timedConditions) ?: TIMED_CHECK_MS)

    private fun bind(binder: () -> (() -> Unit)) {
        binders += binder
        subscriptions += binder()
    }

    /** The chips card's own variables, and the style every chip without `--chip-*` variables of its own takes. */
    private val cardOwnVars = ownVars(ctx, config)
    private val style = ChipStyle.resolve(ctx, cardOwnVars)

    /**
     * [c]'s style. card-mod applies a chip's own `card_mod` to the chip's `ha-card` (its `ha-card` patch finds the
     * chip's config by walking up from the card, card-mod 4.2.1), and Mushroom's chip reads its `--chip-*` variables
     * there (chip.ts), so the ones a chip sets override the card's for that chip alone. `--chip-spacing` is the row's
     * gap, read on the chips card, and `--mush-chip-*` and the text color resolve on the chips card and on the chip's
     * host, outside its `ha-card`: those stay the card's.
     */
    private fun chipStyle(c: JSONObject): ChipStyle {
        val mod = c.optJSONObject("card_mod") ?: return style
        val outer = (if (ctx.cardVars.isEmpty()) ctx.theme.vars else ctx.theme.vars + ctx.cardVars) + cardOwnVars
        val own = ThemeResolver.parseCardMod(mod, outer, ctx.theme).customProperties
            .filterKeys { it.startsWith("chip-") && it != "chip-spacing" }
        return if (own.isEmpty()) style else ChipStyle.resolve(ctx, cardOwnVars + own)
    }
    private val alignment = config.raw.optString("alignment")
    /** A chip length in device px, rounded. */
    private fun chipPx(v: Float): Int = Math.round(v * ctx.dp)

    /**
     * `gap: --chip-spacing` in fractional device px. GeckoView lays the row out at fractional px and snaps each chip's
     * edges to device pixels, so chips sit at their exact offsets ([onLayout]); rounding each piece made every chip
     * a pixel or two wider than HA's, adding up along a row until it wrapped earlier.
     */
    private val spacingF = style.spacing * ctx.dp
    private val spacers = HashSet<View>()

    /** The paddings over and under the rows, uncut, device px. */
    private var padF = 0f to 0f

    /** The rows, their gaps and the paddings, uncut (#3493): two rows of chips on a phone lost 1 to 2 px. */
    override var exactHeightPx = Float.NaN
        private set

    /**
     * Chips hidden because their entity doesn't exist ([buildChip]), and conditional chips whose conditions fail.
     * Declared before `init`, whose chips render first.
     */
    private val missingChips = HashSet<View>()
    private val conditionHiddenChips = HashSet<View>()

    init {
        // Bound from the build: a view dropped without ever being attached (never detached) ends them then.
        endOnDrop {
            subscriptions.forEach { runCatching { it() } }
            subscriptions.clear()
        }
        // card_mod's padding on the chips card's `ha-card` (Mushroom's own is none).
        ThemeResolver.cardStyleForLayout(config.raw, ctx.theme.vars, ctx.theme).paddingInsets?.let { p ->
            setPadding(ctx.px(p.left), ctx.px(p.top), ctx.px(p.right), ctx.px(p.bottom))
            padF = p.top * ctx.dp to p.bottom * ctx.dp
        }
        val chips = config.raw.optJSONArray("chips")
        if (chips != null) {
            for (i in 0 until chips.length()) chips.optJSONObject(i)?.let(::addChip)
        }
    }

    /**
     * The card's own custom properties, with `var()` resolved against the theme, the enclosing cards' variables
     * and the card's other declarations (a second pass, so `--a: var(--b)` on the same card works).
     */
    private fun ownVars(ctx: VitroCardContext, config: CardConfig): Map<String, String> {
        // The same scopes as `theme + card vars` and `+ its own`, reusing a map when there's nothing to add, so a
        // parse already made (by the card's surface, or the first pass) is reused.
        val outer = if (ctx.cardVars.isEmpty()) ctx.theme.vars else ctx.theme.vars + ctx.cardVars
        val first = ThemeResolver.cardStyleForLayout(config.raw, outer, ctx.theme).customProperties
        return if (first.isEmpty()) first else ThemeResolver.cardStyleForLayout(config.raw, outer + first, ctx.theme).customProperties
    }

    /**
     * Shows [chip] unless its entity is missing or its conditions fail. A conditional chip that fails is hidden
     * (`display: none`) and leaves the row. A chip whose entity doesn't exist renders `nothing` but its element stays
     * a flex item, as wide and tall as nothing, so the row's `gap` still falls on both sides of it: the next chip
     * starts 8 px in (t-mushroom-chips-added-to-removed, in GeckoView and Chromium alike). It's laid out at 0 x 0.
     */
    private fun syncChipVisibility(chip: View) {
        val v = when (chip) {
            in conditionHiddenChips -> GONE
            in missingChips -> INVISIBLE
            else -> VISIBLE
        }
        if (chip.visibility != v) {
            chip.visibility = v
            requestLayout()
        }
    }

    private fun addChip(c: JSONObject) {
        val conditional = c.optString("type") == "conditional"
        val inner = if (conditional) c.optJSONObject("chip") ?: return else c
        val conditions = if (conditional) VisibilityCondition.parseList(c.optJSONArray("conditions")) else emptyList()
        val view = if (inner.optString("type") == "spacer") {
            View(ctx.context).also { spacers += it; addView(it, LayoutParams(0, 1)) }
        } else {
            buildChip(inner).also { addView(it, LayoutParams(WRAP_CONTENT, WRAP_CONTENT)) }
        }
        if (conditions.isEmpty()) return
        fun refresh() {
            if (ctx.holds(conditions)) conditionHiddenChips -= view else conditionHiddenChips += view
            syncChipVisibility(view)
        }
        refresh()
        val ids = LinkedHashSet<String>()
        conditions.forEach { it.referencedEntities(ids) }
        ids.forEach { id ->
            bind {
                refresh()
                ctx.store.subscribe(id) { ctx.main.post { refresh() } }
            }
        }
        if (conditions.any { it.dependsOnScreen() }) screenRefreshes += ::refresh
        if (conditions.any { it.dependsOnTime() || it.dependsOnUser() }) timedRefreshes += ::refresh
        conditions.filterTo(timedConditions) { it.dependsOnTime() }
    }

    /** A child's flex main size in fractional device px: a chip's exact width ([ChipView.exactWidth]), a spacer's 0. */
    private fun widthOf(v: View): Float = when {
        v in spacers || v in missingChips -> 0f
        v is ChipView -> v.exactWidth
        else -> v.measuredWidth.toFloat()
    }

    private fun heightOf(v: View): Float = if (v in spacers || v in missingChips) 0f else (v as? ChipView)?.exactHeight ?: v.measuredHeight.toFloat()

    /** The visible children split into flex lines, as `flex-wrap: wrap` breaks them for [innerWidth]. */
    private fun lines(innerWidth: Float): List<List<View>> {
        val out = ArrayList<List<View>>()
        var line = ArrayList<View>()
        var used = 0f
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            val w = widthOf(v)
            val need = if (line.isEmpty()) w else used + spacingF + w
            if (line.isNotEmpty() && need > innerWidth + FIT_SLACK) {
                out += line; line = ArrayList(); used = w
            } else {
                used = need
            }
            line += v
        }
        if (line.isNotEmpty()) out += line
        return out
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val unbounded = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
        val innerPx = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val inner = if (unbounded) Float.MAX_VALUE else innerPx.toFloat()
        val childSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            if (v in spacers) {
                v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1, MeasureSpec.EXACTLY))
                continue
            }
            if (v in missingChips) {
                v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY))
                continue
            }
            if (v !is ChipView) {
                v.measure(childSpec, childSpec)
                continue
            }
            // flex-shrink: 1: a chip wider than the whole row shrinks to it and its label wraps (Mushroom's chip has no
            // `white-space: nowrap`), as HA draws a long weather chip in a narrow column. The row sets the width it
            // lays the chip out at, so a measurement Android serves from its cache can't leave a stale one behind.
            val natural = v.naturalWidth()
            val over = !unbounded && natural > inner + FIT_SLACK
            v.wraps = over
            v.exactWidth = if (over) innerPx.toFloat() else natural
            v.measure(if (over) MeasureSpec.makeMeasureSpec(innerPx, MeasureSpec.AT_MOST) else childSpec, childSpec)
        }
        val ls = lines(inner)
        var h = 0f
        var maxW = 0f
        ls.forEachIndexed { i, line ->
            if (i > 0) h += spacingF
            h += line.maxOf(::heightOf)
            maxW = maxOf(maxW, line.fold(0f) { sum, v -> sum + widthOf(v) } + spacingF * (line.size - 1))
        }
        val w = if (unbounded) Math.round(maxW) + paddingLeft + paddingRight else width
        exactHeightPx = padF.first + h + padF.second
        setMeasuredDimension(w, resolveSize(Math.round(exactHeightPx), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = layOutFromOriginY()

    override fun layOutFromOriginY() {
        val fy = ExactOrigin.ofY(this)
        val inner = (width - paddingLeft - paddingRight).coerceAtLeast(0).toFloat()
        val rtl = pageRtl(this)
        var y = padF.first
        for (line in lines(inner)) {
            val lineH = line.maxOf(::heightOf)
            val content = line.fold(0f) { sum, v -> sum + widthOf(v) } + spacingF * (line.size - 1)
            val free = (inner - content).coerceAtLeast(0f)
            val nSpacers = line.count { it in spacers }
            // Spacer chips grow (flex-grow: 1) and take the free space; otherwise `justify-content` places the line.
            var x = when {
                nSpacers > 0 -> 0f
                alignment == "end" -> free
                alignment == "center" -> free / 2f
                else -> 0f
            }
            val between = if (nSpacers == 0 && alignment == "justify" && line.size > 1) free / (line.size - 1) else 0f
            val top = ExactOrigin.snap(fy, y.toDouble())
            for (v in line) {
                val w = if (v in spacers) free / nSpacers else widthOf(v)
                // Both edges snapped to the device pixel they fall on, as GeckoView snaps a box laid out at fractions.
                val start = if (rtl) paddingLeft + inner - x - w else paddingLeft + x
                // align-items: flex-start: chips sit at the top of the line.
                v.layout(Math.round(start), top, Math.round(start + w), if (v in spacers) top + 1 else ExactOrigin.snap(fy, (y + heightOf(v)).toDouble()))
                x += w + spacingF + between
            }
            y += lineH + spacingF
        }
    }

    /** The entity, light and alarm chips' `computeEntityName`: the chip's own `name`, else the entity's. */
    private fun chipEntityName(c: JSONObject, s: EntityState): String =
        HaEntityName.format(c.opt("name"), s.entityId, s.friendlyName) ?: s.displayName

    /** An icon-only chip's name: its own or its entity's, else what HA calls its back and menu buttons, else its type. */
    private fun chipName(c: JSONObject, type: String, eid: String?): String =
        eid?.let { ctx.store[it]?.let { s -> chipEntityName(c, s).ifBlank { s.displayName } } ?: it }
            ?: c.text("name")
            ?: when (type) {
                "back" -> HaText.ui("ui.common.back").ifBlank { null }
                "menu" -> HaText.ui("ui.sidebar.sidebar_toggle").ifBlank { null }
                else -> null
            }
            ?: type.replaceFirstChar { it.titlecase(Locale.ROOT) }

    /**
     * One chip: Mushroom's `ha-card` in `mushroom-chip`, laid out as GeckoView, the web engine panels run, lays it out
     * (the device run measures it). `box-sizing: content-box` puts the border outside `--chip-height`, and GeckoView
     * snaps a border's width down to whole device pixels before layout: at 1.5x a 1 px border is 1 device px on each
     * side, so the chip is 54 + 2 = 56 px (37.33 CSS px). Its width is the sum of its parts at fractional px (borders,
     * `--chip-padding`, the icon, the 0.15em gap and the label's advance), and [MushroomChipsCardView.onLayout] snaps
     * its edges. Chromium keeps the 1 px in layout (38 CSS px, 57 device px), which is what Vitro drew before.
     *
     * The background fills the whole border box under the border (CSS's `background-clip: border-box`), and the
     * border is drawn over it: a stroke inset by half its width over a fill inset the same way left the border's
     * pixels half over the page, a darker ring than HA's.
     */
    private inner class ChipView(val border: Int, radiusPx: Float, private val st: ChipStyle) : MirrorLinearLayout(ctx.context) {
        val icon = MdiIconView(ctx.context)

        /** The alarm chip's; made with the first state that has it pulse. */
        var pulse: MushroomPulse? = null
        val label = TextView(ctx.context)

        /** The chip's width in fractional device px, as the row lays it out (after any shrink). Set by the row. */
        var exactWidth = 0f

        /**
         * The chip's content width in fractional device px: borders, `--chip-padding`, the icon, the 0.15em gap and the
         * label's advance, at least `min-width`. Worked out from the chip's state alone, never from a measurement.
         */
        fun naturalWidth(): Float {
            val dp = ctx.dp
            val hasIcon = icon.visibility != GONE
            val hasLabel = label.visibility != GONE
            val gap = if (hasIcon && hasLabel) st.height * 0.15f * dp else 0f
            val text = if (hasLabel) android.text.Layout.getDesiredWidth(label.text, label.paint) else 0f
            return maxOf(
                2 * border + 2 * st.paddingX * dp + (if (hasIcon) st.iconSize * dp else 0f) + gap + text,
                minimumWidth.toFloat(),
            )
        }

        /**
         * True while the row shrinks this chip ([MushroomChipsCardView.onMeasure]), so its label may wrap: `line-height:
         * 1` puts its lines a font size apart. A label on one line keeps its own box, which HA centers the same way.
         * Set by the row, not in [onMeasure], which measures a shrinking chip twice a pass.
         */
        var wraps = false
            set(value) {
                if (field == value) return
                field = value
                val fm = label.paint.fontMetricsInt
                label.setLineSpacing(if (value) label.textSize - (fm.descent - fm.ascent) else 0f, 1f)
            }

        private val outerHeight = chipPx(st.height) + 2 * border
        val exactHeight = st.height * ctx.dp + 2 * border
        private val stroke: GradientDrawable? = if (border > 0) {
            GradientDrawable().apply {
                cornerRadius = radiusPx
                setColor(Color.TRANSPARENT)
                setStroke(border, st.borderColor)
            }
        } else {
            null
        }

        init {
            orientation = HORIZONTAL
            // The chip's flex row starts its content at the left (`.content` is no wider than what it holds), which
            // also puts a chip narrower than its min-width's content at the start, as HA does.
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            background = GradientDrawable().apply {
                cornerRadius = radiusPx
                setColor(st.background)
            }
            setWillNotDraw(stroke == null)
            // min-width: var(--chip-height), content-box.
            minimumHeight = outerHeight
            minimumWidth = outerHeight
            setPadding(chipPx(st.paddingX) + border, border, chipPx(st.paddingX) + border, border)
            // The label's advance can pass the rounded padding by a pixel: the chip's own width is the exact one.
            clipToPadding = false
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            val rowH = height - paddingTop - paddingBottom
            // align-items: center puts the 27 px icon 13.5 px down the 54 px row, and GeckoView draws it from the
            // pixel that rounds to (14); LinearLayout's centering floors it (13), a pixel high.
            if (icon.visibility != GONE) {
                val top = paddingTop + Math.round((rowH - icon.measuredHeight) / 2f)
                icon.offsetTopAndBottom(top - icon.top)
            }
            if (label.visibility != GONE && label.layout != null) {
                val baseline = labelBaseline(rowH, label.lineCount)
                label.offsetTopAndBottom(baseline - (label.top + label.baseline))
            }
        }

        /**
         * Where GeckoView draws the label's first baseline, from the chip's top. Mushroom's label is a span with
         * `line-height: 1` (chip.ts 100–105) in `.content`'s `align-items: center` row (79–87), so its lines are one
         * font size tall each and centered in the row at fractional px; each line's baseline is its half-leading plus
         * the font's ascent down, and GeckoView draws text from the baseline rounded to a device pixel. At 1.5x the
         * 16.2 px Roboto line's baseline is 1 + 27 + (15.03 - 3.96) / 2 = 33.54 px down, so 34. Android centers the
         * TextView's whole-pixel font box (ascent 15, descent 4) and floors it: 33, the label a pixel high.
         */
        private fun labelBaseline(rowH: Int, lines: Int): Int {
            val fm = label.paint.fontMetrics
            val ascent = -fm.ascent
            val lineH = label.textSize
            val firstLineTop = paddingTop + (rowH - lines.coerceAtLeast(1) * lineH) / 2f
            return Math.round(firstLineTop + (lineH - (ascent + fm.descent)) / 2f + ascent)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            stroke?.setBounds(0, 0, width, height)
            stroke?.draw(canvas)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val natural = naturalWidth()
            val size = MeasureSpec.getSize(widthMeasureSpec)
            val shrink = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && natural > size
            val width = if (shrink) size.toFloat() else natural
            val inner = if (shrink) MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            super.onMeasure(inner, MeasureSpec.makeMeasureSpec(outerHeight, MeasureSpec.EXACTLY))
            // height: var(--chip-height): a label of more lines than fit overflows it, as HA's does. Nothing between the
            // label and the page clips it (the chip's ha-card and the chips card have no `overflow: hidden`), so
            // GeckoView draws the lines past the chip, above and below it, centered on the row.
            setMeasuredDimension(Math.round(width), outerHeight)
            val rowH = outerHeight - paddingTop - paddingBottom
            // The label's own box, not its lines times the font size: lines that fill the row exactly still have the
            // last one's descent and the first one's accents past it.
            if (label.visibility != GONE && label.measuredHeight > rowH) spill.spill() else spill.unspill()
        }

        /** The label's lines run past the chip ([onMeasure]). */
        private val spill = CardSpill(this)

        /**
         * The label takes the height of all its lines. LinearLayout would give it the chip's row at most, and a TextView
         * cut to its box leaves out the lines that don't fit, where HA's label overflows the chip.
         */
        override fun measureChildWithMargins(child: View, widthSpec: Int, widthUsed: Int, heightSpec: Int, heightUsed: Int) {
            val h = if (child === label) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else heightSpec
            super.measureChildWithMargins(child, widthSpec, widthUsed, h, heightUsed)
        }

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            pulse?.sync()
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            pulse?.sync()
        }
    }

    private fun buildChip(c: JSONObject): LinearLayout {
        val type = c.optString("type", "entity")
        val eid = c.truthyText("entity")
        val st = chipStyle(c)
        // GeckoView snaps a border width down to whole device pixels, never under one ([ChipView]).
        val border = if (st.borderWidth > 0f) (st.borderWidth * ctx.dp).toInt().coerceAtLeast(1) else 0
        val radiusPx = ctx.dp * st.radius
        val chip = ChipView(border, radiusPx, st).apply {
            isClickable = true
            applyHaRipple(this, radiusPx, ctx.theme.dark)
        }
        val icon = chip.icon
        val label = chip.label.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, st.fontSize * ctx.dp * ctx.theme.fontScale)
            setTextColor(st.textColor)
            cssTypeface = MdFonts.typeface(ctx.context, st.fontWeight, false, null, st.fontSize)
            includeFontPadding = false
            transformationMethod = PageParagraph
        }
        val iconSize = chipPx(st.iconSize)
        // ::slotted(*:not(:last-child)) { margin-right: 0.15em }: the gap after the icon when a label follows.
        val iconLp = LinearLayout.LayoutParams(iconSize, iconSize)
        chip.addView(icon, iconLp)
        chip.addView(label, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        fun syncGap() {
            // An icon kept INVISIBLE (the weather chip's empty picture) keeps its box, and the gap after it, as the
            // empty <svg> does in the chip's flex row.
            iconLp.marginEnd = if (label.visibility == VISIBLE && icon.visibility != GONE) chipPx(st.height * 0.15f) else 0
            icon.layoutParams = iconLp
        }
        fun setLabel(raw: String) {
            // white-space: normal: HA's span folds runs of spaces, tabs and newlines into one space (a template's
            // "Temperature\nHumidity" reads on one line), and only a chip the row shrinks wraps. No-break spaces stay.
            val text = raw.replace(CSS_WHITESPACE, " ").trim(' ')
            label.text = text
            label.visibility = if (text.isEmpty()) GONE else VISIBLE
            // A chip with an icon alone is named for TalkBack after its entity, or what it does.
            chip.contentDescription = if (text.isEmpty()) chipName(c, type, eid) else null
            syncGap()
        }

        val actions = MushroomActions.ofChip(type, c)
        if (type == "back" || type == "menu") {
            // back-chip.ts and menu-chip.ts bind a tap of their own and read no action; a long press is a tap.
            chip.setGuardedClickListener { ctx.session.page?.let { if (type == "back") it.back() else it.toggleMenu() } }
        } else {
            chip.setGuardedClickListener { ctx.performAction(actions.tap, eid) }
            chip.bindHoldAction(ctx, actions.hold, eid)
            chip.bindDoubleTapAction(ctx, actions.doubleTap, eid)
        }
        val staticColor = c.text("icon_color")?.takeUnless(::isTemplate)?.let { mushroomRgbColor(ctx, it) }

        when (type) {
            "template" -> {
                var iconName = ""
                var iconColor: Int? = null
                fun paintIcon() {
                    icon.setIcon(iconName, iconColor ?: st.textColor)
                    icon.picture = ctx.mushroomWeatherIcon(iconName)
                    icon.visibility = when {
                        iconName.isBlank() -> GONE
                        // ha-state-icon keeps its flex slot for a bare name without a weather picture.
                        icon.picture == null && ':' !in iconName -> INVISIBLE
                        else -> VISIBLE
                    }
                    syncGap()
                }
                bindChipField(c, "content") { setLabel(it) }
                bindChipField(c, "icon") { iconName = it; paintIcon() }
                bindChipField(c, "icon_color") { iconColor = it.takeIf { s -> s.isNotBlank() }?.let { s -> mushroomRgbColor(ctx, s) }; paintIcon() }
            }
            "back", "menu", "action" -> {
                val fallback = when (type) {
                    "back" -> "mdi:arrow-left"
                    "menu" -> "mdi:menu"
                    else -> "mdi:flash"
                }
                icon.setIcon(c.text("icon") ?: fallback, staticColor ?: st.textColor)
                setLabel("")
            }
            else -> if (eid != null) {
                // entity-chip.ts uses content_info ?? "state". An explicit "" selects no label.
                val info = c.nullishText("content_info") ?: "state"
                val render: (EntityState?) -> Unit = render@{ s ->
                    // Mushroom renders an empty flex item whenever hass.states[eid] is absent, even before
                    // the first snapshot. Keep the subscription so the chip appears when its state arrives.
                    if (s == null) missingChips += chip else missingChips -= chip
                    syncChipVisibility(chip)
                    if (s == null) return@render
                    if (type == "weather") {
                        // Mushroom's weather chip: its copy of HA's weather picture (night variant), then the
                        // conditions and the temperature, each only when asked for, joined by " ⸱ ".
                        icon.setIcon(MdiIcons.weatherIcon(s.state), staticColor ?: ctx.theme.stateIconColor)
                        val picture = HaWeatherSvg.forCondition(s.state, night = true, vars = ctx.theme.vars, mushroom = true)
                        icon.picture = picture
                        // weather-chip.ts draws `getWeatherStateSVG(state)` alone: for a state with no picture
                        // (unavailable, unknown) that's an empty <svg>, which keeps its box but draws nothing.
                        icon.visibility = if (picture == null) INVISIBLE else VISIBLE
                        setLabel(weatherChipLabel(c, s))
                    } else {
                        // Mushroom's entity chip: `ha-state-icon.active { color: var(--color) }`, where `--color` is
                        // only its `icon_color`; otherwise the icon takes the chip's text color (--primary-text-color),
                        // whatever the state (a person at home, a light that is on: parity case mushroom-chips-person).
                        // The light and alarm chips have colors of their own (light-chip.ts, alarm-control-panel-chip.ts).
                        val tint = when (type) {
                            "light" -> if (!mushroomActive(s)) null else
                                s.mushroomOwnColor()?.takeIf { c.optBoolean("use_light_color") } ?: mushroomLightColor(ctx)
                            "alarm-control-panel" -> {
                                val pulses = mushroomAlarmPulses(s.state)
                                if (pulses && chip.pulse == null) chip.pulse = MushroomPulse(icon)
                                chip.pulse?.on = pulses
                                mushroomAlarmColor(ctx, s.state)
                            }
                            else -> staticColor?.takeIf { mushroomActive(s) }
                        } ?: ctx.theme.primaryTextColor
                        icon.setIcon(MdiIcons.resolveIconName(c.text("icon"), s), tint)
                        // Its `state` info draws a timestamp sensor's, a scene's or a button's state relative.
                        val relative = when (info) {
                            "state" -> TimestampText.MUSHROOM
                            "last-changed" -> TimestampText.LAST_CHANGED
                            "last-updated" -> TimestampText.LAST_UPDATED
                            else -> null
                        }
                        setLabel(
                            relative?.invoke(s, ctx.now()) ?: when (info) {
                                "name" -> chipEntityName(c, s)
                                "state" -> s.plainState()
                                else -> ""
                            },
                        )
                        if (relative != null) ctx.showRelativeOr(label, s, label.text.toString(), relative)
                    }
                }
                bind {
                    render(ctx.store[eid])
                    // A queued update can outlive this subscription and run after the chip reattaches.
                    ctx.store.subscribe(eid) { ctx.main.post { render(ctx.store[eid]) } }
                }
            } else if (type in ENTITY_CHIPS) {
                // The same chips with no `entity` at all: `render()` returns `nothing` before it reads one (entity-chip.ts
                // 68, weather-chip.ts 57, light-chip.ts and alarm-control-panel-chip.ts 69), so the element is an empty
                // flex item, as for an entity that doesn't exist (s-chip-entity-entity-unset, s-chip-weather-entity-unset).
                missingChips += chip
                syncChipVisibility(chip)
            } else {
                icon.setIcon(if (c.isNull("icon")) "mdi:home" else c.optString("icon", "mdi:home"), staticColor ?: ctx.theme.primaryColor)
                setLabel(c.optString("content", "").takeUnless(::isTemplate).orEmpty())
            }
        }
        return chip
    }

    /** Applies a chip field now when static, or every time HA re-renders it when it is a template. */
    private fun bindChipField(c: JSONObject, key: String, apply: (String) -> Unit) {
        // A key left empty in YAML (JSON null) is no value, not the text "null" (#1659).
        val raw = if (c.isNull(key)) "" else c.optString(key, "")
        if (isTemplate(raw)) {
            apply("")
            bind { ctx.subscribeMushroomField(raw, c) { apply(it.trim()) } }
        } else {
            apply(raw)
        }
    }

    private fun refreshScreenConditions() {
        if (screenRefreshes.isNotEmpty()) runGuarded("resize") { screenRefreshes.forEach { it() } }
    }

    override fun viewportChanged() = refreshScreenConditions()

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshScreenConditions()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshScreenConditions()
        if (subscriptions.isEmpty()) binders.forEach { subscriptions += it() }
        if (timedRefreshes.isNotEmpty()) {
            timedTick.setPaused(!isShown)
            timedRefreshes.forEach { it() }
            timedTick.schedule(nextTimedCheck())
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow && timedRefreshes.isNotEmpty()) timedTick.setPaused(!isShown)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        timedTick.cancel()
        subscriptions.forEach { runCatching { it() } }
        subscriptions.clear()
    }

    private companion object {
        /** How often a time- or user-gated chip re-checks; the user arrives after the first render. */
        const val TIMED_CHECK_MS = 15_000L

        /** How far past the row a run of chips may reach and still fit: GeckoView's layout unit, 1/60 CSS px. */
        const val FIT_SLACK = 0.02f

        /** CSS's white space, which `white-space: normal` collapses: space, tab, line feed, carriage return, form feed. */
        val CSS_WHITESPACE = Regex("[ \t\n\r\u000C]+")

        /** Mushroom's chips that render `nothing` without an `entity` (the default `type` is `entity`). */
        val ENTITY_CHIPS = setOf("entity", "weather", "light", "alarm-control-panel")
    }
}

/**
 * Mushroom's weather chip label: HA's state display when `show_conditions`, then the temperature attribute as HA's
 * `formatEntityAttributeValue` writes it when `show_temperature` (both off by default), joined by " ⸱ ".
 */
internal fun weatherChipLabel(c: JSONObject, s: EntityState?): String {
    if (s == null) return ""
    val parts = ArrayList<String>(2)
    if (c.optBoolean("show_conditions", false)) parts += s.plainState()
    if (c.optBoolean("show_temperature", false)) {
        val raw = s.attributes["temperature"]
        val v = (raw as? Number)?.toDouble() ?: raw?.toString()?.toDoubleOrNull()
        val unit = s.attributes["temperature_unit"]?.toString().orEmpty()
        when {
            v != null -> parts += HaDisplay.formatValue(v, 3) + when (unit) { "" -> ""; "%", "°" -> unit; else -> " $unit" }
            raw != null -> parts += raw.toString()
            // formatEntityAttributeValue of a missing attribute: HA's "Unknown".
            else -> parts += HaText.ui("state.default.unknown").ifEmpty { "Unknown" }
        }
    }
    return parts.joinToString(" \u2E31 ")
}

/**
 * Mushroom's chip variables for one chips card, in CSS px: `--chip-height` (36), `--chip-padding` (`0 0.25em`),
 * `--chip-icon-size` (0.5em), `--chip-font-size` (0.3em), `--chip-font-weight` (bold), `--chip-spacing` (8),
 * `--chip-border-radius` (19), `--chip-background`, `--chip-border-width` / `-color` (the card's) and the text and
 * icon color (`--primary-text-color`). Each is read from the card's own and inherited `card_mod` variables, then
 * the theme, then the theme's `--mush-chip-*`, then Mushroom's default; `em` is the chip height, as Mushroom sets
 * `font-size: var(--chip-height)` on the chip.
 */
internal class ChipStyle(
    val height: Float,
    val paddingX: Float,
    val iconSize: Float,
    val fontSize: Float,
    val fontWeight: Int,
    val spacing: Float,
    val radius: Float,
    val background: Int,
    val borderWidth: Float,
    val borderColor: Int,
    val textColor: Int,
) {
    companion object {
        private val CHIP_LENGTH = Regex("""^(-?[\d.]+)(px|em|rem)?$""")
        private val CHIP_SPACES = Regex("""\s+""")

        fun resolve(ctx: VitroCardContext, own: Map<String, String>): ChipStyle {
            val theme = ctx.theme
            val vars = theme.vars + ctx.cardVars + own
            fun raw(name: String): String? = (vars["chip-$name"] ?: vars["mush-chip-$name"])
                ?.let { ThemeResolver.resolveValue(it, vars, 0) }?.trim()?.takeIf { it.isNotEmpty() }
            fun len(v: String?, em: Float): Float? {
                val m = CHIP_LENGTH.find(v?.trim().orEmpty()) ?: return null
                val n = m.groupValues[1].toFloatOrNull() ?: return null
                return when (m.groupValues[2]) { "em" -> n * em; "rem" -> n * 16f; else -> n }
            }
            fun color(v: String?): Int? {
                val s = v?.trim()?.lowercase(Locale.ROOT) ?: return null
                return if (s == "none" || s == "transparent") 0 else ThemeResolver.parseColor(s)
            }
            fun varColor(vararg names: String): Int? =
                names.firstNotNullOfOrNull { n -> vars[n]?.let { color(ThemeResolver.resolveValue(it, vars, 0)) } }
            val h = len(raw("height"), 16f) ?: 36f
            val pad = raw("padding")?.split(CHIP_SPACES)?.let { p -> len(p.getOrNull(1) ?: p[0], h) } ?: (0.25f * h)
            val weight = when (val w = raw("font-weight")?.lowercase(Locale.ROOT)) {
                null, "bold" -> 700
                "normal" -> 400
                else -> w.toIntOrNull()?.coerceIn(100, 900) ?: 700
            }
            val text = varColor("primary-text-color") ?: theme.primaryTextColor
            return ChipStyle(
                height = h,
                paddingX = pad,
                iconSize = len(raw("icon-size"), h) ?: (0.5f * h),
                fontSize = len(raw("font-size"), h) ?: (0.3f * h),
                fontWeight = weight,
                spacing = len(raw("spacing"), h) ?: 8f,
                radius = len(raw("border-radius"), h) ?: 19f,
                background = color(raw("background")) ?: varColor("ha-card-background", "card-background-color") ?: theme.cardBackgroundColor,
                borderWidth = len(raw("border-width"), h) ?: vars["ha-card-border-width"]?.let { len(ThemeResolver.resolveValue(it, vars, 0), h) } ?: theme.cardBorderWidthDp,
                borderColor = color(raw("border-color")) ?: varColor("ha-card-border-color", "divider-color") ?: theme.cardBorderColor,
                textColor = text,
            )
        }
    }
}

internal object MushroomChipsCardSpec : CardSpec(
    type = "custom:mushroom-chips-card",
    build = { MushroomChipsCardView(ctx, card) },
)
