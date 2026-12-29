/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.ui.AdjustableAccess
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * mini-media-player's `ha-slider` (mediaControls.js:113-132): Web Awesome's slider at `size="s"` as HA 2026.12 draws
 * it, a 4 px rounded track, the indicator from the start to the value and a 16 px thumb on it, in [indicator] over
 * [track]. Muted (`?disabled=${muted}`) it's at half opacity, and doesn't move. The view reaches 8 px past
 * the track on both sides for the thumb. Letting go sends the value (`@change`), in the slider's own steps.
 */
@SuppressLint("ViewConstructor")
internal class MmpSlider(private val ctx: VitroCardContext, private val onCommit: (Double) -> Unit) : View(ctx.context), DragControl {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    var track: Int = Color.GRAY
        set(v) { if (field != v) { field = v; invalidate() } }
    var indicator: Int = Color.BLUE
        set(v) { if (field != v) { field = v; invalidate() } }
    private var lo = 0.0
    private var hi = 100.0
    private var step = 1.0
    private var bound = 0.0
    private var disabled = false
    private var dragging = false

    /** The value shown: HA's, or the one being dragged. */
    var value = 0.0
        private set

    init {
        SliderAccess.install(this)
    }

    fun bind(min: Double, max: Double, step: Double, value: Double, disabled: Boolean, label: String) {
        lo = min
        hi = max
        this.step = step.takeIf { it > 0.0 } ?: 1.0
        bound = value
        this.disabled = disabled
        isEnabled = !disabled
        contentDescription = label
        // Muted mid-drag, the drag ends without sending, as a cancel does.
        if (disabled && dragging) {
            dragging = false
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        // A drag or a key's pending step keeps its value over an update; it's restored or sent when it ends.
        if (!dragging && !access.editing) {
            this.value = value
            invalidate()
        }
    }

    private val fraction: Float get() = if (hi > lo) ((value - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f) else 0f

    override fun onDraw(canvas: Canvas) {
        val inset = 8f * ctx.dp
        val left = inset
        val right = width - inset
        val h = 4f * ctx.dp
        val cy = height / 2f
        // Muted (`?disabled`): fade the whole slider at once (CSS `opacity: 0.5`), so the track doesn't show through
        // the knob or lighten the filled track (#4274).
        val layer = if (disabled) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), 0x80) else -1
        paint.color = track
        rect.set(left, cy - h / 2f, right, cy + h / 2f)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        val x = left + (right - left) * fraction
        paint.color = indicator
        rect.set(left, cy - h / 2f, x, cy + h / 2f)
        if (x > left) canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        // Disabled (muted), GeckoView draws the thumb too, at the slider's half opacity (the device run's
        // mini-media-player-muted: Chromium hides it, which the host probe showed).
        canvas.drawCircle(x, cy, 8f * ctx.dp, paint)
        if (layer >= 0) canvas.restoreToCount(layer)
    }

    private fun dragTo(x: Float) {
        val inset = 8f * ctx.dp
        val f = ((x - inset) / max(1f, width - 2 * inset)).coerceIn(0f, 1f)
        value = snap(lo + f * (hi - lo))
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (disabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                dragTo(event.x)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) dragTo(event.x) else return false
            MotionEvent.ACTION_UP -> {
                if (!dragging) return false
                dragTo(event.x)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (value != bound) onCommit(value)
                VitroAccess.valueChanged(this)
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                value = bound
                invalidate()
            }
        }
        return true
    }

    // Keep the accessibility range representable by Android. Only the index is coarsened.
    private val stepSize: Double get() = maxOf(step, (hi - lo) / 1_000_000.0)
    private val steps: Int get() = ((hi - lo) / stepSize).roundToInt().coerceAtLeast(0)
    private fun at(i: Int): Double = when {
        i <= 0 -> lo
        i >= steps -> hi
        else -> snap(lo + i * stepSize)
    }
    private fun index(v: Double): Int {
        if (steps >= 2 && stepSize > step && v > lo && v < hi) {
            // Leave room for an arrow even if the nearest index is an endpoint.
            return ((v - lo) / stepSize).roundToInt().coerceIn(1, steps - 1)
        }
        return ((v - lo) / stepSize).roundToInt().coerceIn(0, steps)
    }

    private fun snap(target: Double): Double {
        // The end of the track is selectable even when a whole number of steps falls short.
        if (hi >= lo && target >= hi) return hi
        val count = (target - lo) / step
        // A step below the resolution of a Double cannot move the target.
        val snapped = if (count.isFinite()) lo + kotlin.math.floor(count + 0.5) * step else target
        return snapped.coerceIn(minOf(lo, hi), maxOf(lo, hi))
    }

    // A single step can be smaller than the distance between two range indices.
    private var stepDelta = 0.0

    private inline fun <T> stepping(direction: Int, action: () -> T): T {
        stepDelta = direction * step
        return try { action() } finally { stepDelta = 0.0 }
    }

    /** TalkBack and keys move it by its steps, and send it as letting go does; TalkBack reads the percentage. */
    private val access = AdjustableAccess(
        min = { 0 }, max = { steps }, step = { 1 },
        value = { index(value) },
        preview = { i ->
            value = if (stepDelta == 0.0) at(i) else snap(value + stepDelta)
            invalidate()
            VitroAccess.valueChanged(this)
        },
        commit = { if (value != bound) onCommit(value) },
        restore = { value = bound; invalidate() },
        valueText = {
            val digits = HaFormat.NumberOptions(maximumFractionDigits = 12)
            "${HaFormat.formatNumber(value, options = digits)}%"
        },
    )

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (!disabled) access.onInitialize(info)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (!disabled) {
            val direction = when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
                else -> 0
            }
            stepping(direction) { access.perform(action, arguments) }?.let { return it }
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (disabled) return super.onKeyDown(keyCode, event)
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
            else -> 0
        }
        val handled = stepping(direction) { access.keyDown(keyCode) }
        return handled || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        (!disabled && access.keyUp(event)) || super.onKeyUp(keyCode, event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) access.cancel()
    }
}

/**
 * mini-media-player's `mmp-progress` bar (progress.js:173-197): a [heightCss] px track along the card's bottom in
 * `rgba(100,100,100,.15)` and the elapsed share in [fill] (`--mmp-accent-color`, or `--disabled-text-color` while not
 * playing). The card's rounded corners clip it (`.mmp__container { overflow: hidden; border-radius }`).
 */
internal class MmpProgressBar(private val ctx: VitroCardContext) : View(ctx.context), DragControl {
    override fun fingerAt(x: Float, y: Float) = DragControl.Finger.SLIDES.takeIf { onSeek != null && y >= height - strip }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val round = RoundClip(this)
    var heightCss = 6f
    var fill: Int = Color.RED
    var fraction = 0f
    /** The card's corner radius, device px (the container's clip); the view is the card's content box. */
    var radiusPx = 0f

    /** A seek to this share of the track (progress.js handleSeek); null: the bar only draws. */
    var onSeek: ((Float) -> Unit)? = null
    /** The share under the finger while pressed, then null when the gesture ends. */
    var onPreview: ((Float?) -> Unit)? = null
    /** How far up from its bottom it takes a finger, px. */
    private val strip: Float get() = (heightCss + 10f) * ctx.dp
    private var seeking: Float? = null
        set(v) { if (field != v) { field = v; onPreview?.invoke(v) } }

    /** Ends a press without seeking (the bar went away under it). */
    fun cancelSeek() {
        if (seeking == null) return
        seeking = null
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    /**
     * `.mmp-progress` takes touches in its strip along the card's bottom (`min-height: calc(var(--mmp-progress-height) +
     * 10px)`, progress.js:146-153): a press there previews the position under it, letting go seeks there, and the tap is
     * the bar's (`@click=${e => e.stopPropagation()}`). Anywhere else the card's own tap goes through.
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val seek = onSeek ?: return false
        val f = if (width > 0) (event.x / width).coerceIn(0f, 1f) else 0f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.y < height - strip) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                seeking = f
            }
            MotionEvent.ACTION_MOVE -> if (seeking != null) seeking = f else return false
            MotionEvent.ACTION_UP -> {
                if (seeking == null) return false
                seeking = null
                parent?.requestDisallowInterceptTouchEvent(false)
                seek(f)
            }
            MotionEvent.ACTION_CANCEL -> {
                seeking = null
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        invalidate()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val bottom = height.toFloat()
        val h = heightCss * ctx.dp
        canvas.save()
        round.clip(canvas, radiusPx)
        paint.color = TRACK
        canvas.drawRect(0f, bottom - h, w, bottom, paint)
        paint.color = fill
        // Seeking, the bar shows the position under the finger. It stays as tall: the card never puts `.seeking` on it (#3850).
        val at = seeking ?: fraction
        val fw = w * at.coerceIn(0f, 1f)
        if (pageRtl(this)) canvas.drawRect(w - fw, bottom - h, w, bottom, paint)
        else canvas.drawRect(0f, bottom - h, fw, bottom, paint)
        canvas.restore()
    }

    private companion object {
        val TRACK = Color.argb((0.15f * 255).roundToInt(), 100, 100, 100)
    }
}

/**
 * The card's background art (main.ts:240-276, style.ts:136-231): the picture `background-size: cover` (or `contain`
 * on black for `full-cover-fit`) over the whole card, under `rgba(0,0,0,.5)` with `artwork: cover`, and for the
 * full-cover kinds the player's `linear-gradient(to top, rgba(0,0,0,.5) 25%, transparent)` behind its controls. Without art to
 * show, the card's `background` picture ([backdrop]) fills it, with neither.
 */
internal class MmpArtView(private val ctx: VitroCardContext) : View(ctx.context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val rect = RectF()
    private val matrix = Matrix()
    var bitmap: Bitmap? = null
        // The shader holds the picture: clear it whenever the bitmap changes so replaced/recycled bitmaps are released.
        set(v) { if (field !== v) { field = v; paint.shader = null; invalidate() } }
    var backdrop: Bitmap? = null
        set(v) { if (field !== v) { field = v; paint.shader = null; invalidate() } }
    /** Where [backdrop] is (main.ts:271-277): loaded once, when the card's size is known, sharp at that size. */
    var backdropUrl: String? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = loadBackdrop()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        loadBackdrop()
    }

    private fun loadBackdrop() {
        val url = backdropUrl ?: return
        if (width <= 0 || height <= 0) return
        backdropUrl = null
        loadCover(ctx, this, url) { backdrop = it }
    }

    /** `.mmp__bg`'s opacity: the pictures' and the veil's, not the gradient's, which is the player's own. */
    var opacity = 1f
        set(v) { if (field != v) { field = v; invalidate() } }
    var mode = "cover"
    var radiusPx = 0f
    /** `--mmp-overlay-color` (the cover's veil, the full-cover gradient's color) and `--mmp-overlay-color-stop`. */
    private var overlay = OVERLAY
    private var overlayStop = 0.25f
    /** The stop as a length, CSS px up from the player's bottom (NaN: [overlayStop], a share of its height). */
    private var overlayStopCss = Float.NaN

    /**
     * The theme's `--mini-media-player-overlay-color` ([color], null: unset) and `-overlay-color-stop` ([stop]: a
     * percentage of the player's height, or a length in px, as `linear-gradient(to top, … <stop>, transparent 100%)`
     * takes it (style.ts:213), negative ones too; anything else keeps the card's 25 %), as style.ts:11-15 takes them (#1666).
     */
    fun setOverlay(color: Int?, stop: String?) {
        val t = stop?.trim().orEmpty()
        // A negative stop is kept: CSS places it below the player's bottom and interpolates from there (#1843).
        val share = t.takeIf { it.endsWith("%") }?.removeSuffix("%")?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() }?.div(100f)?.coerceAtMost(1f)
        val css = t.takeIf { it.endsWith("px") }?.removeSuffix("px")?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() } ?: Float.NaN
        val c = color ?: OVERLAY
        val s = share ?: 0.25f
        if (c == overlay && s == overlayStop && (css == overlayStopCss || (css.isNaN() && overlayStopCss.isNaN()))) return
        overlay = c
        overlayStop = s
        overlayStopCss = css
        invalidate()
    }
    /** The player's box in this view, device px (the full-cover gradient's). */
    var playerPadding: dev.glassworks.engine.vitro.theme.EdgeInsetsDp? = null
        set(value) { if (field != value) { field = value; invalidate() } }
    var playerTop = 0f
    var playerBottom = 0f

    override fun onDraw(canvas: Canvas) {
        val art = bitmap
        val bmp = art ?: backdrop ?: return
        if (bmp.isRecycled) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        rect.set(0f, 0f, w, h)
        val layer = if (opacity < 1f) canvas.saveLayerAlpha(rect, (opacity * 255).roundToInt()) else -1
        val contain = art != null && mode == "full-cover-fit"
        if (contain) {
            fillPaint.shader = null
            fillPaint.color = Color.BLACK
            canvas.drawRoundRect(rect, radiusPx, radiusPx, fillPaint)
        }
        // `background-position: center center` with `cover` (the larger scale) or `contain` (the smaller).
        val sx = w / bmp.width
        val sy = h / bmp.height
        val s = if (contain) minOf(sx, sy) else maxOf(sx, sy)
        matrix.setScale(s, s)
        matrix.postTranslate((w - bmp.width * s) / 2f, (h - bmp.height * s) / 2f)
        if (contain) {
            canvas.save()
            canvas.clipPath(clip.apply { reset(); addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW) })
            canvas.drawBitmap(bmp, matrix, paint)
            canvas.restore()
        } else canvas.drawPicture(bmp, matrix, rect, radiusPx, paint) // smooth corners, which a clip cuts in steps
        if (art != null && mode == "cover") {
            fillPaint.shader = null
            fillPaint.color = overlay
            canvas.drawRoundRect(rect, radiusPx, radiusPx, fillPaint)
        }
        if (layer >= 0) canvas.restoreToCount(layer)
        if (art != null && (mode == "full-cover" || mode == "full-cover-fit")) {
            // The player's box has the card's radius too (style.ts:98-102).
            val ph = playerBottom - playerTop
            val stop = if (overlayStopCss.isNaN() || ph <= 0f) overlayStop else (overlayStopCss * ctx.dp / ph).coerceAtMost(1f)
            // To `transparent`: Android interpolates the colors premultiplied, as CSS does, so the fade doesn't darken.
            fillPaint.shader = if (stop >= 0f) {
                LinearGradient(0f, playerBottom, 0f, playerTop, intArrayOf(overlay, overlay, Color.TRANSPARENT), floatArrayOf(0f, stop, 1f), Shader.TileMode.CLAMP)
            } else {
                // A stop below the bottom (#1843): CSS's fade from it to `transparent` at the top has, at the bottom,
                // the color at 1 / (1 - stop) of its alpha (premultiplied, so the same color). Android's stops stay in [0, 1].
                val start = Color.argb(Math.round(Color.alpha(overlay) / (1f - stop)), Color.red(overlay), Color.green(overlay), Color.blue(overlay))
                LinearGradient(0f, playerBottom, 0f, playerTop, start, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            }
            rect.set((playerPadding?.left ?: 0f) * ctx.dp, playerTop, w - (playerPadding?.right ?: 0f) * ctx.dp, playerBottom)
            if (ph > 0f) canvas.drawRoundRect(rect, radiusPx, radiusPx, fillPaint)
            fillPaint.shader = null
        }
    }

    private companion object {
        val OVERLAY = Color.argb(0x80, 0, 0, 0)
    }
}

/**
 * The `artwork: default` thumbnail (main.ts:285-294): the picture `cover` in a circle the size of the icon, with a
 * 2 px border in `--primary-text-color` (the accent while playing) unless `hide.artwork_border`.
 */
internal class MmpThumbView(private val ctx: VitroCardContext) : View(ctx.context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val matrix = Matrix()
    var bitmap: Bitmap? = null
        set(v) {
            if (field === v) return
            field = v
            // The shader holds the bitmap: a cleared thumb lets it go.
            paint.shader = null
            shaderFor = null
            invalidate()
        }
    private var shaderFor: Bitmap? = null
    private var shaderW = 0
    private var shaderH = 0
    /** The border's color, or null for none. */
    var border: Int? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        if (bmp.isRecycled) return
        val d = minOf(width, height).toFloat()
        if (d <= 0f) return
        // One shader per bitmap and size, not one a frame.
        if (shaderFor !== bmp || shaderW != width || shaderH != height) {
            val s = maxOf(d / bmp.width, d / bmp.height)
            matrix.setScale(s, s)
            matrix.postTranslate((width - bmp.width * s) / 2f, (height - bmp.height * s) / 2f)
            paint.shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { it.setLocalMatrix(matrix) }
            shaderFor = bmp; shaderW = width; shaderH = height
        }
        canvas.drawCircle(width / 2f, height / 2f, d / 2f, paint)
        border?.let { c ->
            val bw = 2f * ctx.dp
            ring.strokeWidth = bw
            ring.color = c
            canvas.drawCircle(width / 2f, height / 2f, d / 2f - bw / 2f, ring)
        }
    }
}

/**
 * An `ha-icon-button` in mini-media-player: its inner `ha-button` stays 48 px at the host's inline start, shifted down
 * by [buttonTopCss] when a large `scale` grows the line strut past the inner button's baseline (#3371). A host shrunk
 * below 48 px (the collapsed card's 40 px power button) keeps its icon centered in that 48 px inner box, and a wide
 * host (`scale > 1.2`) pins the 48 px inner button to inline-start, as HA's page draws it. Its child is that icon.
 */
internal class MmpIconButton(
    context: android.content.Context,
    private val dp: Float,
    private val buttonTopCss: Float = 0f,
) : android.widget.FrameLayout(context) {
    init {
        clipChildren = false
    }

    // A fresh state can rebind the button after drawing, or while the finger is still down.
    private val glyph: MdiIconView get() = getChildAt(0) as MdiIconView
    private var drawnIcon: String? = null
    private var pressedIcon: String? = null
    private val clearPress = Runnable { pressedIcon = null }

    fun setIcon(name: String, color: Int) {
        // Record the new glyph in this button's display list even when only the child would redraw.
        if (name != glyph.icon) invalidate()
        glyph.setIcon(name, color)
    }

    fun playback(player: MmpPlayer?): MmpPlayer.Call? = when (pressedIcon ?: glyph.icon) {
        "mdi:pause" -> player?.pause()
        "mdi:play" -> player?.play()
        else -> null
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        drawnIcon = glyph.icon
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(clearPress)
                pressedIcon = drawnIcon ?: glyph.icon
            }
            MotionEvent.ACTION_CANCEL -> pressedIcon = null
        }
        val handled = super.dispatchTouchEvent(ev)
        // View can post the click after ACTION_UP. Clear it after that click, even for a drag off the button.
        if (ev.actionMasked == MotionEvent.ACTION_UP && !post(clearPress)) pressedIcon = null
        return handled
    }

    /** How far right and down of its whole px its exact box starts, device px. */
    private var restX = 0f
    private var restY = 0f

    /** Once laid out: its card gives the rest its own rounding took ([restX], [restY]). */
    fun placedAt(restX: Float, restY: Float) {
        if (this.restX == restX && this.restY == restY) return
        this.restX = restX
        this.restY = restY
        placeIcon()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) = placeIcon()

    private fun placeIcon() {
        val icon = getChildAt(0) as? MdiIconView ?: return
        val inner = 48f * dp
        val bx = if (pageRtl(this)) width - inner else 0f
        icon.layoutGlyph(restX + bx + inner / 2f, restY + buttonTopCss * dp + inner / 2f)
    }
}

/**
 * A short media line's " - " between two parts (style.ts:373-378, `span:before { content: ' - ' }`): drawn before the
 * part's first character and measured with it, so the line's text holds only the parts' own characters, as the page's.
 */
internal class MmpSeparatorSpan : android.text.style.ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        return (paint.measureText(SEP) + paint.measureText(text, start, end)).roundToInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        canvas.drawText(SEP, x, y.toFloat(), paint)
        canvas.drawText(text, start, end, x + paint.measureText(SEP), y.toFloat(), paint)
    }

    companion object {
        const val SEP = " - "

        /** [parts] as one run, the separators drawn by spans on each later part's first character. */
        fun join(parts: List<String>): CharSequence {
            val b = android.text.SpannableStringBuilder()
            for ((i, p) in parts.withIndex()) {
                val at = b.length
                b.append(p)
                if (i > 0 && p.isNotEmpty()) {
                    val first = Character.charCount(Character.codePointAt(p, 0))
                    b.setSpan(MmpSeparatorSpan(), at, at + first, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            return b
        }
    }
}

/**
 * Lays an icon out with the middle of its glyph ([MdiIconView.glyphPx]) at ([x], [y]), as GeckoView places one: its size
 * stays a fraction of a px, its corner goes to a whole one.
 */
internal fun MdiIconView.layoutGlyph(x: Float, y: Float) {
    val glyph = if (glyphPx > 0f) glyphPx else measuredWidth.toFloat()
    val inset = kotlin.math.floor((measuredWidth - glyph) / 2f).toInt()
    val left = (x - glyph / 2f).roundToInt() - inset
    val top = (y - glyph / 2f).roundToInt() - inset
    layout(left, top, left + measuredWidth, top + measuredHeight)
}

/** Draws [picture], placed by [at], in [box] with corners of [radius], smooth ones. [paint] keeps its shader for the next frame. */
internal fun Canvas.drawPicture(picture: Bitmap, at: Matrix, box: RectF, radius: Float, paint: Paint) {
    if (picture.isRecycled) return
    val shader = (paint.shader as? PictureShader)?.takeIf { it.picture === picture } ?: PictureShader(picture).also { paint.shader = it }
    shader.setLocalMatrix(at)
    drawRoundRect(box, radius, radius, paint)
}

private class PictureShader(val picture: Bitmap) : BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

/** The long edge, px, at which a [w] by [h] picture covers a [boxW] by [boxH] box (`background-size: cover`). */
internal fun coverLongEdge(w: Int, h: Int, boxW: Int, boxH: Int): Int =
    kotlin.math.ceil(maxOf(w, h) * maxOf(boxW.toDouble() / w, boxH.toDouble() / h)).toInt()

/** The most a picture is decoded at, as a view's background is. */
private const val MAX_COVER_DIM = 2048

/**
 * Loads [url] for `background-size: cover` in [view], sharp at the view's size: [done] gets the picture, or null without
 * one. A picture is decoded at a half, a quarter, ... of its size, so it's asked for at under twice the view's long edge.
 * One of another shape than the view (a wide photo on a tall card) is drawn larger than that, and is loaded again for it.
 */
internal fun loadCover(ctx: VitroCardContext, view: View, url: String, done: (Bitmap?) -> Unit) {
    val (w, h) = view.width to view.height
    val first = minOf(2 * maxOf(w, h), MAX_COVER_DIM)
    ctx.loadImage(url, view, fullColor = true, maxDim = first) { bmp ->
        done(bmp)
        if (bmp == null) return@loadImage
        val (fullW, fullH) = VitroImageCache.naturalSize(bmp) ?: return@loadImage
        val drawn = coverLongEdge(fullW, fullH, w, h)
        val sharper = minOf(2 * drawn, MAX_COVER_DIM)
        if (sharper <= first || maxOf(bmp.width, bmp.height) >= minOf(drawn, maxOf(fullW, fullH))) return@loadImage
        ctx.loadImage(url, view, fullColor = true, maxDim = sharper) { if (it != null) done(it) }
    }
}
