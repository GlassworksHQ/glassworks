/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/** HA's size classes of a state control (`xs` < 130 px, `sm` < 190, `md` < 250, `lg`). */
internal enum class DialSize {
    XS, SM, MD, LG;

    companion object {
        fun of(widthCss: Float): DialSize = when {
            widthCss < 130f -> XS
            widthCss < 190f -> SM
            widthCss < 250f -> MD
            else -> LG
        }
    }
}

/**
 * Where GeckoView draws an `ha-svg-icon` in a line of text, as in the dial's `.label.secondary`
 * (`state-control-circular-slider-style`): `vertical-align: middle`, `position: relative; bottom: 5%`. On the device
 * run, HA's thermometer sat on whole device px, Vitro's 0.7 px above it and 0.5 to 1 px left of it (#1314).
 *  - `middle` centers the icon half the parent's x-height over its baseline, and GeckoView takes that x-height rounded
 *    to a whole device px (`nsFontMetrics::XHeight`): 13 px for 16 px Roboto at 1.5x, where the face's is 12.68.
 *  - `bottom: 5%` is a share of the containing block's height: the `.label` line (1.6 em, 38.4 px at 1.5x), not the
 *    icon. It raises the icon 1.92 px, not 1.2.
 *  - The inline `<svg>` is drawn at the nearest whole device px, across and down: the run's icons all sat on the
 *    pixel grid, at `round` of where HA's layout puts them (212.2 → 212, 342.55 → 343, 376.28 → 376).
 */
internal object GeckoMiddleIcon {
    /** Roboto's x-height over its em (OS/2 `sxHeight`, 1082 of 2048), which GeckoView's FreeType fonts read. */
    const val ROBOTO_X_HEIGHT = 1082f / 2048f

    /**
     * The x-height of [paint]'s font at its size, px, unrounded: its "x" as a path, which has no overshoot (1082 of
     * 2048 in Roboto, its `sxHeight`; 1118 in Inter). Roboto's when the font has no "x" to read.
     */
    fun xHeight(paint: android.graphics.Paint): Float {
        val path = android.graphics.Path().also { paint.getTextPath("x", 0, 1, 0f, 0f, it) }
        val bounds = android.graphics.RectF().also { path.computeBounds(it, true) }
        return if (bounds.height() > 0f) bounds.height() else ROBOTO_X_HEIGHT * paint.textSize
    }

    /** The top of a [iconPx] icon on a [lineH] line whose text, [fontPx], sits on [baseline] (all device px), unsnapped. */
    fun top(baseline: Float, fontPx: Float, iconPx: Float, lineH: Float): Float =
        baseline - Math.round(ROBOTO_X_HEIGHT * fontPx) / 2f - iconPx / 2f - 0.05f * lineH

    /** [v] at the device px GeckoView draws an inline `<svg>` at: the nearest, a half up. */
    fun snap(v: Float): Float = Math.round(v).toFloat()
}

/**
 * Where `hui-thermostat-card` puts its dial's `<svg>` (`ha-control-circular-slider`), and where GeckoView draws it.
 * On the device run, HA's ring sat a quarter to a half device px below Vitro's, a quarter px to one side, and was
 * half a px wider (#1314):
 *  - The card caps the control at `max-width: <.container's clientHeight>px`. GeckoView draws the card's 1 px border
 *    as one device px (it floors a border to whole device px), so a 312 px cell leaves the container 262.67 CSS px,
 *    and `clientHeight` rounds that to 263: a 394.5 px dial at 1.5x, where a whole-px one is 394.
 *  - The control (8 px of padding round the dial, 16 px less below the large size, its slider's `margin-bottom:
 *    -16px`) is centered in the container, so the dial's box can start at a fraction: 72.75 px down at w324, 182.5
 *    at w150.
 *  - GeckoView draws an outer `<svg>` from its box's origin rounded to a whole device px, at its box's size:
 *    HA's ring was centered at (243.25, 270.25) at w324, (373.25, 270.25) at w498 and 282.5 down at w150.
 * All in device px, in the dial's container: [containerH] tall and as wide as the card's content box (inside its
 * border).
 */
internal object GeckoDialBox {
    /** The dial's size: 320 px at most, 16 px narrower than the card, no wider than the container is tall ([fixed]). */
    fun size(contentW: Int, containerH: Int, fixed: Boolean, dp: Float): Float {
        var css = minOf(320f, contentW / dp - 16f)
        if (fixed) css = minOf(css, Math.round(containerH / dp).toFloat())
        return (css * dp).coerceAtLeast(0f)
    }

    /** The dial's top in the container: the control centered, the dial 8 px into it. */
    fun top(size: Float, containerH: Int, dp: Float): Float {
        val controlH = size + if (DialSize.of(size / dp) == DialSize.LG) 16f * dp else 0f
        return (containerH - controlH) / 2f + 8f * dp
    }

    /** The dial's left in a container [frameW] wide that shares the card's middle. */
    fun left(size: Float, frameW: Int): Float = (frameW - size) / 2f

    /** Where GeckoView draws a box edge at [v]: the nearest device px, a half up. */
    fun snap(v: Float): Float = kotlin.math.floor(v + 0.5f)
}
