/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.animation.PathInterpolator
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.BubbleCover
import dev.glassworks.engine.vitro.model.BubbleMedia
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.HoldsStill
import dev.glassworks.engine.vitro.ui.ImagePool
import dev.glassworks.engine.vitro.ui.SnapshotFetch
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A place that shows a media player's cover and fades to the next one over 2 s (`.bubble-cover-crossfade-layer`): the old
 * one goes as the new one comes, and only this view draws. With Android's animations off, off screen, or with nobody
 * there ([Attention]) it changes at once. [opacity]: the place's own.
 */
@SuppressLint("ViewConstructor")
internal class CoverFade(context: android.content.Context, private val opacity: Float) : View(context), HoldsStill {
    private var before: Bitmap? = null

    /** What it shows, or fades to. */
    var cover: Bitmap? = null
        private set
    private var share = 1f
    private var motion: ValueAnimator? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val from = Rect()
    private val to = Rect()

    init { VitroAccess.notAControl(this) }

    val fading: Boolean get() = before != null

    fun show(next: Bitmap?) {
        if (next === cover) return
        motion?.cancel()
        before = cover
        cover = next
        if (!isAttachedToWindow || !isShown || Attention.away() || !AnimatorScale.animating(context)) return settle()
        share = 0f
        motion = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FADE_MS
            interpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
            addUpdateListener { share = it.animatedValue as Float; if (share >= 1f) settle() else invalidate() }
            start()
        }
        invalidate()
    }

    /** The same cover made again (another size, another address), or one that comes late: no fade. */
    fun replace(same: Bitmap?) {
        motion?.cancel()
        cover = same
        settle()
    }

    private fun settle() {
        share = 1f
        before = null
        invalidate()
    }

    override fun holdStill() { motion?.cancel(); settle() }

    override fun onDetachedFromWindow() {
        holdStill()
        super.onDetachedFromWindow()
    }

    override fun hasOverlappingRendering(): Boolean = false

    override fun onDraw(canvas: Canvas) {
        before?.let { draw(canvas, it, 1f - share) }
        cover?.let { draw(canvas, it, share) }
    }

    /** `background-size: cover; background-position: center`. */
    private fun draw(canvas: Canvas, b: Bitmap, share: Float) {
        paint.alpha = (255 * opacity * share).roundToInt()
        if (paint.alpha == 0 || width == 0 || height == 0) return
        coverCrop(b.width, b.height, width.toFloat(), height.toFloat(), from)
        to.set(0, 0, width, height)
        canvas.drawBitmap(b, from, to, paint)
    }

    companion object {
        const val FADE_MS = 2_000L

        /** The part of a [w] by [h] picture that covers a box of this shape. */
        fun coverCrop(w: Int, h: Int, boxW: Float, boxH: Float, into: Rect) {
            val scale = max(boxW / w, boxH / h)
            val cw = min(w.toFloat(), boxW / scale).roundToInt().coerceAtLeast(1)
            val ch = min(h.toFloat(), boxH / scale).roundToInt().coerceAtLeast(1)
            into.set((w - cw) / 2, (h - ch) / 2, (w - cw) / 2 + cw, (h - ch) / 2 + ch)
        }
    }
}

/**
 * The cover of a Bubble media player ([BubbleCover] says which): in the [icon]'s circle and blurred [behind] the card.
 * One small picture is decoded for both, as large as the circle needs, and the blurred one is a few hundred pixels made
 * from it off the main thread. Both go with their track.
 *
 * A picture that arrives after the track it's for is dropped. The last track's stays while the next one loads, for
 * [STALE_MS] at most, and goes when that fails: Bubble leaves it, and the card shows another song's cover. So it does
 * when an integration names the new track before its picture; here the picture takes the old one's place when it comes.
 */
internal class BubbleMediaCover(
    private val ctx: VitroCardContext, private val card: View, forceIcon: Boolean, private val icon: CoverFade?, private val behind: CoverFade?,
    /** The circle, CSS px. */
    private val iconCss: Float,
    /** Fetches a picture for one card, at most this many px on its longer side. */
    private val fetchPicture: (String, SnapshotFetch, Int, (Bitmap?) -> Unit) -> Unit = { url, request, side, done -> ctx.loadSnapshot(url, request, side, done) },
) {
    private val rule = BubbleCover(forceIcon)
    private var wanted: BubbleCover.Picture? = null
    private var shown: BubbleCover.Picture? = null
    private var small: Bitmap? = null
    private var fetch: SnapshotFetch? = null
    private var failedAt: Long? = null
    /** The picture [wanted], and the one [shown], came with its track: not at an address the track before had. */
    private var own = false
    private var ownShown = false
    /** The card is hidden, and decides when it shows. */
    private var waits = false
    private var last: Pair<String?, BubbleMedia?>? = null
    private var state = ""
    private val stale = Runnable { if (wanted != shown) clear() }
    private val idle = Runnable { decide() }

    init {
        // Loaded for a card in a window only, and asked for again when it comes back.
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = decide()
            override fun onViewDetachedFromWindow(v: View) = leave()
        })
        behind?.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) blur(fades = false) }
    }

    fun render(s: EntityState?, media: BubbleMedia) {
        // `getImage`: with an icon of the card's own it shows that, and no picture anywhere.
        last = s?.let { pictureOf(it) } to media
        state = s?.state.orEmpty()
        decide()
    }

    /** The entity's picture as the card may show it (null: none). */
    var pictureOf: (EntityState) -> String? = { null }

    private fun decide() {
        val (url, media) = last?.takeIf { card.isAttachedToWindow } ?: return
        val now = SystemClock.uptimeMillis()
        val next = rule.show(url, state, media?.playing.orEmpty(), now)
        card.removeCallbacks(idle)
        rule.fadesAt?.let { card.postDelayed(idle, max(0L, it - now)) }
        val retry = next != null && next == wanted && failedAt?.let { now - it >= PICTURE_RETRY_MS } == true
        if (next == wanted && !retry) return
        // Nobody sees a hidden card's cover: it loads the one there is when it shows, and doesn't show another till then.
        if (next != null && !card.isShown) {
            stop()
            wanted = null
            clear()
            if (!waits) { waits = true; ctx.awaitShown(card, { waits = false }) { waits = false; decide() } }
            return
        }
        if (next?.url != wanted?.url) own = true else if (next?.playing != wanted?.playing) own = false
        wanted = next
        stop()
        if (next == null) clear() else load(next, own)
    }

    private fun clear() { shown = null; small = null; icon?.show(null); behind?.show(null) }

    private fun load(p: BubbleCover.Picture, own: Boolean) {
        failedAt = null
        val request = SnapshotFetch().also { fetch = it }
        val before = shown
        // The same picture for another track, or another one for the same: it takes the old one's place without a fade.
        val fades = before == null || before.url != p.url && before.playing != p.playing
        if (before != null && !(ownShown && before.playing == p.playing)) card.postDelayed(stale, STALE_MS)
        // Twice the circle, for a picture twice as wide as it's tall, which is cropped to its middle.
        val need = (max(iconCss, 32f) * ctx.dp * 2).roundToInt()
        fetchPicture(p.url, request, 2 * need) { full ->
            if (fetch !== request) return@fetchPicture
            fetch = null
            card.removeCallbacks(stale)
            if (full == null) {
                failedAt = SystemClock.uptimeMillis()
                clear()
                return@fetchPicture
            }
            // Half of it still fills the circle.
            val bmp = if (min(full.width, full.height) <= need) full else Bitmap.createScaledBitmap(full, full.width / 2, full.height / 2, true).also { full.recycle() }
            ownShown = own
            shown = p
            small = bmp
            if (fades) icon?.show(bmp) else icon?.replace(bmp)
            blur(fades)
        }
    }

    private fun stop() {
        card.removeCallbacks(stale)
        fetch?.cancel()
        fetch = null
    }

    /** The card's box has another size, or a new cover came: [behind] gets its picture. */
    private fun blur(fades: Boolean) {
        val b = behind ?: return
        val from = small ?: return
        val w = b.width / ctx.dp
        val h = b.height / ctx.dp
        if (w <= 0f || h <= 0f) return
        // Counted while it runs, so that a parity picture waits for it.
        GraphWork.run(ctx.main, { runCatching { blurred(from, w, h) }.getOrNull() }, ImagePool.executor) { made ->
            if (small === from) if (fades) b.show(made) else b.replace(made)
        }
    }

    /** The card leaves its window: what's on its way is for nobody. It's asked for again when it comes back ([render]). */
    private fun leave() {
        val loading = fetch != null
        stop()
        card.removeCallbacks(idle)
        if (loading) wanted = shown
    }

    companion object {
        /** How long the last track's cover may show while the next one's loads. */
        const val STALE_MS = 2_000L

        /** `filter: blur(50px)`: the deviation, CSS px, and how many of them one pixel of the blurred copy stands for. */
        private const val DEVIATION = 50f
        private const val STEP = 8f

        /**
         * [cover] filling a [w] by [h] CSS px box and blurred as `.bubble-background` is, which nothing outside the box
         * adds to: it's fainter towards the edges. One pixel for each 8 CSS px, which a blur this wide can't tell apart.
         */
        fun blurred(cover: Bitmap, w: Float, h: Float): Bitmap {
            val bw = ceil(w / STEP).toInt().coerceIn(1, 512)
            val bh = ceil(h / STEP).toInt().coerceIn(1, 512)
            val box = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val crop = Rect().also { CoverFade.coverCrop(cover.width, cover.height, w, h, it) }
            Canvas(box).drawBitmap(cover, crop, Rect(0, 0, bw, bh), Paint(Paint.FILTER_BITMAP_FLAG))
            val px = IntArray(bw * bh).also { box.getPixels(it, 0, bw, 0, 0, bw, bh) }
            // Four channels, the colors times their alpha, across and then down.
            val planes = Array(4) { c -> FloatArray(px.size) { i -> channel(px[i], c) } }
            val reach = ceil(3 * DEVIATION / STEP).toInt()
            val weights = FloatArray(reach + 1) { exp(-(it * STEP) * (it * STEP) / (2 * DEVIATION * DEVIATION)) }
            val total = weights[0] + 2 * weights.drop(1).sum()
            for (c in planes.indices) planes[c] = pass(pass(planes[c], bw, bh, 1, bw, weights, total), bh, bw, bw, 1, weights, total)
            for (i in px.indices) {
                val a = planes[0][i]
                fun of(c: Int) = if (a <= 0f) 0 else (planes[c][i] / a * 255).roundToInt().coerceIn(0, 255)
                px[i] = ((a * 255).roundToInt().coerceIn(0, 255) shl 24) or (of(1) shl 16) or (of(2) shl 8) or of(3)
            }
            box.setPixels(px, 0, bw, 0, 0, bw, bh)
            return box
        }

        private fun channel(argb: Int, c: Int): Float {
            val a = (argb ushr 24) / 255f
            return if (c == 0) a else ((argb ushr (24 - 8 * c)) and 0xFF) / 255f * a
        }

        /** One direction: [n] pixels [step] apart on each of [lines] lines [stride] apart. */
        private fun pass(from: FloatArray, n: Int, lines: Int, step: Int, stride: Int, weights: FloatArray, total: Float): FloatArray {
            val out = FloatArray(from.size)
            for (line in 0 until lines) for (i in 0 until n) {
                var sum = 0f
                for (j in max(0, i - weights.size + 1)..min(n - 1, i + weights.size - 1)) sum += from[line * stride + j * step] * weights[kotlin.math.abs(j - i)]
                out[line * stride + i * step] = sum / total
            }
            return out
        }
    }
}
