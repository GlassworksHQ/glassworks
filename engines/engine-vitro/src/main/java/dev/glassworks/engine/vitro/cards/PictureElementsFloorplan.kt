/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.FlexMinWidth
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.roundToInt

/**
 * The floorplan box of [PictureElementsCardView]: as tall as [ratio] × its width, the image filling it, and every
 * other child positioned by its CSS offsets (`left`/`right`/`top`/`bottom`), optional `width`/`height`, and
 * `transform` (defaulting to HA's `translate(-50%, -50%)`).
 */
internal class FloorplanLayout(
    context: Context,
    private val exactWidthHost: (() -> Float?)? = null,
) : FrameLayout(context), ExactHeight, LaysOutFromOriginY {
    var ratio: Float = 9f / 16f

    override val exactHeightPx: Float
        get() = exactWidthHost?.invoke()?.let { it * ratio } ?: measuredHeight.toFloat()

    override fun layOutFromOriginY() = onLayout(false, left, top, right, bottom)

    init {
        // HA's elements are `overflow: visible`: what an element draws past its own box (a state badge's label hanging
        // under its badge, an oversized state icon, or a service button's wrapped lines past its 40 px pill) shows,
        // and only the card's edge cuts it. Android clips each child to its own bounds when its parent clips children,
        // so this box doesn't; the card around it clips at this box's edge, the card's.
        clipChildren = false
        clipToPadding = false
    }

    /**
     * Placed by [offsets] (`left`/`right`/`top`/`bottom`, CSS `auto` when null -> static position), sized by optional
     * [widthSize]/[heightSize] (or stretched between opposite edges), and transformed by [transform] (null = HA's
     * default `translate(-50%, -50%)`).
     */
    class Params(
        val offsets: ElementOffsets = ElementOffsets.NONE,
        val fill: Boolean = false,
        val widthSize: ElementSize? = null,
        val heightSize: ElementSize? = null,
        val transform: ElementTransform? = null,
        /** Its `z-index`: over the elements of a lower one, and over the ones before it of the same. */
        val layer: Int = 0,
        /** False with `pointer-events: none`: a touch goes to what's under it, though a routed label still gets its share. */
        val takesTouch: Boolean = true,
        /** True for an element-level error card (e.g. an unfinished `conditional` element), sized by [FloorplanGeom.errorCardWidthPx]. */
        val errorCard: Boolean = false,
        val opacity: Float? = null,
    ) : FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT) {
        constructor(xFrac: Float, yFrac: Float) : this(
            offsets = ElementOffsets(left = ElementOffset.Percent(xFrac), top = ElementOffset.Percent(yFrac)),
        )
    }

    override fun addView(child: View, params: ViewGroup.LayoutParams) {
        // Keep an element's own size (set when it was built) and add its position.
        val own = child.layoutParams
        val p = params as? Params ?: Params()
        if (own != null && !p.fill) {
            p.width = own.width
            p.height = own.height
        }
        // The picture is the first child, under them all.
        var at = childCount
        while (at > 1 && ((getChildAt(at - 1).layoutParams as? Params)?.layer ?: 0) > p.layer) at--
        super.addView(child, at, p)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            // HA applies the ratio before rounding the column width to device pixels (#4482).
            val across = ExactOrigin.exactWidthOf(this, w) ?: w.toFloat()
            (across * ratio).roundToInt().coerceAtLeast(0)
        }
        val dp = context.resources.displayMetrics.density
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val p = c.layoutParams as? Params
            if (p?.fill == true) {
                c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                continue
            }
            val off = p?.offsets ?: ElementOffsets.NONE
            if (c is PictureImageElement) c.setContainingWidth(w)
            val insetH = (c as? ContentBoxInsets)?.horizontalInsetPx(w, dp) ?: 0
            val insetV = (c as? ContentBoxInsets)?.verticalInsetPx(w, dp) ?: 0
            val ew = FloorplanGeom.exactWidth(w, dp, off.left, off.right, p?.widthSize, insetH)
            val eh = FloorplanGeom.exactHeight(h, dp, off.top, off.bottom, p?.heightSize, insetV)
            val hs = eh?.let { MeasureSpec.makeMeasureSpec(it, MeasureSpec.EXACTLY) } ?: free
            when {
                ew != null -> c.measure(MeasureSpec.makeMeasureSpec(ew, MeasureSpec.EXACTLY), hs)
                p?.errorCard == true && c is ViewGroup -> {
                    val room = FloorplanGeom.availRoom(w, dp, off.left, off.right)
                    c.measure(MeasureSpec.makeMeasureSpec(FloorplanGeom.errorCardWidthPx(c, dp, room), MeasureSpec.EXACTLY), hs)
                }
                c is PictureImageElement -> {
                    val avail = maxOf(0, FloorplanGeom.availRoom(w, dp, off.left, off.right).roundToInt())
                    c.measure(MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST), hs)
                }
                c is FlexMinWidth -> {
                    // An element is absolutely placed, so its used width is CSS's fit-content (CSS 2.1 §10.3.7): its
                    // max-content, unless that's more than the room from its left/right edge (or full width at static
                    // position), then that room, but never under its widest word. The room keeps its fraction, as CSS's
                    // does (95 % of 150 px leaves 7.5). A service button's title wraps in it (#3404 device run, w150),
                    // its pill that wide (`ha-button { width: 100% }`).
                    c.measure(free, hs)
                    val room = FloorplanGeom.availRoom(w, dp, off.left, off.right)
                    if (c.measuredWidth > room) {
                        val used = maxOf(room, c.minContentWidth().toFloat()).roundToInt()
                        c.measure(MeasureSpec.makeMeasureSpec(used, MeasureSpec.EXACTLY), hs)
                    }
                }
                eh != null -> c.measure(free, hs)
                else -> {
                    // An element is as big as its own content, past the card's edges if it must be: HA's are absolutely
                    // placed, so a `white-space: nowrap` state label keeps its whole line and is centred on its position.
                    measureChild(c, free, free)
                }
            }
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        val dp = context.resources.displayMetrics.density
        val rtl = pageRtl(this)
        val originY = ExactOrigin.ofY(this)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val p = c.layoutParams as? Params ?: Params()
            if (p.fill) {
                c.layout(0, 0, w, h)
                continue
            }
            val cx = FloorplanGeom.placeX(w, dp, c.measuredWidth, p.offsets.left, p.offsets.right, p.widthSize, rtl)
            val cy = FloorplanGeom.placeY(h, dp, c.measuredHeight, p.offsets.top, p.offsets.bottom)
            val tr = p.transform
            if (tr?.none == true && p.heightSize == null && p.offsets.bottom == null && p.offsets.top != null &&
                placeLabel(c, cx, p.offsets.top, originY, dp)
            ) {
                placeOpacity(c, p.opacity)
                continue
            }
            if (tr == null) {
                val l = (cx - c.measuredWidth / 2f).roundToInt()
                val t = ExactOrigin.snap(originY, (cy - c.measuredHeight / 2f).toDouble())
                c.layout(l, t, l + c.measuredWidth, t + c.measuredHeight)
            } else {
                val r = tr.resolve(c.measuredWidth, c.measuredHeight, dp)
                val l = (cx + r.dx).roundToInt()
                val t = ExactOrigin.snap(originY, (cy + r.dy).toDouble())
                c.pivotX = c.measuredWidth / 2f
                c.pivotY = c.measuredHeight / 2f
                c.rotation = r.rotationDeg
                c.scaleX = r.scaleX
                c.scaleY = r.scaleY
                c.layout(l, t, l + c.measuredWidth, t + c.measuredHeight)
            }
            placeOpacity(c, p.opacity)
        }
    }

    /** A label with transform:none has independently snapped edges, not a fixed whole-pixel height (#4605). */
    private fun placeLabel(child: View, x: Float, offset: ElementOffset, origin: Float, dp: Float): Boolean {
        val content = (child as? ElementBox)?.content ?: child
        val label = (content as? StateLabelView)?.label as? ElementLabel ?: return false
        if (label.visibility != VISIBLE || label.measuredHeight != label.naturalHeightPx.roundToInt()) return false
        val exact = exactHeightPx.takeIf { kotlin.math.abs(it - height) < 1f } ?: height.toFloat()
        val y = when (offset) {
            is ElementOffset.Px -> offset.css * dp.toDouble()
            is ElementOffset.Percent -> {
                val units = GeckoTextCut.appUnitsPerDevPx(dp)
                kotlin.math.floor(exact.toDouble() * units * offset.frac) / units
            }
        }
        val l = x.roundToInt()
        val t = ExactOrigin.snap(origin, y)
        val b = ExactOrigin.snap(origin, y + label.naturalHeightPx + (child.measuredHeight - label.measuredHeight))
        child.layout(l, t, l + child.measuredWidth, b)
        label.alignLine(ExactOrigin.fraction(origin + y))
        return true
    }

    /** Whose touch it is, for the elements HA routes ([PictureElementsTouch]). */
    internal val touch = PictureElementsTouch(this, context.resources.displayMetrics.density)

    private var spillBox: ElementBox? = null
    private val touchInv = Matrix()
    private val touchPt = FloatArray(2)
    private val layerRect = RectF()

    private fun takesTouches(v: View): Boolean =
        v.isClickable || v.isLongClickable || (v is ViewGroup && (0 until v.childCount).any { takesTouches(v.getChildAt(it)) })

    /** Whether [touchPt] ([toLocal]) is inside [c]'s box. */
    private fun insideBox(c: View): Boolean = touchPt[0] >= 0f && touchPt[0] < c.width && touchPt[1] >= 0f && touchPt[1] < c.height

    /** Whether [touchPt] is on what a sized label draws past its box, which a press hits as well. */
    private fun insideContent(c: View): Boolean {
        val inner = (c as? ElementBox)?.takeIf { it.spillTouch }?.content ?: return false
        return touchPt[0] >= inner.left && touchPt[0] < inner.right && touchPt[1] >= inner.top && touchPt[1] < inner.bottom
    }

    private fun toLocal(child: View, x: Float, y: Float): Boolean {
        touchPt[0] = x - child.left
        touchPt[1] = y - child.top
        if (!child.matrix.isIdentity) {
            if (!child.matrix.invert(touchInv)) return false
            touchInv.mapPoints(touchPt)
        }
        return true
    }

    private fun sendToSpill(box: ElementBox, ev: MotionEvent): Boolean = sendTo(box, ev, box.content)

    /** [ev] for [inner], in the element [child] or that element itself, whatever lies over it. */
    private fun sendTo(child: View, ev: MotionEvent, inner: View? = null): Boolean {
        if (!toLocal(child, ev.x, ev.y)) return false
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(touchPt[0] - (inner?.left ?: 0), touchPt[1] - (inner?.top ?: 0))
        return try { (inner ?: child).dispatchTouchEvent(copy) } finally { copy.recycle() }
    }

    /** The element a press went to under one with `pointer-events: none`: Android would give it to the one on top. */
    private var under: View? = null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            spillBox = null
            under = null
            // An element hanging above the floorplan (over the card's title) lies outside ViewGroup's normal child
            // bounds check, so dispatch to it directly via [sendTo].
            var through = ev.y < 0f
            fun own(c: View) = if (through) sendTo(c, ev).also { if (it) under = c } else super.dispatchTouchEvent(ev)
            for (i in childCount - 1 downTo 1) {
                val c = getChildAt(i)
                if ((c.layoutParams as? Params)?.takesTouch == false) {
                    through = true
                    continue
                }
                // A routed element's box doesn't take the press: the nearest one's does, once none on top of it has.
                if (touch.isRouted(c)) {
                    if (c.visibility == VISIBLE && toLocal(c, ev.x, ev.y) && (insideBox(c) || insideContent(c))) return touch.press(ev)
                    continue
                }
                if (c.visibility != VISIBLE || !toLocal(c, ev.x, ev.y)) continue
                val inBox = insideBox(c)
                if (c is ElementBox && c.spillTouch) {
                    val inner = c.content
                    val inContent = touchPt[0] >= inner.left && touchPt[0] < inner.right &&
                        touchPt[1] >= inner.top && touchPt[1] < inner.bottom
                    if (!inBox && inContent) {
                        if (sendToSpill(c, ev)) {
                            spillBox = c
                            return true
                        }
                    } else if (inBox) {
                        // Beside its pill, a sized button's box holds the press and does nothing with it.
                        return inContent && own(c)
                    }
                } else if (inBox) {
                    // `_resolveGesture`: a press on an element that isn't routed is that element's, one with no action (an
                    // overlay picture) included: never the icon's under it or beside it.
                    return takesTouches(c) && own(c)
                }
            }
            // A press above the floorplan (on the card's title) that missed every hanging element isn't inside `#root`,
            // so it must not trigger nearest-hit or take the header's room.
            return if (ev.y < 0f) false else touch.press(ev)
        }
        if (touch.follow(ev)) return true
        under?.let {
            val handled = sendTo(it, ev)
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) under = null
            return handled
        }
        val active = spillBox ?: return super.dispatchTouchEvent(ev)
        val handled = sendToSpill(active, ev)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) spillBox = null
        return handled
    }

    private fun collectOverflow(v: View, ox: Float, oy: Float, out: RectF) {
        out.union(ox, oy, ox + v.width, oy + v.height)
        if (v is PictureStateBadge) out.union(ox, oy, ox + v.width, oy + v.visualBottomPx)
        (v as? ElementBox)?.boxShadowReachPx?.takeIf { it > 0f }?.let { r -> out.union(ox - r, oy - r, ox + v.width + r, oy + v.height + r) }
        (v as? ShadowedText)?.shadow?.let { s -> RectF(ox, oy, ox + v.width, oy + v.height).also { s.grow(it, resources.displayMetrics.density) }.let(out::union) }
        if (v is ViewGroup && !v.clipChildren) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i)
                if (c.visibility != GONE) collectOverflow(c, ox + c.left, oy + c.top, out)
            }
        }
    }

    // Android clips a translucent child to its own box. For an overflowing element,
    // apply opacity once around the whole group and keep its own RenderNode opaque.
    private fun placeOpacity(child: View, opacity: Float?) {
        if (opacity == null) return
        val spills = opacity > 0f && opacity < 1f && (child !is ViewGroup || !child.clipChildren) && overflowBounds(child)
        child.alpha = if (spills) 1f else opacity
    }

    private fun overflowBounds(child: View): Boolean {
        layerRect.set(0f, 0f, child.width.toFloat(), child.height.toFloat())
        collectOverflow(child, 0f, 0f, layerRect)
        return layerRect.left < 0f || layerRect.top < 0f || layerRect.right > child.width || layerRect.bottom > child.height
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val opacity = (child.layoutParams as? Params)?.opacity ?: 1f
        if (opacity >= 1f || child.alpha != 1f) return super.drawChild(canvas, child, drawingTime)
        overflowBounds(child)
        if (!child.matrix.isIdentity) child.matrix.mapRect(layerRect)
        layerRect.offset(child.left.toFloat(), child.top.toFloat())
        if (!layerRect.intersect(0f, 0f, width.toFloat(), height.toFloat())) return false
        val layer = canvas.saveLayerAlpha(layerRect, (opacity * 255f).roundToInt().coerceIn(0, 255))
        try {
            // Keep the live display list. Inlining child.draw here froze a late badge picture until layout.
            return super.drawChild(canvas, child, drawingTime)
        } finally {
            canvas.restoreToCount(layer)
        }
    }
}
