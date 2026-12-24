/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button

/** The screen's icons, on a square from -1 to 1. A shard has no drawable resources, so they're drawn. */
internal enum class Glyph(private val stroked: Boolean = false, private val path: Path.() -> Unit) {
    PLAY(path = { triangle(-0.62f, 0.86f, 0.86f) }),
    PAUSE(path = {
        addRoundRect(-0.66f, -0.82f, -0.18f, 0.82f, 0.12f, 0.12f, Path.Direction.CW)
        addRoundRect(0.18f, -0.82f, 0.66f, 0.82f, 0.12f, 0.12f, Path.Direction.CW)
    }),
    NEXT(path = {
        triangle(-0.78f, 0.52f, 0.76f)
        addRoundRect(0.56f, -0.76f, 0.8f, 0.76f, 0.08f, 0.08f, Path.Direction.CW)
    }),
    PREVIOUS(path = {
        triangle(0.78f, -0.52f, 0.76f)
        addRoundRect(-0.8f, -0.76f, -0.56f, 0.76f, 0.08f, 0.08f, Path.Direction.CW)
    }),
    CLOSE(stroked = true, path = { moveTo(-0.7f, -0.35f); lineTo(0f, 0.35f); lineTo(0.7f, -0.35f) }),
    NOTE(path = {
        addOval(-0.72f, 0.4f, -0.12f, 0.9f, Path.Direction.CW)
        addOval(0.24f, 0.2f, 0.84f, 0.7f, Path.Direction.CW)
        addRect(-0.28f, -0.6f, -0.12f, 0.65f, Path.Direction.CW)
        addRect(0.68f, -0.8f, 0.84f, 0.45f, Path.Direction.CW)
        moveTo(-0.28f, -0.6f); lineTo(0.84f, -0.88f); lineTo(0.84f, -0.52f); lineTo(-0.28f, -0.24f); close()
    });

    private val shape by lazy { Path().apply(path).apply { fillType = Path.FillType.WINDING } }

    /** Centered on ([x], [y]), [size] across. */
    fun draw(canvas: Canvas, x: Float, y: Float, size: Float, paint: Paint) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size / 2, size / 2)
        paint.style = if (stroked) Paint.Style.STROKE else Paint.Style.FILL
        paint.strokeWidth = 0.22f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(shape, paint)
        paint.style = Paint.Style.FILL
        canvas.restore()
    }
}

private fun Path.triangle(from: Float, to: Float, half: Float) {
    moveTo(from, -half); lineTo(to, 0f); lineTo(from, half); close()
}

/** A round button with a [Glyph], on a [disc] of a color or on nothing. */
internal class GlyphButton(context: Context, glyph: Glyph, private val pressed: () -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var glyph: Glyph = glyph
        set(value) { if (field != value) { field = value; invalidate() } }

    var disc: Int? = null
        set(value) { field = value; invalidate() }

    init {
        isFocusable = true
        setOnClickListener { pressed() }
        background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), null, GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) })
    }

    /** Whether the player can do it: one that can't is dimmed and takes no touch. */
    fun offered(can: Boolean) {
        isEnabled = can
        alpha = if (can) 1f else 0.35f
    }

    override fun onDraw(canvas: Canvas) {
        val x = width / 2f
        val y = height / 2f
        val on = disc
        if (on != null) {
            paint.color = on
            canvas.drawCircle(x, y, width * 0.44f, paint)
        }
        paint.color = if (on == null) Color.WHITE else INK
        glyph.draw(canvas, x, y, width * if (on != null) 0.36f else 0.34f, paint)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Button::class.java.name
    }

    private companion object {
        val INK = 0xFF101014.toInt()
    }
}
