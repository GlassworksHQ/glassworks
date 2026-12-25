/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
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
        tintColor = color
        paint.color = color
        invalidate()
    }

    /** The catalog arrived after this view drew a stand-in: look the icon up again. Main thread. */
    override fun reloadIcon() {
        iconPath = MdiIcons.pathFor(iconName)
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
            val side = minOf(availW, availH)
            canvas.save()
            canvas.translate(paddingLeft + (availW - side) / 2f, paddingTop + (availH - side) / 2f)
            pic.draw(canvas, side, side, context)
            canvas.restore()
            return
        }
        val src = iconPath ?: MdiIcons.pathFor(iconName).also { iconPath = it }
        paint.color = tintColor
        canvas.drawPath(MdiIcons.placed(src, scale, dx, dy), paint)
    }
}
