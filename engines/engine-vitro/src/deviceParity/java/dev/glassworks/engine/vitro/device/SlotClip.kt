/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup

/**
 * What of a view the clips up to its card cut away, in screen px: the visible rect [View.getGlobalVisibleRect] gives,
 * less the window's own bounds.
 *
 * The web probe (lib/devicepage.mjs) reads a text as the clipping ancestors up to its card leave of it, with no
 * viewport in them: a layout-card whose second column starts at the edge of the canvas keeps "Reading Lamp Reading"
 * past the 1080 CSS px the page is wide. `getGlobalVisibleRect` ends at the window, so the same text read
 * "Reading Lam" in Vitro, and four layout-card cases failed on the characters (device run 46832386994: the last
 * column's tiles of `layout-card`, `s-layout-layout-grid-template-columns-1fr-1fr`,
 * `s-layout-layout-padding-4px-0px-4px-0px` and `x-layout-card-tile-plain-glass`). The walk below is
 * `ViewGroup.getChildVisibleRect`'s, level by level (a child's matrix and offset; the group's bounds when its own
 * parent clips children, as AOSP asks it; its padding when it clips to padding and has some; its `clipBounds` when it has
 * them), and it stops at [slot], the card, as the web's does.
 *
 * The `clipBounds` step was missing when this walk replaced `getGlobalVisibleRect` (which has it), and the Markdown card's
 * side clip went with it: `w150/markdown-table` read "21.4°" and "47%" past the card's edge in Vitro's dump, where both
 * screenshots cut the row at "21." (PR #1419's device run 46917921912, #1173).
 */
internal object SlotClip {
    /** [view]'s visible rect in screen px, or null when a clip below [slot] hides it all. [slot] is an ancestor of [view]. */
    fun visibleRect(view: View, slot: View): Rect? {
        val r = RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
        var child: View = view
        // The card itself: nothing of its own to clip it (a view's own bounds aren't a clip on its content).
        while (view !== slot) {
            if (!child.matrix.isIdentity) child.matrix.mapRect(r)
            val group = child.parent as? ViewGroup ?: return null
            r.offset((child.left - group.scrollX).toFloat(), (child.top - group.scrollY).toFloat())
            // AOSP clips a group's own bounds when ITS parent clips children (ViewGroup.getChildVisibleRect).
            val parent = group.parent
            if (parent == null || (parent is ViewGroup && parent.clipChildren)) {
                if (!r.intersect(0f, 0f, group.width.toFloat(), group.height.toFloat())) return null
            }
            // AOSP's CLIP_TO_PADDING_MASK: the flag and some padding (a group with none clips nothing here).
            if (group.clipToPadding && (group.paddingLeft or group.paddingTop or group.paddingRight or group.paddingBottom) != 0) {
                if (!r.intersect(group.paddingLeft.toFloat(), group.paddingTop.toFloat(), (group.width - group.paddingRight).toFloat(), (group.height - group.paddingBottom).toFloat())) return null
            }
            // AOSP's mClipBounds, in the group's own px: the clip a card sets on what it draws, the card's own included
            // (MarkdownCardView.syncSideClip, HA's `overflow-y: auto` cutting a nowrap table at the card's sides).
            group.clipBounds?.let { cb ->
                if (!r.intersect(cb.left.toFloat(), cb.top.toFloat(), cb.right.toFloat(), cb.bottom.toFloat())) return null
            }
            if (group === slot) break
            child = group
        }
        if (view === slot) r.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
        // The card's screen position (its ancestors' offsets and any transform, as getLocationOnScreen reads them).
        val at = IntArray(2)
        slot.getLocationOnScreen(at)
        r.offset(at[0].toFloat(), at[1].toFloat())
        return Rect(Math.round(r.left), Math.round(r.top), Math.round(r.right), Math.round(r.bottom))
    }
}
