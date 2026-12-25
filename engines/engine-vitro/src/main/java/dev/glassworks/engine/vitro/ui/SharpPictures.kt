/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import java.util.IdentityHashMap
import java.util.WeakHashMap

/**
 * Who uses each sharp picture ([BigPictures]) in this app, and the end of one nobody does (#4153). Left to Android's collector, one a card
 * let go of stays for a long time, with the copy the graphics chip has of it: a page of twenty photos took twice its limit on an S1.
 *
 * It's freed once a frame has been drawn since, and only where it's certain that nothing draws it any more: not while another card uses
 * it, a small copy is being made of it, or the view it was in still has it, is on a hardware layer or is fading. Those stay the
 * collector's. A view that has a freed one all the same draws nothing ([PhotoView]). Main thread.
 */
internal object SharpPictures {
    /** The sharp picture each card shows. A card that's gone without a word drops out by itself. */
    private val shown = WeakHashMap<SizedPicture, Bitmap>()

    /** Those a small copy is being made of, and how many at once. */
    private val copied = IdentityHashMap<Bitmap, Int>()

    /** How many were freed, and how many left to the collector, so far (tests, and measurements). */
    var freed = 0
        private set
    var left = 0
        private set

    /** [owner] shows [bitmap] now, null for one that isn't sharp: what it showed before may go. */
    fun shows(owner: SizedPicture, bitmap: Bitmap?) {
        VitroThreads.assertMain("SharpPictures.shows")
        val before = if (bitmap == null) shown.remove(owner) else shown.put(owner, bitmap)
        if (before != null && before !== bitmap) letGo(before, owner.view)
    }

    /** [owner] shows nothing more, though its view may still have the picture: that one is the collector's. */
    fun forget(owner: SizedPicture) {
        if (shown.remove(owner) != null) left++
    }

    fun copying(bitmap: Bitmap) {
        VitroThreads.assertMain("SharpPictures.copying")
        copied[bitmap] = (copied[bitmap] ?: 0) + 1
    }

    /** The copy for [view] is made, or came to nothing. */
    fun copiedFrom(bitmap: Bitmap, view: View) {
        VitroThreads.assertMain("SharpPictures.copiedFrom")
        val n = (copied[bitmap] ?: return) - 1
        if (n > 0) copied[bitmap] = n else copied.remove(bitmap)
        letGo(bitmap, view)
    }

    private fun used(bitmap: Bitmap) = bitmap in copied || shown.values.any { it === bitmap }

    private fun letGo(bitmap: Bitmap, view: View) {
        if (used(bitmap)) return
        // The first callback comes before the next frame is drawn, the second after it.
        val frames = Choreographer.getInstance()
        frames.postFrameCallback { frames.postFrameCallback { free(bitmap, view) } }
    }

    private fun free(bitmap: Bitmap, view: View) {
        if (bitmap.isRecycled || used(bitmap)) return
        if (has(view, bitmap) || mayStillDraw(view)) {
            left++
            return
        }
        VitroImageCache.forgetSharp(bitmap)
        bitmap.recycle()
        freed++
    }

    /** Whether [view], or one in it, still shows [bitmap]. */
    private fun has(view: View, bitmap: Bitmap): Boolean =
        (view as? ImageView)?.drawable.let { (it as? BitmapDrawable)?.bitmap === bitmap } ||
            view is ViewGroup && (0 until view.childCount).any { has(view.getChildAt(it), bitmap) }

    /** On a hardware layer, or in the middle of a fade: what it drew before may be drawn again. */
    private fun mayStillDraw(view: View): Boolean =
        generateSequence(view) { it.parent as? View }.any { it.layerType != View.LAYER_TYPE_NONE || it.alpha < 1f || it.hasTransientState() }
}

/** An [ImageView] whose picture may be freed under it ([SharpPictures]): it draws nothing then. */
@SuppressLint("AppCompatCustomView")
internal open class PhotoView(context: Context) : ImageView(context) {
    override fun onDraw(canvas: Canvas) {
        if ((drawable as? BitmapDrawable)?.bitmap?.isRecycled == true) return
        super.onDraw(canvas)
    }
}
