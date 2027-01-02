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
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.immich.ImmichAsset
import dev.glassworks.shard.HomeAssistantMedia
import dev.glassworks.shard.ShardContext
import java.io.File
import java.io.IOException
import java.net.NetworkInterface
import java.util.Enumeration
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * One displayed bitmap and one decode at most. Rotate and crop in the canvas without a third bitmap. Without photos
 * ([PhotoKeys.NONE]) it's a large clock on black, and loads nothing.
 *
 * A video of an Immich album shows its still first, as any photo, then plays over it ([VideoSlide]), one at a time. The
 * next picture follows when it ends. One the panel can't play stays a still.
 */
internal class PhotoView(
    context: Context,
    private val shard: ShardContext,
    private val media: HomeAssistantMedia,
    private val immich: ImmichSource,
    private val room: RoomLight,
    private val online: () -> Boolean = ::hasAddress,
    private val newPlayer: () -> MediaPlayer = ::MediaPlayer,
) : FrameLayout(context) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var pending: Future<*>? = null
    @Volatile private var generation = 0
    private var index = 0
    /** How many pictures in a row couldn't be shown. */
    private var broken = 0
    private var photo: Bitmap? = null
    private var video: VideoSlide? = null

    /** A video being opened, on the worker. */
    @Volatile private var opening: VideoBytes? = null

    /** Videos this screensaver couldn't play: they stay stills. */
    private val stills = HashSet<String>()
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
        // As large as the screen, its text in the middle: a new text has its room without another layout.
        addView(message, LayoutParams(-1, -1))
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

    /** [message]'s twin, which is on no screen: trying sizes on it asks for no layout. */
    private val trial = TextView(context).apply { includeFontPadding = false; layoutParams = LayoutParams(-2, -2) }

    /** Says [text], as large as Android's text setting asks, as far as all of it fits above the clock. */
    private fun say(text: String) {
        val usual = minOf(screenWidth, screenHeight) * 0.046f
        var size = usual * resources.configuration.fontScale.coerceIn(1f, 2f)
        trial.text = text
        while (true) {
            trial.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            trial.measure(MeasureSpec.makeMeasureSpec((screenWidth - message.paddingLeft - message.paddingRight).coerceAtLeast(1), MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
            if (trial.measuredHeight <= screenHeight - message.paddingTop - message.paddingBottom || size <= usual * 0.7f) break
            size *= 0.94f
        }
        message.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        message.text = text
        // One that was never drawn has no layout, and doesn't ask for a frame by itself.
        message.invalidate()
    }

    /** The source, and the clock for it. The clock is all there is without photos, so it always shows then. */
    private fun updateClock() {
        source = PhotoKeys.source(shard.prefs.getString(PhotoKeys.SOURCE, null))
        val alone = source == PhotoKeys.NONE
        clock.show(alone || shard.prefs.getBoolean(PhotoKeys.CLOCK, true), alone, screenWidth, screenHeight)
        // Over the clock, never on it.
        val edge = minOf(screenWidth, screenHeight)
        message.setPadding(edge / 14, edge / 14, edge / 14, if (clock.shown && !alone) edge * 7 / 20 else edge / 14)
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
        broken = 0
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
        val videos = fromImmich && shard.prefs.getBoolean(PhotoKeys.VIDEOS, false)
        val position = index++
        val empty = photo == null
        pending = worker.submit {
            var asset: ImmichAsset? = null
            var why: Missing? = null
            var of = 0
            val image = runCatching {
                if (fromImmich) {
                    // The key is read here, on the worker, and goes no further than the client.
                    val closed = { request != generation || Thread.currentThread().isInterrupted }
                    immich.photo(url, shard.secrets.get(PhotoKeys.IMMICH_KEY), album, shard.files, position, videos, closed, { why = it }, { of = it }) { file, from ->
                        asset = from
                        if (request == generation) decode(file, w, h) else null
                    }
                } else {
                    PhotoFiles.remote(media, shard.files, folder, position, { why = it }, { of = it }) { file ->
                        if (request == generation) decode(file, w, h) else null
                    }
                }
            }.getOrNull()
            // Without a network nothing comes, and then that's what to say: not that the folder is empty, or its photos broken.
            if (image == null && why !== Missing.Broken && !online()) why = Missing.Offline
            // Only asked when something has to be said: it's a request of its own.
            else if (empty && (why === Missing.NoneInFolder || why === Missing.NotFetched) && !homeAssistantAnswers()) why = Missing.NoHomeAssistant
            main.post {
                if (request != generation) {
                    image?.first?.recycle()
                    return@post
                }
                if (image == null && why?.skips == true && ++broken < minOf(of, MOST_SKIPPED)) return@post load()
                endVideo()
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
                    say((why ?: Missing.Broken).text(shard.words, fromImmich))
                }
                broken = 0
                val clip = asset?.takeIf { image != null && it.video && it.id !in stills }
                // With nothing to show, a minute's requests mustn't run out: an empty answer then would read as an empty folder.
                // An Immich that can't be asked at all, its name not even looked up, has a minute too, with a photo up as well.
                val rest = image == null && (photo == null || fromImmich && why?.skips != true)
                if (clip != null) open(clip.id, url) else later(if (rest) 60 else 10)
            }
        }
    }

    /**
     * Whether Home Assistant can be asked something now. Its list of photos is empty either way, but the list of other
     * panels' shards says which. On the worker, and only when there were no photos.
     */
    private fun homeAssistantAnswers(): Boolean = try {
        shard.peers.list()
        true
    } catch (_: IOException) {
        false
    } catch (_: RuntimeException) {
        true // No telling.
    }

    /** The next picture, after the time set between two, and no sooner than [least] seconds. */
    private fun later(least: Long = 10) {
        val seconds = shard.prefs.getFloat(PhotoKeys.INTERVAL, 60f).toLong().coerceIn(least, 600)
        main.postDelayed(::load, seconds * 1000L)
    }

    /** Starts to read video [id], whose still is on the screen, then plays it. */
    private fun open(id: String, url: String) {
        val request = generation
        pending = worker.submit {
            val bytes = runCatching { immich.video(url, shard.secrets.get(PhotoKeys.IMMICH_KEY), id) { request != generation } }.getOrNull()
            opening = bytes
            // [cancel] ran before it could see this one: opening it fails.
            if (request != generation) bytes?.cancel()
            val opened = bytes != null && runCatching { bytes.open() }.isSuccess
            if (!opened) bytes?.close()
            main.post {
                if (opening === bytes) opening = null
                if (request != generation) return@post
                if (opened) play(id, bytes!!) else later()
            }
        }
    }

    private fun play(id: String, bytes: VideoBytes) {
        val slide = VideoSlide(context, bytes, newPlayer()) { played ->
            if (played) return@VideoSlide load()
            stills += id
            endVideo()
            later()
        }
        video = slide
        // Under the clock and the message.
        addView(slide, 0, LayoutParams(-1, -1))
        invalidate()
    }

    private fun endVideo() {
        video?.let {
            video = null
            it.release()
            removeView(it)
        }
        invalidate()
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
        if (video == null) shades(canvas)
    }

    /** Over a video, night mode and the shade behind the clock come after its frame. */
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean =
        super.drawChild(canvas, child, drawingTime).also { if (child === video) shades(canvas) }

    private fun shades(canvas: Canvas) {
        if (night) canvas.drawColor(NIGHT_SHADE)
        if (clock.shown) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shade)
    }

    private fun cancel() {
        generation++
        main.removeCallbacksAndMessages(null)
        pending?.cancel(true)
        opening?.let { bytes ->
            opening = null
            bytes.cancel()
            Thread({ bytes.close() }, "photos-video").start()
        }
        photo = null
        endVideo()
    }

    fun close() {
        cancel()
        clock.stop()
        room.stop()
        worker.shutdownNow()
    }

    internal companion object {
        /**
         * How many pictures in a row are passed over before one waits its time. Home Assistant's take two of the twelve
         * requests a minute the panel allows, so this many leave a few for what comes next.
         */
        const val MOST_SKIPPED = 4

        /** Whether the panel has an address on some network. Nothing is asked for. */
        fun hasAddress(): Boolean = runCatching { hasAddress(NetworkInterface.getNetworkInterfaces()) }.getOrDefault(true)

        /** Null, as Java says it, is no interface at all. */
        fun hasAddress(all: Enumeration<NetworkInterface>?): Boolean = all?.toList().orEmpty().any { n ->
            n.isUp && !n.isLoopback && n.inetAddresses.toList().any { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        }

        /** Night mode's text: a dim amber, light enough to read across a dark bedroom. */
        const val NIGHT_TEXT = 0xffa85c2c.toInt()

        /** What night mode puts over a photo: about a sixth of its light is left. */
        const val NIGHT_SHADE = 0xd4000000.toInt()
    }
}
