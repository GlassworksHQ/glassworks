/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import kotlin.math.roundToInt

/** hui-cover-entity-row chooses by button features alone, unlike the sliders in More Info. */
internal class CoverRowButtons(
    private val ctx: VitroCardContext,
    private val entityId: String,
    row: EntityRowLayout,
    gap: Float,
) {
    private val open = Button("open")
    private val stop = Button("stop")
    private val close = Button("close")
    private var mode = CoverMode.POSITION

    init {
        // HA separates 48 CSS px slots with inline spaces and hangs the last one 8 CSS px past the end.
        // Snap both edges from that same end so rounding a slot never shifts its neighbours. The row
        // mirrors the resulting bounds together, including any invisible buttons.
        val size = 48f * ctx.dp
        val slots = listOf(open, stop, close)
        var previousEnd = 0
        slots.forEachIndexed { index, button ->
            val distance = (slots.lastIndex - index) * (size + gap) - 8f * ctx.dp
            val start = (distance + size).roundToInt()
            val end = distance.roundToInt()
            row.addView(button, LinearLayout.LayoutParams(start - end, size.roundToInt()).apply {
                if (index > 0) marginStart = previousEnd - start
                if (index == slots.lastIndex) marginEnd = end
            })
            previousEnd = end
        }
    }

    fun update(s: EntityState?) {
        if (s == null) {
            for (button in listOf(open, stop, close)) {
                button.visibility = View.INVISIBLE
                button.isEnabled = false
            }
            return
        }
        val modern = HaRelease.has(HaChange.COVER_BUTTONS, ctx.haConfig())
        val tilt = s.supports(CoverFeatures.OPEN_TILT or CoverFeatures.STOP_TILT or CoverFeatures.CLOSE_TILT) &&
            !s.supports(CoverFeatures.OPEN or CoverFeatures.STOP or CoverFeatures.CLOSE)
        mode = if (tilt) CoverMode.TILT else CoverMode.POSITION
        open.bind(
            s.supports(if (tilt) CoverFeatures.OPEN_TILT else CoverFeatures.OPEN),
            if (tilt) CoverLogic.canOpenTilt(s, modern) else CoverState.canOpen(s, modern),
            if (tilt) "mdi:arrow-top-right" else CoverState.openIcon(s, modern),
            HaText.ui(if (tilt) "ui.card.cover.open_tilt_cover" else "ui.card.cover.open_cover"),
        )
        stop.bind(
            s.supports(if (tilt) CoverFeatures.STOP_TILT else CoverFeatures.STOP),
            CoverLogic.canStop(s), "mdi:stop", HaText.ui("ui.card.cover.stop_cover"),
        )
        close.bind(
            s.supports(if (tilt) CoverFeatures.CLOSE_TILT else CoverFeatures.CLOSE),
            if (tilt) CoverLogic.canCloseTilt(s, modern) else CoverState.canClose(s),
            if (tilt) "mdi:arrow-bottom-left" else CoverState.closeIcon(s, modern),
            HaText.ui(if (tilt) "ui.card.cover.close_tilt_cover" else "ui.card.cover.close_cover"),
        )
    }

    private inner class Button(action: String) : FrameLayout(ctx.context) {
        private val icon = MdiIconView(ctx.context)

        init {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT) }
            applyHaRipple(this, 999f, ctx.theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON)
            addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            setGuardedClickListener {
                if (isEnabled) {
                    val service = CoverLogic.service(CoverCommand(mode, action))
                    ctx.callService("cover", service, JSONObject().put("entity_id", entityId), null)
                }
            }
        }

        fun bind(supported: Boolean, enabled: Boolean, image: String, label: String) {
            // Both ha-cover-controls and ha-cover-tilt-controls use visibility:hidden for missing features.
            visibility = if (supported) View.VISIBLE else View.INVISIBLE
            isEnabled = supported && enabled
            contentDescription = label
            icon.setIcon(image, if (isEnabled) ctx.theme.primaryTextColor else LightCardView.disabledButtonColor(ctx.theme))
        }
    }
}
