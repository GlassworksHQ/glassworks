/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui.halo

import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.PlayerGlyphs
import dev.glassworks.ui.halo.AudioHalo.Content
import dev.glassworks.ui.halo.AudioHalo.Control
import dev.glassworks.ui.halo.AudioHalo.Part
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val T = Catalog("ui")

/** Only this small child moves. Its timeline has a separate display list so the clock never redraws the cover. */
internal class AudioPanel(context: Context, private val halo: AudioHalo) : FrameLayout(context) {
    enum class Kind { HANDLE, PILL, CARD, MIRROR }

    private val d = resources.displayMetrics.density
    private fun dp(n: Int) = n * d
    private val scale = resources.configuration.fontScale.coerceIn(1f, 1.6f)
    private fun type(size: Int, weight: Int = 400) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(size) * scale
        typeface = Inter.typeface(context, weight, size.toFloat())
    }

    private val name = type(17, 600)
    private val small = type(15, 600)
    private val large = type(26, 600)
    private val regular = type(14)
    private val mirrorText = type(18)
    private var byline = regular
    private val distant = type(20)
    private val skipText = type(9, 600)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private val art = RectF()
    private val line = RectF()
    private val bar = RectF()
    private val timeline = Timeline(context)
    private var note: StaticLayout? = null
    val guidance: CharSequence get() = note?.text ?: ""
    val guidanceBounds = RectF()
    private var pad = 0f
    private var textX = 0f
    private var title = ""
    private var detail = ""
    private var volumeText = ""
    var volumeLevel = Float.NaN
        private set
    var muted = false
        private set
    private var retry = ""
    private var titlePaint = name
    private var subPaint = byline
    private var transport = emptyList<Part>()
    private var model: Content? = null
    private var artShader: BitmapShader? = null
    private var wi = 0
    private var hi = 0
    private val look get() = halo.look
    private val parts get() = halo.parts
    var kind = Kind.HANDLE
        private set

    init {
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(timeline)
    }

    fun clear() {
        artShader = null
        model = null
        fill.shader = null
        note = null
        visibility = GONE
    }

    private fun buttons(n: Content) = buildList {
        val tracks = Control.PREVIOUS_NEXT in n.controls && !n.error
        val skips = Control.SKIP in n.controls && !n.error && !n.live && n.durationMs > 0
        if (tracks) add(Part.PREVIOUS) else if (skips) add(Part.BACK)
        if (Control.PLAY_PAUSE in n.controls) add(Part.PLAY)
        if (tracks) add(Part.NEXT) else if (skips) add(Part.FORWARD)
    }

    /** Geometry and hit targets change together, before the first draw or accessibility query. */
    fun place(n: Content, state: Kind) {
        model = n
        kind = state
        val compact = halo.width <= dp(480)
        val card = state == Kind.CARD
        val mirror = state == Kind.MIRROR
        val pill = state == Kind.PILL
        val handle = state == Kind.HANDLE
        val margin = dp(if (compact) 12 else 16)
        val w = min(halo.width - 2 * margin, when (state) {
            Kind.HANDLE -> dp(84)
            Kind.PILL -> dp(if (compact) 296 else 300)
            Kind.CARD -> if (compact) halo.width.toFloat() else dp(420)
            Kind.MIRROR -> dp(520)
        })
        pad = dp(if (pill) 11 else if (mirror) 22 else if (compact) 14 else 16)
        titlePaint = if (mirror) large else if (pill) small else name
        byline = if (mirror) mirrorText else regular
        subPaint = if (mirror) distant else byline
        titlePaint.color = look.glassInk
        subPaint.color = look.glassMu
        byline.color = look.glassMu
        edge.color = OverlayLook.withAlpha(look.glassInk, 0.22f)
        transport = if (card) buttons(n) else emptyList()
        val volume = card && halo.volume != null
        val percent = byline.measureText("100%") + dp(6)
        retry = if (card && n.error) T("ui.halo.try_again") else ""
        val rowWidth = if (retry.isNotEmpty()) max(dp(44), byline.measureText(retry) + dp(32))
            else (dp(50) * transport.size - dp(6)).coerceAtLeast(0f)
        val stack = volume && transport.isNotEmpty() && w - 2 * pad - rowWidth < dp(132) + percent
        val hint = when {
            mirror && !n.error && n.playing -> T("ui.halo.to_pause", "source" to n.controlledFrom)
            mirror && !n.error -> T("ui.halo.to_play", "source" to n.controlledFrom)
            card && !n.error && Control.PLAY_PAUSE !in n.controls -> when {
                transport.isEmpty() -> T("ui.halo.pause_and_skip", "source" to n.controlledFrom)
                n.playing -> T("ui.halo.to_pause", "source" to n.controlledFrom)
                else -> T("ui.halo.to_play", "source" to n.controlledFrom)
            }
            else -> ""
        }
        val wrap = hint.isNotEmpty() && (mirror || transport.isNotEmpty() || byline.measureText(hint) + dp(150) + percent > w - 2 * pad)
        val noteWidth = if (wrap || !volume) w - 2 * pad else w - 2 * pad - dp(146) - percent
        note = if (hint.isEmpty()) null else StaticLayout.Builder.obtain(hint, 0, hint.length, byline, noteWidth.toInt().coerceAtLeast(1))
            .setIncludePad(false).build()
        val noteGap = dp(if (mirror) 16 else 8)
        val extra = if (wrap) (note?.height ?: 0) + noteGap else 0f
        val controlHeight = dp(if (stack) 94 else 44)
        val artSize = dp(if (mirror) 84 else if (pill) 40 else 56)
        val header = max(artSize, titlePaint.fontSpacing + subPaint.fontSpacing)
        val top = dp(if (mirror) 20 else if (compact) 12 else 14)
        val timeSpace = if (card && !n.live && n.durationMs <= 0) dp(8) else max(dp(36), byline.fontSpacing + dp(10))
        val row = top + header + timeSpace
        val h = when (state) {
            Kind.HANDLE -> dp(44)
            Kind.PILL -> max(dp(62), header + dp(20))
            Kind.CARD -> row + controlHeight + extra + dp(if (compact) 10 else 12)
            Kind.MIRROR -> row + extra + dp(12)
        }
        wi = w.roundToInt()
        hi = h.roundToInt()
        val dock = halo.lights?.dockBounds
        val gap = if (handle) dp(4) else if (mirror) dp(44) else margin
        val x = (halo.width - wi) / 2
        val bottom = HaloMath.bottom(halo.height.toFloat(), gap, x.toFloat(), wi.toFloat(), h, dock, dp(16))
        val y = (bottom - hi).roundToInt()
        if (y < 0 || wi <= 0 || halo.lights?.occupied(x, y, x + wi, y + hi) == true) {
            clear()
            return
        }
        visibility = VISIBLE
        parts.clear()
        bounds.set(0f, 0f, w, h)
        if (handle) {
            parts[Part.OPEN] = RectF(bounds)
            bounds.inset(dp(3), dp(12))
        } else {
            val cy = if (pill) h / 2 - dp(1) else top + header / 2
            art.set(pad, cy - artSize / 2, pad + artSize, cy + artSize / 2)
            textX = art.right + dp(if (pill) 10 else 12)
            var right = w - pad
            if (card) {
                parts[Part.SHEET] = RectF(bounds)
                if (Control.CLOSE in n.controls) {
                    right = w - dp(52)
                    parts[Part.CLOSE] = RectF(right, dp(6), right + dp(44), dp(50))
                }
                parts[Part.GRAB] = RectF(pad, top, right, top + header - dp(8))
                val start = if (!volume || stack) (w - rowWidth) / 2 else pad
                for ((i, part) in transport.withIndex()) {
                    val l = start + i * dp(50)
                    val size = if (retry.isNotEmpty()) rowWidth else dp(44)
                    parts[part] = RectF(l, row, l + size, row + dp(44))
                }
                if (volume) {
                    val vy = when {
                        stack -> row + dp(50)
                        transport.isEmpty() -> row + extra
                        else -> row
                    }
                    val left = when {
                        stack || (wrap && transport.isEmpty()) -> pad
                        transport.isEmpty() -> max(pad, (w - pad) - dp(140) - percent)
                        else -> max(start + rowWidth + dp(8), (w - pad) - dp(202) - (percent - dp(44)))
                    }
                    parts[Part.MUTE] = RectF(left, vy, left + dp(44), vy + dp(44))
                    parts[Part.VOLUME] = RectF(left + dp(44), vy, w - pad - percent, vy + dp(44))
                }
            } else if (pill) {
                if (Control.PLAY_PAUSE in n.controls && !n.error) {
                    right = w - dp(53)
                    parts[Part.PLAY] = RectF(right, cy - dp(22), right + dp(44), cy + dp(22))
                }
                parts[Part.OPEN] = RectF(0f, 0f, if (Part.PLAY in parts) right else w, h)
            }
            note?.let {
                val y = when {
                    mirror -> row + noteGap
                    !wrap -> row + (dp(44) - it.height) / 2
                    transport.isEmpty() -> row
                    else -> row + controlHeight + noteGap
                }
                guidanceBounds.set(pad, y, pad + it.width, y + it.height)
            }
            val room = (right - textX - dp(5)).coerceAtLeast(0f)
            title = TextUtils.ellipsize(n.title, titlePaint, room, TextUtils.TruncateAt.END).toString()
            detail = TextUtils.ellipsize(if (pill) n.artist else n.subtitle, subPaint, room, TextUtils.TruncateAt.END).toString()
            val center = if (pill) h - dp(4) else row - timeSpace / 2
            val half = if (pill) dp(1) else dp(2)
            val inset = if (pill) dp(26) else pad
            line.set(inset, center - half, w - inset, center + half)
            if (card && n.durationMs > 0 && !n.live && Control.SEEK in n.controls) {
                parts[Part.RAIL] = RectF(pad, row - dp(44), w - pad, row)
            }
        }
        artworkChanged()
        updateVolume()
        updateTime()
        measure(MeasureSpec.makeMeasureSpec(wi, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(hi, MeasureSpec.EXACTLY))
        layout(x, y, x + wi, y + hi)
        pivotX = w / 2
        pivotY = h
        invalidate()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val space = if (kind == Kind.PILL) dp(2) else max(dp(14), byline.fontSpacing)
        val y = line.centerY()
        timeline.layout(0, (y - space).toInt(), wi, (y + space).roundToInt())
    }

    fun updateTime() {
        val n = model ?: return
        if (kind == Kind.HANDLE || n.error || (n.durationMs <= 0 && !n.live)) {
            timeline.visibility = GONE
            return
        }
        val pos = halo.position(n)
        val times = kind != Kind.PILL
        if (n.live && !times || !n.live && pos < 0) {
            timeline.visibility = GONE
            return
        }
        timeline.visibility = VISIBLE
        timeline.update(n, pos.coerceIn(0, n.durationMs.coerceAtLeast(0)), times)
    }

    fun artworkChanged() {
        artShader = if (kind == Kind.HANDLE) null else halo.cover?.let { bmp ->
            val scale = max(art.width() / bmp.width, art.height() / bmp.height)
            BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(art.centerX() - bmp.width * scale / 2, art.centerY() - bmp.height * scale / 2)
                })
            }
        }
        invalidate()
    }

    fun fraction(x: Float) = ((x - bar.left) / bar.width().coerceAtLeast(1f)).coerceIn(0f, 1f)

    /** Only mute changes also change the TalkBack button label. */
    fun updateVolume(): Boolean {
        if (Part.VOLUME !in parts) return false
        val v = halo.volume ?: return false
        val level = v.level.coerceIn(0f, 1f)
        val isMuted = v.muted
        val muteChanged = muted != isMuted
        if (level != volumeLevel || muteChanged) {
            volumeLevel = level
            muted = isMuted
            volumeText = "${if (muted) 0 else (level * 100).roundToInt()}%"
            invalidate()
        }
        return muteChanged
    }

    private inner class Timeline(context: Context) : View(context) {
        private var elapsed = ""
        private var remaining = ""
        private var progress = 0f
        private var live = false
        private val accent = Paint(Paint.ANTI_ALIAS_FLAG)

        fun update(n: Content, pos: Long, times: Boolean) {
            live = n.live
            elapsed = when {
                live -> T("ui.halo.live")
                times -> AudioHalo.time(pos)
                else -> ""
            }
            remaining = if (times && !live) "−" + AudioHalo.time(n.durationMs - pos) else ""
            progress = if (live) 0f else pos.toFloat() / n.durationMs
            bar.set(line)
            if (times) {
                bar.left += byline.measureText(elapsed) + dp(10)
                bar.right -= byline.measureText(remaining) + dp(10)
            }
            accent.color = look.glassProgressA
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            val y = line.centerY() - top
            val base = y - (byline.ascent() + byline.descent()) / 2
            c.drawText(elapsed, line.left, base, byline)
            if (live) return
            c.drawText(remaining, line.right - byline.measureText(remaining), base, byline)
            if (bar.width() <= 0) return
            val r = line.height() / 2
            fill.color = look.track
            c.drawRoundRect(bar.left, y - r, bar.right, y + r, r, r, fill)
            val end = bar.left + progress * bar.width()
            c.drawRoundRect(bar.left, y - r, end, y + r, r, r, accent)
            if (Part.RAIL in parts) c.drawCircle(end, y, dp(5), accent)
        }
    }

    override fun onDraw(c: Canvas) {
        val n = model ?: return
        val rad = when (kind) {
            Kind.CARD -> dp(if (halo.width <= dp(480)) 18 else 22)
            Kind.MIRROR -> dp(36)
            else -> bounds.height() / 2
        }
        fill.color = look.glass
        c.drawRoundRect(bounds, rad, rad, fill)
        bounds.inset(0.5f, 0.5f)
        c.drawRoundRect(bounds, rad, rad, edge)
        bounds.inset(-0.5f, -0.5f)
        if (kind == Kind.HANDLE) {
            fill.color = look.glassMu
            val x = bounds.centerX()
            val y = bounds.centerY()
            c.drawRoundRect(x - dp(24), y - dp(2), x + dp(24), y + dp(2), dp(2), dp(2), fill)
            return
        }
        val radius = if (kind == Kind.CARD) dp(12) else art.height() / 2
        fill.shader = artShader
        if (artShader == null) fill.color = look.track
        c.drawRoundRect(art, radius, radius, fill)
        fill.shader = null
        if (artShader == null) PlayerGlyphs.note(c, art.centerX(), art.centerY(), art.width() / 2, look.glassInk, icon)
        val gap = if (detail.isEmpty()) 0f else subPaint.fontSpacing
        val cy = art.centerY()
        c.drawText(title, textX, cy - gap / 2 - (titlePaint.ascent() + titlePaint.descent()) / 2, titlePaint)
        if (detail.isNotEmpty()) c.drawText(detail, textX, cy + titlePaint.fontSpacing / 2 - (subPaint.ascent() + subPaint.descent()) / 2, subPaint)
        note?.let { c.save(); c.translate(guidanceBounds.left, guidanceBounds.top); it.draw(c); c.restore() }
        parts[Part.CLOSE]?.let { PlayerGlyphs.close(c, it.centerX(), it.centerY(), dp(22), look.glassInk, icon) }
        if (kind == Kind.PILL && Part.PLAY in parts) button(c, Part.PLAY, n)
        for (i in transport.indices) button(c, transport[i], n)
        val mute = parts[Part.MUTE] ?: return
        val rail = parts[Part.VOLUME] ?: return
        val y = mute.centerY()
        val level = if (muted) 0f else volumeLevel
        PlayerGlyphs.volume(c, mute.centerX(), y, dp(20), look.glassInk, level, muted, icon)
        val l = rail.left + dp(8)
        val r = rail.right - dp(8)
        fill.color = look.track
        c.drawRoundRect(l, y - dp(2), r, y + dp(2), dp(2), dp(2), fill)
        fill.color = look.glassInk
        c.drawCircle(l + (r - l) * level, y, dp(8), fill)
        c.drawText(volumeText, bounds.right - pad - byline.measureText(volumeText), y - (byline.descent() + byline.ascent()) / 2, byline)
    }

    private fun button(c: Canvas, part: Part, n: Content) {
        val hit = parts.getValue(part)
        val x = hit.centerX()
        val y = hit.centerY()
        val primary = part == Part.PLAY && kind == Kind.CARD
        val ink = if (primary) look.glass else look.glassInk
        fill.color = if (primary) look.glassInk else look.track
        if (part == Part.PLAY && retry.isNotEmpty()) {
            c.drawRoundRect(hit, dp(22), dp(22), fill)
            byline.color = ink
            c.drawText(retry, x - byline.measureText(retry) / 2, y - (byline.ascent() + byline.descent()) / 2, byline)
            byline.color = look.glassMu
            return
        }
        c.drawCircle(x, y, dp(22), fill)
        if (!primary) c.drawCircle(x, y, dp(22) - 0.5f, edge)
        when (part) {
            Part.PLAY -> if (n.playing || n.loading) PlayerGlyphs.pause(c, x, y, dp(20), ink, icon)
                else PlayerGlyphs.play(c, x, y, dp(22), ink, icon)
            Part.PREVIOUS, Part.NEXT -> PlayerGlyphs.track(c, x, y, dp(20), ink, part == Part.NEXT, icon)
            Part.BACK, Part.FORWARD -> PlayerGlyphs.skip(c, x, y, dp(26), ink, part == Part.FORWARD, icon, skipText)
            else -> Unit
        }
    }
}
