/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.MoreInfoKind
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.span
import org.json.JSONObject

/** more-info-cover in 2026.10 and 2026.11. MoreInfoRoute leaves covers with tilt to HA. */
internal class LegacyCoverDialog(
    private val host: MoreInfoHost,
    private val entityId: String,
    initial: EntityState?,
) : LinearLayout(host.ctx.context), MoreInfoBinding {
    private val ctx = host.ctx
    private val header = MoreInfoStateHeader(ctx)
    private val gap: View
    private val control = FrameLayout(context)
    private var modes: View? = null
    private val buttons = LinearLayout(context).apply { orientation = VERTICAL }
    private val slider: VerticalCoverSliderView?
    private val favorites: CoverFavoritesView?
    private val toggle: HaStateControlToggle?

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // Only .controls flexes. Favorites follow it, outside the two flexible gaps.
        gap = MoreInfoFlex.addGap(this)
        addView(control, LayoutParams(MATCH_PARENT, host.controlHeightPx))
        host.onResize { control.layoutParams = control.layoutParams.apply { height = host.controlHeightPx } }

        val features = (initial?.attributes?.get("supported_features") as? Number)?.toInt()
        val position = if (features == null) initial?.attributes?.get("current_position") != null
            else features and CoverFeatures.SET_POSITION != 0
        fun supports(bit: Int) = features == null || features and bit != 0
        val open = supports(CoverFeatures.OPEN)
        val close = supports(CoverFeatures.CLOSE)
        val stop = supports(CoverFeatures.STOP)
        if (open && close && !stop && !position) {
            fun icon(state: String) = MdiIcons.resolveIconName(null, initial?.copy(state = state))
            toggle = HaStateControlToggle(host, entityId, icon("open"), icon("closed"))
            control.addView(toggle, MATCH_PARENT, MATCH_PARENT)
        } else {
            toggle = null
            if (open) action("open_cover", "mdi:arrow-up", HaText.ui("ui.card.cover.open_cover"))
            if (stop && (open || close)) action("stop_cover", "mdi:stop", HaText.ui("ui.card.cover.stop_cover"))
            if (close) action("close_cover", "mdi:arrow-down", HaText.ui("ui.card.cover.close_cover"))
            control.addView(buttons, FrameLayout.LayoutParams(ctx.span(0f, 100f), MATCH_PARENT, Gravity.CENTER))
        }

        slider = if (position) VerticalCoverSliderView(context).apply {
            bubble = SliderBubble(ctx, this)
            contentDescription = HaText.ui("ui.card.cover.position")
            onRelease = { setPosition(it.toDouble()) }
            control.addView(this, FrameLayout.LayoutParams(ctx.span(0f, VerticalCoverSliderView.THICKNESS), MATCH_PARENT, Gravity.CENTER))
        } else null
        if (slider != null && (open || close || stop)) {
            // In these releases the valve labels are aliases for cover.switch_mode. December kept the valve keys.
            val group = HaIconToggleGroup(ctx, listOf(
                Triple("mdi:menu", HaText.ui("ui.dialogs.more_info_control.valve.switch_mode.position"), true),
                Triple("mdi:swap-vertical", HaText.ui("ui.dialogs.more_info_control.valve.switch_mode.button"), false),
            ))
            // Snap the edges of the 24 px gap, 48 px group and next 24 px gap together.
            modes = group
            addView(group, LayoutParams(WRAP_CONTENT, ctx.span(24f, 72f)).apply { topMargin = ctx.span(0f, 24f) })
            group.bind(true)
            buttons.visibility = GONE
            group.onPick = { lift ->
                group.bind(lift)
                slider.visibility = if (lift) VISIBLE else GONE
                buttons.visibility = if (lift) GONE else VISIBLE
            }
        }
        // more-info-cover renders nothing between the gaps for a cover that can't do anything.
        if (!position && !open && !close && !stop) control.visibility = GONE
        MoreInfoFlex.addGap(this)

        favorites = if (!position) null else CoverFavoritesView(ctx).apply {
            visibility = GONE
            onApply = ::setPosition
            onHold = {
                if (ctx.haUser().optBoolean("is_admin")) host.inFrontend(entityId, MoreInfoKind.EDIT_POSITIONS.key, EDITS_FAVORITES) else null
            }
            addFavoriteRow(this)
        }
    }

    /**
     * HA centers the controls under a header 96.8 CSS px tall and only then snaps to whole pixels. The rounded header
     * and gap can put them a pixel off, and the slider needs the fraction left over for its bar.
     */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val top = header.exactHeightPx
        if (top.isNaN()) return
        val below = (if (modes != null) 72f * ctx.dp else 0f) +
            (favorites?.takeIf { it.visibility != GONE }?.let { 24f * ctx.dp + it.height } ?: 0f)
        val centered = if (gap.height == 0) 0f else (b - t - top - control.height - below) / 2f
        val exact = top + centered
        val shift = Math.round(exact) - control.top
        control.offsetTopAndBottom(shift)
        modes?.offsetTopAndBottom(shift)
        slider?.topRemainder = exact - Math.round(exact)
    }

    private fun addFavoriteRow(row: CoverFavoritesView) {
        addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.span(72f, 96f) })
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, result, _ ->
            ctx.main.post {
                if (ok && result is JSONObject && !host.isDismissed && parent === host.body) {
                    bindFavorites(row, ctx.store[entityId], MoreInfoCoverView.favoritesOf(result, CoverMode.POSITION))
                }
            }
        }
    }

    private fun bindFavorites(row: CoverFavoritesView, state: EntityState?, values: List<Double>) {
        row.bind(values, CoverLogic.currentValue(state, CoverMode.POSITION), state == null || state.state == "unavailable", CoverMode.POSITION)
        row.visibility = if (values.isEmpty()) GONE else VISIBLE
    }

    private fun setPosition(value: Double) {
        val cur = ctx.store[entityId] ?: return
        if (host.isDismissed || parent !== host.body || cur.state == "unavailable") return
        val pos = MoreInfoCoverView.jsNumber(value)
        val next = cur.copy(state = if (value > 0) "open" else "closed", attributes = cur.attributes + ("current_position" to pos))
        ctx.callOptimistic(next, "cover", "set_cover_position", JSONObject().put("entity_id", entityId).put("position", pos))
    }

    private fun action(service: String, icon: String, label: String) {
        val button = HaControlButton(ctx, icon, label, 36f, 24f)
        button.tag = service
        button.setOnGuardedClick {
            if (button.isEnabled && button.isShown && !host.isDismissed) {
                ctx.callService("cover", service, JSONObject().put("entity_id", entityId), null)
            }
        }
        buttons.addView(button, LayoutParams(MATCH_PARENT, 0, 1f).apply { if (buttons.childCount > 0) topMargin = ctx.px(10f) })
    }

    override fun bind(state: EntityState?) {
        val pos = CoverLogic.number(state, "current_position")
        // A drag shows its value in the slider's bubble. The header stays on what HA reported.
        header.bind(state, stateText(state))
        toggle?.bind(state)
        for (i in 0 until buttons.childCount) {
            val button = buttons.getChildAt(i) as HaControlButton
            button.isEnabled = state != null && when (button.tag) {
                "open_cover" -> {
                    button.setIcon(CoverState.openIcon(state, modern = false))
                    CoverState.canOpen(state, modern = false)
                }
                "close_cover" -> {
                    button.setIcon(CoverState.closeIcon(state, modern = false))
                    CoverState.canClose(state)
                }
                else -> CoverLogic.canStop(state)
            }
        }
        slider?.apply {
            isEnabled = state != null && state.state != "unavailable"
            setColor(state?.let(::sliderColor) ?: ctx.theme.activeColor("cover"))
            setPercent(pos?.let(CoverLogic::jsRound) ?: 0)
        }
        favorites?.let { bindFavorites(it, state, it.values) }
    }

    /**
     * ha-state-control-cover-position gives `--state-cover-inactive-color` the open color, so a closed or unknown cover's
     * slider doesn't look disabled. A theme's color for the state itself still comes first.
     */
    private fun sliderColor(state: EntityState): Int? {
        if (state.state == "unavailable" || HaStateActive.of(state, state.state)) return HaStateColor.of(ctx, state)
        return state.deviceClass?.let { HaStateColor.property(ctx, "state-cover-$it-${state.state}-color") }
            ?: HaStateColor.property(ctx, "state-cover-${state.state}-color")
            ?: HaStateColor.of(ctx, state, "open")
    }

    internal companion object {
        /** `_stateOverride`: an active cover adds its position to its state, except at 0 and 100, checked before rounding. */
        fun stateText(state: EntityState?): String {
            if (state == null) return HaText.ui("state.default.unknown")
            val word = MoreInfoCoverView.stateWord(state)
            val pos = CoverLogic.number(state, "current_position") ?: CoverLogic.number(state, "current_tilt_position")
            if (state.isUnavailable || state.state == "closed" || pos == null || pos == 0.0 || pos == 100.0) return word
            return "$word · ${MoreInfoCoverView.formatPercent(pos)}"
        }
    }
}
