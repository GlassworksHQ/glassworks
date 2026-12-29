/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.DrawsInBox
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** One item of a glance: its icon gives way to the entity's picture, a 40 px `state-badge` round the icon's middle. */
internal class GlanceItem(private val ctx: VitroCardContext, private val icon: View) : LinearLayout(ctx.context), DrawsInBox {
    private var picture: RowBadgePicture? = null
    private val pictureBox = Rect()

    fun setPicture(url: String?, entityId: String) {
        if (url == null && picture == null) return
        (picture ?: RowBadgePicture(this) { icon.visibility = if (picture?.hidesIcon == true) View.INVISIBLE else View.VISIBLE }
            .also { picture = it }).bind(ctx, url, entityId)
    }

    /** The picture's box, before there's one too: one that comes later asks for no layout, and the card decides its clip in one. */
    override val drawnBox: Rect?
        get() {
            if (icon.parent !== this) return null
            val size = ctx.px(40f)
            val left = icon.left + (icon.width - size) / 2
            val top = icon.top + (icon.height - size) / 2
            pictureBox.set(left, top, left + size, top + size)
            return pictureBox
        }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val picture = picture ?: return
        drawnBox?.let { picture.draw(canvas, it.left, it.top, it.width()) }
    }
}
