/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/**
 * What `hui-fan-entity-row.ts` has in place of the switch for a fan that can't be turned on or off and has more than 6
 * speeds: a speed slider and the state, in [view]. With fewer it's the state alone, and any other fan has its switch, both of
 * them the row's own ([EntityRowSupport.RowMode.FAN]).
 */
internal class FanRow(ctx: VitroCardContext, entityId: String, private val name: () -> String, rowContentWidth: () -> Int) {
    // `_selectedValueChanged`: nothing for the speed it already has.
    private val slider = HaRowSlider(ctx, stepsFromZero = true) { v ->
        if (v != EntityRowControls.numberAttr(ctx.store[entityId], "percentage")) ctx.callOptimistic(
            ctx.proposed(entityId, null, "percentage" to v), "fan", "set_percentage",
            JSONObject().put("entity_id", entityId).put("percentage", EntityRowControls.jsonNumber(v)),
        )
    }
    private val speeds = SliderAndState(ctx, slider, rowContentWidth)
    val view: View = EntityRowControls.NumberHolder(ctx.context).apply {
        clipChildren = false
        addView(speeds, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL or Gravity.END))
    }

    /** Shows [s]'s speed. Whether it does: not for a fan with a switch, or with a few speeds. */
    fun bind(s: EntityState?): Boolean {
        val step = EntityRowControls.numberAttr(s, "percentage_step")?.takeIf { it > 0.0 } ?: 1.0
        val slides = s != null && !turnsOnOrOff(s) && supports(s, SET_SPEED) && FanSpeeds.defaultStyle(step) == "slider"
        view.visibility = if (slides) View.VISIBLE else View.GONE
        if (s == null || !slides) return false
        // The slider reads a number entity: this is the fan's speed as one.
        val percentage = EntityRowControls.numberAttr(s, "percentage") ?: 0.0
        val state = if (s.isUnavailable) s.state else EntityRowControls.jsNumberText(percentage)
        slider.bind(s.copy(state = state, attributes = mapOf("min" to 0, "max" to 100, "step" to step)), name())
        speeds.show(s.plainState())
        return true
    }

    companion object {
        private const val SET_SPEED = 1
        private const val TURN_OFF = 16
        private const val TURN_ON = 32

        /** `supportsOnOff`. */
        fun turnsOnOrOff(s: EntityState?): Boolean = supports(s, TURN_ON) || supports(s, TURN_OFF)
    }
}
