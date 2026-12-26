/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import dev.glassworks.engine.vitro.ui.BadgePill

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
 * A group that clips to its outline (`clipToOutline`, a card's rounded surface among them) cuts its children there too,
 * when it draws, which `getChildVisibleRect` doesn't know: Vitro's Markdown card at 150 px cut its nowrap table's
 * "21.4°" to "21." at its edge, as HA's does, while the dump read "21.4°" and "47%" past the card as shown (device run,
 * 2026-12-02, `w150/markdown-table`: ink 0.0%, SSIM 1.00, and four text failures). The outline's rect counts, the
 * corners' rounding doesn't.
 *
 * The `clipBounds` step was missing when this walk replaced `getGlobalVisibleRect` (which has it), and the Markdown card's
 * side clip went with it: the same case read past the card's edge (PR #1419's device run 46917921912, #1173). Two lanes
 * found the same case from the two sides; both clips count.
 */
internal object SlotClip {
    /**
     * [view]'s visible rect in screen px, or null when a clip below [card] hides it all. [card] is an ancestor of [view]. A
     * badge's row may scroll (`badges_wrap: scroll`): that is around the badge and cuts it, as in the web's and in ParityRender.
     */
    fun visibleRect(view: View, card: View): Rect? {
        val scroller = if (card is BadgePill) generateSequence(card.parent) { it.parent }.firstOrNull { it is HorizontalScrollView } else null
        val slot = scroller as? View ?: card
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
            outlineRect(group)?.let { if (!r.intersect(it)) return null }
            // AOSP's mClipBounds, in the group's own px: the clip a card sets on what it draws, the card's own included
            // (MarkdownCardView.syncSideClip, HA's `overflow-y: auto` cutting a nowrap table at the card's sides).
            group.clipBounds?.let { cb ->
                if (!r.intersect(cb.left.toFloat(), cb.top.toFloat(), cb.right.toFloat(), cb.bottom.toFloat())) return null
            }
            if (group === slot) break
            child = group
        }
        if (view === slot) r.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
        // The card's own bounds, where it's cut there as it draws: on a hardware layer (the layer is the card's size)
        // or under a parent that clips its children. HA's `ha-card` sits inside the web's slot, so its own clip counts
        // there too (the Markdown card's spilling table at 150 px, cut to "21." on both screens).
        if (view !== slot && (slot.layerType == View.LAYER_TYPE_HARDWARE || (slot.parent as? ViewGroup)?.clipChildren == true)) {
            if (!r.intersect(0f, 0f, slot.width.toFloat(), slot.height.toFloat())) return null
        }
        // The card's screen position (its ancestors' offsets and any transform, as getLocationOnScreen reads them).
        val at = IntArray(2)
        slot.getLocationOnScreen(at)
        r.offset(at[0].toFloat(), at[1].toFloat())
        return Rect(Math.round(r.left), Math.round(r.top), Math.round(r.right), Math.round(r.bottom))
    }

    /** The rect [group] clips its children to when it clips to its outline (its own px), or null when it doesn't. */
    fun outlineRect(group: View): RectF? {
        if (!group.clipToOutline) return null
        // No provider: View.rebuildOutline sets no outline (RenderNode's `None`), which clips nothing.
        val provider = group.outlineProvider ?: return null
        val o = Outline()
        provider.getOutline(group, o)
        // An empty outline (the provider set none, or a rect with no area) clips everything: hwui's
        // RenderNode::nothingToDraw is true for a node that clips to an outline that is empty, so it draws nothing.
        if (o.isEmpty) return RectF()
        // A path outline Android can't clip to (no rect) clips nothing.
        if (!o.canClip()) return null
        val rect = Rect()
        return if (o.getRect(rect)) RectF(rect) else RectF(0f, 0f, group.width.toFloat(), group.height.toFloat())
    }
}
