/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.text.TextPaint
import android.view.View
import android.widget.TextView
import kotlin.math.exp
import kotlin.math.floor

/**
 * The boot screen's words, over [WelcomeGlass] and by its clock: its wordmark draws breath and bursts with the stack, its
 * line fades. Each letter is a picture made once, sharp and twice blurred, so moving one costs what a small picture costs,
 * and it's sharp however small the glass is drawn. Main thread, but for [make].
 */
class WelcomeLetters(context: Context) : View(context) {
    private class Letter(val left: Float, val top: Float, val middle: Float, val pictures: List<Bitmap>)
    private class Asked(val letter: String, val x: Float, val baseline: Float, val width: Float, val top: Float, val bottom: Float)

    private var word = emptyList<Letter>()
    private var line = emptyList<Letter>()
    private var time = 0f
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    private val pad = 30f * dp

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** What [make] needs of [text], read on the main thread once it's laid out. */
    class Source internal constructor(internal val paint: TextPaint, internal val letters: List<Any>)

    fun source(text: TextView): Source {
        val l = text.layout ?: return Source(TextPaint(), emptyList())
        val s = l.text
        val x = (text.left + text.totalPaddingLeft).toFloat()
        val y = (text.top + text.totalPaddingTop).toFloat()
        val out = ArrayList<Asked>()
        for (n in 0 until l.lineCount) for (i in l.getLineStart(n) until l.getLineVisibleEnd(n)) {
            if (s[i].isWhitespace() || Character.isLowSurrogate(s[i])) continue
            val end = if (Character.isHighSurrogate(s[i])) i + 2 else i + 1
            val from = l.getPrimaryHorizontal(i)
            val to = if (end < l.getLineVisibleEnd(n)) l.getPrimaryHorizontal(end) else l.getLineRight(n)
            out += Asked(s.substring(i, end), x + from, y + l.getLineBaseline(n), to - from, y + l.getLineTop(n), y + l.getLineBottom(n))
        }
        return Source(TextPaint(text.paint).apply { color = text.currentTextColor }, out)
    }

    /** The pictures, on any thread. */
    class Made internal constructor(internal val word: List<Any>, internal val line: List<Any>)

    fun make(word: Source?, line: Source?): Made = Made(letters(word), letters(line, blurred = false))

    fun use(made: Made) {
        @Suppress("UNCHECKED_CAST") run { word = made.word as List<Letter>; line = made.line as List<Letter> }
        invalidate()
    }

    private fun letters(s: Source?, blurred: Boolean = true): List<Letter> = s?.letters.orEmpty().filterIsInstance<Asked>().map { a ->
        val p = TextPaint(s!!.paint)
        val left = floor(a.x - pad); val top = floor(a.top - pad)
        val w = (a.width + 2 * pad + 2).toInt().coerceAtLeast(1); val h = (a.bottom - a.top + 2 * pad + 2).toInt().coerceAtLeast(1)
        val pictures = (if (blurred) floatArrayOf(0f, NEAR, FAR) else floatArrayOf(0f)).map { r ->
            p.maskFilter = if (r > 0f) BlurMaskFilter(r * dp, BlurMaskFilter.Blur.NORMAL) else null
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).drawText(a.letter, a.x - left, a.baseline - top, p) }
        }
        Letter(left, top, a.x + a.width / 2f, pictures)
    }

    fun at(time: Float) {
        this.time = time
        if (time < WelcomeMotion.BURST + 0.5f) invalidate() else if (word.isNotEmpty() || line.isNotEmpty()) free()
    }

    fun free() { word = emptyList(); line = emptyList(); invalidate() }

    override fun onDraw(canvas: Canvas) {
        val t = time
        val since = t - WelcomeMotion.BURST
        val inhale = WelcomeMotion.smooth(WelcomeMotion.part(t, 1.12f, WelcomeMotion.BURST - 0.06f))
        val n = word.size
        if (since < 0.45f) word.forEachIndexed { i, l ->
            val a = if (n < 2) 0f else (i - (n - 1) / 2f) / ((n - 1) / 2f)
            if (since < 0f) draw(canvas, l, 1f - 0.55f * inhale, -a * 21f * inhale * dp, 0f, 1f - 0.19f * inhale, 0f, 0f)
            else {
                val o = 1f - exp(-5f * since)
                // As far from each other as they are from being the same every time.
                val turn = LEANS[i % LEANS.size]; val down = FALLS[i % FALLS.size]; val far = WIDE[i % WIDE.size]
                draw(canvas, l, 1f - WelcomeMotion.part(since, 0.05f, 0.42f), -a * 21f * dp + a * width * 0.62f * o * far, down * height * 0.42f * o, 1f + o * 1.1f, turn * o * 60f, o * 7f)
            }
        }
        val fades = 1f - WelcomeMotion.part(t, 1.1f, 1.5f)
        if (fades > 0f) for (l in line) draw(canvas, l, fades, 0f, 0f, 1f, 0f, 0f)
    }

    /** [blur] in dp: between the two pictures nearest to it. */
    private fun draw(c: Canvas, l: Letter, alpha: Float, x: Float, y: Float, scale: Float, turn: Float, blur: Float) {
        if (alpha <= 0.004f) return
        if (blur < 0.3f || l.pictures.size < 3) return picture(c, l, l.pictures[0], alpha, x, y, scale, turn)
        val (a, b, k) = if (blur < NEAR) Triple(0, 1, blur / NEAR) else Triple(1, 2, ((blur - NEAR) / (FAR - NEAR)).coerceAtMost(1f))
        if (k < 0.996f) picture(c, l, l.pictures[a], alpha * (1f - k), x, y, scale, turn)
        picture(c, l, l.pictures[b], alpha * k, x, y, scale, turn)
    }

    private fun picture(c: Canvas, l: Letter, b: Bitmap, alpha: Float, x: Float, y: Float, scale: Float, turn: Float) {
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        if (paint.alpha == 0) return
        matrix.setTranslate(l.left + x, l.top + y)
        val my = l.top + b.height / 2f + y
        if (scale != 1f) matrix.postScale(scale, scale, l.middle + x, my)
        if (turn != 0f) matrix.postRotate(turn, l.middle + x, my)
        c.drawBitmap(b, matrix, paint)
    }

    override fun hasOverlappingRendering() = false

    private companion object {
        /** How far the two blurred pictures of a letter are out of focus, dp. */
        const val NEAR = 5f
        const val FAR = 14f
        val LEANS = floatArrayOf(-1.1f, 0.5f, 1.3f, -0.4f, 0.9f, -0.8f, 0.3f, 1.2f, -1.3f, 0.7f)
        val FALLS = floatArrayOf(0.7f, 1.1f, 0.45f, 0.9f, 0.6f, 1.15f, 0.5f, 0.8f, 1f, 0.65f)
        val WIDE = floatArrayOf(1.1f, 0.9f, 1.25f, 0.85f, 1f, 1.2f, 0.95f, 1.05f, 0.82f, 1.15f)
    }
}
