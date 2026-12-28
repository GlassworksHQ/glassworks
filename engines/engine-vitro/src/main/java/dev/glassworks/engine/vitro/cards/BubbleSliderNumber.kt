/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.view.View
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * The number a finger slides to (`.bubble-range-value`), over the card while it slides: 14 px from its end and 6 px in, at
 * its start or in its middle ([side]). As large as the card and drawn by itself, so a new number is only drawn again. In
 * a text view each asked the whole page for a layout, a third of a frame's time on a wall panel.
 */
@SuppressLint("ViewConstructor")
internal class BubbleSliderNumber(private val ctx: VitroCardContext, size: Float = SIZE, private val inset: Float = GAP, private val side: () -> Side) : View(ctx.context), DrawnTextSource {
    enum class Side { LEFT, CENTER, RIGHT }

    /** Bubble's text on its line, for its paint and where its baseline is. */
    private val line = BubbleTextLine(ctx, size, 400, scrolling = false)

    init {
        // We use the paint directly, so TextView.onDraw never sets its text color.
        line.paint.color = line.currentTextColor
        VitroAccess.notAControl(this)
        visibility = GONE
    }

    var text: String = ""
        set(v) { if (field != v) { field = v; cached = null; invalidate() } }

    var shown: Boolean = false
        set(v) { field = v; visibility = if (v) VISIBLE else GONE }

    val textWidth: Float get() = if (shown) line.paint.measureText(text) / ctx.dp else 0f

    private fun left(): Float {
        val gap = inset * ctx.dp
        val wide = line.paint.measureText(text)
        return when (side()) {
            Side.LEFT -> gap
            Side.CENTER -> (width - wide) / 2f
            Side.RIGHT -> width - gap - wide
        }
    }

    private fun baseline() = ((height - LINE * ctx.dp * ctx.theme.fontScale) / 2f + line.exactBaseline()).roundToInt()

    // Only a right-to-left line (e.g. "% 50") or a text reader needs a paragraph. The drag never asks for layout.
    private var cached: StaticLayout? = null
    private fun paragraph(): StaticLayout {
        val rtl = pageRtl(this)
        cached?.let { if ((it.getParagraphDirection(0) < 0) == rtl) return it }
        return StaticLayout.Builder.obtain(text, 0, text.length, line.paint, ceil(line.paint.measureText(text)).toInt() + 2)
            .setTextDirection(if (rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR)
            .setIncludePad(false).build().also { cached = it }
    }

    override fun onDraw(canvas: Canvas) {
        if (!pageRtl(this)) {
            canvas.drawText(text, left(), baseline().toFloat(), line.paint)
            return
        }
        val layout = paragraph()
        canvas.save()
        canvas.translate(left() - layout.getLineLeft(0), (baseline() - layout.getLineBaseline(0)).toFloat())
        layout.draw(canvas)
        canvas.restore()
    }

    override fun drawnTexts(): List<EntityRowView.DrawnText> {
        if (!shown || text.isBlank()) return emptyList()
        val layout = paragraph()
        return listOf(EntityRowView.DrawnText(text, layout, (left() - layout.getLineLeft(0)).roundToInt(),
            baseline() - layout.getLineBaseline(0), line.paint, layout.width, layout.height))
    }

    private companion object {
        const val SIZE = 14f
        const val LINE = 18f
        const val GAP = 20f
    }
}
