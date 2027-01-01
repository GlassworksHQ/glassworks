/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.view.View
import dev.glassworks.engine.vitro.ui.SmallPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * The picture at the start of a Mushroom chip (`shared/chip.ts` `.avatar`): `--avatar-size` square, `object-fit: cover`,
 * round unless `--chip-avatar-border-radius` says otherwise, `--chip-avatar-padding` from the chip's start. [chip] draws
 * it: a chip has no view more for it. Nothing shows until it has loaded, as with the web's `<img>`.
 */
internal class ChipAvatar(private val ctx: VitroCardContext, private val chip: View, private val style: ChipStyle.Avatar) {
    private val sizePx = Math.round(style.size * ctx.dp)
    private val loader = SmallPicture(ctx, chip, style.size) { sizePx to sizePx }
    private var shown: RoundedCoverDrawable? = null

    /** Loads [url]; the one before it goes at once. Null for none. */
    fun show(url: String?) {
        shown = null
        loader.clear()
        if (url != null) loader.load(url) { bitmap ->
            shown = bitmap?.let { RoundedCoverDrawable(it, ctx.dp) { style.corners } }
            chip.invalidate()
        }
    }

    /** Draws it inside the chip's [border], each edge on the px it falls on, as GeckoView snaps an image's box. */
    fun draw(canvas: Canvas, border: Int, rtl: Boolean) {
        val picture = shown ?: return
        val size = style.size * ctx.dp
        val near = border + style.padding * ctx.dp
        val left = if (rtl) chip.width - near - size else near
        val top = (chip.height - size) / 2f
        picture.setBounds(Math.round(left), Math.round(top), Math.round(left + size), Math.round(top + size))
        picture.draw(canvas)
    }
}
