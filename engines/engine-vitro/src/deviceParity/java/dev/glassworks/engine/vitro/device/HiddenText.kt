/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/**
 * Text that's there but can't be seen: its whole box lies inside one opaque shape drawn above it, as the last week's
 * numbers do under the Calendar page's floating button. The report then weighs the button's ink, not the text's
 * (CoveredText.kt). lib/devicepage.mjs reads HA's page by the same rule: the rounded shape itself, every ancestor of it
 * fully opaque, and nothing covered in part.
 */
internal object HiddenText {
    /** Whether [box] (screen px) of a text drawn by [view] is under an opaque view of [root]. */
    fun under(root: View, view: View, box: Rect): Boolean =
        VitroDump.all(root).any { top -> top !== view && holds(top, box) && solid(top, root) && VitroDump.drawsAbove(top, view) }

    /** The view's own rounded rectangle has all four corners of [box], unclipped and unscaled. */
    private fun holds(top: View, box: Rect): Boolean {
        if (box.isEmpty || !top.isShown || !top.matrix.let { it.isIdentity || top.scaleX == 1f && top.scaleY == 1f && top.rotation == 0f && top.rotationX == 0f && top.rotationY == 0f }) return false
        val at = IntArray(2).also(top::getLocationOnScreen)
        val own = Rect(at[0], at[1], at[0] + top.width, at[1] + top.height)
        if (!own.contains(box)) return false
        val r = min(radius(top), min(own.width(), own.height()) / 2f)
        fun inside(x: Int, y: Int): Boolean {
            val dx = maxOf(own.left + r - x, x - (own.right - r), 0f)
            val dy = maxOf(own.top + r - y, y - (own.bottom - r), 0f)
            return hypot(dx, dy) <= r
        }
        return inside(box.left, box.top) && inside(box.right, box.top) && inside(box.left, box.bottom) && inside(box.right, box.bottom)
    }

    private fun radius(v: View): Float = (v.background as? GradientDrawable)?.let { g ->
        // Android 10's getCornerRadii throws for a drawable with one radius for all its corners.
        runCatching { g.cornerRadii }.getOrNull()?.max() ?: g.cornerRadius
    } ?: 0f

    /** One solid color over the whole shape, and no transparency on the way up to [root]. */
    private fun solid(top: View, root: View): Boolean {
        val fill = when (val b = top.background) {
            is ColorDrawable -> b.color.takeIf { b.alpha == 255 }
            is GradientDrawable -> b.color?.defaultColor?.takeIf { b.alpha == 255 && b.colors == null && b.shape == GradientDrawable.RECTANGLE }
            else -> null
        } ?: return false
        if (fill ushr 24 != 255) return false
        val visible = Rect()
        if (!top.getGlobalVisibleRect(visible) || visible.width() < top.width || visible.height() < top.height) return false
        return generateSequence(top) { v -> if (v === root) null else v.parent as? View }.all { it.alpha == 1f }
    }
}
