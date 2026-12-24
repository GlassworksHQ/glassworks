/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.ui.Inter

/**
 * An integration's picture where HA draws a cause's icon (`ha-domain-icon` with `brand-fallback`): an `img` [sizeCss] px
 * wide, which stands on the baseline of a line of [fontCss] px text. So the box is taller than the picture by what such
 * a line has under its baseline, and centered it puts the picture that much higher than an icon. [picture] null: its
 * place, still empty.
 */
@SuppressLint("ViewConstructor")
internal class BrandBadge(ctx: VitroCardContext, picture: View?, sizeCss: Float, fontCss: Float) : FrameLayout(ctx.context) {
    /** The box's height, app units ([GeckoSnap]) and px. */
    val heightAu: Int
    val heightPx: Int

    init {
        val paint = Paint().apply {
            typeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, fontCss)
            textSize = fontCss * ctx.dp * ctx.theme.fontScale
        }
        val line = GeckoSnap.lineAu(paint, ctx.dp)
        heightAu = Math.round(sizeCss * AU_PER_CSS) + line - GeckoSnap.baselineInLine(paint, line, ctx.dp)
        heightPx = Math.round(heightAu / GeckoSnap.perPx(ctx.dp).toFloat())
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (picture != null) addView(picture, LayoutParams(ctx.px(sizeCss), ctx.px(sizeCss), Gravity.TOP))
    }
}
