/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Color
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.OnAttachStateChangeListener
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.CssFlex
import dev.glassworks.engine.vitro.cards.HaStateActive
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.HaStateDisplay
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.cards.applyCardRipple
import dev.glassworks.engine.vitro.cards.cardRipple
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.cssVarFontSize
import dev.glassworks.engine.vitro.cards.cssVarLine
import dev.glassworks.engine.vitro.cards.cssVarSize
import dev.glassworks.engine.vitro.cards.evenCorners
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.defaultOn
import dev.glassworks.engine.vitro.model.text
import kotlin.math.roundToInt
import org.json.JSONObject

/** What HA's `hui-entity-badge` (frontend 20261125.5) says and in what color, apart from how [buildBadge] draws it. */
internal object ViewBadge {
    /** The badge's `(name, state)`: the name only with `show_name`, whatever `name` is; no state with `show_state: false`. */
    fun lines(badge: CardConfig, s: EntityState?, nowMs: Long = 0L, haConfig: JSONObject = JSONObject()): Pair<String?, String?> {
        val name = badge.name(s)?.ifEmpty { null } ?: s?.displayName ?: badge.entity.orEmpty()
        return name.takeIf { badge.raw.optBoolean("show_name", false) } to
            if (badge.raw.defaultOn("show_state")) state(badge, s, nowMs, haConfig)?.text ?: "…" else null
    }

    /** Its `<state-display>`: the domain's own content (a climate's state and temperature, a timer's countdown), as a tile's. */
    fun state(badge: CardConfig, s: EntityState?, nowMs: Long, haConfig: JSONObject): HaStateDisplay.Display? =
        s?.let { HaStateDisplay.of(it, HaStateDisplay.contentOf(badge.raw.opt("state_content")), nowMs, haConfig, name = badge.name(it) ?: it.displayName) }

    /**
     * `--badge-color`: the badge's own [color] while the entity is active; else a light's own, else the state's, else the
     * primary color while active. Grey for the rest.
     */
    fun iconColor(ctx: VitroCardContext, s: EntityState, color: String?): Int {
        if (color != null) return (if (HaStateActive.of(s)) HaStateColor.cssColor(ctx, color) else null) ?: ctx.theme.stateInactiveColor
        val rgb = (s.attributes["rgb_color"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
        if (s.domain == "light" && rgb != null && rgb.size >= 3) return HaStateColor.contrastLightColor(rgb[0], rgb[1], rgb[2])
        return HaStateColor.of(ctx, s) ?: if (HaStateActive.of(s)) ctx.theme.primaryColor else ctx.theme.stateInactiveColor
    }
}

/**
 * HA's `ha-badge`: a 36 px pill with 12 px sides inside its border, its 18 px icon 4 px into them and 8 px before the text,
 * which is the [name] (10 px on a 10 px line) over the [state] (12 px on 14.4), either alone, or neither.
 */
internal open class BadgePill(protected val ctx: VitroCardContext) : MirrorLinearLayout(ctx.context), UnroundedWidth, WaitsWithPage {
    @Volatile final override var waits = false
        private set

    override fun setPageHidden(hidden: Boolean) {
        waits = hidden
        onVisibility?.invoke()
        if (!hidden) TimestampText.resume(this)
    }

    final override var widthRest = 0f
        private set
    private val theme = ctx.theme
    private val dp = ctx.dp
    val icon = MdiIconView(context)
    private val pillSize = ctx.cssVarSize("ha-badge-size") ?: 36f
    protected val pillSizePx = ctx.px(pillSize)
    private val iconPx = ctx.px(ctx.cssVarSize("ha-badge-icon-size") ?: 18f)
    private val stateSize = ctx.cssVarFontSize("ha-badge-font-size") ?: ctx.pageSize(PageSize.S)
    val corners = (theme.evenCorners("ha-badge-border-radius") ?: pillSize / 2) * dp
    /** Its border, an ha-card's, px. */
    private val border = theme.drawnBorderPx(dp)
    /** What's left over when its icon is centered in whole px: at 1.5, 18 of its 36 px leave 27 of 54. */
    private val half = (pillSizePx - iconPx).coerceAtLeast(0) % 2

    // The badge sets no `direction`: its text takes the page's.
    private fun line(size: Float, color: Int) = cssText(ctx, size, color, ctx.pageWeight(PageWeight.MEDIUM)).apply {
        maxLines = 1
        if (size > 0f) setCssLetterSpacing(0.1f / size)
        transformationMethod = PageParagraph
    }
    val name = line(ctx.pageSize(PageSize.XS), theme.secondaryTextColor)
    val state = line(stateSize, theme.primaryTextColor).apply { gravity = Gravity.CENTER_VERTICAL }
    private val texts = object : LinearLayout(context) {
        /** As wide as its longer line to the nearest px, as GeckoView draws the badge around it: a text view's own width is the next one. */
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            widthRest = 0f
            val exact = listOf(name, state).filter { it.visibility != GONE }.maxOfOrNull { CssFlex.width(it) } ?: return
            if (measuredWidth - exact !in 0f..1f) return
            setMeasuredDimension(exact.roundToInt(), measuredHeight)
            widthRest = exact - measuredWidth
        }
    }.apply {
        orientation = VERTICAL
        gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
        // The name's letters are taller than its line: the tails of a "g" run into the state's line, as in a browser.
        name.setPadding(0, 0, 0, ctx.px(2f))
        addView(name, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = -ctx.px(2f) })
        val line = ctx.cssVarLine("ha-line-height-condensed", stateSize) ?: (stateSize * 1.2f)
        addView(state, LayoutParams(WRAP_CONTENT, (ctx.scaledSp(line) * dp).roundToInt()))
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        clipToPadding = false // the icon starts 4 px into it
        clipChildren = false // the text's last fraction of a px
        // ha-badge's `.badge`: ha-card's background and border, painted as ha-card's are (HaCardDrawable).
        val fill = theme.cardBackgroundLayers
        val pill = HaCardDrawable().apply {
            cornerRadius = corners
            setColor(if (fill == null) theme.cardBackgroundColor else Color.TRANSPARENT)
            if (border > 0) setStroke(border, theme.cardBorderColor)
        }
        background = if (fill == null) pill else LayerDrawable(arrayOf(CssBackgroundDrawable(fill, dp, corners), pill))
        minimumHeight = pillSizePx
        minimumWidth = pillSizePx
        // GeckoView centers it on the px after a half, and the row on the one before.
        addView(icon, LayoutParams(iconPx, iconPx).apply { topMargin = half })
        addView(texts, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    // CSS height is fixed even when the label or icon is taller than the badge.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(minimumHeight, MeasureSpec.EXACTLY))
    }

    fun place(iconShown: Boolean, textShown: Boolean) {
        icon.visibility = if (iconShown) VISIBLE else GONE
        texts.visibility = if (textShown) VISIBLE else GONE
        // Its padding inside its border, which its 36 px of height hold too but its width adds to.
        val side = if (textShown) ctx.px(12f) + border else 0
        val left = if (textShown || !iconShown) side else half
        if (paddingLeft != left || paddingRight != side) setPadding(left, 0, side, 0)
        icon.layoutParams = (icon.layoutParams as LayoutParams).apply {
            marginStart = if (textShown) -ctx.px(4f) else 0
            marginEnd = if (textShown) ctx.px(8f) else 0
        }
    }

    internal var onVisibility: (() -> Unit)? = null

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        onVisibility?.invoke()
    }

    fun nameLine(text: String?) {
        name.visibility = if (text == null) GONE else VISIBLE
        name.text = text.orEmpty()
        if (text != null) lineBox(ctx, name, 10f / theme.fontScale, 1f, gecko = true)
    }
}

/**
 * One badge of a view: one of the energy ones ([EnergyBadge]), or HA's `hui-entity-badge` in its [BadgePill]. An entity HA doesn't
 * have is a red alert icon, its id and "Entity not found".
 */
internal fun VitroView.buildBadge(badge: CardConfig, ctx: VitroCardContext): View? {
    EnergyBadge.of(badge, ctx)?.let { return it }
    if (badge.type == "entity-filter") return EntityFilterBadge(ctx, badge) { b -> buildBadge(b, ctx)?.let { wrapVisibility(b, it, ctx) } }
    val eid = badge.entity ?: return null
    val theme = ctx.theme
    val showIcon = badge.raw.defaultOn("show_icon")
    val color = badge.raw.text("color")?.ifEmpty { null }
    val pill = BadgePill(ctx)
    val icon = pill.icon
    val state = pill.state
    val ticking: (EntityState, Long) -> String? = { s, now -> ViewBadge.state(badge, s, now, ctx.haConfig())?.takeIf { it.tickMs != null }?.text }
    val tap = ActionConfig.parse(badge.raw.actionOf("tap_action"), "more-info")
    val hold = ActionConfig.parse(badge.raw.actionOf("hold_action"), "none")
    val doubleTap = ActionConfig.doubleTap(badge.raw)
    val actionable = tap.action != "none" || hold.action != "none" || doubleTap != null
    fun render(s: EntityState?) {
        val missing = s == null && ctx.store.isMissing(eid)
        pill.isEnabled = !missing
        pill.isClickable = !missing && actionable
        pill.isLongClickable = !missing && hold.action != "none"
        if (missing) {
            pill.place(iconShown = true, textShown = true)
            icon.setIcon("mdi:alert-circle", HaStateColor.property(ctx, "red-color") ?: theme.color("red-color"))
            pill.nameLine(eid)
            ctx.showRelativeOr(state, null, HaText.ui("ui.badge.entity.not_found"), ticking)
            pill.contentDescription = null
            return
        }
        val (label, value) = ViewBadge.lines(badge, s, ctx.now(), ctx.haConfig())
        pill.place(showIcon, label != null || value != null)
        // The name is over the state, or in its place without one.
        pill.nameLine(label.takeIf { value != null })
        ctx.showRelativeOr(state, s.takeIf { value != null }, value ?: label.orEmpty(), ticking)
        // An icon-only button badge is named by its formatted configured name (or entity) for TalkBack.
        pill.contentDescription = if (label == null && value == null && actionable) {
            badge.name(s)?.ifEmpty { null } ?: s?.displayName ?: eid
        } else null
        if (showIcon) icon.setIcon(MdiIcons.resolveIconName(badge.icon, s), s?.let { ViewBadge.iconColor(ctx, it, color) } ?: theme.stateInactiveColor)
    }
    // What it last drew: the state, and HA's display data then (a renotify re-sends the same state object).
    var rendered = store[eid]
    var renderedDisplay = store.displayGeneration
    var renderedMissing = store.isMissing(eid)
    pill.setGuardedClickListener { if (pill.isEnabled) ctx.performAction(tap, eid) }
    pill.bindHoldAction(ctx, hold, eid) { pill.isEnabled }
    pill.bindDoubleTapAction(ctx, doubleTap, eid) { pill.isEnabled }
    render(rendered)
    // `<ha-ripple .disabled=${this.type !== "button"}>`: a badge that does nothing shows no press.
    if (actionable) {
        applyCardRipple(pill, pill.corners, theme.dark) { cardRipple(store[eid]?.let { ViewBadge.iconColor(ctx, it, color) } ?: theme.stateInactiveColor) }
    }
    fun redraw() {
        rendered = store[eid]
        renderedDisplay = store.displayGeneration
        renderedMissing = store.isMissing(eid)
        render(rendered)
    }
    fun subscribe() = store.subscribe(eid) { _ -> ctx.main.post { redraw() } }
    // Listening from the build, ended by hiding, detach or a drop before any attach ([wrapConditions] says why).
    var unsub: (() -> Unit)? = subscribe()
    fun stop() {
        unsub?.invoke()
        unsub = null
    }
    fun follow() {
        if (pill.isAttachedToWindow && pill.isShown && !pill.waits) {
            if (unsub == null) unsub = subscribe()
            if (store[eid] !== rendered || store.displayGeneration != renderedDisplay || store.isMissing(eid) != renderedMissing) redraw()
        } else stop()
    }
    pill.endOnDrop(::stop)
    pill.onVisibility = { if (pill.isAttachedToWindow) follow() }
    object : OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = follow()
        override fun onViewDetachedFromWindow(v: View) = stop()
    }.let { l ->
        pill.addOnAttachStateChangeListener(l)
        // Already in the window (wrapped where it stands): it listens now if visible.
        if (pill.isAttachedToWindow) follow()
    }
    return pill
}
