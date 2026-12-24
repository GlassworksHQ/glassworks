/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIcons

/** The light sheet's selected fill in a light theme, and its selected icon in a dark one ([MoreInfoSheet]). */
internal const val SELECTED_DARK = 0xFF212121.toInt()

/** The light dialog's modes ([MoreInfoSheet]'s light): its brightness slider, color wheel or temperature slider. */
internal enum class LightMode { BRIGHTNESS, COLOR, TEMP }

/** A More-Info dock button: brightness (a filled circle when chosen), or a mini color wheel / temperature swatch. */
internal class LightModeButton(context: Context, private val kind: LightMode, private val theme: ResolvedTheme) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * dp }
    private val iconPath = Path()
    private val matrix = android.graphics.Matrix()
    private var shaderSize = 0
    private var shaderHeight = 0
    private var shaderKind: LightMode? = null
    private val brightnessGlyph: Path by lazy { MdiIcons.pathFor("mdi:brightness-6") }

    var chosen = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /** HA's `/static/images/color_wheel.png` (`.wheel.color`), once loaded: the color toggle draws it, covered. */
    var wheelImage: android.graphics.Bitmap? = null
        set(v) { if (field !== v) { field = v; invalidate() } }
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val imageClip = Path()
    private val imageRect = android.graphics.RectF()

    /** HA's mode buttons stay pressed (`aria-pressed`) on the mode that shows. */
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.ToggleButton"
        info.isCheckable = true
        info.isChecked = chosen
    }

    init {
        isClickable = true
        contentDescription = when (kind) {
            LightMode.BRIGHTNESS -> HaText.ui("ui.card.light.brightness")
            LightMode.COLOR -> HaText.ui("ui.dialogs.more_info_control.light.color")
            LightMode.TEMP -> HaText.ui("ui.dialogs.more_info_control.light.color_temp")
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        // ha-icon-button-group's thumb: a 40 px circle round the chosen 48 px toggle (more-info-light, #1908).
        val r = 20f * dp
        if (kind == LightMode.BRIGHTNESS) {
            paint.shader = null
            val iconColor = if (chosen) {
                // The thumb in `--primary-text-color`, the icon in `--primary-background-color`.
                paint.color = theme.primaryTextColor
                canvas.drawCircle(cx, cy, r, paint)
                ThemeResolver.parseColor(theme.vars["primary-background-color"]) ?: theme.backgroundColor
            } else {
                theme.primaryTextColor
            }
            val size = 24f * dp
            iconPath.set(brightnessGlyph)
            matrix.setScale(size / 24f, size / 24f)
            matrix.postTranslate(cx - size / 2f, cy - size / 2f)
            iconPath.transform(matrix)
            paint.color = iconColor
            canvas.drawPath(iconPath, paint)
            return
        }
        // `.wheel`: 28 px; `border-only`: the thumb's 2 px ring round it.
        val inner = 14f * dp
        // The shader follows the size (and the mode, which fixes its kind): built once per change, not per draw.
        if (shaderSize != width || shaderHeight != height || shaderKind != kind) {
            shaderSize = width
            shaderHeight = height
            shaderKind = kind
            paint.shader = if (kind == LightMode.COLOR) {
                android.graphics.SweepGradient(cx, cy, RgbColorWheelView.WHEEL_COLORS, null)
            } else {
                android.graphics.LinearGradient(0f, cy - inner, 0f, cy + inner, TEMP_WHEEL_COLORS, null,
                    android.graphics.Shader.TileMode.CLAMP)
            }
        }
        val image = wheelImage
        if (kind == LightMode.COLOR && image != null) {
            // `background-image: url(color_wheel.png); background-size: cover`, in the 28 px circle.
            imageClip.reset()
            imageClip.addCircle(cx, cy, inner, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(imageClip)
            imageRect.set(cx - inner, cy - inner, cx + inner, cy + inner)
            canvas.drawBitmap(image, null, imageRect, imagePaint)
            canvas.restore()
        } else {
            paint.color = Color.WHITE
            canvas.drawCircle(cx, cy, inner, paint)
        }
        if (chosen) {
            ring.color = theme.primaryTextColor
            canvas.drawCircle(cx, cy, r - ring.strokeWidth / 2f, ring)
        }
    }

    companion object {
        /** `more-info-light.ts` `.wheel.color-temp`: `linear-gradient(0, rgb(166, 209, 255) 0%, white 50%, rgb(255, 160, 0) 100%)` (top to bottom). */
        internal val TEMP_WHEEL_COLORS = intArrayOf(0xFFFFA000.toInt(), Color.WHITE, 0xFFA6D1FF.toInt())
    }
}
