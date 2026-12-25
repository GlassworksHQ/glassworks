/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.OutlineClip
import dev.glassworks.platform.Platform
import kotlin.math.sqrt

/**
 * Round outlines in one another, on Android 6 to 8.1.
 *
 * The graphics code there keeps one round clip at a time (`Snapshot::setClippingRoundRect` of its HWUI replaces the one before),
 * so a view that clips to its outline draws past the round corner of a card or a pop-up it sits in the corner of. Since Android
 * 9 they add up.
 */
internal object NestedOutline {
    private val outline = Outline()
    private val rect = Rect()
    private val box = RectF()
    private val part = RectF()

    /** Whether [view], with corners of [radius] px, would draw in a round corner that something around it clips to. */
    fun meetsOne(view: View, radius: Float): Boolean {
        if (Platform.hasHardwareShapeShadows) return false // Android 9 and later: the same change of the graphics code
        part.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
        var down = false
        var v = view
        while (true) {
            val p = v.parent as? ViewGroup ?: return false
            part.offset(v.left - p.scrollX + v.translationX, v.top - p.scrollY + v.translationY)
            if (p.canScrollHorizontally(1) || p.canScrollHorizontally(-1)) return true // it can come to any corner, without a new draw
            down = down || p.canScrollVertically(1) || p.canScrollVertically(-1)
            val r = if (p.clipToOutline) roundness(p) else 0f
            if (r > 0f && !(if (down) clearOfSides(r) else OutlineClip.holds(box, r, part, radius))) return true
            v = p
        }
    }

    /** The radius [p] clips itself to, with its rect in [box]; 0 for none. Android 6 doesn't tell: the largest there can be. */
    private fun roundness(p: View): Float {
        outline.setEmpty()
        p.outlineProvider?.getOutline(p, outline)
        if (outline.isEmpty || !outline.canClip()) return 0f
        box.set(0f, 0f, p.width.toFloat(), p.height.toFloat())
        if (!Platform.hasGradientDrawableGetters) return minOf(p.width, p.height) / 2f
        if (outline.getRect(rect)) box.set(rect)
        return outline.radius
    }

    /** Whether [part] stays clear of [box]'s corners at any height: a corner of [r] px takes less than a px of the sides it has. */
    private fun clearOfSides(r: Float): Boolean {
        val side = minOf(part.left - box.left, box.right - part.right)
        return side >= r || side >= 0f && r - sqrt(r * r - (r - side) * (r - side)) < 1f
    }
}
