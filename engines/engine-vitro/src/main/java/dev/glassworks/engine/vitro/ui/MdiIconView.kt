/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import dev.glassworks.engine.vitro.cards.CssCorners
import dev.glassworks.engine.vitro.icons.IconSets

/**
 * A view that draws an MDI glyph of its own ([MdiIconView], or a row that draws its icon itself): it looks its glyph
 * up again when the catalog arrives ([MdiIcons.redrawWhenReady]). Main thread.
 */
interface IconHost {
    fun reloadIcon()
}

/** Lightweight Android View drawing one crisp 24x24 MDI icon path in [tintColor]. */
class MdiIconView(context: Context) : View(context), IconHost {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    /** The glyph, looked up when first set or drawn (a view always given an icon never parses `home`). */
    private var iconPath: Path? = null
    private var iconName = "home"
    /** The icon's name as given to [setIcon] (`mdi:` prefix and all). */
    val icon: String get() = iconName

    var tintColor: Int = 0xFFFFFFFF.toInt()
        set(v) { if (field != v) { field = v; paint.color = v; invalidate() } }

    /**
     * The glyph's side in px when it isn't the box's (0: the box's smaller side), drawn centered with its origin floored
     * to a whole px, as GeckoView places an `ha-svg-icon` of a fractional `--mdc-icon-size` in a flex box: Mushroom's
     * 21 CSS px control icon is 31.5 device px at 1.5, at `floor((63 - 31.5) / 2)` = 15 in its 42 px button (device
     * parity run 47610793206, `s-mushroom-lock-icon_type-none`: the glyph 0.71 px lower in a 31 px box).
     */
    var glyphPx: Float = 0f
        set(v) { if (field != v) { field = v; invalidate() } }

    /** A picture drawn instead of the glyph, filling the box (HA's weather pictures); [setIcon] clears it. */
    var picture: dev.glassworks.engine.vitro.cards.MdSvg? = null
        set(v) { if (field !== v) { field = v; invalidate() } }

    // Optional rounded cell clip (button-card's `#img-cell`): one null field on every other icon.
    private var cellClip: CellClip? = null

    /** Whether the last [onDraw] ran [Path.op] against the cell clip (tests: skipped when the glyph lies inside). */
    internal val lastDrawIntersected: Boolean get() = cellClip?.lastDrawIntersected == true

    /** Whether a cell-clip holder is currently allocated (tests: null for plain icons and once corners clear). */
    internal val hasCellClipHolder: Boolean get() = cellClip != null

    /** How many times [Path.op] rebuilt the clipped glyph (tests: unchanged across identical renders). */
    internal val clipRebuildCount: Int get() = cellClip?.rebuildCount ?: 0

    internal fun setCellClip(corners: CssCorners?, left: Float, top: Float, right: Float, bottom: Float, dp: Float) {
        val next = corners?.takeUnless { it.even == 0f }
        if (next == null) {
            if (cellClip != null) {
                cellClip = null
                invalidate()
            }
            return
        }
        val holder = cellClip ?: CellClip().also { cellClip = it }
        if (holder.update(next, left, top, right, bottom, dp)) invalidate()
    }

    fun setIcon(name: String, color: Int = tintColor) {
        // Read before the lookup: a catalog that finishes during it still redraws this view (redrawWhenReady
        // re-checks), and one already loaded costs no registration.
        val mayBeStandIn = MdiIcons.isLoading
        val path = MdiIcons.pathFor(name)
        if (mayBeStandIn) MdiIcons.redrawWhenReady(this)
        if (path.isEmpty) IconSets.await(this, name)
        // The same glyph in the same color: nothing to draw again (a state update that keeps the icon).
        if (picture == null && path === iconPath && name == iconName && color == tintColor) return
        picture = null
        iconName = name
        iconPath = path
        cellClip?.invalidate()
        tintColor = color
        paint.color = color
        invalidate()
    }

    /** A single filled glyph path has no overlapping strokes/layers, so setting view alpha needs no offscreen saveLayer. */
    override fun hasOverlappingRendering(): Boolean = picture != null

    /** The catalog arrived after this view drew a stand-in: look the icon up again. Main thread. */
    override fun reloadIcon() {
        iconPath = MdiIcons.pathFor(iconName)
        cellClip?.invalidate()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val availW = (width - paddingLeft - paddingRight).coerceAtLeast(1).toFloat()
        val availH = (height - paddingTop - paddingBottom).coerceAtLeast(1).toFloat()
        val side = if (glyphPx > 0f) glyphPx else minOf(availW, availH)
        val scale = side / 24f
        var dx = paddingLeft + (availW - side) / 2f
        var dy = paddingTop + (availH - side) / 2f
        if (glyphPx > 0f) {
            dx = kotlin.math.floor(dx)
            dy = kotlin.math.floor(dy)
        }
        picture?.let { pic ->
            val picSide = minOf(availW, availH)
            canvas.save()
            canvas.translate(paddingLeft + (availW - picSide) / 2f, paddingTop + (availH - picSide) / 2f)
            pic.draw(canvas, picSide, picSide, context)
            canvas.restore()
            return
        }
        val src = iconPath ?: MdiIcons.pathFor(iconName).also { iconPath = it }
        paint.color = tintColor
        val clip = cellClip
        if (clip == null) {
            canvas.drawPath(MdiIcons.placed(src, scale, dx, dy), paint)
            return
        }
        clip.draw(canvas, src, scale, dx, dy, side, paint)
    }

    /** Holds native [Path]/[RectF] state only for icons inside a rounded `#img-cell`. */
    private class CellClip {
        private var corners: CssCorners? = null
        private val box = RectF()
        private var dp = 0f
        private val glyphBounds = RectF()
        private val clippedGlyph = Path()
        private val cellPath = Path()
        private var builtSrc: Path? = null
        private var builtScale = 0f
        private var builtDx = 0f
        private var builtDy = 0f
        private var builtCorners: CssCorners? = null
        private val builtBox = RectF()
        private var builtDp = 0f
        private var valid = false
        private var empty = false
        var lastDrawIntersected = false
            private set
        var rebuildCount = 0
            private set

        fun update(next: CssCorners, left: Float, top: Float, right: Float, bottom: Float, nextDp: Float): Boolean {
            if (corners == next && dp == nextDp &&
                box.left == left && box.top == top && box.right == right && box.bottom == bottom
            ) return false
            corners = next
            box.set(left, top, right, bottom)
            dp = nextDp
            valid = false
            return true
        }

        fun invalidate() {
            valid = false
        }

        fun draw(canvas: Canvas, src: Path, scale: Float, dx: Float, dy: Float, side: Float, paint: Paint) {
            val cell = corners ?: return
            // Skip computeBounds and Path.op when the entire icon box lies strictly inside the cell's rounded corners.
            glyphBounds.set(dx, dy, dx + side, dy + side)
            if (cell.contains(glyphBounds, box, dp)) {
                lastDrawIntersected = false
                canvas.drawPath(MdiIcons.placed(src, scale, dx, dy), paint)
                return
            }
            val placed = MdiIcons.placed(src, scale, dx, dy)
            placed.computeBounds(glyphBounds, true)
            if (glyphBounds.isEmpty || !RectF.intersects(glyphBounds, box)) {
                lastDrawIntersected = false
                return
            }
            if (cell.contains(glyphBounds, box, dp)) {
                lastDrawIntersected = false
                canvas.drawPath(placed, paint)
                return
            }
            if (!valid || builtSrc !== src || builtScale != scale || builtDx != dx || builtDy != dy ||
                builtCorners != cell || builtDp != dp || builtBox != box
            ) {
                clippedGlyph.set(placed)
                cell.path(box, dp, cellPath)
                clippedGlyph.op(cellPath, Path.Op.INTERSECT)
                builtSrc = src
                builtScale = scale
                builtDx = dx
                builtDy = dy
                builtCorners = cell
                builtBox.set(box)
                builtDp = dp
                empty = clippedGlyph.isEmpty
                valid = true
                rebuildCount++
            }
            lastDrawIntersected = true
            if (!empty) canvas.drawPath(clippedGlyph, paint)
        }
    }
}
