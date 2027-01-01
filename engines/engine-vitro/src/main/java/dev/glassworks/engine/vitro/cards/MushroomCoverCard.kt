/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.i18n.Catalog

private val T = Catalog("vitro")

/**
 * `custom:mushroom-cover-card` with controls: the state and position under the name ("Open ⸱ 100%"), and the open /
 * stop / close buttons (`show_buttons_control`), the position slider (`show_position_control`) or the tilt slider
 * (`show_tilt_position_control`), with Mushroom's one button to the next of them.
 */
class MushroomCoverCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    private val row = controlRow()
    /** Mushroom's `_controls`, in its order: the first one the cover has shows, and a button moves on to the next. */
    private val coverControls = listOfNotNull(
        "buttons_control".takeIf { config.raw.optBoolean("show_buttons_control") },
        "position_control".takeIf { config.raw.optBoolean("show_position_control") },
        "tilt_position_control".takeIf { config.raw.optBoolean("show_tilt_position_control") },
    )
    private var activeControl = coverControls.firstOrNull()
    private val slider = if ("position_control" in coverControls)
        mushroomSlider(mushroomCoverColor(ctx, "open")) { frac ->
            // cover-position-control.ts: mushroom-slider keeps the dropped position (callShowing).
            val pos = (frac * 100f).roundToInt()
            callShowing({ it.copy(attributes = it.attributes + ("current_position" to pos)) }, "cover", "set_cover_position") { it.put("position", pos) }
        } else null
    /**
     * `mushroom-cover-tilt-position-control` (Mushroom 5.3.0): `current_tilt_position` on a striped track with the
     * indicator at it (no fill), in the position slider's colors; it sends `set_cover_tilt_position`.
     */
    private val tiltSlider = if ("tilt_position_control" in coverControls)
        mushroomSlider(mushroomCoverColor(ctx, "open")) { frac ->
            // cover-tilt-position-control.ts: the slider keeps the dropped tilt (callShowing).
            val tilt = (frac * 100f).roundToInt()
            callShowing({ it.copy(attributes = it.attributes + ("current_tilt_position" to tilt)) }, "cover", "set_cover_tilt_position") {
                it.put("tilt_position", tilt)
            }
        }
            .apply { tiltStripes = true } else null
    /**
     * `mushroom-cover-buttons-control` (Mushroom 5.3.0): open, stop and close, each only when the cover supports it
     * (`supported_features` OPEN 1, STOP 8, CLOSE 2) and each disabled while it can't act. Open and close: an
     * unavailable cover, or one fully open (`current_position` 100, else `open`) or opening (closed or closing), unless
     * its state is assumed ([CoverState]); stop: an unavailable cover only. Open and close take the device class's
     * icons (sideways for an awning, curtain, door or gate).
     */
    private val buttons: List<Pair<Int, FrameLayout>> = if ("buttons_control" in coverControls) listOf(
        COVER_OPEN to mushroomButton("mdi:arrow-up", T("vitro.cover.open")) { call("cover", "open_cover") },
        COVER_STOP to mushroomButton("mdi:stop", T("vitro.cover.stop")) { call("cover", "stop_cover") },
        COVER_CLOSE to mushroomButton("mdi:arrow-down", T("vitro.cover.close")) { call("cover", "close_cover") },
    ) else emptyList()
    /**
     * Mushroom's `renderNextControlButton`: one button, with the icon of the control after the active one (the first
     * after the last), shown while the cover has another. Its description names that control.
     */
    private val nextButton: FrameLayout? = if (coverControls.size > 1) mushroomButton(COVER_CONTROL_ICONS.getValue(coverControls[1]), coverControls[1]) {
        nextControl(available(lastState))?.let { activeControl = it; showActive() }
    } else null

    /**
     * The state the controls were last chosen for ([available]). Declared before `init`: `start()` renders the stored
     * state there, and an initializer after it would reset what that render set (Greptile on #799: switching controls
     * then found no state, and hid every control).
     */
    private var lastState: EntityState? = null

    init {
        buttons.forEach { (_, b) -> addCell(row, b) }
        slider?.let { addCell(row, it, fill = true) }
        slider?.showWhileSliding({ eid?.let { ctx.store[it] } }, { s, at -> s.with("current_position", (at * 100f).roundToInt()) }) {
            setSecondary(mushroomStateLine(config.type, it))
        }
        tiltSlider?.let { addCell(row, it, fill = true) }
        nextButton?.let { row.addView(it, LinearLayout.LayoutParams(ctx.px(controlButtonWidth), ctx.px(controlHeight)).apply { marginStart = ctx.px(controlGap) }) }
        showActive()
        start()
    }

    /**
     * Mushroom's `_controls` for [s]: the configured controls the cover supports (buttons with OPEN, CLOSE or STOP;
     * the position slider with SET_POSITION 4; the tilt slider with SET_TILT_POSITION 128), none without a state.
     */
    private fun available(s: EntityState?): List<String> = if (s == null) emptyList() else coverControls.filter { c ->
        when (c) {
            "buttons_control" -> s.supports(COVER_OPEN or COVER_CLOSE or COVER_STOP)
            "position_control" -> s.supports(COVER_SET_POSITION)
            "tilt_position_control" -> s.supports(COVER_SET_TILT_POSITION)
            else -> false
        }
    }

    /** Mushroom's `_nextControl`: the control after the active one in [available], else the first. */
    private fun nextControl(available: List<String>): String? {
        val active = activeControl ?: return null
        return available.getOrNull(available.indexOf(active) + 1) ?: available.firstOrNull()
    }

    private fun showActive() {
        val available = available(lastState)
        // Mushroom's updateActiveControl: the active control stays while the cover has it, else the first it has.
        if (activeControl !in available) activeControl = available.firstOrNull()
        // cover-card.ts: `this._controls.length > 0`, else no actions block, nor its padding.
        controls.visibility = if (available.isEmpty()) GONE else VISIBLE
        bindButtons(lastState)
        slider?.visibility = if (activeControl == "position_control") VISIBLE else GONE
        tiltSlider?.visibility = if (activeControl == "tilt_position_control") VISIBLE else GONE
        // Mushroom's next-control button: only while there's a next control that isn't the active one.
        nextButton?.let { b ->
            val next = nextControl(available)?.takeIf { it != activeControl }
            b.visibility = if (next == null) GONE else VISIBLE
            if (next != null && b.contentDescription != next) {
                b.contentDescription = next
                (b.getChildAt(0) as? MdiIconView)?.let { it.setIcon(COVER_CONTROL_ICONS.getValue(next), it.tintColor) }
            }
        }
    }

    override fun render(s: EntityState?) {
        // Mushroom: `--rgb-state-cover-open` while open or opening, the disabled color otherwise. The controls stay: cover-card.ts has no
        // `collapsible_controls`, which only its size reads (base-card.ts, [HaGridSize.mushroomGrid]).
        val open = s != null && mushroomActive(s)
        val icon = MdiIcons.resolveIconName(null, s)
        mushroomIconColor(config.type, config.raw, s, ctx)?.let { setShape(icon, it, true) } ?: setShapeDisabled(icon)
        val pos = (s?.attributes?.get("current_position") as? Number)?.toInt()
        // Mushroom: HA's state label, then a position that isn't 0 ("Open ⸱ 100%").
        setSecondary(s?.let { mushroomStateLine(config.type, it) } ?: "…")
        // `--slider-color`: the state's color, whatever it is. An unavailable cover's slider has the disabled look.
        for (it in listOfNotNull(slider, tiltSlider)) if (!open) it.inactiveColor = mushroomCoverColor(ctx, s?.state)
        slider?.setValue((pos ?: 0) / 100f, active = open)
        val tilt = (s?.attributes?.get("current_tilt_position") as? Number)?.toDouble()?.roundToInt()
        tiltSlider?.setValue((tilt ?: 0) / 100f, active = open)
        // mushroom-slider `.disabled` (`!isAvailable`): an unavailable cover's sliders take no touch.
        val usable = s != null && s.state != "unavailable"
        slider?.isEnabled = usable
        tiltSlider?.isEnabled = usable
        lastState = s
        showActive()
    }

    /** The buttons [s] supports, shown while they are the active control, each enabled while it can act. */
    private fun bindButtons(s: EntityState?) {
        var first = true
        // Mushroom ships its own copy of HA's cover helpers as they were before 2026.12 (`modern = false`).
        for ((bit, b) in buttons) {
            val shown = activeControl == "buttons_control" && s != null && s.supports(bit)
            b.visibility = if (shown) VISIBLE else GONE
            if (!shown || s == null) continue
            // mushroom-button-group: no gap where a button isn't drawn.
            (b.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                val start = if (first) 0 else ctx.px(sizes.spacingDp)
                if (lp.marginStart != start) { lp.marginStart = start; b.layoutParams = lp }
            }
            first = false
            when (bit) {
                COVER_OPEN -> (b.getChildAt(0) as? MdiIconView)?.let { it.setIcon(CoverState.openIcon(s, modern = false), it.tintColor) }
                COVER_CLOSE -> (b.getChildAt(0) as? MdiIconView)?.let { it.setIcon(CoverState.closeIcon(s, modern = false), it.tintColor) }
            }
            setMushroomButtonEnabled(b, when (bit) {
                COVER_OPEN -> CoverState.canOpen(s, modern = false)
                COVER_CLOSE -> CoverState.canClose(s)
                else -> s.state != "unavailable"
            })
        }
    }

    private companion object {
        /** `CoverEntityFeature`: OPEN, CLOSE and STOP. */
        const val COVER_OPEN = 1
        const val COVER_CLOSE = 2
        const val COVER_STOP = 8
        const val COVER_SET_POSITION = 4
        const val COVER_SET_TILT_POSITION = 128

        /** Mushroom's cover CONTROLS_ICONS. */
        val COVER_CONTROL_ICONS = mapOf(
            "buttons_control" to "mdi:gesture-tap-button",
            "position_control" to "mdi:gesture-swipe-horizontal",
            "tilt_position_control" to "mdi:rotate-right",
        )
    }
}

internal object MushroomCoverCardSpec : CardSpec(
    type = "custom:mushroom-cover-card",
    build = { if (mushroomOnTile(card)) TileCardView(ctx, card) else MushroomCoverCardView(ctx, card) },
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
