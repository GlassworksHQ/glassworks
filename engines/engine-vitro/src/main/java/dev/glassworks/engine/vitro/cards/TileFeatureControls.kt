/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.MUSHROOM_TEMPLATE
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.featureFill
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.SpillTouch
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import java.util.Locale
import dev.glassworks.engine.vitro.model.truthyText

// What HA 2026.12's tile features share (frontend 20261125.1): `ha-control-button-group`, the feature bits they read,
// and the tables HA builds the playback, vacuum and climate-mode controls from. Their views are in TileCardFeatures.kt.

/** Whether [s] has [bit] in `supported_features` (HA's `supportsFeature`). */
internal fun supports(s: EntityState?, bit: Int): Boolean =
    ((s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0) and bit != 0

/** One `ha-control-button` of a [ButtonGroup]: [key] names it, [onTap] runs unless it's [disabled]. */
internal class GroupButton(
    val key: String,
    val icon: String,
    val label: String,
    val disabled: Boolean,
    val activeColor: Int? = null,
    val onTap: () -> Unit,
)

/**
 * HA's `ha-control-button-group` of `ha-control-button`s as the card features style them (`card-feature-styles.ts`):
 * the buttons side by side, each as wide as the others, 12 px apart, each a 12 px rounded box on `--disabled-color` at
 * 20% with its 20 px icon at 95% in `--primary-text-color`; a disabled one keeps the fill, its icon in
 * `--disabled-text-color`, and sends nothing. The group is a flex row: its first button on the right in a right-to-left
 * page ([MirrorLinearLayout], #3104).
 */
internal class ButtonGroup(
    private val ctx: VitroCardContext,
    private val noStretch: Boolean = false,
    private val lineIcons: Boolean = false,
    private val guardTap: Boolean = false,
    private val absorbDisabled: Boolean = false,
    private val solidActive: Boolean = false,
) : MirrorLinearLayout(ctx.context) {
    private var keys: List<String>? = null
    private val views = ArrayList<Pair<FrameLayout, MdiIconView>>()
    private var current: List<GroupButton> = emptyList()

    init {
        orientation = HORIZONTAL
    }

    private val spill = if (noStretch) CardSpill(this) else null
    private val spillTouch = SpillTouch(this)
    private var overflows = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (spill == null) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Inline area controls prefer 48 CSS px each. The slotted buttons flex down to the
        // intrinsic 20 px icon, then overflow from the start edge of the end-aligned group.
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val gaps = ctx.px(12f) * (childCount - 1).coerceAtLeast(0)
        val natural = ctx.px(48f) * childCount + gaps
        val minimum = ctx.px(20f) * childCount + gaps
        setPaddingRelative((width - natural).coerceAtLeast(0), 0, 0, 0)
        clipToPadding = false
        super.onMeasure(MeasureSpec.makeMeasureSpec(maxOf(width, minimum), MeasureSpec.EXACTLY), heightMeasureSpec)
        setMeasuredDimension(width, measuredHeight)
        overflows = width < minimum
        updateSpill()
    }

    private fun updateSpill() {
        if (overflows) {
            spill?.spill()
            spillTouch.start()
        } else {
            spill?.unspill()
            spillTouch.stop()
        }
    }

    // A cached view comes back at the same size, with nothing in it measured again.
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Measured before it was here, it knew only the boxes round it then.
        spillTouch.stop()
        updateSpill()
    }

    override fun onDetachedFromWindow() {
        spill?.unspill()
        spillTouch.stop()
        super.onDetachedFromWindow()
    }

    fun bind(buttons: List<GroupButton>) {
        val previous = current
        current = buttons
        val k = buttons.map { it.key }
        var restoreFocus = -1
        if (k != keys) {
            // A newly available control can move the focused button. Match by key and occurrence.
            val focused = indexOfChild(focusedChild)
            previous.getOrNull(focused)?.let { button ->
                val occurrence = previous.take(focused).count { it.key == button.key }
                restoreFocus = k.indices.filter { k[it] == button.key }.getOrNull(occurrence) ?: -1
            }
            keys = k
            removeAllViews()
            views.clear()
            buttons.forEachIndexed { i, _ ->
                val icon = MdiIconView(ctx.context).apply { alpha = 0.95f }
                val box = (if (lineIcons) LineIconBox(ctx) else FrameLayout(ctx.context)).apply {
                    background = featureFill(ctx)
                    applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                    isFocusable = true
                    // ha-control-button: a `<button>` named by its label.
                    VitroAccess.role(this, A11yRole.BUTTON)
                    addView(icon, FrameLayout.LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
                    setGuardedClickListener { v -> if (v.isEnabled) current.getOrNull(i)?.takeIf { !it.disabled }?.onTap?.invoke() }
                    if (guardTap) ActionGestures.guardTap(this)
                }
                addView(box, LayoutParams(0, MATCH_PARENT, 1f).apply { if (i > 0) marginStart = ctx.px(12f) })
                views += box to icon
            }
        }
        buttons.forEachIndexed { i, b ->
            val (box, icon) = views[i]
            box.contentDescription = b.label
            box.isEnabled = !b.disabled
            box.isClickable = absorbDisabled || !b.disabled
            if (b.activeColor != null || previous.getOrNull(i)?.activeColor != null) {
                val color = b.activeColor ?: ctx.theme.color("disabled-color")
                val alpha = if (solidActive && b.activeColor != null) 1f else 0.2f
                (box.background as GradientDrawable).setColor(CardSurface.withAlpha(color, alpha))
            }
            val iconColor = when {
                solidActive && b.activeColor != null -> Color.WHITE
                b.activeColor != null -> b.activeColor
                b.disabled -> ctx.theme.disabledTextColor
                else -> ctx.theme.primaryTextColor
            }
            icon.setIcon(b.icon, iconColor)
            if (i == restoreFocus && box.isEnabled) box.requestFocus()
        }
    }
}

/** `CoverEntityFeature.SET_POSITION`, `ClimateEntityFeature` and `MediaPlayerEntityFeature` bits the features read. */
internal const val COVER_SET_POSITION = 4
internal const val CLIMATE_TARGET_TEMPERATURE = 1
internal const val CLIMATE_TARGET_TEMPERATURE_RANGE = 2
internal const val MEDIA_PAUSE = 1
internal const val MEDIA_VOLUME_SET = 4
internal const val MEDIA_VOLUME_MUTE = 8
internal const val MEDIA_PREVIOUS_TRACK = 16
internal const val MEDIA_NEXT_TRACK = 32
internal const val MEDIA_TURN_ON = 128
internal const val MEDIA_TURN_OFF = 256
internal const val MEDIA_VOLUME_STEP = 1024
internal const val MEDIA_STOP = 4096
internal const val MEDIA_PLAY = 16384
internal const val MEDIA_SHUFFLE_SET = 32768
internal const val MEDIA_REPEAT_SET = 262144

/** The target-temperature feature's debounce (`debounce(…, 1000)`). */
internal const val TARGET_TEMPERATURE_DEBOUNCE_MS = 1000L

/** The playback feature drops previous and next under this width (CSS px), with more than three buttons. */
internal const val MEDIA_NARROW_WIDTH = 200f

/**
 * The width (px) [v]'s box has inside [card] at the card's present width, worked out down from the card through the
 * boxes it sits in, not read from [v]: a feature, or the column it sits in, may not have been laid out since it came
 * back from under HA's not-found warning (GONE there, laid out at a width the card may no longer have), or ever. A
 * box at a set width (the inline slot, which the card sizes on each measure) has that width; one that fills its parent
 * has the parent's content box less its margins; one that shares a row by weight (the two columns under an inline
 * feature) has its share of what the row's margins leave. 0 or less while the card hasn't been laid out.
 */
internal fun featureBoxWidth(card: View, v: View): Int {
    if (v === card) return card.width
    val parent = v.parent as? ViewGroup ?: return v.width
    val lp = v.layoutParams
    fun margins(c: View) = (c.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.leftMargin + it.rightMargin } ?: 0
    val weight = (lp as? LinearLayout.LayoutParams)?.weight ?: 0f
    val shares = parent is LinearLayout && parent.orientation == LinearLayout.HORIZONTAL && weight > 0f && lp.width == 0
    if (lp.width > 0 && !shares) return lp.width
    if (lp.width != MATCH_PARENT && !shares) return v.width
    val inner = featureBoxWidth(card, parent) - parent.paddingLeft - parent.paddingRight
    if (!shares) return inner - margins(v)
    val shown = (0 until parent.childCount).map { parent.getChildAt(it) }.filter { it.visibility != View.GONE }
    val weighted = shown.filter { (it.layoutParams as? LinearLayout.LayoutParams)?.let { p -> p.weight > 0f && p.width == 0 } == true }
    val fixed = shown.filter { it !in weighted }
    // LinearLayout shares out what fixed-width siblings (e.g. an inline-below divider gutter) leave.
    if (fixed.any { it.layoutParams.width < 0 }) return v.width
    val fixedW = fixed.sumOf { it.layoutParams.width + margins(it) }
    val total = weighted.sumOf { (it.layoutParams as LinearLayout.LayoutParams).weight.toDouble() }
    if (total <= 0.0) return v.width
    return (((inner - fixedW - weighted.sumOf { margins(it) }).coerceAtLeast(0)) * weight / total).toInt()
}

/** HA's `MEDIA_PLAYER_PLAYBACK_CONTROLS_FEATURES` (`media-player-playback-controls.ts`): a control needs any of these. */
internal val MEDIA_CONTROL_FEATURES = linkedMapOf(
    "turn_on" to listOf(MEDIA_TURN_ON),
    "turn_off" to listOf(MEDIA_TURN_OFF),
    "power" to listOf(MEDIA_TURN_ON, MEDIA_TURN_OFF),
    "media_play" to listOf(MEDIA_PLAY),
    "media_pause" to listOf(MEDIA_PAUSE),
    "media_play_pause" to listOf(MEDIA_PLAY, MEDIA_PAUSE),
    "media_stop" to listOf(MEDIA_STOP),
    "media_previous_track" to listOf(MEDIA_PREVIOUS_TRACK),
    "media_next_track" to listOf(MEDIA_NEXT_TRACK),
    "volume_down" to listOf(MEDIA_VOLUME_STEP),
    "volume_up" to listOf(MEDIA_VOLUME_STEP),
    "volume_mute" to listOf(MEDIA_VOLUME_MUTE),
    "shuffle" to listOf(MEDIA_SHUFFLE_SET),
    "repeat" to listOf(MEDIA_REPEAT_SET),
)

/** HA's `getDefaultMediaPlayerControls`: an assumed-state player gets separate on, off, play and pause. */
internal fun defaultMediaControls(s: EntityState): List<String> =
    if (s.attributes["assumed_state"] == true) {
        listOf("turn_on", "turn_off", "media_previous_track", "media_play", "media_pause", "media_next_track")
    } else {
        listOf("power", "media_previous_track", "media_play_pause", "media_next_track")
    }

/** A playback button: [key] is the service it calls (HA's `action`), which also names it. */
internal class MediaButton(val key: String, val icon: String, val disabled: Boolean)

/** HA's `MEDIA_PLAYER_PLAYBACK_CONTROLS_BUTTONS`: the button [control] is for [s] now. */
internal fun mediaPlaybackButton(s: EntityState, control: String): MediaButton {
    val active = HaStateActive.of(s)
    val assumed = s.attributes["assumed_state"] == true
    val playing = s.state == "playing"
    // `hasMediaContext`: track controls only while there's something to play.
    val context = playing || s.state == "paused" || assumed
    return when (control) {
        "turn_on" -> MediaButton("turn_on", "mdi:power-on", s.state == "unavailable" || (active && !assumed))
        "turn_off" -> MediaButton("turn_off", "mdi:power-off", !active && !assumed)
        "power" -> MediaButton(if (active) "turn_off" else "turn_on", "mdi:power-standby",
            s.state == "unavailable" || !supports(s, if (active) MEDIA_TURN_OFF else MEDIA_TURN_ON))
        "media_play" -> MediaButton("media_play", "mdi:play", !assumed && (!active || playing))
        "media_pause" -> MediaButton("media_pause", "mdi:pause", !playing && !assumed)
        "media_play_pause" -> {
            val canPause = supports(s, MEDIA_PAUSE)
            when {
                !playing -> MediaButton("media_play", "mdi:play", !active)
                canPause -> MediaButton("media_pause", "mdi:pause", !active)
                else -> MediaButton("media_stop", "mdi:stop", !active)
            }
        }
        "media_stop" -> MediaButton("media_stop", "mdi:stop", !context)
        "media_previous_track" -> MediaButton("media_previous_track", "mdi:skip-previous", !context)
        "media_next_track" -> MediaButton("media_next_track", "mdi:skip-next", !context)
        "volume_down" -> MediaButton("volume_down", "mdi:volume-minus", !active)
        "volume_up" -> MediaButton("volume_up", "mdi:volume-plus", !active)
        "volume_mute" -> MediaButton("volume_mute", if (s.attributes["is_volume_muted"] == true) "mdi:volume-off" else "mdi:volume-high", !active)
        "shuffle" -> MediaButton("shuffle", if (s.attributes["shuffle"] == true) "mdi:shuffle" else "mdi:shuffle-disabled", !context)
        else -> MediaButton("repeat", when (s.attributes["repeat"]) {
            "all" -> "mdi:repeat"
            "one" -> "mdi:repeat-once"
            else -> "mdi:repeat-off"
        }, !context)
    }
}

/** `ui.card.media_player.<action>`, the name HA gives a playback button. */
internal fun mediaControlLabel(action: String): String = when (action) {
    "turn_on" -> HaText.ui("ui.card.media_player.turn_on")
    "turn_off" -> HaText.ui("ui.card.media_player.turn_off")
    "media_play" -> HaText.ui("ui.card.media_player.media_play")
    "media_pause" -> HaText.ui("ui.card.media_player.media_pause")
    "media_stop" -> HaText.ui("ui.card.media_player.media_stop")
    "media_previous_track" -> HaText.ui("ui.card.media_player.media_previous_track")
    "media_next_track" -> HaText.ui("ui.card.media_player.media_next_track")
    "volume_down" -> HaText.ui("ui.card.media_player.volume_down")
    "volume_up" -> HaText.ui("ui.card.media_player.volume_up")
    "volume_mute" -> HaText.ui("ui.card.media_player.volume_mute")
    "shuffle" -> HaText.ui("ui.card.media_player.shuffle")
    else -> HaText.ui("ui.card.media_player.repeat")
}

/** `VacuumEntityFeature` bits the commands read. */
internal const val VACUUM_PAUSE = 4
internal const val VACUUM_STOP = 8
internal const val VACUUM_RETURN_HOME = 16
internal const val VACUUM_LOCATE = 512
internal const val VACUUM_CLEAN_SPOT = 1024
internal const val VACUUM_STATE = 4096
internal const val VACUUM_START = 8192

/** HA's `VACUUM_COMMANDS_FEATURES`: each command, in HA's order, and the features any of which it needs. */
internal val VACUUM_COMMAND_FEATURES = linkedMapOf(
    "start_pause" to listOf(VACUUM_PAUSE, VACUUM_START),
    "stop" to listOf(VACUUM_STOP),
    "clean_spot" to listOf(VACUUM_CLEAN_SPOT),
    "locate" to listOf(VACUUM_LOCATE),
    "return_home" to listOf(VACUUM_RETURN_HOME),
)

/** HA's `VACUUM_DEFAULT_COMMANDS`. */
internal val VACUUM_DEFAULT_COMMANDS = listOf("start_pause", "stop", "return_home")

internal class VacuumButton(val icon: String, val label: String, val service: String, val disabled: Boolean)

/** HA's `VACUUM_COMMANDS_BUTTONS`: what [command]'s button is for [s] now. */
internal fun vacuumButton(s: EntityState, command: String): VacuumButton {
    val cleaning = s.state == "cleaning" || s.state == "on"
    return when (command) {
        "start_pause" -> when {
            // `start_pause`, for an old vacuum with neither STATE nor START.
            !supports(s, VACUUM_STATE) && !supports(s, VACUUM_START) && supports(s, VACUUM_PAUSE) ->
                VacuumButton("mdi:play-pause", HaText.ui("ui.dialogs.more_info_control.vacuum.start_pause"), "start_pause", false)
            cleaning && supports(s, VACUUM_PAUSE) ->
                VacuumButton("mdi:pause", HaText.ui("ui.dialogs.more_info_control.vacuum.pause"), "pause", false)
            // `canStart`.
            else -> VacuumButton("mdi:play", HaText.ui("ui.dialogs.more_info_control.vacuum.start"), "start", s.state == "unavailable" || cleaning)
        }
        "stop" -> VacuumButton("mdi:stop", HaText.ui("ui.dialogs.more_info_control.vacuum.stop"), "stop", s.state in setOf("docked", "off", "idle"))
        "clean_spot" -> VacuumButton("mdi:target-variant", HaText.ui("ui.dialogs.more_info_control.vacuum.clean_spot"), "clean_spot", false)
        "locate" -> VacuumButton("mdi:map-marker", HaText.ui("ui.dialogs.more_info_control.vacuum.locate"), "locate", false)
        // `canReturnHome`.
        else -> VacuumButton("mdi:home-import-outline", HaText.ui("ui.dialogs.more_info_control.vacuum.return_home"), "return_to_base",
            s.state == "unavailable" || s.state == "returning")
    }
}

/** HA's `HVAC_MODES`, the order `compareClimateHvacModes` sorts by. */
internal val HVAC_MODE_ORDER = listOf("auto", "heat_cool", "heat", "cool", "dry", "fan_only", "off")

/**
 * The climate-hvac-modes feature's options: the climate's `hvac_modes` sorted by [HVAC_MODE_ORDER] then reversed, or
 * HA's `filterModes`: the card's [configured] modes the climate has, in the card's order.
 */
internal fun hvacModeOptions(s: EntityState, configured: List<String>?): List<String> {
    val supported = (s.attributes["hvac_modes"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
    val ordered = supported.sortedBy { HVAC_MODE_ORDER.indexOf(it) }.reversed()
    return configured?.filter { it in ordered } ?: ordered
}

/** HA's `climateHvacModeIcon` (`data/climate.ts`). */
internal fun hvacModeIcon(mode: String): String = when (mode) {
    "cool" -> "mdi:snowflake"
    "dry" -> "mdi:water-percent"
    "fan_only" -> "mdi:fan"
    "auto" -> "mdi:thermostat-auto"
    "heat" -> "mdi:fire"
    "off" -> "mdi:power"
    "heat_cool" -> "mdi:sun-snowflake-variant"
    else -> "mdi:thermostat"
}

/**
 * The value text of an `ha-control-number-buttons` as HA paints it: `.value::before`, the 20% `--disabled-color` fill,
 * is positioned, so it paints over the value's text (not over the − and +, which sit outside `.value`): [fg] with
 * that fill on top.
 */
internal fun underNumberFill(ctx: VitroCardContext, fg: Int): Int = HaMotion.lerpColor(fg, disabledColor(ctx), 0.2f)

/**
 * The cover-position feature's color without a card `color`: `stateColorCss(stateObj)` under
 * `--state-cover-inactive-color: stateColorCss(stateObj, "open")`, so a closed cover takes its open color unless the
 * theme colors the closed state itself.
 */
internal fun TileCardView.coverPositionColor(s: EntityState): Int {
    val open = HaStateColor.of(cardContext, s, "open") ?: cardContext.theme.activeColor("cover")
    if (s.state == "unavailable" || HaStateActive.of(s)) return HaStateColor.of(cardContext, s) ?: open
    val key = s.state.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_")
    s.deviceClass?.let { dc -> HaStateColor.property(cardContext, "state-cover-$dc-$key-color")?.let { return it } }
    return HaStateColor.property(cardContext, "state-cover-$key-color") ?: open
}

/**
 * hui-card-features' `color`, which some features use instead of `--feature-color`: the tile's `color`
 * (`computeCssColor`), or the template card's rendered one; null without one.
 */
internal fun TileCardView.featureCssColor(): Int? = when {
    config.type == MUSHROOM_TEMPLATE -> templateTileColor
    isTile -> HaStateColor.cssColor(cardContext, config.raw.truthyText("color"))
    else -> null
}

/** HA's `filterModes` (`card-features/common/filter-modes.ts`): keeps [configured] modes that exist in [supported], in [configured]'s order. */
internal fun filterModes(supported: List<String>, configured: List<String>?): List<String> =
    if (configured != null) configured.filter { it in supported } else supported

/** `AlarmControlPanelEntityFeature` bits (`data/alarm_control_panel.ts`). */
internal const val ALARM_ARM_HOME = 1
internal const val ALARM_ARM_AWAY = 2
internal const val ALARM_ARM_NIGHT = 4
internal const val ALARM_ARM_CUSTOM_BYPASS = 16
internal const val ALARM_ARM_VACATION = 32

internal class AlarmModeSpec(val mode: String, val featureBit: Int?, val service: String, val icon: String)

/** HA's `ALARM_MODES` (`data/alarm_control_panel.ts`), in HA's exact key order. */
internal val ALARM_MODES: List<AlarmModeSpec> = listOf(
    AlarmModeSpec("armed_home", ALARM_ARM_HOME, "alarm_arm_home", "mdi:home"),
    AlarmModeSpec("armed_away", ALARM_ARM_AWAY, "alarm_arm_away", "mdi:lock"),
    AlarmModeSpec("armed_night", ALARM_ARM_NIGHT, "alarm_arm_night", "mdi:moon-waning-crescent"),
    AlarmModeSpec("armed_vacation", ALARM_ARM_VACATION, "alarm_arm_vacation", "mdi:airplane"),
    AlarmModeSpec("armed_custom_bypass", ALARM_ARM_CUSTOM_BYPASS, "alarm_arm_custom_bypass", "mdi:shield"),
    AlarmModeSpec("disarmed", null, "alarm_disarm", "mdi:shield-off"),
)

internal val ALARM_MODES_BY_NAME: Map<String, AlarmModeSpec> = ALARM_MODES.associateBy { it.mode }

/** HA's `supportedAlarmModes(stateObj)` (`data/alarm_control_panel.ts`). */
internal fun supportedAlarmModes(s: EntityState): List<String> =
    ALARM_MODES.filter { it.featureBit == null || supports(s, it.featureBit) }.map { it.mode }

/** HA's `ui.card.alarm_control_panel.modes.<mode>`. */
internal fun alarmModeLabel(mode: String): String = when (mode) {
    "armed_home" -> HaText.ui("ui.card.alarm_control_panel.modes.armed_home")
    "armed_away" -> HaText.ui("ui.card.alarm_control_panel.modes.armed_away")
    "armed_night" -> HaText.ui("ui.card.alarm_control_panel.modes.armed_night")
    "armed_vacation" -> HaText.ui("ui.card.alarm_control_panel.modes.armed_vacation")
    "armed_custom_bypass" -> HaText.ui("ui.card.alarm_control_panel.modes.armed_custom_bypass")
    else -> HaText.ui("ui.card.alarm_control_panel.modes.disarmed")
}

private val LOCK_WAITING_STATES = setOf("opening", "unlocking", "locking")

/** HA's `canLock(stateObj)` (`data/lock.ts`). */
internal fun canLock(s: EntityState): Boolean =
    s.state != "unavailable" && (s.attributes["assumed_state"] == true || (s.state != "locked" && s.state !in LOCK_WAITING_STATES))

/** HA's `canUnlock(stateObj)` (`data/lock.ts`). */
internal fun canUnlock(s: EntityState): Boolean =
    s.state != "unavailable" && (s.attributes["assumed_state"] == true || (s.state != "unlocked" && s.state !in LOCK_WAITING_STATES))

/**
 * HA's `ha-control-slider` `steppedValue(percentageToValue(frac))`: `boundedValue(Math.round(raw / step) * step)`
 * (HA snaps to multiples of `step` and clamps last to `[min, max]`, never throwing when `max <= min`).
 */
internal fun steppedSliderValue(frac: Float, min: Double, max: Double, step: Double): Double {
    if (max <= min) return min
    val raw = min + frac.coerceIn(0f, 1f).toDouble() * (max - min)
    val snapped = if (step > 0.0) ClimateTargets.roundToStep(Math.round(raw / step) * step, step) else raw
    return snapped.coerceIn(min, max)
}

/** HA's `--ha-color-border-neutral-quiet`: `--ha-color-neutral-40` (#5e5e5e) on dark, `--ha-color-neutral-90` (#e6e6e6) on light. */
internal fun borderNeutralQuiet(ctx: VitroCardContext): Int =
    ctx.theme.color("ha-color-border-neutral-quiet")
