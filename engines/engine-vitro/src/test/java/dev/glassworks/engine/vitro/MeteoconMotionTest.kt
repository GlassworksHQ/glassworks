/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.ClockWeatherCardModel
import dev.glassworks.engine.vitro.cards.MeteoconMotion
import dev.glassworks.engine.vitro.cards.MeteoconSvg
import dev.glassworks.engine.vitro.cards.MeteoconView
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.SlowTicker
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** clock-weather-card's animated icons (#3368): where each part stands at a moment, and when an icon asks for frames. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // PathInterpolator's real curve, and real pictures
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class MeteoconMotionTest {
    private val scale = AnimatorScale.reader
    private val panel = MeteoconView.panel

    /** An earlier test's last touch stands on a clock that starts over for each test: ahead of this one's, nobody goes away in time (#4082). */
    @Before fun somebodyIsThere() = Attention.here()

    @After fun restore() {
        AnimatorScale.reader = scale
        MeteoconView.panel = panel
    }

    private fun motion(tag: String, vararg a: Pair<String, String>) = MeteoconMotion.of(tag, mapOf(*a))!!

    @Test
    fun eachMotionStandsWhereABrowserHasIt() {
        // The values tools/vitro-parity/svg_still.py gives; its pictures match Chromium's own (`setCurrentTime`).
        val cloud = motion("animateTransform", "type" to "translate", "calcMode" to "spline", "dur" to "3s", "keySplines" to ".42 0 .58 1; .42 0 .58 1", "values" to "0 0;0 -3;0 0")
        for ((ms, y) in listOf(0L to 0f, 300L to -0.245f, 1200L to -2.755f, 2400L to -0.9957f)) assertArrayEquals("$ms", floatArrayOf(0f, y), cloud.at(ms, FloatArray(2)), 0.01f)
        val drop = motion("animateTransform", "type" to "translate", "begin" to "-0.6s", "calcMode" to "spline", "dur" to "1s", "keySplines" to ".42 0 1 1", "values" to "0 0;0 20")
        for ((ms, y) in listOf(0L to 8.5824f, 300L to 16.7886f, 1200L to 13.8327f)) assertArrayEquals("$ms", floatArrayOf(0f, y), drop.at(ms, FloatArray(2)), 0.05f)
        val fade = motion("animate", "attributeName" to "opacity", "begin" to "-0.6s", "dur" to "1s", "keyTimes" to "0;0.15;0.85;1", "values" to "0;1;1;0")
        for ((ms, a) in listOf(0L to 1f, 300L to 0.6667f, 1200L to 1f, 2400L to 0f)) assertArrayEquals("$ms", floatArrayOf(a), fade.at(ms, FloatArray(1)), 0.001f)
        val rays = motion("animateTransform", "type" to "rotate", "dur" to "6s", "values" to "0 39.0 51.0;360 39.0 51.0")
        assertArrayEquals(floatArrayOf(72f, 39f, 51f), rays.at(1200L, FloatArray(3)), 0.01f)
        assertNull("one Vitro doesn't know", MeteoconMotion.of("animate", mapOf("attributeName" to "r", "dur" to "1s", "values" to "1;2")))
    }

    @Test
    fun everyIconMovesButTheOneForNoWeather() {
        for (type in listOf("fill", "flat", "line", "monochrome")) for (name in ICONS) assertEquals("$type/$name", name != "not-available", MeteoconSvg.icon(type, name)!!.moves)
    }

    /** The hail's third stone was gone at 300 ms, the moment the icons stood at before (#3615). */
    @Test
    fun everyPartOfEveryIconShowsWhereItStands() {
        val icons = listOf("fill", "flat", "line", "monochrome").flatMap { type -> ICONS.map { name -> "$type/$name" to MeteoconSvg.icon(type, name)!! } }
        for ((name, svg) in icons) assertTrue("$name: ${svg.faintest(MeteoconView.STILL_MS)}", svg.faintest(MeteoconView.STILL_MS) > 0.6f)
        assertTrue("some parts do fade", icons.any { (_, svg) -> svg.faintest(300L) < 0.01f })
    }

    /** The list's icons are made again as the temperature changes: one made with nobody there doesn't move first. */
    @Test
    fun anIconMadeWithNobodyThereRestsAtOnce() {
        AnimatorScale.reader = { 1f }
        Attention.here()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Attention.AWAY_MS + 1_000))
        val (_, icon) = shown()
        icon.set("line", "rain", animated = true)
        assertFalse(icon.drawn())
        Attention.here()
        assertTrue("until somebody is back", icon.drawn())
    }

    @Test
    fun aFrameWithNothingMovedIsTheStillIcon() {
        // Until its rays turn, the sun is the still set's: drawn from its cut parts as from the whole.
        val svg = MeteoconSvg.icon("fill", "clear-day")!!
        fun picture(draw: (Canvas) -> Unit) = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { draw(Canvas(it).apply { drawColor(Color.WHITE) }) }
        val still = picture { svg.draw(it, 96f, 96f) }
        val film = svg.film(96f, 96f, 0.01f)
        fun off(b: Bitmap) = (0 until 96 * 96).count { i -> val p = still.getPixel(i % 96, i / 96); val q = b.getPixel(i % 96, i / 96); kotlin.math.abs(Color.blue(p) - Color.blue(q)) > 60 }
        assertTrue("${off(picture { film.draw(it, 0L) })} px", off(picture { film.draw(it, 0L) }) < 12)
        assertTrue("turned", off(picture { film.draw(it, 375L) }) > 100)
    }

    private fun shown(besideHeader: Boolean = false, paused: () -> Boolean = { false }): Pair<FrameLayout, MeteoconView> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val icon = MeteoconView(activity, besideHeader, paused)
        val root = FrameLayout(activity).apply { addView(icon, FrameLayout.LayoutParams(40, 40)) }
        activity.setContentView(root)
        root.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 200, 200)
        return root to icon
    }

    private fun MeteoconView.drawn(): Boolean { draw(Canvas(Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888))); return running }

    @Test
    fun onlyAnIconSomeoneSeesMovingAsksForFrames() {
        AnimatorScale.reader = { 1f }
        var paused = false
        val (root, icon) = shown { paused }
        icon.set("line", "rain")
        assertFalse("a still icon", icon.drawn())
        icon.set("line", "not-available", animated = true)
        assertFalse("an icon with nothing that moves", icon.drawn())
        icon.set("line", "rain", animated = true)
        assertTrue(icon.drawn())
        paused = true
        assertFalse("its card is paused", icon.drawn())
        paused = false
        assertTrue(icon.drawn())
        AnimatorScale.reader = { 0f }
        icon.start()
        assertFalse("Android's animations are off", icon.drawn())
        AnimatorScale.reader = { 1f }
        icon.start()
        assertTrue(icon.drawn())
        root.removeView(icon)
        assertFalse("off the screen", icon.running)
    }

    /** On a 2 GB panel only the header's icon moves; the strip's and the list's stand on the frame that shows all of them. */
    @Test
    fun aPanelWithLittleMemoryMovesOnlyTheHeadersIcon() {
        AnimatorScale.reader = { 1f }
        val config = org.json.JSONObject("{sections:{header:{animated_icons:false},forecast_strip:{animated_icons:true}}}")
        for (layers in LayerPool.CardLayers.entries) {
            MeteoconView.panel = { layers }
            val all = layers == LayerPool.CardLayers.ALL
            for (beside in listOf(false, true)) {
                val (_, icon) = shown(beside)
                icon.set("line", "rain", animated = true)
                assertEquals("$layers, beside the header $beside", !beside || all, icon.drawn())
                val picture = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).also { icon.draw(Canvas(it)) }
                assertTrue("it's there all the same", (0 until 1600).count { Color.alpha(picture.getPixel(it % 40, it / 40)) > 100 } > 50)
            }
            assertEquals("a card with moving icons in its strip alone", all, ClockWeatherCardModel.moves(config, all))
            assertTrue("the header's moves unless told not to", ClockWeatherCardModel.moves(org.json.JSONObject(), all))
        }
    }

    @Test
    fun withNobodyThereItRestsOnAWholeFrameAndGoesOnWithATouch() {
        AnimatorScale.reader = { 1f }
        val (_, icon) = shown()
        icon.set("line", "rain", animated = true)
        assertTrue(icon.drawn())
        // Draws it every 50 ms, as the ticker does, until it rests.
        fun untilItRests(most: Long): Long? = (50..most step 50).firstOrNull { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); !icon.drawn() }
        assertNull("somebody was there within the minute", untilItRests(Attention.AWAY_MS - 5_000))
        assertTrue("then it stands within its turn of 6 s", untilItRests(12_000) != null)
        fun picture() = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).also { icon.draw(Canvas(it)) }
        val resting = picture()
        AnimatorScale.reader = { 0f }
        icon.start()
        val still = picture()
        val off = (0 until 1600).count { i -> kotlin.math.abs(Color.alpha(resting.getPixel(i % 40, i / 40)) - Color.alpha(still.getPixel(i % 40, i / 40))) > 90 }
        assertTrue("on the frame that shows every drop: $off px off", off < 60)
        AnimatorScale.reader = { 1f }
        icon.start()
        assertFalse("nobody is back yet", icon.drawn() && Attention.away())
        Attention.here()
        assertTrue(icon.drawn())
    }

    @Test
    fun whatMovesMovesInTheSameFrame() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val drawn = ArrayList<Pair<Int, Long>>()
        val views = List(3) { i -> object : View(activity) { override fun invalidate() { super.invalidate(); drawn += i to SystemClock.uptimeMillis() } } }
        drawn.clear()
        for (v in views) { SlowTicker.next(v); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9)) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertEquals("each once", listOf(0, 1, 2), drawn.map { it.first })
        assertEquals("at one moment", 1, drawn.map { it.second }.toSet().size)
        SlowTicker.next(views[0]); SlowTicker.drop(views[0]); drawn.clear()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertEquals("one that stopped asks for none", emptyList<Pair<Int, Long>>(), drawn)
    }

    /** A tick can come late (a busy main thread): what's drawn again before it has come is still on that one. */
    @Test
    fun aRedrawWhileTheTickIsLateStartsNoSecondClock() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var frames = 0
        val icon = object : View(activity) {
            override fun invalidate() {
                super.invalidate()
                frames++
                SlowTicker.next(this)
            }
        }
        for (late in 1..3) {
            SlowTicker.next(icon)
            shadowOf(Looper.getMainLooper()).pause()
            SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 3 * SlowTicker.FRAME_MS)
            SlowTicker.next(icon)
        }
        frames = 0
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20 * SlowTicker.FRAME_MS))
        assertTrue("$frames frames in the time of 20", frames in 19..21)
        SlowTicker.drop(icon)
    }

    @Test
    fun maskedAnimatedIconsCompositeCleanlyAcrossFrames() {
        for (name in listOf("rain", "snow", "sleet", "hail", "thunderstorms-day-rain", "partly-cloudy-day", "fog-day", "extreme-rain")) {
            val svg = MeteoconSvg.icon("line", name)!!
            val film = svg.film(96f, 96f, 0.5f)
            fun frame(ms: Long) = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { film.draw(Canvas(it), ms) }
            val a = frame(0L)
            val b = frame(400L)
            val nonEmpty = (0 until 96 * 96).count { i -> Color.alpha(a.getPixel(i % 96, i / 96)) > 60 }
            val changed = (0 until 96 * 96).count { i -> a.getPixel(i % 96, i / 96) != b.getPixel(i % 96, i / 96) }
            assertTrue("$name renders visible pixels ($nonEmpty)", nonEmpty > 200)
            assertTrue("$name animates across frames ($changed)", changed > 20)
        }
    }

    /** What lets an icon share one scratch bitmap between its frames' parts ([MeteoconFilm]). */
    @Test
    fun anIconHasOneMaskedPartAtMost() {
        val masks = Regex("""\smask="url""")
        val text = MeteoconSvg::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/meteocons.txt")!!.use { it.readBytes().toString(Charsets.UTF_8) }
        val counts = text.split("#meteocon ").filter { it.isNotBlank() }.associate { it.substringBefore('\n').trim() to masks.findAll(it).count() }
        assertEquals(88, counts.size)
        assertEquals(37, counts.values.count { it == 1 })
        assertEquals(emptyMap<String, Int>(), counts.filterValues { it > 1 })
    }

    /** The header's icon starts between two px: the sun behind the cloud is masked, and lies where the unmasked parts do. */
    @Test
    fun aMaskedPartKeepsItsPlaceBetweenTwoPx() {
        val film = MeteoconSvg.icon("line", "partly-cloudy-day")!!.film(96f, 96f, 0.5f)
        // The middle of the orange px: the cloud's are bluer than they're red.
        fun sunAt(x: Float): Float {
            val b = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            film.draw(Canvas(b).apply { drawColor(Color.BLACK); translate(x, 1f) }, 0L)
            var sum = 0f
            var at = 0f
            for (i in 0 until 100 * 100) b.getPixel(i % 100, i / 100).let { p -> maxOf(0, Color.red(p) - Color.blue(p)).let { w -> sum += w; at += w * (i % 100) } }
            return at / sum
        }
        val whole = sunAt(1f)
        for (part in listOf(0.25f, 0.4f, 0.5f, 0.6f, 0.75f)) assertEquals("$part px on", part, sunAt(1f + part) - whole, 0.1f)
    }

    private companion object {
        val ICONS = listOf("clear-day", "clear-night", "cloudy", "extreme-rain", "fog-day", "fog-night", "hail", "not-available", "partly-cloudy-day", "partly-cloudy-night", "rain",
            "sleet", "snow", "sunrise", "sunset", "thunderstorms-day-rain", "thunderstorms-day", "thunderstorms-night-rain", "thunderstorms-night", "weather-alert", "wind-alert", "wind")
    }
}
