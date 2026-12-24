/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.OverlayOptions
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** A panel's screen to try a shard on: its pixels, and how many there are to a dp. */
internal class PanelShape(val id: String, val name: String, val width: Int, val height: Int, val dpi: Int) {
    companion object {
        /** The frames whose density is known, by id. Their names and sizes are the frames' own (panels.tsv, from `frame.json`). */
        private val DPI = mapOf("aqara-s1-plus" to 240, "sonoff-nspanel-pro-gen2" to 160, "lululemon-mirror" to 240)

        /** Those panels, and two shapes between them. */
        val ALL: List<PanelShape> = run {
            val frames = PanelShape::class.java.getResourceAsStream("panels.tsv")!!.bufferedReader().useLines { rows -> rows.map { it.split('\t') }.associateBy { it[0] } }
            DPI.map { (id, dpi) -> frames.getValue(id).let { PanelShape(id, it[1], it[2].toInt(), it[3].toInt(), dpi) } } + listOf(
                PanelShape("wide", "Wide, 1280 × 800", 1280, 800, 160),
                PanelShape("upright", "Upright, 360 × 640 dp", 720, 1280, 320),
            )
        }
    }
}

/**
 * The simulated panel's screen: something in place of the dashboard, the shard's screensaver over it, and the shard's
 * overlays over that, placed and dressed as Core's `ShardOverlays` does. Main thread, but for [picture].
 */
internal class StudioScreen(val shape: PanelShape, private val shardName: String, private val log: (String) -> Unit) {
    private val activity: Activity
    private val root: FrameLayout
    private val dashboard: Dashboard
    private val saver: FrameLayout
    private val cards: FrameLayout
    private val theme: StudioTheme
    private val bitmap = Bitmap.createBitmap(shape.width, shape.height, Bitmap.Config.ARGB_8888)
    private var pixels = ByteBuffer.allocate(bitmap.byteCount)
    private var before = ByteBuffer.allocate(bitmap.byteCount)

    /** The picture showing now, a PNG. Any thread. */
    @Volatile var picture: ByteArray = ByteArray(0)
        private set

    val context: Context get() = activity

    init {
        val dp = shape.dpi / 160f
        val w = (shape.width / dp).toInt()
        val h = (shape.height / dp).toInt()
        RuntimeEnvironment.setQualifiers("w${w}dp-h${h}dp-${if (w >= h) "land" else "port"}-${shape.dpi}dpi")
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        theme = StudioTheme(activity)
        dashboard = Dashboard(activity)
        saver = FrameLayout(activity)
        cards = FrameLayout(activity)
        root = FrameLayout(activity).apply { for (layer in listOf(dashboard, saver, cards)) addView(layer, -1, -1) }
        activity.setContentView(root)
    }

    /** The dashboard's path, and whether the screen is lit. */
    var view: String by dashboard::path
    var lit: Boolean = true
    var quiet: Boolean = false
        set(v) { field = v; host.refresh() }

    /** Draws the screen. True when it isn't what [picture] shows. */
    fun draw(): Boolean {
        root.measure(View.MeasureSpec.makeMeasureSpec(shape.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(shape.height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, shape.width, shape.height)
        bitmap.eraseColor(BLACK)
        if (lit) root.draw(Canvas(bitmap))
        pixels.clear()
        bitmap.copyPixelsToBuffer(pixels)
        pixels.flip()
        if (picture.isNotEmpty() && pixels == before) return false
        before = pixels.also { pixels = before }
        picture = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        return true
    }

    private var down = 0L

    /** A finger at [x], [y] in the screen's pixels: `down`, `move` or `up`. */
    fun touch(kind: String, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val action = when (kind) {
            "down" -> MotionEvent.ACTION_DOWN.also { down = now }
            "move" -> MotionEvent.ACTION_MOVE
            else -> MotionEvent.ACTION_UP
        }
        val event = MotionEvent.obtain(down, now, action, x, y, 0)
        root.dispatchTouchEvent(event)
        event.recycle()
    }

    /** The screensaver's [view], or none. */
    fun screensaver(view: View?) {
        saver.removeAllViews()
        if (view != null) saver.addView(view, -1, -1)
    }

    val overlays: OverlayHost get() = host
    val overlayShowing: Boolean get() = host.current != null

    /** Runs when an overlay asks for the screen. */
    var wake: () -> Unit = {}

    /** The shard stopped: its card goes. */
    fun closeOverlays() { host.current?.dismiss() }

    private val host = Host()
    private val main = Handler(Looper.getMainLooper())

    private inner class Host : OverlayHost {
        var current: Card? = null
        private val times = ArrayDeque<Long>()

        fun refresh() { current?.refresh() }

        override fun show(view: View, options: OverlayOptions): Overlay = present(view, options, textOnly = false)

        override fun showText(title: String, message: String, options: OverlayOptions): Overlay {
            val text = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(theme.title(activity, title))
                addView(theme.body(activity, message).apply { setPadding(0, (8 * StudioTheme.dp(activity)).toInt(), 0, 0) })
            }
            return present(text, options, textOnly = true)
        }

        private fun present(view: View, options: OverlayOptions, textOnly: Boolean): Overlay {
            check(Looper.myLooper() == Looper.getMainLooper()) { "overlays are shown from the main thread" }
            val now = SystemClock.elapsedRealtime()
            while (times.isNotEmpty() && now - times.first() >= MINUTE) times.removeFirst()
            if (times.size >= MAX_SHOWS) {
                log("An overlay was refused: a shard gets $MAX_SHOWS a minute, and this one has had them.")
                main.post(options.onDismissed)
                return Refused
            }
            times.addLast(now)
            current?.dismiss()
            require(view.parent == null) { "Overlay view already attached" }
            return Card().also { current = it; it.bind(view, options, textOnly) }
        }
    }

    private object Refused : Overlay {
        override val isShowing = false
        override fun update(view: View, options: OverlayOptions) {}
        override fun dismiss() {}
    }

    /** One card, as the panel draws it: the shard's name, Close, and the shard's own view. */
    private inner class Card : Overlay {
        private val dp = StudioTheme.dp(activity)
        private fun px(v: Float) = (v * dp).toInt()
        private val close = theme.button(activity, "Close", dev.glassworks.shard.ButtonKind.QUIET).apply { setOnClickListener { dismiss() } }
        private val content = FrameLayout(activity)
        private val frame = object : FrameLayout(activity) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val w = (MeasureSpec.getSize(widthSpec) - px(32f)).coerceIn(1, px(560f))
                val h = (MeasureSpec.getSize(heightSpec) - px(32f)).coerceAtLeast(1)
                super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
            }
        }
        private lateinit var options: OverlayOptions
        private var deadline = Long.MAX_VALUE
        private var woke = false
        private val tick = Runnable { refresh() }

        init {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = StudioTheme.card(StudioTheme.CARD_RADIUS, dp, StudioTheme.GROUND)
                isClickable = true
                setPadding(px(20f), px(12f), px(20f), px(20f))
                addView(LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 0, 0, px(12f))
                    addView(theme.heading(activity, shardName).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(8f) })
                    addView(close)
                }, -1, -2)
                addView(content, -1, -2)
            }
            frame.addView(card, -1, -2)
        }

        override val isShowing: Boolean get() = frame.parent != null

        override fun update(view: View, options: OverlayOptions) = bind(view, options, textOnly = false)

        fun bind(view: View, options: OverlayOptions, textOnly: Boolean) {
            if (host.current !== this) return
            if (view.parent !== content) {
                require(view.parent == null) { "Overlay view already attached" }
                content.removeAllViews()
                content.addView(view)
            }
            this.options = options
            close.visibility = if (!textOnly && options.ownDismiss) View.GONE else View.VISIBLE
            options.timeoutMs?.let { deadline = minOf(deadline, SystemClock.elapsedRealtime() + minOf(it, MAX_TIMEOUT)) }
            refresh()
        }

        fun refresh() {
            main.removeCallbacks(tick)
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return dismiss()
            if (quiet && !options.urgent) {
                cards.removeView(frame)
            } else {
                if (!isShowing) cards.addView(frame, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                if (options.wakeScreen && !woke) { woke = true; wake() }
            }
            if (deadline != Long.MAX_VALUE) main.postDelayed(tick, minOf(left, 1_000L))
        }

        override fun dismiss() {
            if (host.current !== this) return
            host.current = null
            main.removeCallbacks(tick)
            cards.removeView(frame)
            content.removeAllViews()
            main.post(options.onDismissed)
        }
    }

    /** Where the owner's dashboard is on a panel: cards with nothing in them, and the path of the view. */
    private class Dashboard(context: Context) : View(context) {
        var path = "/lovelace/home"
            set(v) { field = v; invalidate() }
        private val dp = StudioTheme.dp(context)
        private val fill = Paint().apply { color = 0x0affffff; isAntiAlias = true }
        private val ink = Paint().apply { color = 0x59ffffff; isAntiAlias = true; textSize = 14 * dp }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(StudioTheme.GROUND)
            val gap = 12 * dp
            val columns = maxOf(1, (width / (220 * dp)).toInt())
            val w = (width - gap * (columns + 1)) / columns
            val h = 96 * dp
            var top = 48 * dp
            while (top < height) {
                for (n in 0 until columns) {
                    val left = gap + n * (w + gap)
                    canvas.drawRoundRect(left, top, left + w, top + h, 16 * dp, 16 * dp, fill)
                }
                top += h + gap
            }
            canvas.drawText(path, gap, 30 * dp, ink)
        }
    }

    private companion object {
        const val BLACK = 0xff000000.toInt()
        const val MINUTE = 60_000L
        const val MAX_TIMEOUT = 5 * MINUTE
        const val MAX_SHOWS = 6
    }
}
