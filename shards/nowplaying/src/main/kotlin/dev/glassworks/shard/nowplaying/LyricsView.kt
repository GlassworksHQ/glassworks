/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.view.View
import kotlin.math.abs
import kotlin.math.min

/** The song's words, with the line being sung a little above the middle. It moves only when the line changes. */
internal class LyricsView(context: Context, face: Typeface) : View(context) {
    private val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = face }
    private var layouts = emptyList<StaticLayout>()
    /** Each line's top, from the first one's. */
    private var tops = IntArray(0)
    private var line = -1
    private var scroll = 0f
    private var moving: ValueAnimator? = null

    var lyrics: Lyrics? = null
        set(value) {
            if (field === value) return
            field = value
            line = -1
            contentDescription = null
            arrange()
        }

    /** The screen runs from right to left: every line starts there, whatever its language. */
    var rtl = false
        set(value) { if (field != value) { field = value; arrange() } }

    fun textSize(px: Float) {
        if (paint.textSize == px) return
        paint.textSize = px
        arrange()
    }

    /** The line sung now, or -1 before the first. */
    fun show(line: Int) {
        if (line == this.line) return
        val near = abs(line - this.line) <= 3
        this.line = line
        moving?.cancel()
        val to = target()
        if (near && isShown && ValueAnimator.areAnimatorsEnabled()) {
            moving = ValueAnimator.ofFloat(scroll, to).apply {
                duration = MOVE_MS
                addUpdateListener { scroll = it.animatedValue as Float; invalidate() }
                start()
            }
        } else {
            scroll = to
        }
        contentDescription = lyrics?.lines?.getOrNull(line)?.text
        invalidate()
    }

    private fun target(): Float {
        if (layouts.isEmpty()) return 0f
        val at = line.coerceIn(0, layouts.size - 1)
        return tops[at] + layouts[at].height / 2f - height * SUNG_AT
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = arrange()

    private fun arrange() {
        moving?.cancel()
        layouts = if (width <= 0) emptyList() else lyrics?.lines.orEmpty().map {
            val text = it.text.ifEmpty { BREAK }
            StaticLayout.Builder.obtain(text, 0, text.length, paint, width).setAlignment(alignment(text))
                .setLineSpacing(0f, 1.1f).setIncludePad(false).build()
        }
        val gap = (paint.textSize * 0.75f).toInt()
        tops = IntArray(layouts.size)
        var top = 0
        layouts.forEachIndexed { n, l -> tops[n] = top; top += l.height + gap }
        scroll = target()
        invalidate()
    }

    /** A line starts on its own language's side. On a screen from right to left, one in Latin script starts on the right too. */
    private fun alignment(text: String) =
        if (!rtl || TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, 0, text.length)) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE

    override fun onDraw(canvas: Canvas) {
        val fade = height * 0.16f
        layouts.forEachIndexed { n, l ->
            val y = tops[n] - scroll
            if (y + l.height < 0 || y > height) return@forEachIndexed
            // Lines fade towards both ends, by where their middle is, so none is cut off sharply.
            val middle = y + l.height / 2f
            val edge = (min(middle, height - middle) / fade).coerceIn(0f, 1f)
            paint.alpha = ((if (n == line) 255 else OTHERS) * edge).toInt()
            canvas.save()
            canvas.translate(0f, y)
            l.draw(canvas)
            canvas.restore()
        }
        paint.alpha = 255
    }

    override fun onDetachedFromWindow() {
        moving?.cancel()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val SUNG_AT = 0.42f
        const val MOVE_MS = 300L
        const val OTHERS = 120
        const val BREAK = "♪"
    }
}
