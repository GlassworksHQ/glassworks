/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.MdiIconView

/**
 * `ha-control-select-menu`'s trigger (the select feature, Mushroom's select card, and More Info's
 * [HaControlSelectMenu] and select row): a row whose fill is `.select-anchor:before`,
 * `--control-select-menu-background-color` (the disabled color) at 20%. That's a positioned pseudo-element, and the
 * value isn't positioned, so HA paints the fill over it, not under: the value reads dimmer than its
 * `--primary-text-color` (225 to 194 on HA's dark theme). The icon and the arrow are `ha-svg-icon`s (an `ha-icon`
 * holds one), whose `:host` is `position: relative` (`src/components/ha-svg-icon.ts`): positioned too and later in tree
 * order, they paint over the fill at full color (device parity run: HA's arrow at 225, Vitro's at 194 under the fill).
 * [fill] draws the same way here: over the children, then the icons ([MdiIconView]) over it; the ripple (the
 * foreground) still draws over all of them.
 */
internal open class HaSelectMenuBox(context: Context, private val fill: Drawable) : LinearLayout(context) {
    /** True while [dispatchDraw] draws the children under the fill, which leaves the icons for after it. */
    private var underFill = false

    override fun dispatchDraw(canvas: Canvas) {
        underFill = true
        try {
            super.dispatchDraw(canvas)
        } finally {
            underFill = false
        }
        fill.setBounds(0, 0, width, height)
        fill.draw(canvas)
        val time = drawingTime
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is MdiIconView && (child.visibility == VISIBLE || child.animation != null)) drawChild(canvas, child, time)
        }
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean =
        if (underFill && child is MdiIconView) false else super.drawChild(canvas, child, drawingTime)

    companion object {
        /** The value's `letter-spacing`: `.select-anchor`'s 0.25px, which `.value` inherits, on its 14 px. */
        const val VALUE_LETTER_SPACING_EM = 0.25f / 14f
    }
}
