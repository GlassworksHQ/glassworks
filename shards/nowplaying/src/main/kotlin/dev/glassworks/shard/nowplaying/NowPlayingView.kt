/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import dev.glassworks.shard.MediaCommand
import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayerState
import dev.glassworks.shard.ShardTheme
import dev.glassworks.shard.Words
import java.util.Locale
import kotlin.math.abs

/** The artwork and what the screen takes from it. */
internal class Cover(val art: Bitmap, val backdrop: Backdrop)

/** What a person can do on the screen. */
internal interface Actions {
    fun send(command: MediaCommand)
    fun seek(positionMs: Long)
    fun close()
}

/**
 * What plays, full screen. It draws what it's told and passes on touches. While music plays on a screen that's on, it wakes
 * once a second for the time and at each line of the lyrics, and otherwise not at all.
 */
internal class NowPlayingView(
    context: Context,
    theme: ShardTheme,
    private val words: Words,
    private val actions: Actions,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : ViewGroup(context) {
    private val dp = resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())

    private val art = ArtView(context)
    /** The artwork on the screen. */
    internal val artwork: Bitmap? get() = art.bitmap
    private val source = text(theme.medium).apply { setTextColor(DIM) }
    private val title = text(theme.bold)
    private val artist = text(theme.regular).apply { setTextColor(SOFT) }
    private val song = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        listOf(source, title, artist).forEach { addView(it, LinearLayout.LayoutParams(-1, -2)) }
    }
    /** The last of a touch on [bar] was a cancel: the panel went black, or another view took it. */
    private var cutOff = false
    private val bar = object : SeekBar(context) {
        override fun onTouchEvent(event: MotionEvent): Boolean {
            cutOff = event.actionMasked == MotionEvent.ACTION_CANCEL
            return super.onTouchEvent(event)
        }
    }.apply {
        max = STEPS
        splitTrack = false
        background = null
        contentDescription = words("nowplaying.position")
    }
    private val elapsed = text(theme.medium).apply { setTextColor(SOFT) }
    private val length = text(theme.medium).apply { setTextColor(SOFT); gravity = Gravity.END }
    private val previous = GlyphButton(context, Glyph.PREVIOUS) { actions.send(MediaCommand.PREVIOUS) }
    private val play = GlyphButton(context, Glyph.PLAY) { toggle() }
    private val next = GlyphButton(context, Glyph.NEXT) { actions.send(MediaCommand.NEXT) }
    private val close = GlyphButton(context, Glyph.CLOSE) { actions.close() }
    private val lyrics = LyricsView(context, theme.bold)
    private val message = text(theme.regular).apply {
        maxLines = Int.MAX_VALUE
        ellipsize = null
        gravity = Gravity.CENTER
        visibility = GONE
        background = GradientDrawable().apply { setColor(0xFF101014.toInt()); cornerRadius = theme.cornerRadiusPx }
    }

    private var state = MediaPlayerState(MediaPlayback.UNAVAILABLE)
    private var places: Places? = null
    /**
     * Android's own direction. A view's [getLayoutDirection] is always from left to right here: the app doesn't declare
     * `supportsRtl`, so Android never hands it on.
     */
    private val rtl get() = resources.configuration.layoutDirection == LAYOUT_DIRECTION_RTL
    private var screenOn = true
    /** The column stays while the next song's words are looked up, so the screen doesn't jump between two songs. */
    private var lyricsRoom = false
    private var dragging = false
    /** Where a person moved to, shown until the player says where it is. */
    private var movedTo: Pair<Long, Long>? = null

    private var backdrop: Bitmap? = null
    private var before: Bitmap? = null
    private var fade = 1f
    private var fading: ValueAnimator? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val whole = Rect()

    private val tick = Runnable { progress() }
    private val hush = Runnable { message.visibility = GONE }

    init {
        setWillNotDraw(false)
        clipChildren = false
        listOf(art, song, bar, elapsed, length, previous, play, next, lyrics, close, message).forEach(::addView)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, at: Int, byPerson: Boolean) {
                if (!byPerson) return
                val to = position(at) ?: return
                elapsed.text = time(to)
                // A step from a keyboard or TalkBack comes without a touch around it.
                if (!dragging) moveTo(to)
            }
            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                // A SeekBar says so for a cancel as well: the song stays where it is.
                if (cutOff) progress() else position(bar.progress)?.let(::moveTo)
            }
        })
        // A song runs from left to right in every language, as its buttons do.
        for (v in listOf(bar, elapsed, length)) v.layoutDirection = LAYOUT_DIRECTION_LTR
        label()
        tint(Color.WHITE)
    }

    private fun text(face: android.graphics.Typeface) = TextView(context).apply {
        typeface = face
        setTextColor(Color.WHITE)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private fun label() {
        close.contentDescription = words("nowplaying.close")
        previous.contentDescription = words("nowplaying.previous")
        next.contentDescription = words("nowplaying.next")
        play.contentDescription = words(if (playing()) "nowplaying.pause" else "nowplaying.play")
    }

    private fun playing() = state.playback == MediaPlayback.PLAYING || state.playback == MediaPlayback.BUFFERING

    private fun toggle() = actions.send(if (playing()) MediaCommand.PAUSE else MediaCommand.PLAY)

    fun show(state: MediaPlayerState) {
        if (state.positionTimeMs != this.state.positionTimeMs || state.title != this.state.title) movedTo = null
        this.state = state
        source.text = state.name.orEmpty()
        source.visibility = if (state.name.isNullOrBlank()) GONE else VISIBLE
        title.text = state.title.orEmpty()
        by = listOfNotNull(state.artist, state.album).filter { it.isNotBlank() }.distinct()
        artist.visibility = if (by.isEmpty()) GONE else VISIBLE
        credit()
        play.glyph = if (playing()) Glyph.PAUSE else Glyph.PLAY
        play.offered(if (playing()) MediaCommand.PAUSE in state.commands else MediaCommand.PLAY in state.commands)
        previous.offered(MediaCommand.PREVIOUS in state.commands)
        next.offered(MediaCommand.NEXT in state.commands)
        val timed = state.durationMs != null && state.positionAtMs != null
        listOf(bar, elapsed, length).forEach { it.visibility = if (timed) VISIBLE else INVISIBLE }
        bar.isEnabled = timed && state.canSeek
        bar.thumb.alpha = if (bar.isEnabled) 255 else 0
        label()
        progress()
    }

    /** Who it's by and what it's from. */
    private var by = emptyList<String>()

    /** The album goes when the artist leaves it hardly any room: "An Artist ·…" says nothing more than "An Artist". */
    private fun credit() {
        val whole = by.joinToString(" · ")
        val room = places?.song?.width ?: 0
        val alone = by.size > 1 && room > 0 && artist.paint.measureText(whole) > room && artist.paint.measureText(by.first()) > room * MOST_ARTIST
        put(artist, if (alone) by.first() else whole)
    }

    /** The song's words. [pending]: they're being looked up. */
    fun show(words: Lyrics?, pending: Boolean) {
        lyrics.lyrics = words
        val room = words != null || (pending && lyricsRoom)
        if (room != lyricsRoom) {
            lyricsRoom = room
            requestLayout()
        }
        lyrics.visibility = if (room) VISIBLE else GONE
        progress()
    }

    /** The artwork, or null for a song without. */
    fun show(cover: Cover?) {
        art.bitmap = cover?.art
        val next = cover?.backdrop?.bitmap()
        fading?.cancel()
        before = backdrop
        backdrop = next
        fade = 1f
        if (isShown && screenOn && ValueAnimator.areAnimatorsEnabled()) {
            fade = 0f
            fading = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = FADE_MS
                addUpdateListener {
                    fade = it.animatedValue as Float
                    if (fade == 1f) before = null
                    invalidate()
                }
                start()
            }
        } else {
            before = null
        }
        tint(cover?.backdrop?.accent ?: Color.WHITE)
        invalidate()
    }

    /** Says [text] over the controls for a while. */
    fun say(text: String) {
        message.text = text
        message.visibility = VISIBLE
        message.announceForAccessibility(text)
        main.removeCallbacks(hush)
        main.postDelayed(hush, MESSAGE_MS)
    }

    fun screen(on: Boolean) {
        if (on == screenOn) return
        screenOn = on
        progress()
    }

    /** No more work: the screen is gone. */
    fun end() {
        main.removeCallbacksAndMessages(null)
        fading?.cancel()
        screenOn = false
    }

    private fun tint(accent: Int) {
        val height = (6 * dp).toInt().coerceAtLeast(3)
        fun strip(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = height / 2f; setSize(-1, height) }
        val at = bar.progress
        bar.progressDrawable = LayerDrawable(arrayOf(strip(0x4DFFFFFF), ClipDrawable(strip(accent), Gravity.LEFT, ClipDrawable.HORIZONTAL))).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
            for (n in 0..1) { setLayerHeight(n, height); setLayerGravity(n, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL) }
        }
        bar.thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            val size = (18 * dp).toInt()
            setSize(size, size)
        }
        bar.thumb.alpha = if (bar.isEnabled) 255 else 0
        // A new drawable starts empty.
        bar.progress = 0
        bar.progress = at
        play.disc = accent
    }

    private fun position(at: Int): Long? = state.durationMs?.let { it * at / STEPS }

    private fun moveTo(positionMs: Long) {
        movedTo = positionMs to now()
        actions.seek(positionMs)
        progress()
    }

    /** Where the song is at [at]. */
    private fun position(at: Long): Long? {
        val (to, since) = movedTo ?: return state.positionMs(at)
        if (at - since > MOVED_MS) { movedTo = null; return state.positionMs(at) }
        val on = if (state.playback == MediaPlayback.PLAYING) at - since else 0
        return (to + on).coerceAtMost(state.durationMs ?: Long.MAX_VALUE)
    }

    private fun progress() {
        main.removeCallbacks(tick)
        val at = position(now()) ?: return
        state.durationMs?.let {
            if (!dragging) {
                bar.progress = (at * STEPS / it).toInt()
                put(elapsed, time(at))
            }
            put(length, time(it))
        }
        val words = lyrics.lyrics
        val line = words?.at(at) ?: -1
        lyrics.show(line)
        if (!screenOn || !isAttachedToWindow || state.playback != MediaPlayback.PLAYING) return
        val second = 1_000 - at % 1_000
        val nextLine = words?.lines?.getOrNull(line + 1)?.let { it.atMs - at } ?: second
        main.postDelayed(tick, minOf(second, nextLine).coerceAtLeast(16))
    }

    /** Only a new text lays the view out again. */
    private fun put(view: TextView, text: String) { if (view.text.toString() != text) view.text = text }

    private fun time(ms: Long): String {
        val s = ms / 1_000
        val locale = Locale.forLanguageTag(words.language)
        return if (s >= 3_600) String.format(locale, "%d:%02d:%02d", s / 3_600, s / 60 % 60, s % 60) else String.format(locale, "%d:%02d", s / 60, s % 60)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        progress()
    }

    override fun onDetachedFromWindow() {
        end()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        if (w <= 0 || h <= 0) return
        val p = Places.of(w, h, dp, lyricsRoom, resources.configuration.fontScale, rtl).also { places = it }
        title.maxLines = p.titleLines
        song.gravity = if (p.centered) Gravity.TOP else Gravity.CENTER_VERTICAL
        for (t in listOf(source, title, artist)) t.gravity = if (p.centered) Gravity.CENTER_HORIZONTAL else if (rtl) Gravity.RIGHT else Gravity.LEFT
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, p.titlePx)
        artist.setTextSize(TypedValue.COMPLEX_UNIT_PX, p.artistPx)
        source.setTextSize(TypedValue.COMPLEX_UNIT_PX, p.smallPx)
        source.setPadding(0, 0, 0, (p.smallPx * 0.4f).toInt())
        artist.setPadding(0, (p.artistPx * 0.3f).toInt(), 0, 0)
        elapsed.setTextSize(TypedValue.COMPLEX_UNIT_PX, p.smallPx)
        length.setTextSize(TypedValue.COMPLEX_UNIT_PX, p.smallPx)
        credit()
        lyrics.rtl = rtl
        lyrics.textSize(p.lyricPx)
        val inset = (16 * dp).toInt()
        val wide = (w * 0.8f).toInt()
        val high = p.progress.top - p.close.top
        message.setTextSize(TypedValue.COMPLEX_UNIT_PX, whole(p.artistPx, wide - 2 * inset, high - 2 * inset))
        message.setPadding(inset, inset, inset, inset)
        fun View.fit(width: Int, height: Int) = measure(exactly(width), exactly(height))
        art.fit(p.art.width, p.art.height)
        song.fit(p.song.width, p.song.height)
        // Room for the thumb at both ends lines the bar up with the text. The padding over and under it takes touches
        // too: all of the progress area, and at least 24 dp each way from the line.
        barH = p.progress.height - p.timeH
        reach = ((24 * dp).toInt() - barH / 2).coerceAtLeast(0)
        bar.setPadding(thumb, reach, thumb, p.timeH)
        bar.fit(p.progress.width + 2 * thumb, reach + p.progress.height)
        elapsed.fit(p.progress.width / 2, p.timeH)
        length.fit(p.progress.width / 2, p.timeH)
        for (b in listOf(previous, play, next)) b.fit(p.button, p.button)
        close.fit(p.close.width, p.close.height)
        p.lyrics?.let { lyrics.fit(it.width, it.height) }
        message.measure(MeasureSpec.makeMeasureSpec(wide, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(high, MeasureSpec.AT_MOST))
    }

    /** [message]'s twin, which is on no screen: trying sizes on it asks for no layout. */
    private val trial = text(theme.regular).apply { maxLines = Int.MAX_VALUE; ellipsize = null; layoutParams = LayoutParams(-2, -2) }

    /** The largest size up to [px] at which all of [message]'s text fits: what to do is at its end. */
    private fun whole(px: Float, width: Int, height: Int): Float {
        trial.text = message.text
        var size = px
        while (true) {
            trial.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            trial.measure(MeasureSpec.makeMeasureSpec(width.coerceAtLeast(1), MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
            if (trial.measuredHeight <= height || size <= SMALLEST_DP * dp) return size
            size = (size * 0.94f).coerceAtLeast(SMALLEST_DP * dp)
        }
    }

    private var fromX = 0f
    private var fromY = 0f
    /** Two fingers are somebody else's gesture. */
    private var oneFinger = true

    /** A swipe down anywhere but on the song's position closes the screen too: a notification can be over [close]. */
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { fromX = event.x; fromY = event.y; oneFinger = true }
            MotionEvent.ACTION_POINTER_DOWN -> oneFinger = false
            MotionEvent.ACTION_MOVE -> return oneFinger && !onBar() && down(event) > ViewConfiguration.get(context).scaledTouchSlop * 2
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility") // Close and Back do the same.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) oneFinger = false
        if (event.actionMasked == MotionEvent.ACTION_UP && oneFinger && !onBar() && down(event) > SWIPE_DP * dp) actions.close()
        return true
    }

    private fun onBar() = bar.visibility == VISIBLE && fromY >= bar.top && fromY < bar.bottom && fromX >= bar.left && fromX < bar.right

    /** How far down a touch has gone; 0 for one that goes more to a side. */
    private fun down(event: MotionEvent) = (event.y - fromY).takeIf { it > 2 * abs(event.x - fromX) } ?: 0f

    private val thumb get() = (10 * dp).toInt()
    /** How high [bar] is drawn, and how far over that it takes touches. */
    private var barH = 0
    private var reach = 0
    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), MeasureSpec.EXACTLY)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val p = places ?: return
        fun View.at(x: Int, y: Int) = layout(x, y, x + measuredWidth, y + measuredHeight)
        whole.set(0, 0, width, height)
        art.at(p.art.left, p.art.top)
        song.at(p.song.left, p.song.top)
        bar.at(p.progress.left - thumb, p.progress.top - reach)
        elapsed.at(p.progress.left, p.progress.top + barH)
        length.at(p.progress.right - length.measuredWidth, p.progress.top + barH)
        val size = p.button
        val step = minOf(size * 5 / 4, (p.controls.width - size) / 2)
        val middle = p.controls.left + (p.controls.width - size) / 2
        val top = p.controls.top + (p.controls.height - size) / 2
        previous.at(middle - step, top)
        play.at(middle, top)
        next.at(middle + step, top)
        close.at(p.close.left, p.close.top)
        p.lyrics.let { if (it != null) lyrics.at(it.left, it.top) else lyrics.layout(0, 0, 0, 0) }
        message.at((width - message.measuredWidth) / 2, p.progress.top - message.measuredHeight)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(PLAIN)
        fun draw(b: Bitmap?, alpha: Float) {
            paint.alpha = (alpha * 255).toInt()
            if (b != null) canvas.drawBitmap(b, null, whole, paint)
            else { paint.color = PLAIN; paint.alpha = (alpha * 255).toInt(); canvas.drawRect(whole, paint) }
        }
        if (fade < 1f) draw(before, 1f)
        draw(backdrop, fade)
    }

    /** The artwork, cropped square, with round corners; a note for a song without. */
    private class ArtView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val fit = Matrix()
        private val to = RectF()
        var bitmap: Bitmap? = null
            set(value) {
                if (field === value) return
                field = value
                paint.shader = value?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
                invalidate()
            }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun onDraw(canvas: Canvas) {
            to.set(0f, 0f, width.toFloat(), height.toFloat())
            val round = width * 0.045f
            val b = bitmap
            if (b != null) {
                val scale = width.toFloat() / minOf(b.width, b.height)
                fit.setScale(scale, scale)
                fit.postTranslate((width - b.width * scale) / 2, (height - b.height * scale) / 2)
                paint.shader.setLocalMatrix(fit)
                paint.color = Color.WHITE
                canvas.drawRoundRect(to, round, round, paint)
            } else {
                paint.color = 0x24FFFFFF
                canvas.drawRoundRect(to, round, round, paint)
                paint.color = 0x99FFFFFF.toInt()
                Glyph.NOTE.draw(canvas, width / 2f, height / 2f, width * 0.4f, paint)
            }
        }
    }

    private companion object {
        val PLAIN = 0xFF14151B.toInt()
        val SOFT = 0xE0FFFFFF.toInt()
        val DIM = 0xC8FFFFFF.toInt()
        const val STEPS = 1_000
        const val SWIPE_DP = 96
        const val SMALLEST_DP = 12
        /** The artist's most of the line before the album goes. */
        const val MOST_ARTIST = 0.8f
        const val FADE_MS = 400L
        const val MESSAGE_MS = 12_000L
        /** How long a position a person chose counts, if the player says nothing. */
        const val MOVED_MS = 4_000L
    }
}
