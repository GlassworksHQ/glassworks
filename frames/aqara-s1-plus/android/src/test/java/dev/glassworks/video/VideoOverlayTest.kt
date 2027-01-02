package dev.glassworks.video

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import dev.glassworks.edge.EdgeLights
import dev.glassworks.frame.Input
import dev.glassworks.i18n.Language
import dev.glassworks.testing.EndsScreens
import dev.glassworks.timers.Anchor
import dev.glassworks.timers.BoardView
import dev.glassworks.timers.DockMath
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.halo.AudioHalo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.glassworks.ui.LightInPlace

/** The real overlay through a whole item: it draws each state, takes taps, and never re-enters itself (a stack overflow on a panel once). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class VideoOverlayTest {
    @get:Rule val light = LightInPlace()
    @get:Rule val screens = EndsScreens()
    private class Controls : VideoControls {
        var closed = 0; var toggled = 0; var retried = 0
        val seeks = ArrayList<String>(); var picked = 0f
        override fun pausePicture() {}
        override fun toggle() { toggled++ }
        override fun seekBy(deltaMs: Long) { seeks += "by $deltaMs" }
        override fun seekTo(ms: Long) { seeks += "to $ms" }
        override fun setSpeed(speed: Float) { picked = speed }
        override fun retry() { retried++ }
        override fun close() { closed++ }
        override fun positionMs() = 30_000L
        override fun bufferedMs() = 60_000L
    }

    private val item = VideoItem("https://example.com/a.mp4", "A clip")
    private val playing = VideoState(item, Phase.PLAYING, 1, durationMs = 120_000, seekable = true, videoWidth = 1280, videoHeight = 720)

    private fun draw(v: View) = v.draw(Canvas(Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)))

    private class Volume : VideoVolume {
        override var level = 0.5f
        override var muted = false
        override fun set(level: Float) { this.level = level }
        override fun mute(on: Boolean) { muted = on }
    }

    /** The texts one draw of [v] puts on the screen, and where. */
    private class Drawn(val text: String, val left: Float, val right: Float, val top: Float, val bottom: Float)
    private fun drawn(v: View): List<Drawn> {
        val out = ArrayList<Drawn>()
        v.draw(object : Canvas(Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)) {
            private fun add(text: String, x: Float, y: Float, paint: Paint) {
                @Suppress("DEPRECATION") val at = FloatArray(9).also { matrix.getValues(it) }
                val left = x + at[Matrix.MTRANS_X]
                val base = y + at[Matrix.MTRANS_Y]
                out += Drawn(text, left, left + paint.measureText(text), base + paint.ascent(), base + paint.descent())
            }
            override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                add(text, x, y, paint)
                super.drawText(text, x, y, paint)
            }
            // The lines of a StaticLayout.
            override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) {
                add(text.substring(start, end), x, y, paint)
                super.drawText(text, start, end, x, y, paint)
            }
        })
        return out
    }

    /** The player at [w] by [h] px on a screen reading animations as off. */
    private fun player(w: Int, h: Int, state: VideoState, controls: Controls = Controls(), volume: Volume = Volume(), set: VideoOverlay.() -> Unit = {}): VideoOverlay {
        val a = Mockup.activity()
        Settings.Global.putFloat(a.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val hub = VideoHub().apply { attach(controls) }
        val o = Mockup.show(VideoOverlay(a, hub))
        o.volume = volume
        o.set()
        o.update(state)
        Mockup.layout(o, w, h)
        draw(o)
        return o
    }

    private val sizes = listOf(640 to 320, 780 to 360, 360 to 640, 360 to 780, 480 to 480)
    private val languages = listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")

    @After fun english() {
        Language.reset()
        RuntimeEnvironment.setFontScale(1f)
    }

    /** The speed is as easy to hit as the buttons beside it, and its menu stays where it was. */
    @Test @Config(qualifiers = "w780dp-h360dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aNearMissOnTheSpeedOpensItsMenu() {
        Language.setProfile("de")
        for (off in listOf(-26f, 0f, 26f)) {
            val c = Controls()
            val o = player(780, 360, playing, c)
            val label = drawn(o).single { it.text == "1×" }
            tap(o, (label.left + label.right) / 2, 360 - 64 + off)
            val menu = drawn(o)
            val heading = menu.single { it.text == "GESCHWINDIGKEIT" }
            assertEquals("$off", 360f - 64 - 20 - 36 - 152 + 10, heading.top, 0.5f)
            val half = menu.single { it.text == "1.5×" }
            tap(o, (half.left + half.right) / 2, (half.top + half.bottom) / 2)
            assertEquals("$off", 1.5f, c.picked, 0f)
        }
    }

    /** An error says all of it on the screen, and both buttons hold their words: small screens, large text, every language. */
    @Test @Config(qualifiers = "w360dp-h780dp-port-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anErrorFitsItsWordsAndButtons() {
        val wrong = ArrayList<String>()
        for (scale in listOf(1f, 1.3f, 1.5f)) for (language in languages) for ((w, h) in sizes) {
            RuntimeEnvironment.setFontScale(scale)
            Language.setProfile(language)
            for (problem in listOf(VideoProblem.UNREACHABLE, VideoProblem.UNSUPPORTED, VideoProblem.DECODE)) {
                screens.end()
                val c = Controls()
                val o = player(w, h, playing.copy(phase = Phase.ERROR, problem = problem, errorDetail = "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"), c)
                val texts = drawn(o)
                val what = "$language at ${w}x$h, text $scale, $problem"
                for (t in texts) if (t.left < 0 || t.right > w || t.top < 0 || t.bottom > h)
                    wrong += "$what: “${t.text}” spans ${t.left}..${t.right} by ${t.top}..${t.bottom}"
                val said = texts.joinToString(" ") { it.text.trim() }
                if (VideoOverlay.ERROR_TITLE !in said) wrong += "$what: no whole heading in “$said”"
                for ((label, pressed) in listOf(VideoOverlay.TRY_AGAIN to { c.retried }, VideoOverlay.CLOSE to { c.closed })) {
                    val t = texts.firstOrNull { it.text == label }
                    if (t == null) { wrong += "$what: “$label” is cut"; continue }
                    tap(o, t.left - 8, (t.top + t.bottom) / 2)
                    tap(o, t.right + 8, (t.top + t.bottom) / 2)
                    if (pressed() != 2) wrong += "$what: “$label” is wider than its button"
                }
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    private fun nodes(o: VideoOverlay) = o.getChildAt(o.childCount - 2).accessibilityNodeProvider

    /** The controls a screen reader reaches now, by name. */
    private fun named(o: VideoOverlay): Map<String, Pair<Int, AccessibilityNodeInfo>> {
        draw(o)
        val p = nodes(o)!!
        return (0..200).mapNotNull { id -> p.createAccessibilityNodeInfo(id)?.let { it.contentDescription.toString() to (id to it) } }.toMap()
    }

    private fun AccessibilityNodeInfo.can(action: Int) = actionList.any { it.id == action }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aScreenReaderReachesEveryControlByName() {
        val c = Controls()
        val volume = Volume()
        var now = 10_000L
        val o = player(1280, 800, playing, c, volume) { this.now = { now } }
        val p = nodes(o)!!
        fun click(name: String) = assertTrue(name, p.performAction(named(o).getValue(name).first, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(setOf("Close", "Pause", "Back 10 seconds", "Forward 10 seconds", "Position, 0:30 of 2:00", "Speed, 1×", "Volume", "Close the controls"), named(o).keys)

        click("Pause"); assertEquals(1, c.toggled)
        click("Back 10 seconds"); click("Forward 10 seconds")
        assertEquals(listOf("by -10000", "by 10000"), c.seeks)
        click("Speed, 1×")
        assertTrue("the picked speed says so", named(o).getValue("Normal").second.isSelected)
        click("1.5×"); assertEquals(1.5f, c.picked, 0f)

        // Both sliders: their value, a step each way, and straight to a value.
        c.seeks.clear()
        val (rail, timeline) = named(o).getValue("Position, 0:30 of 2:00")
        assertEquals("android.widget.SeekBar", timeline.className)
        assertEquals(listOf(0f, 30f, 120f), timeline.rangeInfo.run { listOf(min, current, max) })
        assertTrue("it can be set to a value", timeline.actionList.any { it.id == android.R.id.accessibilityActionSetProgress })
        assertFalse("a slider isn't pressed", p.performAction(rail, AccessibilityNodeInfo.ACTION_CLICK, null))
        fun to(value: Float) = android.os.Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) }
        p.performAction(rail, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
        p.performAction(rail, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
        p.performAction(rail, android.R.id.accessibilityActionSetProgress, to(90f))
        assertEquals(listOf("by 10000", "by -10000", "to 90000"), c.seeks)

        click("Volume")
        draw(o)
        val slider = (0..200).first { p.createAccessibilityNodeInfo(it)?.let { n -> n.contentDescription == "Volume" && n.rangeInfo != null } == true }
        assertEquals(50f, p.createAccessibilityNodeInfo(slider)!!.rangeInfo.current, 0.01f)
        p.performAction(slider, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
        assertEquals(0.6f, volume.level, 0.001f)
        p.performAction(slider, android.R.id.accessibilityActionSetProgress, to(100f))
        assertEquals(1f, volume.level, 0.001f)
        assertFalse("nothing above the top", p.createAccessibilityNodeInfo(slider)!!.can(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
        click("Mute"); assertTrue(volume.muted)
        assertTrue("Unmute" in named(o))
        click("Close the controls") // the menu first, as a tap outside it does
        assertFalse("Unmute" in named(o))

        // The controls stay while it rests on one, go when it leaves, and come back from the picture.
        val (pause, _) = named(o).getValue("Pause")
        assertTrue(p.performAction(pause, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
        now += 60_000; Mockup.idle()
        Mockup.layout(o, 1280, 800)
        assertTrue("Pause" in named(o))
        assertTrue(p.performAction(pause, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null))
        now += 60_000; Mockup.idle()
        Mockup.layout(o, 1280, 800)
        assertEquals(setOf("Now playing: A clip. Open the controls"), named(o).keys)
        click("Now playing: A clip. Open the controls")
        click("Close"); assertEquals(1, c.closed)

        o.update(playing.copy(phase = Phase.ERROR, problem = VideoProblem.UNREACHABLE))
        assertEquals(setOf("Couldn't play this. The panel couldn't reach the link.", "Try again", "Close"), named(o).keys)
        click("Try again"); assertEquals(1, c.retried)
        o.update(playing.copy(hasVideo = false))
        assertEquals("audio has its own card", null, nodes(o))
        o.update(playing); o.input = Input.NONE
        assertEquals("no controls without touch", null, nodes(o))
    }

    /** TalkBack rests on Pause and the video closes, is replaced or steps aside: its place goes with that, not into the next one. */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aScreenReadersPlaceEndsWithTheVideo() {
        val ways = mapOf<String, (VideoOverlay, next: Int) -> Unit>(
            "closed" to { o, next -> o.update(VideoState(generation = next - 1)); o.update(playing.copy(generation = next)) },
            "replaced" to { o, next -> o.update(playing.copy(generation = next)) },
            "sound alone" to { o, _ -> o.update(playing.copy(hasVideo = false)); o.update(playing) },
            "aside" to { o, _ -> o.aside = true; o.aside = false },
        )
        for ((way, happens) in ways) {
            var now = 10_000L
            val o = player(1280, 800, playing) { this.now = { now } }
            val p = nodes(o)!!
            val pause = named(o).getValue("Pause").first
            assertTrue(p.performAction(pause, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
            happens(o, 2)
            Mockup.layout(o, 1280, 800)
            assertTrue("$way: it can rest there again", p.performAction(named(o).getValue("Pause").first, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
            happens(o, 3)
            now += 60_000; Mockup.idle()
            Mockup.layout(o, 1280, 800)
            assertFalse("$way: nothing holds the controls up", "Pause" in named(o))
        }
    }

    /** Resting on the picture, which is always there, doesn't keep the controls over it. A tap brings them back. */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aScreenReaderOnThePictureLetsTheControlsGo() {
        var now = 10_000L
        val o = player(1280, 800, playing) { this.now = { now } }
        val p = nodes(o)!!
        val picture = named(o).getValue("Close the controls").first
        assertTrue(p.performAction(picture, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
        now += 5_000; Mockup.idle()
        Mockup.layout(o, 1280, 800)
        assertEquals(setOf("Now playing: A clip. Open the controls"), named(o).keys)
        assertTrue(p.performAction(picture, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertTrue("Pause" in named(o))
    }

    /** What went wrong can be read, and isn't a button: to TalkBack or to a finger. */
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aScreenReaderReadsWhatWentWrong() {
        Language.setProfile("de")
        val c = Controls()
        val o = player(480, 480, playing.copy(phase = Phase.ERROR, problem = VideoProblem.REFUSED), c)
        val (id, words) = named(o).getValue("Wiedergabe nicht möglich. Der Server hat den Link abgelehnt.")
        assertFalse(words.isClickable || words.can(AccessibilityNodeInfo.ACTION_CLICK))
        val p = nodes(o)!!
        assertFalse(p.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertTrue(p.performAction(id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
        val at = Rect().also { @Suppress("DEPRECATION") words.getBoundsInParent(it) }
        tap(o, at.exactCenterX(), at.exactCenterY())
        assertEquals(0, c.retried + c.closed + c.toggled)
    }

    /** The names are the catalogs': nothing is left in English, and nothing is a key. */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun everyControlIsNamedInEveryLanguage() {
        val sayings = languages.associateWith { language ->
            Language.setProfile(language)
            val o = player(1280, 800, playing)
            named(o).keys.onEach { assertTrue("$language: “$it”", it.isNotBlank() && "ui." !in it && "video." !in it) }
        }
        for ((language, names) in sayings) {
            assertEquals("$language: $names", 8, names.size)
            if (language != "en") assertTrue("$language: $names", names.count { it in sayings.getValue("en") } <= 2) // "Pause", "Volume"
        }
    }

    private fun close(o: VideoOverlay) = Rect().also {
        @Suppress("DEPRECATION") named(o).getValue("Close").second.getBoundsInParent(it)
    }.let(::RectF)

    /** Close is never under the timers, which take its touches: wherever they sit, paused too, and it goes home after them. */
    @Test @Config(qualifiers = "w360dp-h780dp-port-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun closeKeepsOutFromUnderTheTimers() {
        val film = playing.copy(item = item.copy(title = "Along the north coast", subtitle = "A slow drive, filmed at dawn"))
        val wrong = ArrayList<String>()
        for (scale in listOf(1f, 1.5f)) for ((w, h) in sizes) for (phase in listOf(Phase.PAUSED, Phase.PLAYING)) {
            screens.end()
            RuntimeEnvironment.setFontScale(scale)
            val c = Controls()
            lateinit var edge: EdgeLights
            val o = player(w, h, film.copy(phase = phase), c) { edge = EdgeLights(context); lights = edge }
            val home = close(o)
            assertEquals(RectF(w - 80f, 20f, w - 24f, 76f), home)
            val compact = minOf(w, h) <= 340 || w <= 520 && h <= 520
            for (timers in listOf(200f to 52f, 300f to BoardView.heightDp(7, BoardView.rowsFor(7, h - if (compact) 24f else 36f)))) for (at in Anchor.entries) {
                val p = DockMath.slot(at, w.toFloat(), h.toFloat(), timers.first, timers.second, if (compact) 12f else 18f)
                val dock = RectF(p.x, p.y, p.x + timers.first, p.y + timers.second)
                edge.dockBounds = dock
                assertTrue("a move of the timers draws again", o.getChildAt(1).let { shadowOf(it).wasInvalidated() })
                draw(o)
                val close = close(o)
                val what = "${w}x$h, text $scale, $phase, timers $dock"
                if (RectF.intersects(close, dock)) wrong += "$what: Close at $close is under them"
                if (close.left < 0 || close.top < 0 || close.right > w || close.bottom > h - 108f) wrong += "$what: Close at $close"
                if (!RectF.intersects(home, dock) && close != home) wrong += "$what: Close left its corner for nothing"
                val before = c.closed
                tap(o, close.centerX(), close.centerY())
                if (c.closed != before + 1) wrong += "$what: a tap on Close at $close did something else"
                shadowOf(o.getChildAt(1)).clearWasInvalidated()
            }
            edge.dockBounds = null
            draw(o)
            assertEquals("back in its corner", home, close(o))
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** The whole volume slider is on the screen: a finger at its top sets 100, and at its bottom 0. */
    @Test @Config(qualifiers = "w640dp-h320dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theVolumeSliderFitsAShortScreen() {
        for (scale in listOf(1f, 1.3f, 1.5f)) for ((w, h) in sizes) {
            screens.end()
            RuntimeEnvironment.setFontScale(scale)
            val volume = Volume()
            val o = player(w, h, playing, volume = volume)
            tap(o, w - 64f, h - 64f)
            val value = drawn(o).single { it.text == "50" }
            val what = "${w}x$h, text $scale"
            assertTrue("$what: the value spans ${value.top}..${value.bottom}", value.top >= 12f && value.bottom < h - 120f)
            val x = (value.left + value.right) / 2
            val t = SystemClock.uptimeMillis()
            val railTop = value.top + 30f // the value's line, and the gap under it
            o.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, h - 120f - 80f, 0))
            o.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_MOVE, x, railTop, 0))
            assertEquals(what, 1f, volume.level, 0.001f)
            o.dispatchTouchEvent(MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_MOVE, x, h - 120f - 68f, 0))
            assertEquals(what, 0f, volume.level, 0.001f)
            o.dispatchTouchEvent(MotionEvent.obtain(t, t + 80, MotionEvent.ACTION_UP, x, h - 120f - 68f, 0))
        }
    }

    private fun tap(v: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0))
    }

    private val quiet = playing.copy(item = VideoRequest.parse(item.url, item.title, """{"controls":false}""", null))

    private fun picture(v: View): Bitmap {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        return b
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theDashboardGetsTheWholeTapUntilTheFirstPictureEvenIfThePlayerIsReady() {
        val a = Mockup.activity()
        val root = Mockup.show(FrameLayout(a))
        val events = mutableListOf<Int>()
        root.addView(View(a).apply {
            setBackgroundColor(Color.CYAN)
            setOnTouchListener { _, e -> events.add(e.actionMasked); true }
        })
        val o = VideoOverlay(a, VideoHub())
        root.addView(o)
        Mockup.layout(root)
        val dashboard = picture(root)
        for (phase in listOf(Phase.LOADING, Phase.PLAYING)) {
            o.update(quiet.copy(phase = phase))
            Mockup.layout(root)
            assertTrue(phase.name, dashboard.sameAs(picture(root)))
            assertFalse(o.back())
            events.clear()
            tap(root, 100f, 100f)
            assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), events)
        }
        (o.getChildAt(0) as VideoTexture).rendered()
        events.clear()
        tap(root, 100f, 100f)
        assertTrue(events.isEmpty())
        o.update(VideoState())
        assertTrue(dashboard.sameAs(picture(root)))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun quietVideoDrawsOnlyThePictureUntilAnErrorOnEitherKindOfFrame() {
        val o = Mockup.show(VideoOverlay(Mockup.activity(), VideoHub()))
        var now = 0L
        o.now = { now }
        val blank = Bitmap.createBitmap(Mockup.W, Mockup.H, Bitmap.Config.ARGB_8888)
        for (input in listOf(Input.TOUCH, Input.NONE)) {
            o.input = input
            o.update(quiet.copy(phase = Phase.LOADING))
            Mockup.layout(o)
            now += 1_000
            assertTrue("no start message", blank.sameAs(picture(o)))
            now += VideoOverlay.STILL_LOADING_MS
            assertTrue(blank.sameAs(picture(o)))
            val texture = o.getChildAt(0) as VideoTexture
            o.update(quiet)
            texture.rendered()
            val controls = o.getChildAt(1)
            for (state in listOf(quiet, quiet.copy(stalled = true), quiet.copy(phase = Phase.PAUSED), quiet)) {
                o.update(state)
                now += 1_000
                assertTrue("$input $state", blank.sameAs(picture(controls)))
            }
            now += VideoOverlay.INFO_MS
            assertTrue(blank.sameAs(picture(controls)))
            o.update(quiet.copy(generation = 2, live = true, seekable = false, durationMs = -1))
            (o.getChildAt(0) as VideoTexture).rendered()
            now += 1_000
            assertTrue(blank.sameAs(picture(controls)))
            val error = quiet.copy(generation = 2, phase = Phase.ERROR, problem = VideoProblem.UNREACHABLE)
            o.update(error)
            val message = picture(o)
            assertFalse(blank.sameAs(message))
            o.update(error.copy(item = item))
            assertTrue("the same error screen", message.sameAs(picture(o)))
            o.update(VideoState())
            assertEquals(View.GONE, o.visibility)
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tapRevealsCloseAndTheNextPlayHasItsOwnControls() {
        val a = Mockup.activity()
        Settings.Global.putFloat(a.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val c = Controls()
        val hub = VideoHub().apply { attach(c) }
        val o = Mockup.show(VideoOverlay(a, hub).apply {
            attachSurface = hub::surface
            detachSurface = hub::detachSurface
        })
        var now = 0L
        o.now = { now }
        o.update(quiet)
        Mockup.layout(o)
        assertFalse(o.back())
        (hub.surface as VideoTexture).rendered()
        val controls = o.getChildAt(1)
        val hidden = picture(controls)
        tap(o, 500f, 300f)
        assertFalse(hidden.sameAs(picture(controls)))
        now += 500
        val d = o.resources.displayMetrics.density
        tap(o, o.width - 52 * d, 48 * d)
        assertEquals(1, c.closed)
        tap(o, 500f, 300f)
        assertTrue(hidden.sameAs(picture(controls)))
        o.update(quiet.copy(generation = 2, phase = Phase.LOADING))
        Mockup.layout(o)
        assertFalse(o.back())
        assertTrue(hidden.sameAs(picture(controls)))
        val late = hub.surface as VideoTexture
        o.update(playing.copy(generation = 3))
        Mockup.layout(o)
        late.rendered()
        assertTrue(hub.surface is SurfaceView)
        assertFalse(hidden.sameAs(picture(controls)))
        tap(o, o.width - 52 * d, 48 * d)
        assertEquals(2, c.closed)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun losingTheTextureReturnsTheDashboardUntilTheNextFrameEvenPausedOrStalled() {
        val o = Mockup.show(VideoOverlay(Mockup.activity(), VideoHub()))
        val blank = Bitmap.createBitmap(Mockup.W, Mockup.H, Bitmap.Config.ARGB_8888)
        for (s in listOf(quiet, quiet.copy(phase = Phase.PAUSED), quiet.copy(stalled = true))) {
            o.update(s)
            Mockup.layout(o)
            val texture = o.getChildAt(0) as VideoTexture
            texture.rendered()
            tap(o, 500f, 300f)
            Mockup.idle()
            Mockup.layout(o)
            texture.lost()
            assertFalse(o.back())
            assertTrue(blank.sameAs(picture(o)))
            o.refresh()
            assertTrue(blank.sameAs(picture(o)))
            texture.rendered()
            assertTrue(o.back())
            assertTrue(blank.sameAs(picture(o.getChildAt(1))))
        }
    }

    /** A quiet video only plays on once its first picture is there: one that starts under a call must still get it. */
    @Test fun aQuietVideoThatStartsWhileItStandsAsideKeepsItsOutput() {
        val o = Mockup.show(VideoOverlay(Mockup.activity(), VideoHub()))
        o.aside = true
        o.update(quiet.copy(phase = Phase.LOADING))
        Mockup.layout(o)
        assertEquals("Android makes an output for a view that is there", View.VISIBLE, o.visibility)
        (o.getChildAt(0) as VideoTexture).rendered()
        o.update(quiet)
        assertEquals(0f, o.alpha, 0f)
        assertFalse(o.coversScreen || o.back())
        o.aside = false
        assertEquals(1f, o.alpha, 0f)
        assertTrue(o.coversScreen && (o.getChildAt(0) as VideoTexture).hasPicture)
    }

    @Test fun goesThroughAnItemAndBack() {
        val hub = VideoHub()
        val c = Controls()
        hub.attach(c)
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        var fit = VideoPrefs.FIT
        o.fit = { fit }
        for (s in listOf(
            playing.copy(phase = Phase.LOADING), playing, playing.copy(phase = Phase.PAUSED), playing.copy(live = true, durationMs = -1),
            playing.copy(phase = Phase.ERROR, error = "x", errorDetail = "y"), playing.copy(hasVideo = false), VideoState(generation = 1),
        )) {
            o.update(s)
            fit = if (fit == VideoPrefs.FIT) VideoPrefs.FILL else VideoPrefs.FIT // the shape changes while it plays
            Mockup.layout(o)
            Mockup.idle()
            draw(o)
        }
        assertEquals(View.GONE, o.visibility)
    }

    /**
     * #2800: a SurfaceView marks its window for transparent-region walks as soon as it attaches, hidden or not, and
     * Android never takes that back. Until something plays, the overlay has none.
     */
    @Test fun noSurfaceUntilSomethingPlays() {
        val hub = VideoHub()
        hub.attach(Controls())
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub).apply {
            attachSurface = hub::surface // as VideoWiring wires it
            detachSurface = hub::detachSurface
        })
        fun surfaces() = (0 until o.childCount).map(o::getChildAt).filterIsInstance<SurfaceView>()
        o.update(VideoState(generation = 1))
        Mockup.layout(o)
        assertTrue("idle: no surface", surfaces().isEmpty())
        assertEquals(null, hub.surface)

        o.update(playing)
        Mockup.layout(o)
        val sv = surfaces().single()
        assertTrue("under the controls and the halo", o.getChildAt(0) === sv)
        assertTrue("the engine draws into it", hub.surface === sv)
        assertEquals(View.VISIBLE, sv.visibility)
        assertTrue("laid out where the picture goes", sv.width > 0 && sv.height > 0)

        o.update(VideoState(generation = 2))
        assertTrue("kept for the next item, hidden", surfaces().single() === sv && sv.visibility == View.GONE)
        o.update(playing.copy(generation = 3))
        assertTrue("the same surface again", surfaces().single() === sv && hub.surface === sv)
        o.release()
        assertEquals(null, hub.surface)
    }

    /** #2800: an audio-only link (the halo) or one that fails before any picture shows makes no surface either. */
    @Test fun noSurfaceForAudioOrAnEarlyError() {
        val hub = VideoHub()
        hub.attach(Controls())
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub).apply {
            attachSurface = hub::surface
            detachSurface = hub::detachSurface
        })
        fun surfaces() = (0 until o.childCount).map(o::getChildAt).filterIsInstance<SurfaceView>()
        o.update(playing.copy(hasVideo = false))
        Mockup.layout(o)
        assertTrue("audio: no surface", surfaces().isEmpty())
        assertEquals(null, hub.surface)

        o.update(playing.copy(generation = 2, phase = Phase.ERROR, error = "x"))
        Mockup.layout(o)
        assertTrue("failed before a picture: no surface", surfaces().isEmpty())

        o.update(playing.copy(generation = 3))
        Mockup.layout(o)
        val sv = surfaces().single()
        assertTrue("a picture: the engine draws into it", hub.surface === sv && sv.visibility == View.VISIBLE)
        o.update(playing.copy(generation = 4, hasVideo = false))
        assertTrue("kept, hidden, for audio after a picture", surfaces().single() === sv && sv.visibility == View.GONE)
        o.release()
        assertEquals(null, hub.surface)
    }

    @Test fun aPhoneHeldUprightGetsADockThatFits() {
        val hub = VideoHub()
        hub.attach(Controls())
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.update(playing)
        val d = o.resources.displayMetrics.density
        Mockup.layout(o, (360 * d).toInt(), (740 * d).toInt())
        draw(o) // no overlap math to go negative, and the timeline still draws
    }

    @Test fun aSwipeThatEndsOnCloseDoesntClose() {
        val hub = VideoHub()
        val c = Controls()
        hub.attach(c)
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.update(playing)
        Mockup.layout(o)
        val controls = o.getChildAt(1)
        draw(controls)
        val d = o.resources.displayMetrics.density
        val t = SystemClock.uptimeMillis()
        controls.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, o.width / 2f, o.height / 2f, 0))
        controls.dispatchTouchEvent(MotionEvent.obtain(t, t + 200, MotionEvent.ACTION_UP, o.width - 52 * d, 48 * d, 0))
        assertEquals(0, c.closed)
    }

    /** The second tap lands on the timeline the first one brought up: still ten seconds, not another part of the film. */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aDoubleTapOnTheTimelineSkipsTenSecondsAndADragStillScrubs() {
        fun hidden(c: Controls, clock: () -> Long): VideoOverlay {
            val o = player(1280, 800, playing, c) { now = clock }
            tap(o, 640f, 300f) // hides the controls
            draw(o)
            return o
        }
        fun touch(o: View, action: Int, x: Float) {
            val t = SystemClock.uptimeMillis()
            o.dispatchTouchEvent(MotionEvent.obtain(t, t, action, x, 736f, 0))
        }
        for ((x, skip) in listOf(902f to 10_000L, 420f to -10_000L)) for (held in listOf(40L, 200L)) {
            val c = Controls()
            var now = 10_000L
            val o = hidden(c) { now }
            now += 1_000
            tap(o, x, 736f)
            draw(o)
            now += 180
            touch(o, MotionEvent.ACTION_DOWN, x)
            now += held
            touch(o, MotionEvent.ACTION_MOVE, x + 2)
            touch(o, MotionEvent.ACTION_UP, x + 2)
            assertEquals(listOf("by $skip"), c.seeks)
        }
        // A drag right after the controls appear, and a tap on the timeline once they've been there a while.
        val c = Controls()
        var now = 10_000L
        val o = hidden(c) { now }
        now += 1_000
        tap(o, 902f, 736f)
        draw(o)
        now += 100
        touch(o, MotionEvent.ACTION_DOWN, 902f)
        touch(o, MotionEvent.ACTION_MOVE, 800f)
        touch(o, MotionEvent.ACTION_MOVE, 700f)
        touch(o, MotionEvent.ACTION_UP, 700f)
        now += 1_000
        draw(o)
        tap(o, 902f, 736f)
        assertEquals("${c.seeks}", 2, c.seeks.size)
        val (dragged, tapped) = c.seeks.map { it.removePrefix("to ").toLong() }
        assertTrue("$dragged then $tapped", dragged in 60_000L..70_000L && tapped in 93_000L..103_000L)
    }

    /** The second tap of a double tap, held on the timeline past the time the controls stay, and then dragged: from where it is. */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aHeldSecondTapDragsFromWhereItIs() {
        fun touch(o: View, action: Int, x: Float) {
            val t = SystemClock.uptimeMillis()
            o.dispatchTouchEvent(MotionEvent.obtain(t, t, action, x, 736f, 0))
        }
        for (ends in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            val c = Controls()
            var now = 10_000L
            val o = player(1280, 800, playing, c) { this.now = { now } }
            tap(o, 640f, 300f) // hides the controls
            draw(o)
            now += 1_000
            tap(o, 902f, 736f)
            draw(o)
            now += 180
            touch(o, MotionEvent.ACTION_DOWN, 902f)
            repeat(3) { now += 2_000; Mockup.idle(); Mockup.layout(o, 1280, 800); draw(o) }
            assertTrue("the controls stay under the finger", "Pause" in named(o))
            if (ends == MotionEvent.ACTION_UP) {
                touch(o, MotionEvent.ACTION_MOVE, 880f)
                touch(o, MotionEvent.ACTION_UP, 880f)
                val at = c.seeks.single().removePrefix("to ").toLong()
                assertTrue("$at", at in 90_000L..100_000L)
            } else {
                touch(o, MotionEvent.ACTION_CANCEL, 902f)
                now += 5_000; Mockup.idle(); Mockup.layout(o, 1280, 800)
                assertFalse("let go of, they leave", "Pause" in named(o))
            }
        }
    }

    /** Timers that come up between a finger's down and up move Close. The tap is still for what was under the finger. */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aTapIsForWhatTheFingerCameDownOn() {
        fun touch(o: View, action: Int, x: Float, y: Float) {
            val t = SystemClock.uptimeMillis()
            o.dispatchTouchEvent(MotionEvent.obtain(t, t, action, x, y, 0))
        }
        val board = RectF(962f, 18f, 1262f, 372f)
        val c = Controls()
        lateinit var edge: EdgeLights
        val o = player(1280, 800, playing, c) { edge = EdgeLights(context); lights = edge }
        val home = close(o)
        touch(o, MotionEvent.ACTION_DOWN, home.centerX(), home.centerY())
        edge.dockBounds = board
        val moved = close(o)
        assertFalse(RectF.intersects(home, moved))
        touch(o, MotionEvent.ACTION_UP, home.centerX(), home.centerY())
        assertEquals("Close was pressed", 1, c.closed)

        edge.dockBounds = null
        draw(o)
        touch(o, MotionEvent.ACTION_DOWN, moved.centerX(), moved.centerY())
        edge.dockBounds = board
        draw(o)
        touch(o, MotionEvent.ACTION_UP, moved.centerX(), moved.centerY())
        assertEquals("the picture was", 1, c.closed)
        assertFalse("which puts the controls away", "Close" in named(o))

        // Another video starts under the finger: what it was for is gone.
        tap(o, 300f, 300f)
        touch(o, MotionEvent.ACTION_DOWN, moved.centerX(), moved.centerY())
        o.update(playing.copy(generation = 2))
        draw(o)
        touch(o, MotionEvent.ACTION_UP, moved.centerX(), moved.centerY())
        assertEquals(1, c.closed)
        assertTrue("its controls stay", "Close" in named(o))
    }

    /** Opens the halo's sheet with a tap on its tab, and draws it, so its buttons have their places. */
    private fun openSheet(o: VideoOverlay) {
        val d = o.resources.displayMetrics.density
        o.halo.motion = { false }
        Mockup.layout(o); draw(o)
        tap(o, o.halo.tabCenterX(), o.height - 36 * d)
        draw(o)
    }

    @Test fun theHaloRetriesAFailedLinkAndPausesWhileItLoads() {
        val hub = VideoHub()
        val c = Controls()
        hub.attach(c)
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.update(playing.copy(hasVideo = false, phase = Phase.ERROR, error = "x"))
        openSheet(o)
        val play = o.halo.rect(AudioHalo.Part.PLAY)!!
        tap(o, play.centerX(), play.centerY())
        assertEquals("Try again from the sheet", 1, c.retried)
        o.update(playing.copy(hasVideo = false, generation = 2, phase = Phase.LOADING))
        Mockup.layout(o); draw(o)
        val pause = o.halo.rect(AudioHalo.Part.PLAY)!!
        tap(o, pause.centerX(), pause.centerY())
        assertEquals("Pause while it loads", 1, c.toggled)
    }

    private fun liveAudio(controls: Controls): VideoOverlay {
        val hub = VideoHub().apply { attach(controls) }
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.halo.motion = { false }
        o.update(playing.copy(hasVideo = false, live = true, durationMs = -1, seekable = false))
        Mockup.layout(o)
        return o
    }

    @Test fun swipingALiveStreamAlwaysLeavesAHandleToStopIt() {
        val c = Controls()
        val o = liveAudio(c)
        val d = o.resources.displayMetrics.density
        repeat(2) {
            val hit = o.halo.rect(AudioHalo.Part.OPEN)!!
            val t = SystemClock.uptimeMillis()
            o.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, hit.centerX(), hit.centerY(), 0))
            o.dispatchTouchEvent(MotionEvent.obtain(t, t + 100, MotionEvent.ACTION_UP, hit.centerX(), hit.centerY() + 22 * d, 0))
            assertFalse(o.halo.peeking)
            assertEquals(View.VISIBLE, o.visibility)
            assertEquals(44 * d, o.halo.rect(AudioHalo.Part.OPEN)!!.height(), 0.5f)
        }
        assertEquals(0, c.closed)
        openSheet(o)
        val close = o.halo.rect(AudioHalo.Part.CLOSE)!!
        tap(o, close.centerX(), close.centerY())
        assertEquals(1, c.closed)
    }

    @Test fun talkBackCanDismissTheAudioPillButNeverItsHandle() {
        val c = Controls()
        val o = liveAudio(c)
        val p = o.halo.accessibilityNodeProvider!!
        val open = AudioHalo.Part.OPEN.ordinal
        assertTrue(p.createAccessibilityNodeInfo(open)!!.isDismissable)
        assertTrue(p.performAction(open, AccessibilityNodeInfo.ACTION_DISMISS, null))
        assertEquals(View.VISIBLE, o.visibility)
        val handle = p.createAccessibilityNodeInfo(open)!!
        assertFalse(handle.isDismissable)
        assertFalse(handle.actionList.any { it.id == AccessibilityNodeInfo.ACTION_DISMISS })
        assertFalse(p.performAction(open, AccessibilityNodeInfo.ACTION_DISMISS, null))
        assertEquals(0, c.closed)
        assertTrue(p.performAction(open, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertTrue(p.performAction(AudioHalo.Part.CLOSE.ordinal, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(1, c.closed)
    }

    @Test fun theHaloLetsTouchesOutsideItsTabThrough() {
        val hub = VideoHub()
        hub.attach(Controls())
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.update(playing.copy(hasVideo = false))
        Mockup.layout(o)
        draw(o)
        val d = o.resources.displayMetrics.density
        val t = SystemClock.uptimeMillis()
        assertFalse("the dashboard takes a touch away from the tab", o.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 50f, 50f, 0)))
        assertFalse("and in the corner where the card was", o.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, o.width - 60f, o.height - 60f, 0)))
        assertTrue("the tab takes its own", o.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, o.halo.tabCenterX(), o.height - 36 * d, 0)))
    }

    @Test fun theLayerRisesForTheHaloAndItsSheet() {
        val hub = VideoHub()
        hub.attach(Controls())
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        val d = o.resources.displayMetrics.density
        o.update(playing)
        assertEquals("full screen: under the edge light and the timers", 10f, o.elevation / d, 0.01f)
        o.update(playing.copy(hasVideo = false))
        assertEquals("audio: over the edge light, under the timers", 11.5f, o.elevation / d, 0.01f)
        openSheet(o)
        assertEquals("the open sheet: over the timer pills", 13f, o.elevation / d, 0.01f)
        assertTrue(o.back())
        assertEquals(11.5f, o.elevation / d, 0.01f)
    }

    @Test fun aQuickSecondTapOnHiddenControlsIsADoubleTapNotClose() {
        val hub = VideoHub()
        val c = Controls()
        hub.attach(c)
        val o = Mockup.show(VideoOverlay(Mockup.activity(), hub))
        o.update(playing)
        Mockup.layout(o)
        val controls = o.getChildAt(1)
        draw(controls)
        tap(controls, o.width / 2f, o.height / 2f) // hides the controls
        draw(controls)
        val d = o.resources.displayMetrics.density
        val close = Pair(o.width - 52 * d, 48 * d)
        tap(controls, close.first, close.second) // shows them
        draw(controls)
        tap(controls, close.first, close.second) // right away, where Close now is
        assertEquals("Close not pressed by a double tap", 0, c.closed)
    }
}
