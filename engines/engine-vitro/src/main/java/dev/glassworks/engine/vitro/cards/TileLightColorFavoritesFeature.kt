/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.whileShown
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * HA's `hui-light-color-favorites-card-feature`: the light's favorite colors in a row, as many as fit at 32 px with 8 px
 * between them, sharing the row's width. They're the ones saved in its registry entry, else HA's defaults for what the light
 * can do, and none before the entry is there (or for a light without one, which keeps the empty row). A tap turns the light on
 * in that color.
 */
internal fun TileCardView.buildLightColorFavoritesFeature(entityId: String): View {
    val ctx = cardContext
    val row = LightColorRow(ctx)
    var entry: JSONObject? = null

    fun supported(s: EntityState?): Boolean =
        s != null && s.domain == "light" && MoreInfoLightView.Caps.of(s).let { it.color || it.colorTemp }

    fun show(s: EntityState?) {
        row.visibility = if (supported(s)) View.VISIBLE else View.GONE
        if (s == null || !supported(s)) return
        val e = entry
        val saved = e?.optJSONObject("options")?.optJSONObject("light")?.optJSONArray("favorite_colors")
        val colors = when {
            e == null -> emptyList()
            saved != null -> (0 until saved.length()).mapNotNull(saved::optJSONObject)
            else -> MoreInfoLightView.defaultFavorites(s, MoreInfoLightView.Caps.of(s))
        }
        row.bind(colors, s)
    }

    row.onPick = { color ->
        val cur = ctx.store[entityId]
        if (supported(cur) && cur?.state != "unavailable") {
            ctx.callService("light", "turn_on", JSONObject(color.toString()).put("entity_id", entityId), null)
        }
    }
    renewingSubscription {
        ctx.whileShown.hold {
            ctx.session.entityRegistryEntries.watch(entityId) {
                entry = it
                show(ctx.store[entityId])
            }
        }
    }
    featureBinders += ::show
    return row
}

/**
 * The color a favorite shows (`ha-favorite-color-button`'s `_rgbColor`). Neither this feature nor More Info tells the button
 * which light it's for, so its two whites are always HA's 2700 and 6500 K. One saved without all its whites is its plain
 * color, and one without a whole color is white.
 */
internal fun favoriteRgb(f: JSONObject): Int {
    fun channels(key: String, least: Int) = f.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optDouble(it, 0.0) } }?.takeIf { it.size >= least }
    channels("hs_color", 2)?.let { return LightColor.hsvToArgb(it[0].toFloat(), (it[1] / 100).toFloat(), 1f) }
    if (f.has("color_temp_kelvin")) {
        val (r, g, b) = HaColorTempBarView.temperatureToRgb(f.optDouble("color_temp_kelvin"))
        return Color.rgb(r, g, b)
    }
    channels("rgb_color", 3)?.let { return LightTint().of(it.take(3)) }
    channels("rgbw_color", 3)?.let { return LightTint(white = it.getOrNull(3)).of(it.take(3)) }
    channels("rgbww_color", 3)?.let { return LightTint(cold = it.getOrNull(3), warm = it.getOrNull(4)).of(it.take(3)) }
    return Color.WHITE
}

/** HA's `luminosity` (relative luminance, sRGB). */
internal fun luminosity(c: Int): Double {
    fun ch(v: Int): Double {
        val x = v / 255.0
        return if (x <= 0.03928) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
}

/** The row of `ha-favorite-color-button`s. */
@SuppressLint("ViewConstructor")
internal class LightColorRow(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    var onPick: ((JSONObject) -> Unit)? = null
    private var colors: List<JSONObject> = emptyList()
    private var shown: Pair<List<String>, Boolean>? = null

    init {
        clipChildren = false
    }

    fun bind(favorites: List<JSONObject>, s: EntityState) {
        val off = s.state == "unavailable"
        val now = favorites.map { it.toString() } to off
        if (now == shown) return
        shown = now
        colors = favorites
        removeAllViews()
        favorites.forEachIndexed { i, f -> addView(Pill(ctx, favoriteRgb(f), off).apply { name(this, i) }) }
    }

    private fun name(v: View, i: Int) {
        VitroAccess.role(v, A11yRole.BUTTON, HaText.ui("ui.dialogs.more_info_control.light.favorite_color.set", "number" to i))
        v.setGuardedClickListener { if (v.isEnabled) colors.getOrNull(i)?.let { onPick?.invoke(it) } }
        ActionGestures.guardTap(v)
    }

    /** `floor((width + gap) / (32 + gap))`: a narrower row shows fewer. */
    private fun fits(width: Int): Int = minOf(childCount, floor((width / ctx.dp + GAP) / (LEAST + GAP) + 1e-4f).toInt().coerceAtLeast(0))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else ctx.px(HEIGHT)
        val n = fits(w)
        for (i in 0 until childCount) {
            val (from, to) = if (i < n) span(i, n, w) else 0 to 0
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(to - from, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(if (i < n) h else 0, MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val n = fits(r - l)
        for (i in 0 until childCount) {
            val (from, to) = if (i < n) span(i, n, r - l) else 0 to 0
            getChildAt(i).layout(from, 0, to, if (i < n) b - t else 0)
        }
    }

    /** The [i]th of [n]'s sides, each on the device px nearest its exact place, from the page's start. */
    private fun span(i: Int, n: Int, width: Int): Pair<Int, Int> {
        val gap = GAP.toDouble() * ctx.dp
        val share = (width - gap * (n - 1)) / n
        val from = (if (pageRtl(this)) n - 1 - i else i) * (share + gap)
        return ExactOrigin.roundHalfUp(from) to ExactOrigin.roundHalfUp(from + share)
    }

    /** One color: a light one has a border in the divider's color; pressed, it grows a tenth; disabled, it's gray and half clear. */
    private class Pill(private val ctx: VitroCardContext, rgb: Int, off: Boolean) : View(ctx.context) {
        private var corners: CssCorners? = null

        init {
            isClickable = true
            isFocusable = true
            isEnabled = !off
            alpha = if (off) 0.5f else 1f
            fun shade(c: Int) = if (!off) c else (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)).roundToInt().let { Color.argb(Color.alpha(c), it, it, it) }
            // The color goes on under its see-through border.
            background = HaCardDrawable().apply {
                setColor(shade(rgb))
                if (luminosity(rgb) > 0.8) setStroke(floor(ctx.dp).toInt().coerceAtLeast(1), shade(ctx.theme.dividerColor))
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            corners = null
        }

        override fun draw(canvas: Canvas) {
            val now = ctx.featureCorners()
            if (now !== corners) (background as HaCardDrawable).apply {
                corners = now
                val r = now.even
                if (r != null) cornerRadius = r * ctx.dp else cornerRadii = now.radii(width.toFloat(), height.toFloat(), ctx.dp)
            }
            super.draw(canvas)
        }

        override fun setPressed(pressed: Boolean) {
            if (pressed != isPressed) (if (pressed) GROWN else 1f).let { animate().scaleX(it).scaleY(it).setDuration(180L).start() }
            super.setPressed(pressed)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            animate().cancel()
            scaleX = 1f
            scaleY = 1f
        }
    }

    private companion object {
        const val LEAST = 32f
        const val GAP = 8f
        const val HEIGHT = 42f
        const val GROWN = 1.1f
    }
}
