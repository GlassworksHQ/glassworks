/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.icu.text.DateFormat as Skeleton
import android.media.ExifInterface
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.shard.HomeAssistantMedia
import dev.glassworks.shard.ShardContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Android's explicit clock preference wins. In automatic mode use the panel's locale, even on a US device. */
internal fun photoTime(context: Context, locale: Locale, now: Date): String {
    val panel = context.createConfigurationContext(Configuration().apply { setLocale(locale) })
    val skeleton = if (DateFormat.is24HourFormat(panel)) Skeleton.HOUR24_MINUTE else "hm"
    return SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(now)
}

/** One displayed bitmap and one decode at most. Rotate and crop in the canvas without a third bitmap. */
internal class PhotoView(
    context: Context,
    private val shard: ShardContext,
    private val media: HomeAssistantMedia,
    private val immich: ImmichSource,
) : FrameLayout(context) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var pending: Future<*>? = null
    @Volatile private var generation = 0
    private var index = 0
    private var photo: Bitmap? = null
    private val transform = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint()
    private val time = label()
    private val date = label()
    private val message = label()
    private val clock = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(time)
        addView(date)
    }

    init {
        setWillNotDraw(false)
        addView(clock, LayoutParams(-1, -2, Gravity.BOTTOM))
        message.gravity = Gravity.CENTER
        addView(message, LayoutParams(-1, -2, Gravity.CENTER))
    }

    private fun label() = TextView(context).apply {
        setTextColor(Color.WHITE)
        includeFontPadding = false
        setShadowLayer(5f, 0f, 1f, 0x88000000.toInt())
    }

    private var edge = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val next = minOf(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        if (next > 0 && edge != next && !worker.isShutdown) {
            edge = next
            prepareLabels()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun prepareLabels() {
        val inset = edge / 14
        clock.setPadding(inset, 0, inset, inset)
        time.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        time.setTextSize(TypedValue.COMPLEX_UNIT_PX, edge * 0.17f)
        date.setTextSize(TypedValue.COMPLEX_UNIT_PX, edge * 0.044f)
        message.setPadding(inset, 0, inset, 0)
        message.setTextSize(TypedValue.COMPLEX_UNIT_PX, edge * 0.046f)
        updateClock()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0 || worker.isShutdown) return
        shade.shader = LinearGradient(0f, h - edge * 0.6f, 0f, h.toFloat(), Color.TRANSPARENT, 0xb0000000.toInt(), Shader.TileMode.CLAMP)
        refresh()
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = Date()
            val locale = Locale.forLanguageTag(shard.words.language)
            time.text = photoTime(context, locale, now)
            val pattern = DateFormat.getBestDateTimePattern(locale, Skeleton.MONTH_WEEKDAY_DAY)
            date.text = SimpleDateFormat(pattern, locale).format(now)
            main.postDelayed(this, 60_000L - now.time % 60_000L)
        }
    }

    private fun updateClock() {
        main.removeCallbacks(tick)
        clock.visibility = if (shard.prefs.getBoolean(PhotoKeys.CLOCK, true)) VISIBLE else GONE
        if (clock.visibility == VISIBLE) tick.run()
    }

    fun refresh() {
        if (width <= 0 || height <= 0 || worker.isShutdown) return
        cancel()
        updateClock()
        message.text = ""
        index = 0
        load()
    }

    private fun load() {
        val w = width
        val h = height
        val request = generation
        val fromImmich = PhotoKeys.source(shard.prefs.getString(PhotoKeys.SOURCE, null)) == PhotoKeys.IMMICH
        val folder = shard.prefs.getString(PhotoKeys.FOLDER, "").orEmpty().trim()
        val url = shard.prefs.getString(PhotoKeys.IMMICH_URL, "").orEmpty()
        val album = shard.prefs.getString(PhotoKeys.IMMICH_ALBUM, "").orEmpty()
        val position = index++
        pending = worker.submit {
            val image = runCatching {
                if (fromImmich) {
                    // The key is read here, on the worker, and goes no further than the client.
                    val closed = { request != generation || Thread.currentThread().isInterrupted }
                    immich.photo(url, shard.secrets.get(PhotoKeys.IMMICH_KEY), album, shard.files, position, closed) { file ->
                        if (request == generation) decode(file, w, h) else null
                    }
                } else {
                    PhotoFiles.remote(media, shard.files, folder, position) { file ->
                        if (request == generation) decode(file, w, h) else null
                    }
                }
            }.getOrNull()
            main.post {
                if (request != generation) {
                    image?.first?.recycle()
                    return@post
                }
                if (image != null) {
                    val (bitmap, orientation) = image
                    val rotation = when (orientation) {
                        ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
                        ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180
                        ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
                        else -> 0
                    }
                    val flip = orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                        orientation == ExifInterface.ORIENTATION_TRANSVERSE ||
                        orientation == ExifInterface.ORIENTATION_FLIP_HORIZONTAL ||
                        orientation == ExifInterface.ORIENTATION_FLIP_VERTICAL
                    photo = bitmap
                    val swap = rotation % 180 != 0
                    val scale = maxOf(w.toFloat() / (if (swap) bitmap.height else bitmap.width),
                        h.toFloat() / (if (swap) bitmap.width else bitmap.height))
                    transform.setTranslate(-bitmap.width / 2f, -bitmap.height / 2f)
                    transform.postRotate(rotation.toFloat())
                    transform.postScale(if (flip) -scale else scale, scale)
                    transform.postTranslate(w / 2f, h / 2f)
                    message.text = ""
                    invalidate()
                } else if (photo == null) {
                    message.text = shard.words(if (fromImmich) "photos.missingImmich" else "photos.missing")
                }
                val seconds = shard.prefs.getFloat(PhotoKeys.INTERVAL, 60f).toLong().coerceIn(10, 600)
                main.postDelayed(::load, seconds * 1000L)
            }
        }
    }

    private fun decode(file: File, w: Int, h: Int): Pair<Bitmap, Int>? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        if (options.outWidth <= 0 || options.outHeight <= 0 || Thread.currentThread().isInterrupted) return null
        options.inSampleSize = PhotoFiles.sample(options.outWidth, options.outHeight, w, h)
        options.inJustDecodeBounds = false
        options.inPreferredConfig = Bitmap.Config.RGB_565
        val orientation = runCatching {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return BitmapFactory.decodeFile(file.path, options)?.let { it to orientation }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xff101823.toInt())
        photo?.let { canvas.drawBitmap(it, transform, paint) }
        if (clock.visibility == VISIBLE) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shade)
    }

    private fun cancel() {
        generation++
        main.removeCallbacksAndMessages(null)
        pending?.cancel(true)
        photo = null
        invalidate()
    }

    fun close() {
        cancel()
        worker.shutdownNow()
    }
}
