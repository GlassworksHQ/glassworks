/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHaActions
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
        // The img's `alt`: `alt_text`; an empty one is decorative and names nothing.
        config.optString("alt_text", "").takeIf { it.isNotEmpty() }?.let { contentDescription = it }
        bindHaActions(ctx, config, null, defaultTap = "more-info", defaultHold = "none")
        // HA's `hasAnyAction` (no `tap_action`, or any `tap_action`, `hold_action` or `double_tap_action` but `none`,
        // `{}` included) gives the img its `tabindex`; without one it takes no press and no focus. An image either way.
        fun has(k: String) = config.optJSONObject(k)?.let { it.optString("action") != "none" } ?: false
        val clickable = config.optJSONObject("tap_action") == null || has("tap_action") || has("hold_action") || has("double_tap_action")
        VitroAccess.role(this, A11yRole.IMAGE)
        if (!clickable) {
            isClickable = false
            isLongClickable = false
            isFocusable = false
        }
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
