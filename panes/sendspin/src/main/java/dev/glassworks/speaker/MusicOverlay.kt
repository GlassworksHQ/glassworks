package dev.glassworks.speaker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import dev.glassworks.frame.Input
import dev.glassworks.theme.Themes
import dev.glassworks.ui.NowPlayingCard
import dev.glassworks.ui.PlayerLook

/**
 * The music pane's layer over the dashboard: the Now playing card (the core's [NowPlayingCard], the video pane's look)
 * while Sendspin or AirPlay plays and "Show what's playing" is on ([MusicCard] decides when). Touches outside the card
 * pass through, so the dashboard stays usable around it. On a frame with no touch (the Mirror) it shows no buttons.
 *
 * There's no Play/Pause: neither source can be controlled from the panel yet. The Sendspin player has no controller
 * role, and the AirPlay receiver doesn't speak DACP back to the sender.
 *
 * Under the video overlay, the timers, the notifications and the voice orb; it hides while the video pane shows
 * anything ([covered]). Main thread.
 */
@SuppressLint("ViewConstructor")
class MusicOverlay(context: Context, private val hub: MusicHub) : View(context) {
    var input: Input = Input.TOUCH
    /** The overlays' theme from the Appearance page: the app hands it over (the pane doesn't read the core's settings). */
    var theme: () -> Themes.Pick = { Themes.DEFAULT }
    /** The card's setting ([SendspinPrefs.card]). */
    var enabled: () -> Boolean = { false }
    /** Fetches Music Assistant's cover from its link; the callback may come on any thread. */
    var fetch: (url: String, done: (Bitmap?) -> Unit) -> Unit = { _, done -> done(null) }
    /** Decodes AirPlay's cover; the callback may come on any thread. */
    var decode: (bytes: ByteArray, done: (Bitmap?) -> Unit) -> Unit = { _, done -> done(null) }
    /** `System.nanoTime` in ms: the clock the sources' positions are on. */
    var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    private val card = NowPlayingCard(context)
    private val model = MusicCard()
    private var covered = false
    private var palette: Themes.Palette? = null
    private var look = PlayerLook(Themes.DEFAULT.palette)
    private var cover: Bitmap? = null
    private var coverId: String? = null
    private val ticker = Runnable { refresh() }

    init {
        visibility = GONE
        // Where the video overlay sits (10 dp), which hides this card while it shows anything: under the timers
        // (12 dp), the notifications (14 dp) and the voice orb (16 dp).
        elevation = 10 * resources.displayMetrics.density
    }

    /** The video pane shows something (or stopped showing it): the card hides meanwhile. */
    fun covered(on: Boolean) {
        if (on == covered) return
        covered = on
        refresh()
    }

    /** Asks the pane what plays and shows the card for it; again while something plays, as the position moves. */
    fun refresh() {
        removeCallbacks(ticker)
        val p = theme().palette
        if (p != palette) { palette = p; look = PlayerLook(p) }
        val n = hub.now()
        val shown = model.update(n, clock(), enabled(), covered)
        loadCover(shown?.cover)
        visibility = if (shown != null) VISIBLE else GONE
        if (shown == null) card.clear()
        invalidate()
        // The position moves, Music Assistant's next track takes effect at its time, and the card leaves after a pause.
        if (model.live) postDelayed(ticker, if (shown != null && n.durationMs > 0) TICK_MS else IDLE_TICK_MS)
    }

    fun release() {
        removeCallbacks(ticker)
    }

    private fun loadCover(c: Cover?) {
        val id = c?.id
        if (id == coverId) return
        coverId = id
        cover = null
        val done: (Bitmap?) -> Unit = { bmp -> post { if (coverId == id) { cover = bmp; invalidate() } } }
        when (c) {
            is Cover.Link -> fetch(c.url, done)
            is Cover.Image -> decode(c.bytes, done)
            null -> {}
        }
    }

    override fun onDraw(c: Canvas) {
        val n = model.shown ?: return
        card.touch = input == Input.TOUCH
        card.animate = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f) > 0f
        card.draw(c, width.toFloat(), height.toFloat(), look, NowPlayingCard.Content(
            title = MusicCard.title(n),
            subtitle = MusicCard.subtitle(n),
            cover = cover,
            progress = MusicCard.progress(n, model.positionTime(clock())),
        ))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (model.shown == null) return false
        // The card takes only its own touches: the dashboard stays usable around it.
        if (e.actionMasked == MotionEvent.ACTION_DOWN && !card.contains(e.x, e.y)) return false
        if (input != Input.TOUCH) return false
        if (e.actionMasked == MotionEvent.ACTION_UP && card.hit(e.x, e.y) == NowPlayingCard.Part.CLOSE) {
            model.close()
            refresh()
        }
        return true
    }

    companion object {
        /** While the card shows a position: the line moves. */
        const val TICK_MS = 500L
        /** Otherwise, while something plays: a closed card's next track, or the card's leaving after a pause. */
        const val IDLE_TICK_MS = 1_000L
    }
}
