/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.icu.text.DateFormat as Skeleton
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.format.DateFormat
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat as Fields
import java.text.FieldPosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Android's explicit clock preference wins. In automatic mode use the panel's locale, even on a US device. */
private fun timeFormat(context: Context, locale: Locale): SimpleDateFormat {
    val panel = context.createConfigurationContext(Configuration().apply { setLocale(locale) })
    val skeleton = if (DateFormat.is24HourFormat(panel)) Skeleton.HOUR24_MINUTE else "hm"
    return SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
}

internal fun photoTime(context: Context, locale: Locale, now: Date): String = timeFormat(context, locale).format(now)

/** [photoTime] with a small AM or PM, so the digits of a 12-hour clock can be large too. */
internal fun largeTime(context: Context, locale: Locale, now: Date): CharSequence {
    val half = FieldPosition(Fields.AM_PM_FIELD)
    val text = SpannableString(timeFormat(context, locale).format(now, StringBuffer(), half))
    if (half.endIndex > half.beginIndex) {
        // With the space before it, which would be as wide as the digits' otherwise.
        val from = if (half.beginIndex > 0 && isSpace(text[half.beginIndex - 1])) half.beginIndex - 1 else half.beginIndex
        text.setSpan(RelativeSizeSpan(HALF_SCALE), from, half.endIndex, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return text
}

private fun isSpace(c: Char) = Character.isWhitespace(c) || Character.isSpaceChar(c)

/** An AM or PM beside the large clock, as a part of its digits' size. */
private const val HALF_SCALE = 0.3f

/**
 * The time over the date: small in the bottom corner over a photo, or [large] in the middle of the screen when there is
 * none. It draws once a minute and stands a little elsewhere each time, so bright digits don't stay in one place all
 * night: on some screens that leaves a mark. Main thread.
 */
internal class PhotoClock(context: Context, private val language: () -> String) : LinearLayout(context) {
    private val main = Handler(Looper.getMainLooper())
    private val time = label()
    private val date = label()
    private var large = false
    private var screenWidth = 0
    private var screenHeight = 0

    /** Whether the clock is on. */
    val shown: Boolean get() = visibility == VISIBLE

    init {
        orientation = VERTICAL
        visibility = GONE
        addView(time, LayoutParams(-1, -2))
        addView(date, LayoutParams(-1, -2))
        time.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }

    private fun label() = TextView(context).apply {
        setTextColor(Color.WHITE)
        includeFontPadding = false
        maxLines = 1
        setShadowLayer(5f, 0f, 1f, 0x88000000.toInt())
    }

    /** Draws the clock for a screen of [width] by [height] pixels, or takes it away. */
    fun show(on: Boolean, large: Boolean, width: Int, height: Int) {
        main.removeCallbacks(tick)
        this.large = large
        screenWidth = width
        screenHeight = height
        visibility = if (on) VISIBLE else GONE
        layoutParams = FrameLayout.LayoutParams(-1, -2, if (large) Gravity.CENTER else Gravity.BOTTOM)
        val side = if (large) Gravity.CENTER_HORIZONTAL else Gravity.START
        time.gravity = side
        date.gravity = side
        if (large) setPadding(0, 0, 0, 0) else setPadding(inset, 0, inset, inset)
        if (on) tick.run()
    }

    fun color(color: Int) {
        time.setTextColor(color)
        date.setTextColor(color)
    }

    /** Nothing of it runs on. */
    fun stop() = main.removeCallbacks(tick)

    private val edge get() = minOf(screenWidth, screenHeight)

    /** The small clock's margin, which it also moves in. */
    private val inset get() = edge / 14

    private val tick = object : Runnable {
        override fun run() {
            val now = Date()
            draw(now)
            main.postDelayed(this, MINUTE_MS - now.time % MINUTE_MS)
        }
    }

    internal fun draw(now: Date) {
        val locale = Locale.forLanguageTag(language())
        time.text = if (large) largeTime(context, locale, now) else photoTime(context, locale, now)
        date.text = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, Skeleton.MONTH_WEEKDAY_DAY), locale).format(now)
        if (large) {
            // One size for every time of the day: the widest has four digits.
            val widest = largeTime(context, locale, widest())
            time.size(minOf(screenHeight * 0.42f, fitting(time, widest, screenWidth * LARGE_WIDTH)))
            date.size(minOf(edge * 0.075f, fitting(date, date.text, screenWidth * LARGE_WIDTH)))
        } else {
            // Never wider than the screen, with a long word for the half of the day. As above, one size all day.
            val room = (screenWidth - 2 * inset).coerceAtLeast(1).toFloat()
            time.size(minOf(edge * 0.17f, fitting(time, photoTime(context, locale, widest()), room), fitting(time, time.text, room)))
            date.size(minOf(edge * 0.044f, fitting(date, date.text, room)))
        }
        // The place follows from the minute, so drawing twice in one doesn't move it.
        val (x, y) = PLACES[Math.floorMod(now.time / MINUTE_MS, PLACES.size.toLong()).toInt()]
        // Large digits have thick strokes and room around them, so they go further.
        val step = if (large) edge * LARGE_STEP else SMALL_STEP_DP * resources.displayMetrics.density
        translationX = x * step
        translationY = y * step
    }

    private fun TextView.size(px: Float) = setTextSize(TypedValue.COMPLEX_UNIT_PX, px)

    /** The size at which [text] in [label]'s font is [width] pixels wide. */
    private fun fitting(label: TextView, text: CharSequence, width: Float): Float {
        val paint = Paint(label.paint).apply { textSize = 100f }
        val scaled = (text as? Spanned)?.getSpans(0, text.length, RelativeSizeSpan::class.java)?.firstOrNull()
        val full = paint.measureText(text.toString())
        val small = if (scaled == null) 0f else {
            paint.measureText(text.substring((text as Spanned).getSpanStart(scaled), text.getSpanEnd(scaled))) * (1f - HALF_SCALE)
        }
        return 100f * width / (full - small)
    }

    /** Ten at night, in the time zone the panel has now. */
    private fun widest(): Date = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 22); set(Calendar.MINUTE, 0) }.time

    private companion object {
        const val MINUTE_MS = 60_000L

        /** How much of the screen's width the large clock may take. The rest is its room to move in. */
        const val LARGE_WIDTH = 0.84f
        const val LARGE_STEP = 0.03f

        /** As far as the dashboard view over the screensaver moves, and well inside the clock's own margin. */
        const val SMALL_STEP_DP = 4f

        /** Its places in turn, in steps from its own: the first is its own. */
        val PLACES = listOf(0 to 0, 1 to 0, 1 to 1, 0 to 1, -1 to 1, -1 to 0, -1 to -1, 0 to -1, 1 to -1)
    }
}
