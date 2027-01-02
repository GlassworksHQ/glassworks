/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.bindHaActions
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.displayWidthPx
import dev.glassworks.engine.vitro.ui.hasConfiguredAction
import org.json.JSONObject
import kotlin.math.max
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
    private val sized = SizedPicture(ctx, this) {
        if (width <= 0) null
        else PictureBox(width, 0, fills = false, most = max(resources.displayWidthPx, resources.displayHeightPx), across = width.toFloat(), maxPixels = BigPictures.MAX_CARD_PIXELS)
    }

    /** Currently shown bitmap (tests). */
    internal val shownBitmapForTests: Bitmap? get() = bitmap

    init {
        bindHaActions(ctx, config, null, defaultTap = "more-info", defaultHold = "none")
        // HA's `hasAnyAction` (no `tap_action`, or any `tap_action`, `hold_action` or `double_tap_action` but `none`,
        // `{}` included) gives the img its `tabindex`; without one it takes no press and no focus. An image either way.
        fun has(k: String) = hasConfiguredAction(config, k)
        val clickable = config.actionOf("tap_action") == null || has("tap_action") || has("hold_action") || has("double_tap_action")
        VitroAccess.role(this, A11yRole.IMAGE)
        // The img's `alt`: `alt_text`, and an empty one is decorative and names nothing. With no `alt_text` the img has
        // no name of its own and a screen reader reads its file's name: one that takes a press is named that way.
        val alt = if (config.has("alt_text") && !config.isNull("alt_text")) config.optString("alt_text") else null
        contentDescription = when {
            alt != null -> alt.ifEmpty { null }
            clickable -> fileName(config.text("image").orEmpty())
            else -> null
        }
        if (!clickable) {
            isClickable = false
            isLongClickable = false
            isFocusable = false
        }
        sized.load(config.text("image").orEmpty()) { bmp ->
            if (bmp != null && !bmp.isRecycled) {
                val had = bitmap != null
                bitmap = bmp
                val ratio = VitroImageCache.ratioOf(bmp)
                val wantH = if (ratio > 0f && ratio.isFinite() && width > 0) (width / ratio).roundToInt() else -1
                if (!had || (wantH >= 0 && wantH != height)) requestLayout()
                invalidate()
            }
        }
    }

    /** The last part of [url]'s path ("album.png"), decoded; null for a `data:` image, which has no file. */
    private fun fileName(url: String): String? {
        if (url.trimStart().startsWith("data:")) return null
        val name = url.substringBefore('#').substringBefore('?').trimEnd('/').substringAfterLast('/')
        return runCatching { java.net.URLDecoder.decode(name, "UTF-8") }.getOrDefault(name).ifBlank { null }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val bmp = bitmap?.takeIf { !it.isRecycled }
        val ratio = bmp?.let { VitroImageCache.ratioOf(it) }?.takeIf { it > 0f && it.isFinite() }
        val height = if (ratio == null) 0 else (width / ratio).roundToInt()
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap?.takeIf { !it.isRecycled } ?: return
        dst.set(0, 0, width, height)
        canvas.drawBitmap(bmp, null, dst, paint)
    }
}
