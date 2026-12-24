/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.media.ExifInterface
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.shard.HomeAssistantMedia
import dev.glassworks.shard.ShardContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * One displayed bitmap and one decode at most. Rotate and crop in the canvas without a third bitmap. Without photos
 * ([PhotoKeys.NONE]) it's a large clock on black, and loads nothing.
 */
internal class PhotoView(
    context: Context,
    private val shard: ShardContext,
    private val media: HomeAssistantMedia,
    private val immich: ImmichSource,
    private val room: RoomLight,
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
    private val clock = PhotoClock(context) { shard.words.language }
    private val message = TextView(context).apply {
        setTextColor(Color.WHITE)
        includeFontPadding = false
        setShadowLayer(5f, 0f, 1f, 0x88000000.toInt())
        gravity = Gravity.CENTER
    }
    private var source = PhotoKeys.HA
    private var night = false

    init {
        setWillNotDraw(false)
        addView(clock)
        addView(message, LayoutParams(-1, -2, Gravity.CENTER))
        updateNight()
    }

    private var screenWidth = 0
    private var screenHeight = 0

    /** Text gets its size here, before its own measure: one changed later, while Android lays out, wouldn't count. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w > 0 && h > 0 && (w != screenWidth || h != screenHeight) && !worker.isShutdown) {
            screenWidth = w
            screenHeight = h
            val edge = minOf(w, h)
            message.setPadding(edge / 14, 0, edge / 14, 0)
            message.setTextSize(TypedValue.COMPLEX_UNIT_PX, edge * 0.046f)
            updateClock()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0 || worker.isShutdown) return
        shade.shader = LinearGradient(0f, h - minOf(w, h) * 0.6f, 0f, h.toFloat(), Color.TRANSPARENT, 0xb0000000.toInt(), Shader.TileMode.CLAMP)
        restart()
    }

    /** The source, and the clock for it. The clock is all there is without photos, so it always shows then. */
    private fun updateClock() {
        source = PhotoKeys.source(shard.prefs.getString(PhotoKeys.SOURCE, null))
        val alone = source == PhotoKeys.NONE
        clock.show(alone || shard.prefs.getBoolean(PhotoKeys.CLOCK, true), alone, screenWidth, screenHeight)
    }

    /**
     * Night mode went on or off, or the room got dark or light. Only colors change: the photo stays, and nothing is
     * loaded again. The light sensor runs only while it has a say.
     */
    fun updateNight() {
        val auto = shard.prefs.getBoolean(PhotoKeys.NIGHT_AUTO, false)
        if (auto && !worker.isShutdown) room.start() else room.stop()
        night = shard.prefs.getBoolean(PhotoKeys.NIGHT, false) || auto && room.dark
        val color = if (night) NIGHT_TEXT else Color.WHITE
        clock.color(color)
        message.setTextColor(color)
        invalidate()
    }

    /** Another setting or the language changed. */
    fun refresh() {
        if (width <= 0 || height <= 0 || worker.isShutdown) return
        updateClock()
        restart()
    }

    private fun restart() {
        cancel()
        message.text = ""
        index = 0
        if (source != PhotoKeys.NONE) load()
    }

    private fun load() {
        val w = width
        val h = height
        val request = generation
        val fromImmich = source == PhotoKeys.IMMICH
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
        if (source == PhotoKeys.NONE) return canvas.drawColor(Color.BLACK)
        canvas.drawColor(0xff101823.toInt())
        photo?.let { canvas.drawBitmap(it, transform, paint) }
        if (night) canvas.drawColor(NIGHT_SHADE)
        if (clock.shown) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shade)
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
        clock.stop()
        room.stop()
        worker.shutdownNow()
    }

    private companion object {
        /** Night mode's text: a dim amber, light enough to read across a dark bedroom. */
        const val NIGHT_TEXT = 0xffa85c2c.toInt()

        /** What night mode puts over a photo: about a sixth of its light is left. */
        const val NIGHT_SHADE = 0xd4000000.toInt()
    }
}
