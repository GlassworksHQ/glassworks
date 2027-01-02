package dev.glassworks.video

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.frame.Input
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Mockup
import dev.glassworks.KioskPrefs
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.s1.PanePrefs
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.settings.MenuFixture
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * Screenshots of the real [VideoOverlay] at the S1's 1440x720 px, in each state of the approved mockup, plus the Mirror
 * (no touch, portrait) and a light theme. The picture is a drawn stand-in (a surface draws nothing here); the titles are
 * made up. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*VideoMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VideoMockups {
    @get:Rule val light = LightInPlace()

    @Before fun interFromSources() = Mockup.interFromSources()
    @Before fun stillFrames() = scale(0f)
    @After fun animationsBack() = scale(1f)

    private fun scale(s: Float) {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, s)
    }

    private class Controls(val pos: Long) : VideoControls {
        override fun pausePicture() {}
        override fun toggle() {}
        override fun seekBy(deltaMs: Long) {}
        override fun seekTo(ms: Long) {}
        override fun setSpeed(speed: Float) {}
        override fun retry() {}
        override fun close() {}
        override fun positionMs() = pos
        override fun bufferedMs() = pos + 95_000
    }

    private class Volume : VideoVolume {
        override var level = 0.62f
        override var muted = false
        override fun set(level: Float) { this.level = level }
        override fun mute(on: Boolean) { muted = on }
    }

    private val film = VideoItem("https://example.com/films/coast.mp4", "Along the north coast", "A slow drive, filmed at dawn")
    private val playing = VideoState(film, Phase.PLAYING, generation = 1, durationMs = 1_538_000, seekable = true, videoWidth = 1920, videoHeight = 1080)

    private fun shot(
        name: String, state: VideoState, pick: String = "glassworks/dark", input: Input = Input.TOUCH, pos: Long = 754_000,
        w: Int = Mockup.W, h: Int = Mockup.H, fill: Boolean = false, clock: Long = 3_700, dashboard: Boolean = false,
        then: (VideoOverlay, View) -> Unit = { _, _ -> },
    ) {
        val hub = VideoHub()
        hub.attach(Controls(pos))
        val a = Mockup.activity()
        val root = FrameLayout(a)
        if (dashboard) root.addView(Dashboard(a), FrameLayout.LayoutParams(-1, -1))
        var now = 0L
        val o = VideoOverlay(a, hub).apply {
            this.input = input
            theme = { Themes.pick(pick) }
            fit = { if (fill) VideoPrefs.FILL else VideoPrefs.FIT }
            volume = Volume()
            this.now = { now }
        }
        root.addView(o, FrameLayout.LayoutParams(-1, -1))
        Mockup.show(root)
        o.update(state)
        // The picture: a drawn stand-in on the surface, which the overlay makes when something first plays.
        if (!dashboard || state.phase != Phase.LOADING) {
            (o.getChildAt(0) as? SurfaceView)?.background = BitmapDrawable(a.resources, footage())
        }
        now = clock
        Mockup.layout(root, w, h)
        Mockup.idle()
        // The activity's traversal uses its own screen size. Restore the requested frame before measuring the picture.
        Mockup.layout(root, w, h)
        val controls = o.getChildAt(1)
        val texture = o.getChildAt(0) as? VideoTexture
        if (texture != null && state.phase == Phase.PLAYING) {
            texture.rendered()
            // A TextureView can't take a drawable. Put the same stand-in at its laid-out bounds.
            val frame = View(a).apply { background = BitmapDrawable(a.resources, footage()) }
            o.addView(frame, 1, FrameLayout.LayoutParams(texture.width, texture.height).apply {
                leftMargin = texture.left
                topMargin = texture.top
            })
        }
        then(o, controls)
        Mockup.layout(root, w, h)
        Mockup.save(name, root, w, h)
    }

    private fun tap(v: View, xDp: Float, yDp: Float) {
        val d = v.resources.displayMetrics.density
        val x = if (xDp < 0) v.width + xDp * d else xDp * d
        val y = if (yDp < 0) v.height + yDp * d else yDp * d
        // Draw once so the controls know where each button is.
        v.draw(Canvas(Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)))
        val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test
    fun welcomeClip() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        for (input in listOf(Input.TOUCH, Input.NONE)) {
            val mirror = input == Input.NONE
            val panel = if (mirror) "mirror" else "s1"
            for (controls in listOf(true, false)) {
                val version = if (controls) "before" else "after"
                val data = if (controls) "{}" else """{"controls":false}"""
                val item = VideoRequest.parse("https://example.com/welcome.mp4", "Welcome home", data, null)
                val clip = playing.copy(item = item, durationMs = 10_000)
                fun capture(name: String, state: VideoState) {
                    shot("$panel-$name-$version", state, input = input, pos = 1_000,
                        w = if (mirror) 1080 else Mockup.W, h = if (mirror) 1920 else Mockup.H,
                        clock = 1_000, dashboard = true) { overlay, _ ->
                        if (name == "tap") tap(overlay, 320f, 200f)
                    }
                }
                capture("loading", clip.copy(phase = Phase.LOADING))
                capture("playing", clip)
                capture("tap", clip)
                capture("error", clip.copy(phase = Phase.ERROR, problem = VideoProblem.UNREACHABLE))
            }
        }
    }

    @Test
    fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        shot("video-1-playing", playing)
        shot("video-2-starting", playing.copy(phase = Phase.LOADING), clock = 1_200)
        shot("video-3-paused", playing.copy(phase = Phase.PAUSED))
        shot("video-4-controls-hidden", playing) { _, c -> tap(c, 480f, 240f) }
        shot("video-5-speed", playing.copy(speed = 1.5f)) { _, c -> tap(c, -130f, -64f) }
        shot("video-6-volume", playing) { _, c -> tap(c, -64f, -64f) }
        shot("video-7-live", playing.copy(item = film.copy(title = "Harbour camera", subtitle = "Live from the pier"), live = true, durationMs = -1, seekable = false))
        shot("video-8-error", playing.copy(phase = Phase.ERROR, error = "The panel couldn't reach the link.", errorDetail = "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"))
        shot("video-9-fill", playing, fill = true)
        shot("video-10-light-theme", playing, pick = "dune/light")
        shot("video-11-audio-card", VideoState(VideoItem("https://example.com/podcasts/ep12.mp3", "Episode 12: Quiet mornings", "Home Automation Weekly"), Phase.PLAYING, 1, durationMs = 2_712_000, seekable = true, hasVideo = false), dashboard = true, pos = 512_000)
        shot("video-12-audio-card-light", VideoState(VideoItem("https://example.com/radio/live.aac", "Morning radio", "Live"), Phase.PAUSED, 1, live = true, hasVideo = false), pick = "glassworks/light", dashboard = true)
        shot("video-13-mirror", playing, input = Input.NONE, w = Mockup.H, h = Mockup.W)
    }

    /** The Video page in the panel's settings, on, while something plays. */
    @Test
    fun settingsPage() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        val app = RuntimeEnvironment.getApplication()
        KioskPrefs(app).urlSetting = "http://homeassistant.local:8123/lovelace/panel"
        val hub = VideoHub().apply { publish(playing) }
        val video = VideoDefinition(PanePrefs(app).paneFile("video"), hub) { "aqara-s1-plus-a1b2c3" }
        video.switch.on = true
        val radio = radioDefinition(app, FixedReadout(null, running = true))
        val panes = listOf(
            MenuFixture.cardOnly("voice", "Voice", "Assist and timers"), MenuFixture.cardOnly("sendspin", "Music", "A Sendspin speaker"),
            video, radio,
        ) + MenuFixture.switchOnly(app)
        o.show(MenuFixture.model(app, radio, status = "screen on", panes = panes))
        Mockup.idle()
        o.previewSection("video")
        Mockup.idle()
        Mockup.layout(o)
        Mockup.save("video-settings", o)
    }

    /** A drawn coast at dawn: sky, sun, sea and hills, in 16:9. */
    private fun footage(): Bitmap {
        val w = 1920; val h = 1080
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h * 0.62f, intArrayOf(0xff1b2a4a.toInt(), 0xff6a5a8c.toInt(), 0xfff2a477.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h * 0.62f, p)
        p.shader = RadialGradient(w * 0.62f, h * 0.6f, 260f, intArrayOf(0xfffff1c7.toInt(), 0x00ffd9a0), null, Shader.TileMode.CLAMP)
        c.drawCircle(w * 0.62f, h * 0.6f, 260f, p)
        p.shader = LinearGradient(0f, h * 0.6f, 0f, h.toFloat(), intArrayOf(0xff36507a.toInt(), 0xff0e1a2e.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, h * 0.6f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        p.color = 0xff15233a.toInt()
        val hill = android.graphics.Path().apply {
            moveTo(0f, h * 0.66f); cubicTo(w * 0.15f, h * 0.5f, w * 0.3f, h * 0.55f, w * 0.42f, h * 0.68f)
            lineTo(w * 0.42f, h.toFloat()); lineTo(0f, h.toFloat()); close()
        }
        c.drawPath(hill, p)
        p.color = 0x33ffe3b8
        for (i in 0 until 14) c.drawRect(w * 0.5f + i * 18f, h * 0.64f + i * 14f, w * 0.75f - i * 12f, h * 0.645f + i * 14f, p)
        return b
    }

    /** A stand-in for a light Home Assistant dashboard behind the card. */
    private class Dashboard(context: Context) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val readings = listOf("Living room" to "72°F", "Porch lights" to "On", "Front door" to "Locked",
            "Kitchen" to "70°F", "Garage" to "Closed", "Patio" to "64°F")
        override fun onDraw(c: Canvas) {
            c.drawColor(0xfff3f4f6.toInt())
            val d = resources.displayMetrics.density
            p.color = 0xff03a9f4.toInt(); c.drawRect(0f, 0f, width.toFloat(), 56 * d, p)
            p.color = Color.WHITE
            p.textSize = 20 * d
            c.drawText("Home", 24 * d, 35 * d, p)
            val cols = if (width < height) 2 else 3
            val gap = 16 * d; val cw = (width - gap * (cols + 1)) / cols
            for ((i, reading) in readings.withIndex()) {
                val x = gap + (i % cols) * (cw + gap); val y = 72 * d + (i / cols) * (150 * d + gap)
                p.color = Color.WHITE
                c.drawRoundRect(RectF(x, y, x + cw, y + 150 * d), 12 * d, 12 * d, p)
                p.color = 0xff485768.toInt(); p.textSize = 17 * d
                c.drawText(reading.first, x + 20 * d, y + 38 * d, p)
                p.color = 0xff15233a.toInt(); p.textSize = 32 * d
                c.drawText(reading.second, x + 20 * d, y + 100 * d, p)
            }
        }
    }
}
