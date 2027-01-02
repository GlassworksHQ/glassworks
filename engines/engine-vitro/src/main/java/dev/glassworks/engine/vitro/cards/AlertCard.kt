/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.graphics.Color
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.SlotHeightFrame
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.isPanelCard
import dev.glassworks.engine.vitro.ui.setGuardedClickListener

/**
 * HA 2026's `alert` card (`hui-alert-card`): a tile for an alarm panel, binary sensor, cover or lock. While the entity
 * is in its alert state (triggered, on, open; jammed, unlocked or open for a lock) the card is washed in
 * `alert_color` (its state color by default) at 30%, pulsing with `pulse: true`; otherwise in `clear_color` (none by
 * default). The icon takes that color, else `--secondary-text-color`; the state, how long ago it changed and the
 * area show under the name unless `hide_state`.
 */
class AlertCardView(ctx: VitroCardContext, private val config: CardConfig) :
    HaTileLikeCardView(ctx, config.raw.optBoolean("vertical", false)) {
    private val raw = config.raw
    private val entityId = config.entity.orEmpty()
    private val washView = AlertWash(ctx.context)
    private var pulse: ValueAnimator? = null
    private var pulsing = false

    private val warnAndFill = HaRelease.has(HaChange.ALERT_GRID_AND_WARNING, ctx.haConfig())
    override val fixedInfoHeight: Boolean
        get() = warnAndFill && ctx.cardLayout == "grid" && raw.optJSONObject("grid_options")?.opt("rows") != "auto"

    /**
     * Before 2027.1 or while waiting for HA, `hui-alert-card.render()` returns `nothing` (hui-alert-card.ts, `if (!stateObj) return nothing`),
     * so there is no ha-card to draw or tap, but its `hui-card` isn't hidden (the card never sets `hidden`), so its
     * place stays: a sections cell as tall as its grid rows, nothing in a masonry column. A card whose entity
     * disappears keeps its cell empty, and one whose entity appears fills it.
     */
    private var empty = false

    /** The margin belongs to the ha-card, which exists only while the entity has a state. */
    internal var showMargin: ((Boolean) -> Unit)? = null
        set(value) {
            field = value
            value?.invoke(!empty)
        }

    /** Whether the card has an action (`ha-tile-container .interactive`): a control TalkBack and keys reach. */
    private var tappable = false

    init {
        addView(washView, 0, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        shapeWash()
        val tap = ActionConfig.parse(raw.actionOf("tap_action"), "more-info")
        val hold = ActionConfig.parse(raw.actionOf("hold_action"), "none")
        val doubleTap = ActionConfig.doubleTap(raw)
        tappable = tap.action != "none" || hold.action != "none" || doubleTap != null
        if (tappable) {
            isClickable = true
            applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
            setGuardedClickListener { ctx.performAction(tap, entityId) }
            bindHoldAction(hold, entityId)
            bindDoubleTapAction(doubleTap, entityId)
            VitroAccess.role(this, A11yRole.BUTTON)
        }
        observe(entityId, ::render)
        ctx.onColors(iconView) { render(ctx.store[entityId]) }
    }

    override val actionsBlocked: Boolean get() = super.actionsBlocked || empty

    private fun shapeWash() = washView.fitInside(drawnBorderSides, cardTheme.cardBorderRadiusDp * ctx.dp)

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) = shapeWash()

    private fun render(s: EntityState?) {
        if (empty != (s == null)) {
            empty = s == null
            showMargin?.invoke(!empty)
            // No ha-card, so no control: nothing for TalkBack or keys to reach (and nothing to name) until it's back.
            importantForAccessibility = if (empty) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_AUTO
            isFocusable = !empty && tappable
            requestLayout()
            invalidate()
        }
        // A pending state is different from an entity HA has confirmed is missing.
        val warning = warnAndFill && showEntityNotFound(entityId, s)
        if (!warning) row.visibility = if (s == null) INVISIBLE else VISIBLE
        if (s == null) {
            hostInset = 0
            pulsing = false
            updatePulse()
            return
        }
        val active = isAlertActive(s)
        val spec = if (active) raw.text("alert_color") ?: "state" else raw.text("clear_color") ?: "none"
        val color = when (spec) {
            "none" -> null
            "state" -> HaStateColor.of(ctx, s)
            else -> HaStateColor.cssColor(ctx, spec)
        }
        pulsing = active && raw.optBoolean("pulse", false) && color != null
        washView.color = color ?: Color.TRANSPARENT
        updatePulse()
        val name = config.name(s) ?: s.displayName
        val area = HaDisplay.areaOf(entityId)?.let { HaDisplay.areaName(it) }
        val second = if (raw.optBoolean("hide_state", false)) null else buildString {
            append(s.plainState())
            if (s.lastChanged > 0.0) append(" · ").append(shortRelative((s.lastChanged * 1000).toLong(), ctx.now()))
            if (area != null) append(" · ").append(area)
        }
        setLines(name, second)
        paintIcon(MdiIcons.resolveIconName(config.icon, s), color ?: ctx.secondaryInk, withDisc = false)
        contentDescription = name
    }

    private fun updatePulse() {
        pulse?.cancel()
        pulse = null
        if (!pulsing) {
            washView.alpha = 0.3f
            return
        }
        // HA's `@media (prefers-reduced-motion: reduce)`: no pulse, the wash held at `--ha-alert-pulse-opacity`. Android's
        // "Remove animations" is the panel's reduced motion. A card that waits ([paused]: culled, its view hidden, the
        // screen off) holds it too, and pulses again as it resumes.
        if (!isAttachedToWindow || !isShown || paused || !AnimatorScale.animating(context)) {
            washView.alpha = 0.3f
            return
        }
        // `pulse-opacity` from 0 to 0.3 over 1 s, ease-in-out, back and forth.
        pulse = ValueAnimator.ofFloat(0f, 0.3f).apply {
            duration = 1000L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { washView.alpha = it.animatedValue as Float }
            start()
        }
    }

    /**
     * Until 2027.1 hui-alert-card's host is `display: block`, so its `ha-card { height: 100% }` has no height to fill: in a grid
     * cell taller than its content (a vertical alert's two rows) the card is as tall as its content, at the cell's top.
     */
    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        placeContainer()
        val placed = row.layoutParams as MarginLayoutParams
        hostInset = 0
        if (empty && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) {
            // The empty host of a card that rendered nothing: no height of its own outside a grid cell.
            super.measureCard(widthMeasureSpec, heightMeasureSpec)
            setMeasuredDimension(measuredWidth, 0)
            return
        }
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY || MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            super.measureCard(widthMeasureSpec, heightMeasureSpec)
            return
        }
        if (empty || fixedInfoHeight || warnAndFill && (parent is SlotHeightFrame || isPanelCard())) {
            // A stretched auto row fills the surface too, while its info keeps its natural height.
            super.measureCard(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // The content row decides (the wash under it would take whatever height it's offered), and the ha-card is as tall
        // as it; the view is the host, which fills the cell around it ([hostInset]).
        val cell = MeasureSpec.getSize(heightMeasureSpec)
        row.measure(
            MeasureSpec.makeMeasureSpec((MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - placed.leftMargin - placed.rightMargin).coerceAtLeast(0), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((cell - paddingTop - paddingBottom).coerceAtLeast(0), MeasureSpec.AT_MOST),
        )
        // What a border thicker than usual, or a bottom one of its own, adds to the row's height.
        val border = if (placed.topMargin > 0 || borderPastTopPx(BORDER_BOTTOM) != 0) placed.topMargin + placed.bottomMargin else 0
        val content = minOf(cell, row.measuredHeight + paddingTop + paddingBottom + border)
        super.measureCard(widthMeasureSpec, MeasureSpec.makeMeasureSpec(content, MeasureSpec.EXACTLY))
        hostInset = cell - content
        setMeasuredDimension(measuredWidth, cell)
    }

    /**
     * The px of the cell under the card: `hui-alert-card`'s host is `display: block`, so it fills its grid cell while the
     * `ha-card` in it is only as tall as its content. The view is the host (the slot HA's page reports is the cell), and
     * its surface, border and shadow stop at the card ([HaCardDrawable.bottomInset]); a touch below the card is the cell's.
     */
    private var hostInset = 0

    /**
     * ha-tile-container's `.container { margin: calc(-1 * var(--ha-card-border-width, 1px)) }` takes the variable (1.5 device
     * px at 1.5x) where GeckoView draws the border floored (1): the container runs half a px past each edge, and GeckoView
     * snaps its far edge out to the next px. The info is a px wider than the card's content leaves it, and a text that fits
     * only there keeps a letter more ("Locked · 3 hr.…", "Open · 5 min. ago · Ha…": device run, w150).
     */
    override val runsOverEnd: Boolean get() = true

    /** The `ha-card`'s own height, in px: the view's less what the cell leaves under it (tests). */
    internal val cardBoxHeight: Int get() = measuredHeight - hostInset

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        (background as? dev.glassworks.engine.vitro.ui.HaCardDrawable)?.let { bg ->
            if (bg.bottomInset != hostInset) {
                bg.bottomInset = hostInset
                invalidateOutline()
                invalidate()
            }
        }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && hostInset > 0 && ev.y >= height - hostInset) return false
        return super.dispatchTouchEvent(ev)
    }

    /** Only the warning can draw while [empty]. */
    override fun draw(canvas: android.graphics.Canvas) {
        if (empty && entityNotFoundView == null) return
        super.draw(canvas)
    }

    /**
     * "5 min. ago" moves on with the clock while the entity stays as it is: redrawn each minute while attached. It waits
     * while the card does ([paused]), and redraws at once on resume if a minute went by meanwhile.
     */
    private val tick: PausableTimer = PausableTimer(ctx.main) {
        render(ctx.store[entityId])
        scheduleTick()
    }

    private fun scheduleTick() = tick.schedule(60_000L)

    /** Whether the minute redraw is posted (tests: nothing is while the card waits). */
    internal val tickPosted: Boolean get() = tick.isPosted

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updatePulse()
        tick.setPaused(paused)
        scheduleTick()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow && pulsing && isShown != (pulse != null)) updatePulse()
    }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        if (pulsing && paused == (pulse != null)) updatePulse()
        tick.setPaused(paused)
        // Back from the shelf, its time is as a card built now has it. Scrolled back into view, [tick] does when it's due.
        if (!paused && ctx.scope.gate?.isShelved == true && isAttachedToWindow && failure == null) {
            render(ctx.store[entityId])
            scheduleTick()
        }
    }

    override fun onDetachedFromWindow() {
        pulse?.cancel()
        pulse = null
        tick.cancel()
        super.onDetachedFromWindow()
    }

    companion object {
        val ALERT_DOMAINS = setOf("alarm_control_panel", "binary_sensor", "cover", "lock")

        /** HA's `isAlertActive`. */
        fun isAlertActive(s: EntityState): Boolean = s.state in when (s.domain) {
            "alarm_control_panel" -> setOf("triggered")
            "cover" -> setOf("open")
            "lock" -> setOf("jammed", "unlocked", "open")
            else -> setOf("on")
        }

        /** `ha-relative-time format="short"`: "5 min. ago". */
        fun shortRelative(fromMs: Long, nowMs: Long): String = dev.glassworks.engine.vitro.data.HaFormat.relativeTime(
            fromMs, nowMs, style = "short", zone = dev.glassworks.engine.vitro.data.HaLocale.timeZone(),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// date
// ---------------------------------------------------------------------------------------------

internal object AlertCardSpec : CardSpec(
    type = "alert",
    configError = { SmallCardConfigs.alertError(raw, entity) },
    build = { AlertCardView(ctx, card) },
    masonry = MasonrySize.Static { if (raw.optBoolean("vertical", false)) 2 else 1 },
    // hui-toggle-group-card, hui-shortcut-card, hui-alert-card: one row, two vertical.
    gridDefaults = { HaGridSize(6, if (raw.optBoolean("vertical", false)) 2 else 1) },
    // hui-alert-card's `getGridOptions`: at least 6 columns and a row, or 3 and two vertical.
    gridMinimums = { if (raw.optBoolean("vertical", false)) HaGridSize(3, 2) else HaGridSize(6, 1) },
    // tileCardStyle: `ha-card { height: 100% }`, which a card pinned with card-mod's `position: fixed` resolves against
    // the viewport (a grid cell already stretches every card).
    fullHeight = true,
)
