/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * hui-image's `#brokenImage` (the same in 2026.10, .11 and .12): a gray box with a 36 px broken picture in the middle, in place
 * of one that can't be loaded, over [under] in [card] and below what lies on the picture. It keeps the box the picture had, or
 * would have. Only for one that isn't there ([dev.glassworks.engine.vitro.ui.LoadedPicture.refused]), not for one that got no
 * answer, which comes by itself when the connection is back.
 *
 * It's one picture's: another one, or none, takes it away as the card asks for it ([asked]), where Home Assistant leaves it until
 * another has loaded. It also goes when this one comes after all. Made when it's first needed.
 */
internal class BrokenPicture(
    private val ctx: VitroCardContext,
    private val card: ViewGroup,
    private val box: () -> ViewGroup.LayoutParams = { FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT) },
    private val under: () -> View,
) {
    var view: View? = null
        private set

    val shown: Boolean get() = view?.visibility == View.VISIBLE

    /** The picture it stands for. */
    private var url: String? = null

    /**
     * The card asks for [url] now, or for none: another picture's box is over, whatever becomes of this one. An entity's address has a
     * new token or state again and again (`/api/image_proxy/image.a?token=…`): it's the same picture, whose box stays until it loads,
     * so one that's still missing doesn't blink.
     */
    fun asked(url: String?) { if (url?.substringBefore('?') != this.url?.substringBefore('?')) hide() }

    /** [url] isn't there. */
    fun show(url: String) {
        this.url = url
        val v = view ?: FrameLayout(ctx.context).apply {
            setBackgroundColor(GREY)
            addView(MdiIconView(ctx.context).apply { setIcon("mdi:image-broken", ICON) }, FrameLayout.LayoutParams(ctx.px(36f), ctx.px(36f), Gravity.CENTER))
            card.addView(this, card.indexOfChild(under()) + 1, box())
            view = this
        }
        v.visibility = View.VISIBLE
    }

    fun hide() {
        url = null
        view?.visibility = View.GONE
    }

    private companion object {
        /** CSS `grey`; Android's own gray is lighter. */
        const val GREY = 0xFF808080.toInt()

        /** `image-broken.svg`'s own fill. */
        const val ICON = 0xFF505050.toInt()
    }
}
