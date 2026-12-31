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
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import kotlin.math.roundToInt

/** hui-cover-entity-row chooses by button features alone, unlike the sliders in More Info. */
internal class CoverRowButtons(
    private val ctx: VitroCardContext,
    private val entityId: String,
    row: LinearLayout,
    gap: Float,
    /** How far they reach past the row's end, CSS px. */
    overhang: Float = 8f,
    /** They tilt a cover that only tilts. */
    private val tilts: Boolean = true,
) {
    private val open = Button("open")
    private val stop = Button("stop")
    private val close = Button("close")
    private var mode = CoverMode.POSITION

    init {
        // HA's input slot stops clicks over the whole control, including hidden buttons and inline spaces.
        val controls = object : FrameLayout(ctx.context) {
            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                mirrorChildren(this)
            }
        }.apply {
            isClickable = true
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        // Snap both edges from the row end, including the [overhang], before converting to local bounds.
        val slots = listOf(open, stop, close)
        val size = 48f * ctx.dp
        fun distance(index: Int) = (slots.lastIndex - index) * (size + gap) - overhang * ctx.dp
        val end = distance(slots.lastIndex).roundToInt()
        val start = (distance(0) + size).roundToInt()
        row.addView(controls, LinearLayout.LayoutParams(start - end, size.roundToInt()).apply { marginEnd = end })
        slots.forEachIndexed { index, button ->
            val near = distance(index).roundToInt()
            val far = (distance(index) + size).roundToInt()
            controls.addView(button, FrameLayout.LayoutParams(far - near, size.roundToInt(), Gravity.END).apply {
                marginEnd = near - end
            })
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
        val tilt = tilts && s.supports(CoverFeatures.OPEN_TILT or CoverFeatures.STOP_TILT or CoverFeatures.CLOSE_TILT) &&
            !s.supports(CoverFeatures.OPEN or CoverFeatures.STOP or CoverFeatures.CLOSE)
        mode = if (tilt) CoverMode.TILT else CoverMode.POSITION
        open.bind(
            s.supports(if (tilt) CoverFeatures.OPEN_TILT else CoverFeatures.OPEN),
            if (tilt) CoverLogic.canOpenTilt(s, modern) else CoverState.canOpen(s, modern, HaRelease.has(HaChange.COVER_OPEN_NO_STOP, ctx.haConfig())),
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
            ctx.onColors(icon) { icon.tintColor = ink() }
            addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            setGuardedClickListener {
                if (isEnabled) {
                    val service = CoverLogic.service(CoverCommand(mode, action))
                    ctx.callService("cover", service, JSONObject().put("entity_id", entityId), null)
                }
            }
        }

        private fun ink() = if (isEnabled) ctx.cardInk else ctx.disabledRowIcon()

        fun bind(supported: Boolean, enabled: Boolean, image: String, label: String) {
            // Both ha-cover-controls and ha-cover-tilt-controls use visibility:hidden for missing features.
            visibility = if (supported) View.VISIBLE else View.INVISIBLE
            isEnabled = supported && enabled
            contentDescription = label
            icon.setIcon(image, ink())
        }
    }
}
