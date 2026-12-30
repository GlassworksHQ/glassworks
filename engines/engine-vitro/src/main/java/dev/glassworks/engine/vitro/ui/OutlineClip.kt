/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import dev.glassworks.engine.vitro.cards.HaRipple
import dev.glassworks.platform.Platform
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Clips children together in dispatchDraw, at the column's translated bounds. */
internal interface ClipsAtBounds {
    val clipOffsetX: Float
    val clipTopPx: Int
    val clipBottomPx: Int
}

/** A plain container that draws something of its own over its children and says where, so [OutlineClip] can test that box. */
internal interface DrawsInBox {
    /** The box it may draw in, now or once a picture comes, in its own px; null when it draws nothing. */
    val drawnBox: Rect?
}

/**
 * Whether a card's content can draw into its rounded corners ([contentReachesCorners]), so the card needs
 * `clipToOutline` to keep it inside them ([ScrollPath.contentClip]).
 *
 * Without hardware layers (most of a long view's cards, once the layer budget is spent), a card that clips to its
 * outline has every draw inside it clipped to an anti-aliased rounded rect on each frame. Most cards keep their content
 * inside their padding, far from the corners, and need no clip: a tile's ripple is rounded like the card, an entities
 * card's rows sit 16 px in. A picture, a camera, a graph footer along the bottom edge, a card_mod `padding: 0`, a
 * child of unknown drawing at a corner keep the clip.
 *
 * The test is geometric and conservative. A view whose bounds stay inside the card's rounded rect is fine, whatever it
 * draws (a view's drawing is clipped to its bounds). A view that reaches a corner is fine only if it's a plain
 * container that draws nothing of its own there (no background or foreground outside the card's rounding, no `onDraw`
 * or `dispatchDraw` of its own unless it says where ([DrawsInBox]), no transform or shadow) and all its children pass.
 * Anything else keeps the clip.
 */
internal object OutlineClip {
    /** How far inside the card's arc content must stay, px: the clip's anti-aliased edge is about a pixel wide. */
    private const val MARGIN = 1f

    /** Arc samples per corner when a rounded shape is tested (the arc bulges at most ~0.1 px between two at 18 px). */
    private const val ARC_STEPS = 8
    private val ARC_COS = FloatArray(ARC_STEPS + 1) { s -> cos((Math.PI / 2) * s / ARC_STEPS).toFloat() }
    private val ARC_SIN = FloatArray(ARC_STEPS + 1) { s -> sin((Math.PI / 2) * s / ARC_STEPS).toFloat() }

    private val drawsOwnCache = HashMap<Class<*>, Boolean>()

    /**
     * Why [card] needs its outline clip (for tests and traces), or null when nothing it draws reaches beyond its rounded corners.
     * For CSS corners the card knows the eight radii. Otherwise it needs a readable round background outline
     * (Android 7 and later).
     */
    fun needsClip(card: CardSurface): String? {
        if (card.outlineProvider !== ViewOutlineProvider.BACKGROUND) return "outline provider"
        val bg = card.background ?: return "no background"
        card.surfaceCorners?.let { corners ->
            val w = card.width.toFloat()
            val h = card.surfaceHeight.toFloat()
            if (w <= 0f || h <= 0f) return "unlaid"
            val radii = corners.css.radii(w, h, corners.dp)
            return contentReachesCorners(card, Box(w, h, radii.max(), radii))
        }
        val shape = roundShape(bg) ?: return "background " + bg.javaClass.simpleName
        val radius = outlineRadius(shape, card.width, card.height) ?: return "background shape"
        return contentReachesCorners(card, radius)
    }

    /**
     * Why [card]'s own surface needs its outline clip, whatever its content draws, or null when its background paints
     * only inside its own shape: a GradientDrawable, which rounds its fill and border itself on every Android version, with
     * or without gradients or a picture under it, or a picture alone, which rounds itself too. Anything else (another
     * outline) can paint past the rounding and keeps the clip.
     */
    fun surfaceNeedsClip(card: CardSurface): String? {
        if (card.outlineProvider !== ViewOutlineProvider.BACKGROUND) return "outline provider"
        val bg = card.background ?: return "no background"
        val roundPicture = bg is CardPictureDrawable ||
            bg is LayerDrawable && (0 until bg.numberOfLayers).all { bg.getDrawable(it).let { d -> d is CardPictureDrawable || d is GradientDrawable } }
        return if (roundPicture || roundShape(bg) != null) null else "background " + bg.javaClass.simpleName
    }

    /** What rounds [bg] and all it paints: itself, or the card's border over gradients that are as round ([CssBackgroundDrawable]). */
    private fun roundShape(bg: Drawable): GradientDrawable? = when {
        bg is GradientDrawable -> bg
        bg is LayerDrawable && (0 until bg.numberOfLayers - 1).all { bg.getDrawable(it) is CssBackgroundDrawable } -> bg.getDrawable(bg.numberOfLayers - 1) as? GradientDrawable
        else -> null
    }

    /**
     * Why [card]'s content needs the clip (the first view found at a corner, for the log), or null when nothing it
     * draws reaches beyond its rounded outline of [radius] px.
     */
    fun contentReachesCorners(card: CardSurface, radius: Float): String? {
        val w = card.width.toFloat()
        val h = card.height.toFloat()
        if (w <= 0f || h <= 0f) return "unlaid"
        // GradientDrawable rounds no more than half the shorter side, its outline too.
        return contentReachesCorners(card, Box(w, h, min(radius, min(w, h) / 2f)))
    }

    private fun contentReachesCorners(card: CardSurface, box: Box): String? {
        if (overridesDrawing(card.javaClass, CardSurface::class.java)) return "card draws"
        card.foreground?.let { fg ->
            val masked = fg is HaRipple && card.surfaceCorners?.let { fg.follows(it.css, it.dp) } == true
            if (!masked && !drawableInside(fg, 0f, 0f, box.w, box.h, box)) return "card foreground"
        }
        for (i in 0 until card.childCount) {
            val reason = viewInside(card.getChildAt(i), 0f, 0f, box)
            if (reason != null) return reason
        }
        return null
    }

    /** [r] bounds every arc. With [radii] each corner can be elliptical and reach past the middle. */
    private class Box(val w: Float, val h: Float, val r: Float, val radii: FloatArray? = null) {
        /** A hard corner (a rect's) stays [MARGIN] inside the arc; a rounded edge, anti-aliased like the clip, may meet it. */
        private val hardArc = (r - MARGIN).coerceAtLeast(0f)
        private val softArc = r + EPS

        /** The point is inside the rounded rect: within [hardArc] of the corner's center ([soft]: [softArc]). */
        fun contains(x: Float, y: Float, soft: Boolean = false): Boolean {
            if (x < -EPS || y < -EPS || x > w + EPS || y > h + EPS) return false
            if (r <= 0f) return true
            if (radii != null) {
                return insideArc(radii, 0, x, y, soft) && insideArc(radii, 2, w - x, y, soft) &&
                    insideArc(radii, 4, w - x, h - y, soft) && insideArc(radii, 6, x, h - y, soft)
            }
            val dx = when {
                x < r -> r - x
                x > w - r -> x - (w - r)
                else -> return true
            }
            val dy = when {
                y < r -> r - y
                y > h - r -> y - (h - r)
                else -> return true
            }
            val arc = if (soft) softArc else hardArc
            return dx * dx + dy * dy <= arc * arc
        }

        /** Test the ellipse in unit-circle coordinates. Allow for the clip edge along the shorter axis. */
        private fun insideArc(a: FloatArray, i: Int, x: Float, y: Float, soft: Boolean): Boolean {
            val rx = a[i]
            val ry = a[i + 1]
            if (rx == 0f || ry == 0f || x >= rx || y >= ry) return true
            val dx = 1f - x / rx
            val dy = 1f - y / ry
            val limit = if (soft) 1f else (1f - MARGIN / min(rx, ry)).coerceAtLeast(0f)
            return dx * dx + dy * dy <= limit * limit
        }

        /** A rect inside the bounds that doesn't reach into a corner's square: no arc to test. */
        fun clearOfCorners(l: Float, t: Float, rr: Float, b: Float): Boolean =
            (l >= r || t >= r) && (rr <= w - r || t >= r) && (l >= r || b <= h - r) && (rr <= w - r || b <= h - r)

        /** The rect (l, t, r, b) with corners of [rc] (clamped as GradientDrawable clamps it) is inside. */
        fun containsRoundRect(l: Float, t: Float, rr: Float, b: Float, rc: Float): Boolean {
            if (l < -EPS || t < -EPS || rr > w + EPS || b > h + EPS) return false
            if (clearOfCorners(l, t, rr, b)) return true
            val k = min(rc, min(rr - l, b - t) / 2f).coerceAtLeast(0f)
            if (k <= 0f) return contains(l, t) && contains(rr, t) && contains(l, b) && contains(rr, b)
            // Each corner's arc, from its center toward the corner it rounds (zero allocations).
            return cornerArcInside(l + k, t + k, -k, -k) &&
                cornerArcInside(rr - k, t + k, k, -k) &&
                cornerArcInside(l + k, b - k, -k, k) &&
                cornerArcInside(rr - k, b - k, k, k)
        }

        private fun cornerArcInside(cx: Float, cy: Float, sx: Float, sy: Float): Boolean {
            for (s in 0..ARC_STEPS) {
                if (!contains(cx + sx * ARC_COS[s], cy + sy * ARC_SIN[s], soft = true)) return false
            }
            return true
        }
    }

    /** The radius of the outline [v] clips to; 0 for none, or one Android can't clip to. Android 6 tells a card's alone: else the largest there can be. */
    fun clipRadius(v: View): Float {
        // After a layout these are still the bounds of the last draw. They're set to what the view's next draw sets them to anyway:
        // it keeps its own note that its size changed, so that draw still sets them and builds the outline anew.
        v.background?.let { b -> if (b.bounds.width() != v.width || b.bounds.height() != v.height) b.setBounds(0, 0, v.width, v.height) }
        outline.setEmpty()
        v.outlineProvider?.getOutline(v, outline)
        if (outline.isEmpty || !outline.canClip()) return 0f
        if (Platform.hasGradientDrawableGetters) return outline.radius
        return (v.background as? HaCardDrawable)?.takeIf { v.outlineProvider === ViewOutlineProvider.BACKGROUND }?.evenRadius ?: (min(v.width, v.height) / 2f)
    }

    /** Whether [part], itself a rounded rect of [partRadius], is inside [box] with corners of [radius]. */
    fun holds(box: RectF, radius: Float, part: RectF, partRadius: Float): Boolean = Box(box.width(), box.height(), radius)
        .containsRoundRect(part.left - box.left, part.top - box.top, part.right - box.left, part.bottom - box.top, partRadius)

    /** Null when [v] (at [ox], [oy] in the card) draws nothing outside the card's rounded rect; else why. */
    private fun viewInside(v: View, ox: Float, oy: Float, box: Box): String? {
        // Gone takes a layout to come back, which draws the card again. Invisible doesn't: it counts as shown.
        if (v.visibility == View.GONE) return null
        val l = ox + v.left
        val t = oy + v.top
        val r = ox + v.right
        val b = oy + v.bottom
        // A view's own drawing is clipped to its bounds: inside the rounded rect, it's fine whatever it draws.
        // Unless it's moved, scaled or casts a shadow, which reach beyond its bounds.
        if (!plainTransform(v)) return "transform " + v.javaClass.simpleName
        if (v is ClipsAtBounds && v is ViewGroup && !v.clipChildren) {
            // Both the column itself and its shifted/snapped clip must fit inside the rounded card.
            val x = v.clipOffsetX
            val ct = t + minOf(0, v.clipTopPx)
            val cb = b + maxOf(0, v.clipBottomPx - v.height)
            if (!box.containsRoundRect(l + minOf(0f, x), ct, r + maxOf(0f, x), cb, 0f)) return "column " + v.javaClass.simpleName
            return null
        }
        if (v !is ViewGroup || v.clipChildren) {
            if (box.containsRoundRect(l, t, r, b, 0f)) return null
        }
        // A view that keeps all it draws inside its own rounded outline: inside if that is.
        roundOutline(v)?.let { rc -> if (box.containsRoundRect(l, t, r, b, rc)) return null }
        if (v.javaClass == View::class.java || v is EmptyCardView) {
            // A spacer: only its background and foreground draw.
            return if (drawablesInside(v, l, t, r, b, box)) null else "spacer " + v.javaClass.simpleName
        }
        if (v !is ViewGroup) return "leaf " + v.javaClass.simpleName
        if (!plainContainer(v)) return "container " + v.javaClass.simpleName
        if (!drawablesInside(v, l, t, r, b, box)) return "drawable " + v.javaClass.simpleName
        (v as? DrawsInBox)?.drawnBox?.let { own ->
            if (!box.containsRoundRect(l + own.left, t + own.top, l + own.right, t + own.bottom, 0f)) return "drawing " + v.javaClass.simpleName
        }
        val cx = l - v.scrollX
        val cy = t - v.scrollY
        for (i in 0 until v.childCount) {
            val reason = viewInside(v.getChildAt(i), cx, cy, box)
            if (reason != null) return reason
        }
        return null
    }

    private fun plainTransform(v: View): Boolean =
        v.translationX == 0f && v.translationY == 0f && v.scaleX == 1f && v.scaleY == 1f && v.rotation == 0f &&
            v.rotationX == 0f && v.rotationY == 0f && v.elevation == 0f && v.translationZ == 0f && (v as? CardSurface)?.drawsShadow != true

    /**
     * The radius of the rounded rect [v] clips itself to (clipToOutline on its background's outline, a rounded
     * GradientDrawable), or null when it doesn't.
     */
    private fun roundOutline(v: View): Float? {
        if (!v.clipToOutline || v.outlineProvider !== ViewOutlineProvider.BACKGROUND) return null
        return gradientRadius(v.background ?: return null, v.width.toFloat(), v.height.toFloat())
    }

    /** A plain container: its own drawing is only its background and foreground, its children the rest. */
    private fun plainContainer(v: ViewGroup): Boolean {
        if (!v.willNotDraw()) return false
        // The framework part must be a plain layout (not a scroller with edge effects, not a list), the app's part
        // must not draw anything itself.
        var c: Class<*> = v.javaClass
        while (!c.name.startsWith("android.")) c = c.superclass ?: return false
        if (c != FrameLayout::class.java && c != LinearLayout::class.java && c != RelativeLayout::class.java &&
            c != ViewGroup::class.java
        ) {
            return false
        }
        if (v is LinearLayout && v.dividerDrawable != null && v.dividerDrawable !is StackGap) return false
        return v is DrawsInBox || !overridesDrawing(v.javaClass, c)
    }

    private fun drawablesInside(v: View, l: Float, t: Float, r: Float, b: Float, box: Box): Boolean {
        v.background?.let { if (!drawableInside(it, l, t, r, b, box)) return false }
        v.foreground?.let { if (!drawableInside(it, l, t, r, b, box)) return false }
        return true
    }

    /** [d], drawn over the view's bounds (l, t, r, b), stays inside the card's rounded rect. */
    private fun drawableInside(d: Drawable, l: Float, t: Float, r: Float, b: Float, box: Box): Boolean {
        val rc = when (d) {
            is ColorDrawable -> if (d.alpha == 0) return true else 0f
            // The ripple is masked to a rounded rect of its radius.
            is HaRipple -> d.cornerRadiusPx
            is GradientDrawable -> gradientRadius(d, r - l, b - t) ?: 0f
            // A ripple without a mask may draw on an ancestor (projection), outside the view.
            is RippleDrawable -> return false
            // Others draw inside their bounds: as the whole rect.
            else -> 0f
        }
        return box.containsRoundRect(l, t, r, b, rc)
    }

    /** A GradientDrawable's corner radius over a [w] x [h] rect, or null when it isn't a rounded rect. */
    private fun gradientRadius(d: Drawable, w: Float, h: Float): Float? =
        if (d is GradientDrawable) outlineRadius(d, w.toInt(), h.toInt()) else null

    private val outline = Outline()

    /**
     * The radius of [d]'s outline over a [w] x [h] rect (already clamped to half the shorter side, as it's drawn and
     * clipped), or null when its outline isn't a rounded rect (per-corner radii, an oval that isn't a circle, a line).
     * Read from the outline, never from `getCornerRadii()`, which up to Android 10 throws for a drawable rounded with
     * `setCornerRadius()` (it clones an array it never made), nor `getShape()`. `Outline.getRadius()` is Android 7.
     */
    private fun outlineRadius(d: GradientDrawable, w: Int, h: Int): Float? {
        if (!Platform.hasGradientDrawableGetters || w <= 0 || h <= 0) return null
        // The bounds the view draws it at (it sets them before each draw; the first draw comes after this test).
        val b = d.bounds
        if (b.width() != w || b.height() != h) d.setBounds(0, 0, w, h)
        outline.setEmpty()
        d.getOutline(outline)
        if (outline.isEmpty) return null
        val r = outline.radius
        return if (r >= 0f) r else null
    }

    /** [cls] or a class between it and [stop] declares its own draw (onDraw, dispatchDraw, draw, onDrawForeground). */
    private fun overridesDrawing(cls: Class<*>, stop: Class<*>): Boolean = drawsOwnCache.getOrPut(cls) {
        var c: Class<*>? = cls
        var draws = false
        while (c != null && c != stop && !c.name.startsWith("android.")) {
            if (c.declaredMethods.any { m ->
                    m.name in DRAW_METHODS && m.parameterTypes.size == 1 && m.parameterTypes[0] == Canvas::class.java
                }
            ) {
                draws = true
                break
            }
            c = c.superclass
        }
        draws
    }

    private val DRAW_METHODS = setOf("onDraw", "dispatchDraw", "draw", "onDrawForeground")

    private const val EPS = 0.01f
}

/**
 * Remembers the layout/surface snapshot a [CardSurface]'s [OutlineClip] decision was computed for, so pure redraws
 * (dial/slider drags, chart scrubs, animations) skip re-walking the card's entire view tree on every frame.
 */
internal class OutlineClipCache {
    private var layouts = -1
    private var w = -1
    private var h = -1
    private var sh = -1
    private var bg: Drawable? = null
    private var fg: Drawable? = null
    private var provider: ViewOutlineProvider? = null
    private var corners: SurfaceCorners? = null
    private var contentClip = false
    private var clipsWithPath = false
    private var contentSpills = false

    fun isFresh(card: CardSurface): Boolean =
        layouts == card.layouts && w > 0 && h > 0 && w == card.width && h == card.height && sh == card.surfaceHeight &&
            bg === card.background && fg === card.foreground && provider === card.outlineProvider &&
            corners === card.surfaceCorners && contentClip == ScrollPath.contentClip &&
            clipsWithPath == card.clipsWithPath && contentSpills == card.contentSpills

    fun record(card: CardSurface) {
        layouts = card.layouts
        w = card.width
        h = card.height
        sh = card.surfaceHeight
        bg = card.background
        fg = card.foreground
        provider = card.outlineProvider
        corners = card.surfaceCorners
        contentClip = ScrollPath.contentClip
        clipsWithPath = card.clipsWithPath
        contentSpills = card.contentSpills
    }
}
