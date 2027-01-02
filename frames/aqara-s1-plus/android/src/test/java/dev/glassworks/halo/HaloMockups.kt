package dev.glassworks.halo

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.i18n.Language
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerBoard
import dev.glassworks.TimerBoard.Entry
import dev.glassworks.TimerOverlay
import dev.glassworks.edge.EdgeLights
import dev.glassworks.frame.Input
import dev.glassworks.notifications.Delivery
import dev.glassworks.notifications.Notification
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.notifications.NotificationStore
import dev.glassworks.notifications.NotificationsHub
import dev.glassworks.notifications.Priority
import dev.glassworks.speaker.Cover
import dev.glassworks.speaker.MusicHub
import dev.glassworks.speaker.MusicNow
import dev.glassworks.speaker.MusicOverlay
import dev.glassworks.theme.Themes
import dev.glassworks.testing.FreshFrames
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.halo.AudioHalo
import dev.glassworks.video.Phase
import dev.glassworks.video.VideoControls
import dev.glassworks.video.VideoHub
import dev.glassworks.video.VideoItem
import dev.glassworks.video.VideoOverlay
import dev.glassworks.video.VideoState
import dev.glassworks.video.VideoVolume
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration
import dev.glassworks.ui.LightInPlace

/**
 * The audio halo, rendered from the real views (the music and video panes' layers, [EdgeLights], [TimerOverlay]) over a
 * stand-in dashboard at the S1's 1440x720, 480x480 in German, the Mirror's 1080x1920 and a phone's 822x1782: at
 * rest, the peek, the sheet, paused, a light theme, and with running timers, their last 10 s and Timer done. Titles,
 * names and covers are made up. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*HaloMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HaloMockups {
    @get:Rule val light = LightInPlace()
    @get:Rule val frames = FreshFrames()

    @Before fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 0f)
        scale(0f) // still frames: the halo reads the system's setting
        Mockup.interFromSources()
    }

    @After fun tearDown() {
        Language.reset()
        TimerBoard.reset()
        ShadowChoreographer.setPaused(false)
        scale(1f)
    }

    private fun scale(s: Float) {
        android.provider.Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, s)
    }

    private fun idle(ms: Long = 600) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun bakeWait() = repeat(20) { Thread.sleep(150); idle(16) }

    private fun layout(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    private fun save(name: String, v: View, w: Int, h: Int) {
        val scratch = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        repeat(3) { layout(v, w, h); v.draw(Canvas(scratch)); idle(300) }
        layout(v, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(File(Mockup.dir!!).apply { mkdirs() }, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private class Scene(val root: FrameLayout, val lights: EdgeLights, val timers: TimerOverlay, val halo: AudioHalo, val w: Int, val h: Int) {
        var clock = 0L
    }

    private val sendspin = MusicNow(
        MusicNow.Source.SENDSPIN, playing = true, title = "Slow Tides", artist = "Harbor Lights", album = "Night Swims",
        cover = Cover.Link("http://192.0.2.30:8095/imageproxy?path=night-swims.jpg"), positionMs = 71_000, durationMs = 252_000, atMs = 0,
        // What Music Assistant's group accepts through the Sendspin player's controller role.
        commands = setOf(MusicNow.Command.PLAY, MusicNow.Command.PAUSE, MusicNow.Command.PREVIOUS, MusicNow.Command.NEXT),
    )
    private val podcast = VideoState(
        VideoItem("https://example.com/podcasts/ep12.mp3", "Episode 12: Calm automations", "Home Automation Weekly", artwork = "https://example.com/ep12.jpg"),
        Phase.PLAYING, 1, durationMs = 2_490_000, seekable = true, hasVideo = false,
    )

    private class Controls : VideoControls {
        override fun pausePicture() {}
        override fun toggle() {}
        override fun seekBy(deltaMs: Long) {}
        override fun seekTo(ms: Long) {}
        override fun setSpeed(speed: Float) {}
        override fun retry() {}
        override fun close() {}
        override fun positionMs() = 724_000L
        override fun bufferedMs() = 900_000L
    }

    private class Volume : VideoVolume {
        override var level = 0.55f
        override var muted = false
        override fun set(level: Float) { this.level = level }
        override fun mute(on: Boolean) { muted = on }
    }

    /** The layers as the app stacks them, over a dashboard, with music ([music]) or the video pane's audio. */
    private fun scene(
        pick: String = "glassworks/dark", w: Int = 1440, h: Int = 720, input: Input = Input.TOUCH,
        music: MusicNow? = sendspin, video: VideoState? = null, bottomTimer: Boolean = false,
    ): Scene {
        val app = RuntimeEnvironment.getApplication()
        KioskPrefs(app).overlayTheme = pick
        app.getSharedPreferences("timers", Context.MODE_PRIVATE).edit().clear().apply {
            if (bottomTimer) putString("anchor", "BOTTOM")
        }.commit()
        val a: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(a)
        root.addView(Dashboard(a, dark = Themes.pick(pick).palette.darkGround, colorful = pick == "aurora/dark"), FrameLayout.LayoutParams(-1, -1))
        val lights = EdgeLights(a)
        val timers = TimerOverlay(a).apply { touch = { input == Input.TOUCH } }
        timers.edgeLights = lights
        root.addView(lights, FrameLayout.LayoutParams(-1, -1))
        var clock = 0L
        val halo: AudioHalo
        if (video != null) {
            val hub = VideoHub().apply { attach(Controls()) }
            val o = VideoOverlay(a, hub).apply {
                this.input = input
                theme = { Themes.pick(pick) }
                volume = Volume()
                artwork = { _, done -> done(cover(night = false)) }
                now = { clock }
                this.lights = lights
            }
            root.addView(o, FrameLayout.LayoutParams(-1, -1))
            halo = o.halo
            o.update(video)
        } else {
            val hub = MusicHub()
            hub.attach { music!! }
            val o = MusicOverlay(a, hub).apply {
                this.input = input
                theme = { Themes.pick(pick) }
                enabled = { true }
                this.clock = { 60_000 }
                fetch = { _, done -> done(cover(night = true)) }
                this.lights = lights
            }
            o.halo.now = { clock }
            o.halo.volume = object : AudioHalo.Volume {
                override val level = 0.55f
                override val muted = false
                override fun set(level: Float) {}
                override fun mute(on: Boolean) {}
            }
            root.addView(o, FrameLayout.LayoutParams(-1, -1))
            halo = o.halo
            o.refresh()
        }
        root.addView(timers, timers.layoutParams())
        a.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        layout(root, w, h)
        idle()
        layout(root, w, h)
        return Scene(root, lights, timers, halo, w, h).also { s -> halo.now = { s.clock } }
    }

    /** The peek leaves: what you live with. */
    private fun rest(s: Scene) { s.clock += 10_000; s.halo.refresh(); idle() }

    private fun openSheet(s: Scene) {
        val d = s.root.resources.displayMetrics.density
        layout(s.root, s.w, s.h)
        s.root.draw(Canvas(Bitmap.createBitmap(s.w, s.h, Bitmap.Config.ARGB_8888)))
        val x = s.halo.tabCenterX(); val y = s.h - 36 * d
        val t = SystemClock.uptimeMillis()
        s.root.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        s.root.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0))
        idle()
    }

    private fun timers(s: Scene, vararg e: Entry) { TimerBoard.update(e.toList()); s.timers.refresh(); idle(400) }

    @Config(qualifiers = "w480dp-h480dp-mdpi")
    @Test fun alongsideOtherOverlays() {
        assumeTrue(Mockup.dir != null)
        val s = scene("aurora/dark", 480, 480, bottomTimer = true)
        val notes = NotificationOverlay(s.root.context, NotificationsHub(), null, now = { 0L })
        s.root.addView(notes, FrameLayout.LayoutParams(-1, -1))
        s.lights.quietLayer = notes
        s.timers.onDockBounds = { notes.keepClear = it }
        timers(s, Entry("p", "Pasta", 600, 491, true))
        val n = Notification("Front door is unlocked", "It's been unlocked for 20 minutes.", priority = Priority.NORMAL)
        val delivery = Delivery.of(Priority.NORMAL, false)
        val entry = NotificationStore.Entry(1L, n, 0L, delivery, delivery.held)
        notes.update(NotificationsHub.State(cards = listOf(entry), list = listOf(entry)))
        save("square-together", s.root, s.w, s.h)
        check(s.halo.rect(AudioHalo.Part.OPEN)!!.bottom < s.lights.dockBounds!!.top)
    }

    @Config(qualifiers = "w480dp-h480dp-mdpi")
    @Test fun square() {
        assumeTrue(Mockup.dir != null)
        Language.setProfile("de")
        val song = sendspin.copy(title = "Morgenlicht über dem See", commands = emptySet())
        scene("dune/light", 480, 480, music = song).also {
            save("square-pill", it.root, it.w, it.h)
            openSheet(it)
            save("square-card", it.root, it.w, it.h)
        }
    }

    @Config(qualifiers = "w411dp-h891dp-port-xhdpi")
    @Test fun colorful() {
        assumeTrue(Mockup.dir != null)
        scene("aurora/dark", 822, 1782, music = null, video = podcast).also {
            save("portrait-pill", it.root, it.w, it.h)
            openSheet(it)
            save("portrait-card", it.root, it.w, it.h)
        }
    }

    private fun skipOnly(pick: String, w: Int, h: Int, name: String) {
        val song = sendspin.copy(commands = setOf(MusicNow.Command.PREVIOUS, MusicNow.Command.NEXT))
        val s = scene(pick, w, h, music = song)
        openSheet(s)
        save(name, s.root, s.w, s.h)
    }

    @Config(qualifiers = "w480dp-h480dp-mdpi")
    @Test fun skipOnlyGerman() {
        assumeTrue(Mockup.dir != null)
        Language.setProfile("de")
        RuntimeEnvironment.setFontScale(1.4f)
        try {
            skipOnly("dune/light", 480, 480, "skip-only-de")
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test fun s1() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        skipOnly("glassworks/dark", 1440, 720, "skip-only-en")
        scene().also { rest(it); save("halo-01-rest", it.root, it.w, it.h) }
        scene().also { save("halo-02-peek", it.root, it.w, it.h) }
        scene().also { openSheet(it); save("halo-04-sheet-music-assistant", it.root, it.w, it.h) }
        scene(music = null, video = podcast).also { openSheet(it); save("halo-05-sheet-home-assistant", it.root, it.w, it.h) }
        scene(music = null, video = podcast.copy(phase = Phase.PAUSED)).also { rest(it); save("halo-06-paused", it.root, it.w, it.h) }
        scene(music = null, video = podcast.copy(phase = Phase.PAUSED)).also { openSheet(it); save("halo-07-sheet-paused", it.root, it.w, it.h) }
        scene(music = sendspin.copy(source = MusicNow.Source.AIRPLAY, title = "Paper Lanterns", artist = "The Quiet Rooms", album = null, cover = null, commands = emptySet()))
            .also { openSheet(it); save("halo-08-sheet-airplay", it.root, it.w, it.h) }
        scene(pick = "dusk/light", music = null, video = podcast).also { openSheet(it); save("halo-09-sheet-light", it.root, it.w, it.h) }
        scene(pick = "dusk/light").also { rest(it); save("halo-10-rest-light", it.root, it.w, it.h) }
        // With the timers: the default top dock, the last 10 s, Done, and timers moved to the bottom middle.
        scene().also { rest(it); timers(it, Entry("p", "Pasta", 600, 444, true)); save("halo-11-timer-beam-top", it.root, it.w, it.h) }
        scene().also { rest(it); timers(it, Entry("p", "Pasta", 600, 444, true), Entry("e", "Eggs", 420, 7, true)); save("halo-12-timer-last-10s", it.root, it.w, it.h) }
        scene().also {
            rest(it); openSheet(it)
            TimerBoard.update(listOf(Entry("p", "Pasta", 600, 491, true), Entry("e", "Eggs", 420, 0, true)))
            TimerBoard.finished("Eggs")
            TimerBoard.update(listOf(Entry("p", "Pasta", 600, 491, true)))
            it.timers.refresh(); bakeWait(); idle(1200)
            save("halo-13-timer-done", it.root, it.w, it.h)
            TimerBoard.dismissFinished(); TimerBoard.reset()
        }
        scene().also {
            it.root.context.getSharedPreferences("timers", Context.MODE_PRIVATE).edit().putString("anchor", "BOTTOM").commit()
            rest(it)
            val t = TimerOverlay(it.root.context).apply { edgeLights = it.lights }
            it.root.removeView(it.timers); it.root.addView(t, t.layoutParams())
            layout(it.root, it.w, it.h); idle()
            TimerBoard.update(listOf(Entry("p", "Pasta", 600, 444, true))); t.refresh(); idle(400)
            layout(it.root, it.w, it.h); idle()
            save("halo-14-timers-bottom-middle", it.root, it.w, it.h)
            TimerBoard.reset()
        }
        // Music Assistant without the controller role (an older server): the sheet says where to pause and skip.
        scene(music = sendspin.copy(commands = emptySet())).also { openSheet(it); save("halo-15-sheet-music-assistant-no-controller", it.root, it.w, it.h) }
        // AirPlay once the sender's remote control (DACP) answers.
        scene(music = sendspin.copy(source = MusicNow.Source.AIRPLAY, title = "Paper Lanterns", artist = "The Quiet Rooms", album = null, cover = null))
            .also { openSheet(it); save("halo-16-sheet-airplay-remote", it.root, it.w, it.h) }
    }

    @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    @Test fun mirror() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        scene(w = 1080, h = 1920, input = Input.NONE).also { save("halo-m1-mirror-peek", it.root, it.w, it.h) }
        scene(w = 1080, h = 1920, input = Input.NONE).also { rest(it); save("halo-m2-mirror-rest", it.root, it.w, it.h) }
        // Paused: the video pane's podcast.
        scene(w = 1080, h = 1920, input = Input.NONE, music = null, video = podcast.copy(phase = Phase.PAUSED)).also { rest(it); save("halo-m3-mirror-paused", it.root, it.w, it.h) }
        scene(w = 1080, h = 1920, input = Input.NONE).also {
            timers(it, Entry("p", "Pasta", 600, 444, true))
            save("halo-m4-mirror-timer-beam", it.root, it.w, it.h)
        }
    }

    /** A phone (the generic app): the compact sheet, whose timeline runs under the cover and the text. */
    @Config(qualifiers = "w411dp-h891dp-port-xhdpi")
    @Test fun phone() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        scene(w = 822, h = 1782, music = null, video = podcast).also { openSheet(it); save("halo-p1-phone-sheet", it.root, it.w, it.h) }
        scene(w = 822, h = 1782).also { openSheet(it); save("halo-p2-phone-sheet-music", it.root, it.w, it.h) }
    }

    /** A made-up cover: a dusk sea in two lights, or a plain podcast tile. */
    private fun cover(night: Boolean): Bitmap {
        val s = 300
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (night) {
            p.shader = LinearGradient(0f, 0f, 0f, s.toFloat(), intArrayOf(0xff1d2350.toInt(), 0xff3a2a5c.toInt()), null, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, s.toFloat(), s.toFloat(), p)
            p.shader = RadialGradient(s * 0.6f, s * 0.42f, 80f, intArrayOf(0xfff7b58a.toInt(), 0xffe58ba3.toInt()), null, Shader.TileMode.CLAMP)
            c.drawCircle(s * 0.6f, s * 0.42f, 80f, p)
            p.shader = null; p.color = 0xff6aa8d8.toInt()
            c.drawRect(0f, s * 0.72f, s.toFloat(), s.toFloat(), p)
        } else {
            p.color = 0xff0f3b4a.toInt(); c.drawRect(0f, 0f, s.toFloat(), s.toFloat(), p)
            p.color = 0xfff2c14e.toInt(); c.drawCircle(s * 0.5f, s * 0.46f, 70f, p)
            p.color = 0xff0f3b4a.toInt(); c.drawCircle(s * 0.5f, s * 0.46f, 40f, p)
            p.color = 0xfff2c14e.toInt(); c.drawRect(s * 0.47f, s * 0.6f, s * 0.53f, s * 0.8f, p)
        }
        return b
    }

    /** A stand-in Home Assistant dashboard with no header (the kiosk hides it): tiles with made-up names. */
    internal class Dashboard(context: Context, private val dark: Boolean, private val colorful: Boolean) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val names = listOf(
            "Thermostat" to "21.5°", "Weather" to "18°", "Living room" to "On · 80 %", "Front door" to "Locked",
            "Kitchen" to "Off", "Garage" to "Closed", "Hallway" to "Clear", "Vacuum" to "Docked", "Washer" to "32 min left",
            "Bedroom blinds" to "Open · 60 %", "Porch light" to "Off", "Office fan" to "Off", "Garden" to "Watered 6:00",
            "Office" to "On · 45 %", "Solar now" to "2.4 kW", "Back door" to "Closed", "Dining" to "Off", "Side gate" to "Locked",
            "Bedroom fan" to "Low", "Stairs" to "Off", "Water heater" to "52 °C", "Driveway" to "Clear", "Hall" to "Off",
            "Living blinds" to "Closed", "Car charger" to "Idle", "Mower" to "Docked", "Patio" to "Off", "Den" to "Off",
        )

        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            c.drawColor(if (colorful) Color.rgb(10, 39, 54) else if (dark) Color.rgb(17, 18, 22) else Color.rgb(240, 241, 244))
            val cols = if (width > height) 4 else 2
            val gap = 10f; val th = 64f
            val cw = (width / d - gap * (cols + 1)) / cols
            var i = 0
            var y = gap
            while (y * d < height && i < names.size) {
                for (col in 0 until cols) {
                    if (i >= names.size) break
                    val x = gap + col * (cw + gap)
                    p.color = if (colorful) Color.rgb(22, 56 + i % 3 * 6, 71 + i % 4 * 4) else if (dark) Color.rgb(28, 29, 33) else Color.WHITE
                    c.drawRoundRect(x * d, y * d, (x + cw) * d, (y + th) * d, 12 * d, 12 * d, p)
                    val on = names[i].second.startsWith("On")
                    p.color = if (on) Color.rgb(250, 204, 21) else if (dark) Color.rgb(60, 62, 68) else Color.rgb(226, 228, 233)
                    c.drawCircle((x + 30) * d, (y + th / 2) * d, 18 * d, p)
                    p.color = if (dark) Color.rgb(232, 233, 236) else Color.rgb(24, 26, 30); p.textSize = 14 * d
                    c.drawText(names[i].first, (x + 58) * d, (y + 28) * d, p)
                    p.color = if (dark) Color.rgb(150, 154, 162) else Color.rgb(104, 108, 116); p.textSize = 12 * d
                    c.drawText(names[i].second, (x + 58) * d, (y + 46) * d, p)
                    i++
                }
                y += th + gap
            }
        }
    }
}
