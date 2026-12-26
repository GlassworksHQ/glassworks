/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.view.View
import kotlin.math.max

/**
 * A picture drawn small in [owner] (a person on a tile, a row's logo), read at one to two times that size and in full color (#4039): a
 * 512 px portrait in a 48 px circle takes 0.06 MB for its 0.5. [drawn] is how large it's drawn now, px, across and down, 0 while that isn't
 * known: [usual] CSS px till then. Drawn larger later, it's read again; what's shown stays until the larger one is there.
 */
internal class SmallPicture(
    private val ctx: VitroCardContext, private val owner: View, private val usual: Float = 48f, private val drawn: () -> Pair<Int, Int>,
) : View.OnLayoutChangeListener {
    private var url: String? = null
    private var public = false
    private var show: ((Bitmap?) -> Unit)? = null
    private var turn = 0

    /** The size the one shown was read for, 0 while there's none. */
    private var readFor = 0
    private var asking = 0

    /** Loads [url] and hands it to [done], null when there's none, and again if it's drawn larger later. */
    fun load(url: String, public: Boolean = false, done: (Bitmap?) -> Unit) {
        clear()
        this.url = url
        this.public = public
        show = done
        owner.addOnLayoutChangeListener(this)
        ask(size())
    }

    fun clear() {
        turn++
        url = null
        show = null
        readFor = 0
        asking = 0
        owner.removeOnLayoutChangeListener(this)
    }

    /** Lets go of another picture than [url]. One of [url] may still come: Home Assistant didn't answer, and is asked again once it's back. */
    fun clearUnless(url: String) { if (this.url != url) clear() }

    private fun size(): Pair<Int, Int> = drawn().takeIf { it.first > 0 && it.second > 0 } ?: ctx.px(usual).let { it to it }

    private fun ask(at: Pair<Int, Int>) {
        val url = url ?: return
        val mine = turn
        val side = max(at.first, at.second)
        asking = side
        ctx.loadImage(url, owner, public = public, box = PictureBox(at.first, at.second, fills = true, most = VitroCardContext.MAX_IMAGE_DIM, small = true)) { got ->
            if (mine != turn || side < asking) return@loadImage
            if (got == null) { if (readFor == 0) show?.invoke(null) else asking = readFor; return@loadImage }
            readFor = side
            show?.invoke(got)
        }
    }

    /** Asks for a larger one where it's drawn larger than what it was read for. */
    fun look() {
        if (url == null || readFor == 0) return
        val at = drawn()
        if (max(at.first, at.second) > asking) ask(at)
    }

    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) = look()
}
