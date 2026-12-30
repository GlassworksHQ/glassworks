/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.inlineLeft
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import org.json.JSONObject
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.directionMark
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.pageRtl

// Both number rows and display rows inherit the body size and ellipsize at the inline end.
private fun stateInfoLabel(ctx: VitroCardContext, color: Int) = cssText(ctx, ctx.pageSize(PageSize.M), color, ctx.pageWeight(PageWeight.NORMAL)).apply {
    if (this is GeckoCutText) pageParagraph = true
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    gravity = Gravity.CENTER_VERTICAL or if (pageRtl(this)) Gravity.RIGHT else Gravity.START
}

/**
 * The state row of HA's default More Info view (`ha-more-info-info`'s `state-card-content`, frontend 20261125.1) for
 * every domain the sheet draws there, including numbers ([StateCardRow]): the row `stateCardType` picks, built again when
 * the state picks another (an alert going idle, a select going unavailable).
 *
 * | Type | HA's element | The row |
 * |---|---|---|
 * | `display` | `state-card-display` | `state-info`, the state at the inline end |
 * | `number` | `state-card-number`, `state-card-input_number` | `state-info`, then a box or slider |
 * | `select` | `state-card-select`, `state-card-input_select` | the state badge, then the options' menu (its label hidden, its arrow shown) |
 * | `button` | `state-card-button`, `state-card-input_button` | `state-info`, then Press (`ha-control-button`) |
 * | `alert` | `state-card-alert` | `state-info`, then its toggle while active (on, or acknowledged), else its state |
 * | `toggle` | `state-card-toggle` (an automation's) | `state-info`, then `ha-entity-toggle` |
 * | `event` | `state-card-event` | `state-info`, then the last event's time over its type |
 * | `scene` | `state-card-scene` | `state-info`, then Activate (`ha-button` plain, small) |
 */
@SuppressLint("ViewConstructor")
internal class MoreInfoStateCard(private val ctx: VitroCardContext, private val entityId: String) : FrameLayout(ctx.context), ExactHeight {
    override var exactHeightPx = Float.NaN
        get() = when (val row = getChildAt(0)) {
            is StateCardRow -> row.exactHeightPx
            else -> if (type == "display" && measuredHeight > field.roundToInt()) measuredHeight.toFloat() else field
        }
        private set
    private var type: String? = null
    private var update: (EntityState?) -> Unit = {}
    private val theme get() = ctx.theme
    private val bodySize = ctx.pageSize(PageSize.M)
    private val bodyWeight = ctx.pageWeight(PageWeight.NORMAL)

    /** Shows [s], first building the row its type needs when that changed. */
    fun bind(s: EntityState?) {
        val t = typeOf(entityId, s)
        if (t != type) {
            type = t
            removeAllViews()
            update = build(t)
        }
        update(s)
    }

    /** The type of row showing ([typeOf]), for tests. */
    internal val shownType: String? get() = type

    private fun build(t: String): (EntityState?) -> Unit = when (t) {
        "number" -> buildNumber()
        "select" -> buildSelect()
        "button" -> buildButton()
        "alert" -> buildAlert()
        "toggle" -> buildAlert(always = true)
        "event" -> buildEvent()
        "scene" -> buildScene()
        else -> buildDisplay()
    }

    // ---- state-info: the 40 px badge, 8 px, the name (16.8 px line) over the time (22.4 px line) ----

    private inner class StateInfo(inputNumber: Boolean = false) {
        val badge = MoreInfoBadge(ctx, entityId)
        private val name = stateInfoLabel(ctx, theme.primaryTextColor)
        private val time = stateInfoLabel(ctx, theme.secondaryTextColor)
        val labels = StateInfoLabels(ctx, name, time, inputNumber)
        private val times = StateTimesTip(ctx, time)

        /** The badge alone ([withLabels] false: a select's row) or with the name and the time. */
        fun bind(s: EntityState?, withLabels: Boolean = true) {
            badge.bind(s)
            if (!withLabels) return
            name.text = entityName(s)
            // No age without a last change (0: HA never sent one), as ha-relative-time shows nothing then. state-info's
            // is `capitalize`d (state-info.ts): "Yesterday", where a tile's reads "yesterday".
            time.text = s?.takeIf { it.lastChanged > 0.0 }?.let { HaFormat.capitalize(HaFormat.relativeTime((it.lastChanged * 1000).toLong(), ctx.now())) }.orEmpty()
            times.bind(s)
        }
    }

    /** `formatEntityName(stateObj, { type: "entity" })`: the entity's own name, else its device's. */
    private fun entityName(s: EntityState?): String {
        val parts = HaDisplay.nameParts(entityId, s?.friendlyName ?: entityId)
        return parts.entity ?: parts.device ?: s?.friendlyName ?: entityId
    }

    /** `.horizontal.justified.layout`: state-info, then [end] [endGap] px after it, at least [heightCss] tall. */
    private fun infoRow(info: StateInfo, end: View, endParams: LinearLayout.LayoutParams, endGap: Float, heightCss: Float = 40f) {
        exactHeightPx = maxOf(heightCss * ctx.dp, info.labels.stackHeightPx)
        val display = type == "display"
        val row = object : MirrorLinearLayout(ctx.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                if (display && end is TextView && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                    // state-card-display gives state-info at least 120 px, then a 16 px gap and at least 50 px of value.
                    val room = (MeasureSpec.getSize(widthMeasureSpec) - ctx.px(136f)).coerceAtLeast(ctx.px(50f))
                    if (end.maxWidth != room) end.maxWidth = room
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                info.labels.snap(height)
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(info.badge, LinearLayout.LayoutParams(ctx.span(0f, 40f), ctx.span(0f, 40f)))
        row.addView(info.labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ctx.span(40f, 48f) })
        row.addView(end, endParams.apply { marginStart = ctx.px(endGap) })
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, if (display) LayoutParams.WRAP_CONTENT else exactHeightPx.roundToInt()))
    }

    private fun stateText(): TextView = cssText(ctx, bodySize, theme.primaryTextColor, bodyWeight).apply {
        if (this is GeckoCutText) pageParagraph = true
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL or if (pageRtl(this)) Gravity.LEFT else Gravity.END
    }

    // Both .state flex items center the inherited line. A larger body font can exceed
    // the badge's 40px even though the row already has room in the name/time stack.
    private fun stateHeight(value: TextView) = maxOf(ctx.px(40f), (1.6f * value.textSize).roundToInt())

    // ---- state-card-number and state-card-input_number ----

    private fun buildNumber(): (EntityState?) -> Unit {
        val info = StateInfo(inputNumber = entityId.startsWith("input_number."))
        val row = StateCardRow(ctx.context, info.badge, info.labels, ctx.dp)
        val control = EntityRowControls.stateCardNumber(
            ctx, entityId, { entityName(ctx.store[entityId]) },
            rowWidthCss = { row.rowWidthPx / ctx.dp }, flexWidthCss = { row.flexWidthPx / ctx.dp },
        )
        row.setControl(control.view)
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        return { s ->
            control.update(s)
            info.bind(s)
        }
    }

    // ---- state-card-display ----

    private fun buildDisplay(): (EntityState?) -> Unit {
        val info = StateInfo()
        val value = stateText().apply { minimumHeight = stateHeight(this) }
        infoRow(info, value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), 16f)
        return { s ->
            info.bind(s)
            // state-card-display.ts sets direction:ltr only on .state.has-unit_of_measurement.
            val unit = s != null && "unit_of_measurement" in s.attributes
            val lines = if (unit) 1 else Int.MAX_VALUE
            if (value.maxLines != lines) value.maxLines = lines
            if (value is GeckoCutText) value.pageParagraph = !unit
            // With it, the state's `margin-inline-start` is on its left, the row's end once it is mirrored.
            if (pageRtl(value)) (value.layoutParams as LinearLayout.LayoutParams).let { lp ->
                val side = if (unit) ctx.px(16f) else 0
                if (lp.marginEnd != side) {
                    lp.marginEnd = side
                    lp.marginStart = ctx.px(16f) - side
                    value.requestLayout()
                }
            }
            val text = s?.let { MoreInfoStateHeader.stateCardDisplay(it, ctx.now()) } ?: HaText.ui("state.default.unknown")
            val mark = if (unit && pageRtl(value)) directionMark(value, rtl = false, text = text) else null
            value.text = if (mark == null) text else mark + text
        }
    }

    // ---- state-card-alert: ha-entity-toggle while active, else the state (`.state`, 16 px after state-info) ----

    /** [always]: `state-card-toggle`, the toggle whatever the state (it's `display` once unavailable, [typeOf]). */
    private fun buildAlert(always: Boolean = false): (EntityState?) -> Unit {
        val info = StateInfo()
        val end = object : FrameLayout(ctx.context) {
            // ha-entity-toggle's touch target, a little larger than it ([SwitchTouchTarget]).
            private val switchTarget = SwitchTouchTarget()

            override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean =
                switchTarget.dispatch(this, ev) ?: super.dispatchTouchEvent(ev)
        }
        val toggle = HaSwitchView(ctx).apply {
            isClickable = true
            isFocusable = true
        }
        val value = stateText()
        end.addView(toggle, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL or Gravity.END))
        end.addView(value, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.END))
        infoRow(info, end, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, stateHeight(value)), 16f)
        var shown: EntityState? = null
        toggle.setOnGuardedClick {
            val s = shown ?: return@setOnGuardedClick
            if (s.state == "unavailable") return@setOnGuardedClick
            val turnOn = !toggle.isOn
            // ha-entity-toggle: switched at once, the alert's turn_on or turn_off (turn_off acknowledges it), and
            // back to the state's own after 2 s if no new state came meanwhile.
            toggle.setOn(turnOn)
            ctx.callService(entityId.substringBefore('.'), if (turnOn) "turn_on" else "turn_off", JSONObject().put("entity_id", entityId), null)
            postDelayed(guardedRunnable("tick") { if (shown === s) toggle.setOn(isOn(s)) }, TOGGLE_RESYNC_MS)
        }
        return { s ->
            shown = s
            info.bind(s)
            val active = s != null && (always || HaStateActive.of(s))
            toggle.visibility = if (active) VISIBLE else GONE
            value.visibility = if (active) GONE else VISIBLE
            if (active) {
                toggle.setOn(isOn(s))
                // ha-switch's label is HA's "Toggle {name}"; Vitro's switches name what a tap does, as the toggle group's.
                toggle.contentDescription = if (isOn(s)) haUi("ui.components.entity.entity-toggle.turn_off", "Turn {name} off", "name" to entityName(s))
                else haUi("ui.components.entity.entity-toggle.turn_on", "Turn {name} on", "name" to entityName(s))
            } else {
                value.text = s?.formattedState() ?: HaText.ui("state.default.unknown")
            }
        }
    }

    // ---- state-card-event: the event's time (its state) over its type, both at the end ----

    private fun buildEvent(): (EntityState?) -> Unit {
        val info = StateInfo()
        val column = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or if (pageRtl(this)) Gravity.LEFT else Gravity.END
        }
        val line = 1.6f * ctx.pageCssPx(PageSize.M)
        val time = stateText()
        val type = stateText().apply { setTextColor(theme.secondaryTextColor) }
        column.addView(time, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ctx.span(0f, line)))
        column.addView(type, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ctx.span(line, 2 * line)))
        // `.container` has two regular body lines. At a small text size the badge can be taller.
        infoRow(info, column, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT), 8f,
            heightCss = maxOf(40f, 2 * line))
        return { s ->
            info.bind(s)
            time.text = s?.formattedState() ?: HaText.ui("state.default.unknown")
            // formatEntityAttributeValue(stateObj, "event_type"): its label, else the type as sent.
            type.text = s?.attributes?.get("event_type")?.let { HaStateDisplay.attributeValue(s, "event_type", it, ctx.haConfig()) }.orEmpty()
        }
    }

    // ---- state-card-scene: Activate, a plain small ha-button (#1894) ----

    private fun buildScene(): (EntityState?) -> Unit {
        val info = StateInfo()
        val button = HaButton(ctx, accent = false, small = true).apply {
            setLabel(HaText.ui("ui.card.scene.activate"))
            // activateScene (data/scene.ts).
            setOnGuardedClick { ctx.callService("scene", "turn_on", JSONObject().put("entity_id", entityId), null) }
        }
        // `.horizontal.justified.layout` sets no `align-items`: the button's host stretches to the 40 px row, and the
        // 32 px button inside it draws at the row's top, not centered (#3097).
        infoRow(info, button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ctx.px(32f)).apply { gravity = Gravity.TOP }, 8f)
        return { s -> info.bind(s) }
    }

    // ---- state-card-button: Press, an ha-control-button with ha-action-result ----

    private fun buildButton(): (EntityState?) -> Unit {
        val info = StateInfo()
        val button = PressButton()
        infoRow(info, button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ctx.px(40f)), 8f)
        return { s ->
            info.bind(s)
            button.contentDescription = "${HaText.ui("ui.card.button.press")} ${entityName(s)}".trim()
        }
    }

    /**
     * `ha-control-button` (`width: auto`, at least 40 px, 16 px sides, 40 px tall): `--disabled-color` at 20 % with
     * `--ha-border-radius-md` corners behind its 14 px medium label. A press calls the domain's `press`; its result
     * (`ha-action-result`) takes the label's place for 2 s: a check, or the error octagram.
     */
    @SuppressLint("ViewConstructor")
    private inner class PressButton : FrameLayout(ctx.context) {
        /** The fill, a positioned `::before`, paints over the bare text too (#4408). */
        private val label = cssText(ctx, ctx.pageSize(PageSize.M), ButtonCardColors.mixColors(theme.primaryTextColor, disabledColor(ctx), 20f), Inter.MEDIUM).apply {
            text = HaText.ui("ui.card.button.press")
            maxLines = 1
            gravity = Gravity.CENTER
        }
        private val result = MdiIconView(ctx.context).apply { visibility = GONE }
        private var busy = false
        private var generation = 0

        init {
            minimumWidth = ctx.px(40f)
            setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
            background = GradientDrawable().apply {
                cornerRadius = 8f * ctx.dp
                setColor(CardSurface.withAlpha(disabledColor(ctx), 0.2f))
            }
            addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
            addView(result, LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
            isClickable = true
            isFocusable = true
            applyHaRipple(this, 8f * ctx.dp, theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON)
            setOnGuardedClick { press() }
        }

        private fun press() {
            // `if (this._result.busy) return`: one press at a time.
            if (busy) return
            busy = true
            val run = ++generation
            ctx.callServiceThen(entityId.substringBefore('.'), "press", JSONObject().put("entity_id", entityId), null) { ok ->
                if (run != generation) return@callServiceThen
                busy = false
                label.alpha = 0f
                result.setIcon(if (ok) "mdi:check-bold" else "mdi:alert-octagram",
                    if (ok) theme.primaryTextColor else HaStateColor.property(ctx, "error-color") ?: theme.primaryTextColor)
                result.visibility = VISIBLE
                postDelayed(guardedRunnable("tick") {
                    if (run == generation) {
                        result.visibility = GONE
                        label.alpha = 1f
                    }
                }, RESULT_MS)
            }
        }

        override fun onDetachedFromWindow() {
            // `disconnectedCallback`: no result is left showing.
            generation++
            busy = false
            result.visibility = GONE
            label.alpha = 1f
            super.onDetachedFromWindow()
        }
    }

    // ---- state-card-select / state-card-input_select ----

    private fun buildSelect(): (EntityState?) -> Unit {
        val info = StateInfo()
        val menu = SelectMenu()
        exactHeightPx = 48f * ctx.dp
        addView(SelectRow(info.badge, menu), LayoutParams(LayoutParams.MATCH_PARENT, Math.round(exactHeightPx)))
        return { s ->
            info.bind(s, withLabels = false)
            menu.bind(s)
        }
    }

    /**
     * `:host { display: flex; gap: 8px }` of a 40 px `state-badge` and a menu `width: 100%`: the two overflow the row
     * by the badge and the gap, and both shrink by their share of it (flex-shrink 1, by their basis), so the badge is
     * a little under 40 px (38 on the S1) and the menu takes the rest. Both are centred on the row's 48 px.
     */
    @SuppressLint("ViewConstructor")
    private inner class SelectRow(private val badge: View, private val menu: View) : ViewGroup(ctx.context) {
        init {
            addView(badge)
            addView(menu)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val (badgeW, menuW) = shares(w / ctx.dp)
            val h = ctx.px(48f)
            badge.measure(MeasureSpec.makeMeasureSpec(Math.round(badgeW * ctx.dp), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ctx.px(40f), MeasureSpec.EXACTLY))
            menu.measure(MeasureSpec.makeMeasureSpec(Math.round(menuW * ctx.dp), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val h = b - t
            val bt = (h - badge.measuredHeight) / 2
            val rtl = pageRtl(this)
            val bx = inlineLeft(rtl, r - l, 0, badge.measuredWidth)
            badge.layout(bx, bt, bx + badge.measuredWidth, bt + badge.measuredHeight)
            val mx = if (rtl) 0 else r - l - menu.measuredWidth
            menu.layout(mx, 0, mx + menu.measuredWidth, menu.measuredHeight)
        }
    }

    /**
     * `ha-control-select-menu` with `hide-label` and `show-arrow`: 48 px, padded 6 × 10 px, `--disabled-color` at 20 %
     * with `--ha-border-radius-lg` corners, drawn over the value and the arrow as HA's `.select-anchor::before` is
     * ([HaSelectMenuBox]); its icon box empty (only its 10 px gap shows), the selected option's label (14 px), and a
     * 20 px `mdi:menu-down` 10 px from the end. The label (the entity's name) is visually hidden: it names
     * the menu for TalkBack. A tap lists the options ([showOptions]), the selected one highlighted; another one picked is
     * selected.
     */
    @SuppressLint("ViewConstructor")
    private inner class SelectMenu : HaSelectMenuBox(ctx.context, selectMenuFill(ctx)) {
        private val value = cssText(ctx, ctx.pageSize(PageSize.M), theme.primaryTextColor).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            // .select-anchor sets text-align: left even when the option inherits RTL direction.
            gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            if (this is GeckoCutText) pageParagraph = true
            setCssLetterSpacing(ctx.spacingEm(0.25f, ctx.pageSize(PageSize.M)))
        }
        private val arrow = MdiIconView(ctx.context)
        private var options: List<Pair<String, String>> = emptyList()
        private var selected: String? = null

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(10f), ctx.px(6f), ctx.px(10f), ctx.px(6f))
            addView(value, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = ctx.px(10f) })
            addView(arrow, LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginStart = ctx.px(10f) })
            isClickable = true
            isFocusable = true
            applyHaRipple(this, 12f * ctx.dp, theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON)
            setOnGuardedClick { open() }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            mirrorChildren(this)
        }

        fun bind(s: EntityState?) {
            val opts = when (val v = s?.attributes?.get("options")) {
                is List<*> -> v.mapNotNull { it?.toString() }
                is org.json.JSONArray -> (0 until v.length()).map { v.optString(it) }
                else -> emptyList()
            }
            // A select's options as HA formats them (`formatEntityState(stateObj, option)`), an input_select's as written.
            options = opts.map { o -> o to (if (s != null && s.domain == "select") s.copy(state = o).formattedState() else o) }
            selected = s?.state
            val label = options.firstOrNull { it.first == selected }?.second
            value.text = label.orEmpty()
            // Only an unavailable entity disables it, and that one shows the display row instead (stateCardType).
            val color = theme.primaryTextColor
            value.setTextColor(color)
            arrow.setIcon("mdi:menu-down", color)
            contentDescription = listOfNotNull(entityName(s), label).joinToString(", ")
        }

        private fun open() {
            // The options as the menu shows them: a pick means what the user saw, even if a bind changes them meanwhile.
            // The menu is a window of its own: its pick runs outside the sheet's touch dispatch.
            showOptions(theme, options.toList(), selected) { v -> sheetGuarded("action") { EntityRowControls.choose(ctx, entityId, v) } }
        }
    }

    companion object {
        /** `ha-entity-toggle`: back to the state's own after this long without a new state. */
        const val TOGGLE_RESYNC_MS = 2000L

        /** `ha-action-result`'s `RESULT_DURATION`. */
        const val RESULT_MS = 2000L

        /**
         * HA's `stateCardType` for [entityId] in state [s], among the rows this view draws: an unavailable (or missing)
         * entity's row is `display`; select, input_select, button, input_button, alert, event and scene have their own, and an automation its toggle.
         */
        fun typeOf(entityId: String, s: EntityState?): String {
            if (s == null || s.state == "unavailable") return "display"
            return when (entityId.substringBefore('.')) {
                "number", "input_number" -> "number"
                "select", "input_select" -> "select"
                "button", "input_button" -> "button"
                "alert" -> "alert"
                "event" -> "event"
                "automation" -> if (s.attributes["control"] == "hidden") "display" else "toggle"
                "scene" -> "scene"
                else -> "display"
            }
        }

        /** `ha-entity-toggle`'s `isOn`: not off, closed or locked, nor unavailable or unknown. */
        fun isOn(s: EntityState?): Boolean =
            s != null && s.state !in setOf("off", "closed", "locked", "unavailable", "unknown")

        /**
         * The two widths (CSS px) of a select's row [rowCss] wide: a 40 px badge and a menu as wide as the row, 8 px
         * apart, each shrunk by its basis's share of what overflows.
         */
        fun shares(rowCss: Float): Pair<Float, Float> {
            // The overflow is the badge and the gap (48 px), whatever the row's width.
            val badge = 40f - 48f * 40f / (40f + rowCss)
            return badge to (rowCss - 8f - badge).coerceAtLeast(0f)
        }
    }
}

/**
 * state-info.ts:122-134 condenses only the name. state-card-number.ts:156-159 installs haStyle
 * (1.6), but state-card-input_number.ts:116 inherits the dialog's normal line height.
 */
@SuppressLint("ViewConstructor")
internal class StateInfoLabels(
    ctx: VitroCardContext, private val name: TextView, private val time: TextView, private val inputNumber: Boolean,
) : LinearLayout(ctx.context) {
    private var normal: FloatArray? = null
    private val nameHeight get() = 1.2f * name.textSize
    private val timeHeight get() = normal?.get(0) ?: (1.6f * time.textSize)
    val stackHeightPx get() = nameHeight + timeHeight

    init {
        orientation = VERTICAL
        addView(name, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        addView(time, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        fitLines()
    }

    /** The parent calls [snap] with the new height and both new paints on the next layout. */
    fun fitLines() {
        if (inputNumber) {
            val fm = time.paint.fontMetrics
            normal = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, time.textSize, time.typeface)
        }
        val first = nameHeight.roundToInt()
        name.layoutParams.height = first
        time.layoutParams.height = stackHeightPx.roundToInt() - first
        requestLayout()
    }

    fun snap(rowHeight: Int) {
        // Center the unrounded stack first. The two baselines can round in opposite directions.
        val start = (rowHeight - stackHeightPx) / 2f - top
        // GeckoCutText already centers tall fonts that overflow the condensed name line.
        if (name !is GeckoCutText || name.lineBoxShiftPx == 0) {
            val fm = name.paint.fontMetrics
            val nameAbove = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, name.textSize, nameHeight)
            name.baselineAt((start + nameAbove).roundToInt())
        }
        val above = normal?.get(1) ?: time.paint.fontMetrics.let {
            CssLineBoxSpan.geckoAbove(-it.ascent, it.descent, time.textSize, timeHeight)
        }
        time.baselineAt((start + nameHeight + above).roundToInt())
    }
}
