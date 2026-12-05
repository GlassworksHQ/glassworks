/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import dev.glassworks.theme.Themes
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * The Now playing card (the video pane's approved mockup): a glass card in the bottom-right corner with the cover, the
 * title and a line under it, a thin progress line, a lit Play/Pause and Close. The video pane draws it for a link with
 * no picture, and the music pane for what Sendspin or AirPlay plays. Both draw it here, so they look the same.
 *
 * It's a drawer, not a view: the pane's own layer calls [draw] from its `onDraw` and asks [hit] where a touch landed.
 * A layer lets every touch outside [contains] through, so the dashboard stays usable around the card. On a frame with
 * no touch (the Mirror, [touch] false) it spans the width and draws no buttons.
 */
class NowPlayingCard(private val context: Context) {
    /**
     * What the round button on the card does when pressed: nothing is drawn for [NONE]. [LOADING] is the lit Pause with a
     * spinner turning around it, so a link that loads or buffers can still be paused. [RETRY] is a plain Play that plays a
     * failed link again. The button is [Part.PLAY] for every one of them.
     */
    enum class Button { NONE, PLAY, PAUSE, LOADING, RETRY }

    /** The parts of the card a touch can land on. */
    enum class Part { CARD, PLAY, CLOSE }

    /**
     * What the card shows. [title] is the first line, [subtitle] the second (left out when empty). [progress] is where
     * playback is, 0 to 1, and [buffered] how far it's loaded; no line when [progress] is null. [live] shows the Live
     * tag instead of a line.
     */
    data class Content(
        val title: String,
        val subtitle: String = "",
        val cover: Bitmap? = null,
        val button: Button = Button.NONE,
        val live: Boolean = false,
        val progress: Float? = null,
        val buffered: Float = 0f,
    )

    /** A frame with touch: buttons, and the card in the corner. False: the Mirror's full-width card with none. */
    var touch = true
    /** Whether the spinner turns (the system's animator scale). */
    var animate = true
    var now: () -> Long = SystemClock::uptimeMillis

    private val res get() = context.resources
    private fun dp(v: Float) = v * res.displayMetrics.density
    private fun sp(v: Float) = v * res.displayMetrics.scaledDensity

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val r2 = RectF()
    private val parts = HashMap<Part, RectF>()

    /** Where [part] was in the last [draw], or null if it wasn't drawn. */
    fun rect(part: Part): RectF? = parts[part]?.let(::RectF)

    /** Whether ([x], [y]) is on the card as last drawn: a layer takes only these touches. */
    fun contains(x: Float, y: Float): Boolean = parts[Part.CARD]?.contains(x, y) == true

    /** The button or Close under ([x], [y]), else [Part.CARD] on the card, else null. */
    fun hit(x: Float, y: Float): Part? =
        listOf(Part.CLOSE, Part.PLAY).firstOrNull { parts[it]?.contains(x, y) == true } ?: Part.CARD.takeIf { contains(x, y) }

    /** Nothing drawn: no touch lands on the card until the next [draw]. */
    fun clear() = parts.clear()

    /** Draws the card in the corner of a [width] × [height] layer. */
    fun draw(c: Canvas, width: Float, height: Float, look: PlayerLook, content: Content) {
        parts.clear()
        val w = width
        val h = height
        val gutter = if (touch) dp(24f) else dp(32f)
        val cw = if (touch) min(dp(448f), w - gutter * 2) else w - gutter * 2
        val ch = dp(104f)
        val card = RectF(w - gutter - cw, h - gutter - ch, w - gutter, h - gutter)
        glassRound(c, look, card, dp(22f))
        parts[Part.CARD] = RectF(card)
        // The cover, or the theme's lights with a note.
        val art = RectF(card.left + dp(16f), card.centerY() - dp(36f), card.left + dp(16f) + dp(72f), card.centerY() + dp(36f))
        val bmp = content.cover
        if (bmp != null) {
            val sh = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val scale = max(art.width() / bmp.width, art.height() / bmp.height)
            sh.setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                postTranslate(art.centerX() - bmp.width * scale / 2, art.centerY() - bmp.height * scale / 2)
            })
            fill.shader = sh
        } else {
            fill.shader = LinearGradient(art.left, art.top, art.right, art.bottom, look.a, look.b, Shader.TileMode.CLAMP)
        }
        c.drawRoundRect(art, dp(14f), dp(14f), fill); fill.shader = null
        if (bmp == null) PlayerGlyphs.note(c, art.centerX(), art.centerY(), dp(32f), look.onLit, glyph)
        // Buttons from the right: Close, Play/Pause.
        var right = card.right - dp(12f)
        if (touch) {
            val closeC = right - dp(22f)
            PlayerGlyphs.close(c, closeC, card.centerY(), dp(20f), look.glassMu, glyph)
            parts[Part.CLOSE] = RectF(closeC - dp(22f), card.centerY() - dp(22f), closeC + dp(22f), card.centerY() + dp(22f))
            right -= dp(44f) + dp(6f)
            if (content.button != Button.NONE) {
                val pc = right - dp(28f)
                drawPlay(c, look, content.button == Button.PAUSE || content.button == Button.LOADING, pc, card.centerY(), dp(28f))
                if (content.button == Button.LOADING) drawSpinner(c, look, pc, card.centerY(), dp(33f))
                right -= dp(56f) + dp(8f)
            }
        }
        // The words.
        val tl = art.right + dp(16f)
        val tw = right - tl
        val title = content.title
        val sub = content.subtitle
        val tp = textPaint(16f, 600, look.glassInk)
        val sp2 = textPaint(13f, 400, look.glassMu)
        val lines = (tp.descent() - tp.ascent()) + (if (sub.isNotEmpty()) dp(3f) + sp2.descent() - sp2.ascent() else 0f)
        var y = card.centerY() - lines / 2 - dp(4f)
        y += -tp.ascent(); c.drawText(TextUtils.ellipsize(title, tp, tw, TextUtils.TruncateAt.END).toString(), tl, y, tp); y += tp.descent()
        if (sub.isNotEmpty()) { y += dp(3f) - sp2.ascent(); c.drawText(TextUtils.ellipsize(sub, sp2, tw, TextUtils.TruncateAt.END).toString(), tl, y, sp2) }
        // Progress along the bottom of the words, or Live.
        val py = card.bottom - dp(16f)
        val progress = content.progress
        if (content.live) {
            fill.color = look.acc; c.drawCircle(tl + dp(3.5f), py, dp(3.5f), fill)
            val lp = textPaint(11f, 600, look.glassMu).apply { letterSpacing = 0.2f }
            c.drawText(LIVE.uppercase(Locale.ROOT), tl + dp(12f), py - (lp.ascent() + lp.descent()) / 2, lp)
        } else if (progress != null) {
            drawRail(c, look, tl, card.right - dp(16f), py, progress.coerceIn(0f, 1f), content.buffered.coerceIn(0f, 1f), dp(3f))
        }
    }

    private fun drawRail(c: Canvas, look: PlayerLook, l: Float, rgt: Float, cy: Float, frac: Float, buf: Float, h: Float) {
        r.set(l, cy - h / 2, rgt, cy + h / 2)
        fill.color = look.track; c.drawRoundRect(r, h / 2, h / 2, fill)
        if (buf > frac) { r.set(l, cy - h / 2, l + (rgt - l) * buf, cy + h / 2); fill.color = look.buffered; c.drawRoundRect(r, h / 2, h / 2, fill) }
        if (frac > 0f) {
            r.set(l, cy - h / 2, l + (rgt - l) * frac, cy + h / 2)
            fill.shader = LinearGradient(l, 0f, rgt, 0f, look.acc, look.acc2, Shader.TileMode.CLAMP)
            c.drawRoundRect(r, h / 2, h / 2, fill); fill.shader = null
        }
    }

    /** The lit Pause while it plays, the plain Play while it doesn't. */
    private fun drawPlay(c: Canvas, look: PlayerLook, playing: Boolean, cx: Float, cy: Float, rad: Float) {
        if (playing) {
            fill.shader = LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad, look.a, look.b, Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, rad, fill); fill.shader = null
            PlayerGlyphs.pause(c, cx, cy, rad * 0.875f, look.onLit, glyph)
        } else {
            fill.color = look.glassInk; c.drawCircle(cx, cy, rad, fill)
            PlayerGlyphs.play(c, cx + rad * 0.04f, cy, rad * 0.875f, if (look.light) Color.WHITE else Themes.INK_DARK, glyph)
        }
        parts[Part.PLAY] = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
    }

    private fun drawSpinner(c: Canvas, look: PlayerLook, cx: Float, cy: Float, radius: Float) {
        val ring = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        stroke.strokeWidth = dp(3f); stroke.strokeCap = Paint.Cap.ROUND
        stroke.color = look.track; c.drawOval(ring, stroke)
        val turn = if (animate) (now() % 1600L) / 1600f * 360f else 0f
        stroke.color = look.acc; c.drawArc(ring, turn - 90f, 108f, false, stroke); stroke.strokeCap = Paint.Cap.BUTT
    }

    private fun glassRound(c: Canvas, look: PlayerLook, rc: RectF, rad: Float) {
        fill.color = look.glass; c.drawRoundRect(rc, rad, rad, fill)
        stroke.color = look.edge; stroke.strokeWidth = dp(1f)
        r2.set(rc.left + dp(0.5f), rc.top + dp(0.5f), rc.right - dp(0.5f), rc.bottom - dp(0.5f))
        c.drawRoundRect(r2, rad, rad, stroke)
    }

    /** One paint per size and weight, recolored on use: a draw makes none. */
    private val paints = HashMap<Long, TextPaint>()
    private fun textPaint(sizeSp: Float, weight: Int, color: Int): TextPaint {
        val key = (sizeSp.toBits().toLong() shl 16) or weight.toLong()
        val p = paints.getOrPut(key) { TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(sizeSp); typeface = face(weight, sizeSp) } }
        p.color = color; p.letterSpacing = 0f; p.fontFeatureSettings = null
        return p
    }

    private fun face(weight: Int, sizeSp: Float): Typeface = runCatching { Inter.typeface(context, weight, sizeSp) }.getOrDefault(Typeface.DEFAULT)

    companion object {
        const val LIVE = "Live"
    }
}
