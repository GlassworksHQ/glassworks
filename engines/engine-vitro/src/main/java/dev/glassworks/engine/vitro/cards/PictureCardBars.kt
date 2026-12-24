/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.ui.mirrorChildren
import org.json.JSONObject

/**
 * hui-picture-entity-card's footer with both the name and the state (`.footer.both`, hui-picture-entity-card.ts:142-146
 * and 251-274, frontend 20261125.1): `display: flex; justify-content: space-between`, `nowrap; overflow: hidden`, 16 px
 * padding, `position: absolute; left: 0; right: 0`. Its `text-overflow: ellipsis` is on the flex container, whose items
 * are blocks of their own, so no "…" is ever drawn (TextOverflow.cpp:809-814 and 839-850, FIREFOX_159_0_RELEASE). Each
 * item keeps its whole text (`min-width: auto` is its nowrap line), so the name sits at the start and the state at the
 * end while both fit; past that, the free space is negative, `space-between` packs them from the start, and the state
 * follows the name straight on. The footer clips them at its padding box (Gecko's scroll port, inside the border:
 * [dev.glassworks.engine.vitro.ui.GeckoTextCut.clipEdge]), that is the card's edge and not its 16 px padding: hence
 * `clipToPadding = false`.
 */
internal class PictureFooterBoth(context: Context) : ViewGroup(context) {
    init {
        clipToPadding = false
    }

    private fun items(): List<View> = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val inner = MeasureSpec.makeMeasureSpec((height - paddingTop - paddingBottom).coerceAtLeast(0), MeasureSpec.EXACTLY)
        // Each item at its whole one-line width: a flex item's `min-width: auto` keeps it from shrinking below that.
        for (v in items()) v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), inner)
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val kids = items()
        val room = (r - l) - paddingLeft - paddingRight
        val free = room - kids.sumOf { it.measuredWidth }
        // `space-between`: the free space between the items; none (packed from the start) once it's negative.
        val gap = if (free > 0 && kids.size > 1) free.toFloat() / (kids.size - 1) else 0f
        var x = paddingLeft.toFloat()
        for (v in kids) {
            val left = kotlin.math.round(x).toInt()
            v.layout(left, paddingTop, left + v.measuredWidth, paddingTop + v.measuredHeight)
            x += v.measuredWidth + gap
        }
        mirrorChildren(this)
    }
}

/**
 * Puts a picture card's [texts] where GeckoView draws them, centered in the footer on its `line-height: 16px` (a glance
 * title's taller line centers the same): Android's own centering drops a half px, a px too high (#4022).
 */
internal fun captionsOnTheirLine(dp: Float, vararg texts: TextView) {
    for (text in texts) {
        val bar = text.parent as? View ?: continue
        if (text.visibility != View.VISIBLE || text.layout == null) continue
        text.baselineAt(GeckoSnap.centeredBaseline(0, GeckoSnap.au(bar.height.toFloat(), dp), GeckoSnap.au(16f * dp, dp), text.paint, dp))
    }
}

/**
 * hui-picture-glance-card's `.box`: a flex row with `justify-content: space-between` holding the title (when it has
 * one) and the two icon rows. The icon rows take their width first and the title what is left (it ellipsizes); the
 * free space goes evenly between the items. The title centers vertically (`align-self: center`); the icon rows start
 * at the box's top padding so icons stay aligned across rows even when one row renders a 12 px state line beneath its
 * icons. An empty title takes no slot, as HA renders no title element then; an empty icon row keeps its (zero-width)
 * slot, as HA's empty `.row` does.
 */
internal class GlanceBar(context: Context) : ViewGroup(context) {
    init {
        // A `.wrapper` is 40 px and its row no narrower than its icons, so they run past a bar too narrow for them, over its end
        // padding, up to the card's own clip (`ha-card { overflow: hidden }`): `.box` has none (#3765).
        clipToPadding = false
    }

    private fun present(v: View): Boolean = v.visibility != GONE && !(v is TextView && v.text.isNullOrEmpty())

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val avail = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val unbounded = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var used = 0
        var tallest = 0
        val texts = ArrayList<View>()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            if (c is TextView) { texts += c; continue }
            c.measure(unbounded, unbounded)
            used += c.measuredWidth
            tallest = maxOf(tallest, c.measuredHeight)
        }
        for (c in texts) {
            c.measure(MeasureSpec.makeMeasureSpec((avail - used).coerceAtLeast(0), MeasureSpec.AT_MOST), unbounded)
            if (present(c)) tallest = maxOf(tallest, c.measuredHeight)
        }
        // `.box` hangs from the card's bottom (`position: absolute; bottom: 0`): one taller than a low card runs past its top,
        // where the card cuts it, and keeps its state lines.
        setMeasuredDimension(width, maxOf(tallest + paddingTop + paddingBottom, minimumHeight))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val items = (0 until childCount).map(::getChildAt).filter(::present).ifEmpty { return }
        val avail = (r - l - paddingLeft - paddingRight).coerceAtLeast(0)
        val free = (avail - items.sumOf { it.measuredWidth }).coerceAtLeast(0)
        val gaps = items.size - 1
        val inner = b - t - paddingTop - paddingBottom
        var x = paddingLeft.toFloat()
        items.forEachIndexed { i, c ->
            val top = if (c is TextView) paddingTop + (inner - c.measuredHeight) / 2 else paddingTop
            val left = Math.round(x)
            c.layout(left, top, left + c.measuredWidth, top + c.measuredHeight)
            x += c.measuredWidth + if (gaps > 0 && i < gaps) free.toFloat() / gaps else 0f
        }
        mirrorChildren(this)
    }
}

/**
 * hui-picture-glance-card's `.state` text (hui-picture-glance-card.ts:294-301): when `attribute` is set,
 * `prefix + attributes[attribute] + suffix` (missing/null attributes render empty); else `formatEntityState`.
 */
internal fun glanceEntityStateText(entry: EntityRowConfig, s: EntityState): String {
    val attr = entry.attribute
    if (attr != null) {
        val raw = s.attributes[attr]
        val value = when {
            raw == null || raw === JSONObject.NULL -> ""
            raw is Double && raw.isFinite() && raw == kotlin.math.floor(raw) && kotlin.math.abs(raw) < 1e15 -> raw.toLong().toString()
            raw is Float && raw.isFinite() && raw == kotlin.math.floor(raw) && kotlin.math.abs(raw) < 1e7 -> raw.toLong().toString()
            else -> raw.toString()
        }
        return "${entry.prefix.orEmpty()}$value${entry.suffix.orEmpty()}"
    }
    return s.plainState()
}
