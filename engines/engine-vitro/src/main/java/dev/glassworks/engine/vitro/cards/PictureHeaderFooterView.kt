/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * `hui-picture-header-footer` (frontend 20261125.1), an entities card's `header` or `footer` of `type: picture`: an
 * `img` (`display: block; width: 100%`) at the image's own shape, and nothing (0 px) until it has loaded. Its `alt` is
 * `alt_text`. It runs HA's `handleAction` with no entity of its own: a tap's `tap_action`, else More Info, which tells
 * in a toast that there's nothing to open; a hold or double tap only when the config gives one (`hasAction`).
 */
class PictureHeaderFooterView(private val ctx: VitroCardContext, config: JSONObject) : View(ctx.context) {
    private var bitmap: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dst = Rect()

    init {
        config.optString("alt_text", "").takeIf { it.isNotEmpty() }?.let { contentDescription = it }
        val tap = ActionConfig.parse(config.optJSONObject("tap_action"), "more-info")
        // HA's `hasAnyAction`: no `tap_action` counts as one (More Info), as does any action but `none`.
        val clickable = !config.has("tap_action") || tap.action != "none" ||
            listOf("hold_action", "double_tap_action").any { k -> config.optJSONObject(k)?.optString("action").let { it != null && it != "none" } }
        setGuardedClickListener { ctx.performAction(tap, null) }
        bindHoldAction(ctx, ActionConfig.parse(config.optJSONObject("hold_action"), "none"), null)
        bindDoubleTapAction(ctx, ActionConfig.doubleTap(config), null)
        if (clickable) VitroAccess.role(this, A11yRole.BUTTON)
        ctx.loadImage(config.optString("image"), this, fullColor = true) { bmp ->
            if (bmp != null) {
                bitmap = bmp
                requestLayout()
                invalidate()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val bmp = bitmap
        val height = if (bmp == null || bmp.width <= 0) 0 else (width.toFloat() * bmp.height / bmp.width).roundToInt()
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        dst.set(0, 0, width, height)
        canvas.drawBitmap(bmp, null, dst, paint)
    }
}
