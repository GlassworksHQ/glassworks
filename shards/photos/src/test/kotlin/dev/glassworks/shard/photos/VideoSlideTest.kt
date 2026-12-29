/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import dev.glassworks.immich.ImmichHttp
import dev.glassworks.shard.testing.FakeHomeAssistantMedia
import dev.glassworks.shard.testing.FakeShardContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaPlayer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** A video in the slideshow: its still, then the video over it, then the next picture. The player is Robolectric's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VideoSlideTest {
    /** Robolectric's player has no picture, so no size either. */
    private inner class Player : MediaPlayer() {
        override fun getVideoWidth() = size.first
        override fun getVideoHeight() = size.second
        override fun setDataSource(source: MediaDataSource) { setupFails?.let { throw it }; super.setDataSource(source) }
        override fun start() { if (startFails) error("the decoder is gone"); super.start() }
        override fun setVolume(left: Float, right: Float) { volume = left to right; super.setVolume(left, right) }
        // Robolectric 4.17 peeks at the next message and then polls the queue separately. If
        // ShadowMediaPlayer removes its completion in between, idle() can run the photo timer
        // in its place (#4844). Serialize the shadow's queue changes with the paused looper.
        override fun release() {
            Handler(Looper.getMainLooper()).post {
                super.release()
                released++
            }
        }
    }

    private val app = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())
    private val context = FakeShardContext(app, id = "photos")
    private val image = "6f1c2a9e-3b8d-4c1e-9a77-1b2c3d4e5f60"
    private val clip = "7a2d3b0f-4c9e-4d2f-8b88-2c3d4e5f6071"
    private var size = 1280 to 720
    private var volume: Pair<Float, Float>? = null
    private var setupFails: RuntimeException? = null
    private var startFails = false
    private var created = 0
    private var released = 0
    @Volatile private var open = 0
    @Volatile private var videoStatus = 206
    /** Read through while the workers still add to it, which a synchronizedList doesn't cover. */
    private val asked = CopyOnWriteArrayList<String>()

    private fun png(color: Int) = ByteArrayOutputStream().also {
        Bitmap.createBitmap(144, 72, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()
    private val stills = mapOf(image to png(Color.WHITE), clip to png(Color.RED))

    private val immich = ImmichSource(http = { server -> ImmichHttp { r ->
        val path = r.url.removePrefix(server.api).substringBefore('?')
        asked += path
        fun body(bytes: ByteArray) = ImmichHttp.Response(200, emptyMap(), ByteArrayInputStream(bytes))
        when {
            path == "/search/metadata" ->
                body("""{"assets":{"items":[{"id":"$clip","type":"VIDEO"},{"id":"$image","type":"IMAGE"}],"nextPage":null}}""".toByteArray())
            path.endsWith("/video/playback") -> {
                open++
                ImmichHttp.Response(videoStatus, mapOf("content-range" to "bytes 0-999/1000"), ByteArrayInputStream(ByteArray(1000))) { open-- }
            }
            else -> body(stills.getValue(path.split('/')[2]))
        }
    } })
    private val view by lazy { PhotoView(app, context, FakeHomeAssistantMedia(), immich, RoomLight(app) {}) { created++; Player() } }

    @Before fun set() {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(12_000, 50) }
        context.prefs.edit().putString(PhotoKeys.SOURCE, PhotoKeys.IMMICH).putString(PhotoKeys.IMMICH_URL, "https://photos.example.com")
            .putString(PhotoKeys.IMMICH_ALBUM, "9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f").putBoolean(PhotoKeys.VIDEOS, true)
            .putBoolean(PhotoKeys.CLOCK, false).commit()
        context.secrets.put(PhotoKeys.IMMICH_KEY, "k3y")
    }

    @After fun close() {
        view.close()
        until("let go") { open == 0 && released == created }
        ShadowMediaPlayer.resetStaticState()
    }

    private fun show() {
        view.measure(MeasureSpec.makeMeasureSpec(1440, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY))
        view.layout(0, 0, 1440, 720)
    }

    /** Work on the view's own threads, seen from the main one. */
    private fun until(what: String, seen: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < end) {
            main.idle()
            if (seen()) return
            Thread.sleep(10)
        }
        error("never: $what")
    }

    private val slide get() = view.getChildAt(0) as? VideoSlide
    private fun pixel() = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }.getPixel(720, 5)
    private val red = { c: Int -> Color.red(c) > 240 && Color.green(c) < 10 }

    /** The video's still, then its player with a surface, as Android gives one with the first draw. */
    private fun ready(): VideoSlide {
        show()
        until("the video") { slide != null }
        return slide!!.also {
            it.layout(0, 0, 1440, 720)
            it.onSurfaceTextureAvailable(SurfaceTexture(0), 1440, 720)
        }
    }

    private fun frames(slide: VideoSlide, n: Int) = repeat(n) { slide.onSurfaceTextureUpdated(SurfaceTexture(0)) }

    @Test fun `its still shows, it plays without sound, and the next picture follows at its end`() {
        val slide = ready()
        assertTrue("the still is under it", red(pixel()))
        assertEquals(0f to 0f, volume)
        main.idleFor(Duration.ofMillis(100))
        frames(slide, 100)
        main.idleFor(Duration.ofSeconds(11))
        assertEquals("still playing", slide, this.slide)
        main.idleFor(Duration.ofSeconds(2))
        until("the photo") { pixel() == Color.WHITE }
        assertNull("the video is gone", this.slide)
        until("the player and the download let go") { released == 1 && open == 0 }
        assertEquals("one question for the video", 1, asked.count { it.endsWith("/video/playback") })
    }

    @Test fun `a long video ends after half a minute`() {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(600_000, 50) }
        val slide = ready()
        main.idleFor(Duration.ofMillis(100))
        frames(slide, 100)
        main.idle()
        main.idleFor(Duration.ofMillis(VideoSlide.MAX_MS - 1000))
        assertEquals(slide, this.slide)
        main.idleFor(Duration.ofSeconds(2))
        until("the photo") { pixel() == Color.WHITE }
    }

    /** The still stays for a photo's time, then the slideshow goes on; the video isn't tried again. */
    private fun staysAStill() {
        until("no video") { slide == null }
        assertTrue("its still stays", red(pixel()))
        until("let go") { open == 0 && released == 1 }
        val remaining = main.nextScheduledTaskTime.toMillis() - android.os.SystemClock.uptimeMillis()
        assertTrue("next photo scheduled about a minute out (was $remaining ms)", remaining in 58_000L..60_000L)
        main.idleFor(Duration.ofSeconds(50))
        val p = pixel()
        assertTrue(
            "still stays before the photo's time is up (pixel=#${Integer.toHexString(p)}, uptime=${android.os.SystemClock.uptimeMillis()}, next=${main.nextScheduledTaskTime.toMillis()})",
            red(p),
        )
        main.idleFor(Duration.ofSeconds(11))
        until("the photo") { pixel() == Color.WHITE }
        val tries = asked.count { it.endsWith("/video/playback") }
        main.idleFor(Duration.ofSeconds(61))
        until("the still again") { red(pixel()) }
        main.idleFor(Duration.ofSeconds(30))
        assertEquals("not tried again", tries, asked.count { it.endsWith("/video/playback") })
    }

    @Test fun `a video too large for a panel stays a still`() {
        size = 3840 to 2160
        ready()
        main.idleFor(Duration.ofMillis(100))
        staysAStill()
    }

    @Test fun `one the panel can't play stays a still`() {
        // Longer than START_MS so the start timeout ends it rather than playback completion at 12 s (#4844).
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(60_000, 50) }
        ready()
        main.idleFor(Duration.ofMillis(100))
        // No frame ever comes.
        main.idleFor(Duration.ofMillis(VideoSlide.START_MS))
        staysAStill()
    }

    @Test fun `one that stutters stays a still`() {
        val slide = ready()
        main.idleFor(Duration.ofMillis(100))
        frames(slide, 10)
        main.idle()
        main.idleFor(Duration.ofMillis(VideoSlide.CHECK_MS - 1))
        assertEquals("still playing until the frame check", slide, this.slide)
        main.idleFor(Duration.ofMillis(1))
        assertNull("the frame check rejected the video", this.slide)
        staysAStill()
    }

    @Test fun `one the server refuses shows its still for a photo's time`() {
        videoStatus = 500
        show()
        // Until the view knows, which its worker tells it: from then the next picture is waiting.
        until("refused") { asked.any { it.endsWith("/video/playback") } && open == 0 && !main.nextScheduledTaskTime.isZero }
        main.idleFor(Duration.ofSeconds(50))
        assertNull(slide)
        assertTrue(red(pixel()))
        main.idleFor(Duration.ofSeconds(11))
        until("the photo") { pixel() == Color.WHITE }
    }

    @Test fun `hidden while it plays, the player and the download are let go`() {
        ready()
        main.idleFor(Duration.ofMillis(100))
        view.close()
        assertNull(slide)
        until("let go") { released == 1 && open == 0 }
        assertTrue("nothing is waiting", main.nextScheduledTaskTime.isZero)
    }

    /** In a window, where Android takes a TextureView's surface back as it leaves. */
    private fun inWindow(): Pair<FrameLayout, VideoSlide> {
        val root = FrameLayout(app)
        Robolectric.buildActivity(Activity::class.java).setup().get().setContentView(root)
        root.addView(view, FrameLayout.LayoutParams(1440, 720))
        val slide = ready()
        slide.setSurfaceTexture(SurfaceTexture(0))
        main.idleFor(Duration.ofMillis(100))
        frames(slide, 100)
        main.idle()
        return root to slide
    }

    /** The panel takes the view off the screen first, and only then says it's hidden. */
    @Test fun `touched away while it plays, the view leaves the window whole`() {
        val (root, slide) = inWindow()
        val children = (0 until view.childCount).map(view::getChildAt)
        assertEquals("the video is one of them", slide, children[0])
        root.removeView(view)
        for (child in children) assertFalse("$child left too", child.isAttachedToWindow)
        view.close()
        assertNull(this.slide)
        until("let go") { released == 1 && open == 0 }
        assertTrue("nothing is waiting", main.nextScheduledTaskTime.isZero)
    }

    @Test fun `when Android takes its surface back, the slideshow goes on`() {
        val (_, slide) = inWindow()
        slide.onSurfaceTextureDestroyed(SurfaceTexture(0))
        until("the photo") { pixel() == Color.WHITE }
        assertNull(this.slide)
        until("let go") { released == 1 && open == 0 }
    }

    /** Android gives the surface while it draws the view's children, so none may go before it's done. */
    @Test fun `a player that refuses the video leaves after the draw, not in it`() {
        setupFails = IllegalArgumentException("no")
        val slide = ready()
        assertEquals("still there", view, slide.parent)
        staysAStill()
    }

    @Test fun `a player that can't start leaves the still`() {
        startFails = true
        ready()
        main.idleFor(Duration.ofMillis(100))
        staysAStill()
    }

    @Test fun `one that's over before its first frame is told has played`() {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(0, 0) }
        val slide = ready()
        frames(slide, 1)
        until("the photo, without waiting a photo's time") { pixel() == Color.WHITE }
    }

    @Test fun `it fills the screen and keeps its shape`() {
        size = 720 to 1280
        val slide = ready()
        main.idleFor(Duration.ofMillis(100))
        val at = FloatArray(9).also { slide.getTransform(Matrix()).getValues(it) }
        // 720 wide fills 1440, so 1280 high becomes 2560, over a view 720 high.
        assertEquals(1f, at[Matrix.MSCALE_X], 0.001f)
        assertEquals(2560f / 720, at[Matrix.MSCALE_Y], 0.001f)
    }

    @Test fun `night mode dims a video's still once, not twice`() {
        ready()
        val lit = Color.red(pixel())
        context.prefs.edit().putBoolean(PhotoKeys.NIGHT, true).commit()
        view.updateNight()
        assertTrue("$lit then ${Color.red(pixel())}", Color.red(pixel()) in 30..60)
    }

    @Test fun `off, videos are skipped`() {
        context.prefs.edit().putBoolean(PhotoKeys.VIDEOS, false).commit()
        show()
        until("the photo") { pixel() == Color.WHITE }
        assertTrue(asked.none { clip in it })
    }
}
