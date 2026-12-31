/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import dev.glassworks.testing.FreshFrames
import dev.glassworks.ui.LineIcon
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.SetupLight
import dev.glassworks.ui.Uplight
import java.time.Duration
import kotlin.math.cos
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** What setup's stack does with what the panel has: it holds things up, lays them down lit, and nothing on it jumps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupStageTest {
    @get:Rule val frames = FreshFrames()

    private val bakeOn = Uplight.bakeOn
    /**
     * On its own thread the light now and then ended the test run, in Robolectric's native code. And the light under what's held up came
     * by a real thread's time, not the test's clock: a picture taken before it was there didn't match one taken after.
     */
    @Before fun lightInPlace() { Uplight.bakeOn = { it.run() }; stage.inPlace = true }
    @After fun lightAsItWas() { Uplight.bakeOn = bakeOn }

    private val a: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val stage = SetupStage(a).also { a.setContentView(it, ViewGroup.LayoutParams(-1, -1)); it.measure(exactly(960), exactly(480)); it.layout(0, 0, 960, 480) }
    private val code = SetupStage.Held.Code(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))

    /** A frame every 16 ms of the test's clock; else Robolectric plays a whole animation as soon as the looper runs. */
    @Before fun frames() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun reset() {
        Settings.Global.putFloat(a.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        ShadowChoreographer.setPaused(false)
        SetupLight.now = SetupLight.BRAND
    }

    /** [ms] go by, a frame at a time. */
    private fun pass(ms: Long) = repeat((ms / 16).toInt() + 1) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun exactly(v: Int) = View.MeasureSpec.makeMeasureSpec(v, View.MeasureSpec.EXACTLY)

    private fun picture() = Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888).also { b -> Canvas(b).let { it.drawColor(0xFF0A0B0F.toInt()); stage.draw(it) } }

    /** The first row with something of the stack in it. */
    private fun topOf(b: Bitmap): Int {
        val row = IntArray(b.width)
        return (0 until b.height).first { y -> b.getPixels(row, 0, b.width, 0, y, b.width, 1); row.any { Color.green(it) > 0x30 } }
    }

    private fun light(b: Bitmap, x: Int, y: Int, w: Int, h: Int): Float {
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, x, y, w, h)
        return px.sumOf { (Color.red(it) + Color.green(it) + Color.blue(it)).toLong() } / (3f * w * h)
    }

    /** The most any of [frames] pictures, 16 ms apart, is brighter or darker than the one before, over the stack. */
    private fun step(frames: Int): Float {
        var was = light(picture(), 96, 120, 280, 260)
        var most = 0f
        repeat(frames) { stage.previewAfter(16f); val now = light(picture(), 96, 120, 280, 260); most = maxOf(most, kotlin.math.abs(now - was)); was = now }
        return most
    }

    /** As Glassworks Pocket has it: its words say where there's room, and a step alone never moves it. */
    @Test fun whoeverShowsItCanPutItAnywhere() {
        fun at() = stage.now.run { listOf(left, top, unit) }
        stage.stand(PlateStack.Place(20f, 30f, 1.5f), there = true, ms = 0f)
        stage.show(SetupStage.Scene(seeks = true))
        assertEquals(listOf(20f, 30f, 1.5f), at())
        pass(400)
        assertTrue("rings go out", stage.ringsOut > 0)
        stage.show(SetupStage.Scene(plates = 1))
        pass(1_500)
        assertEquals("it stays", listOf(20f, 30f, 1.5f), at())
        assertEquals(1f, stage.litNow(0), 0f)
        stage.stand(PlateStack.Place(200f, 90f, 1f), there = true, ms = 900f)
        pass(300)
        assertTrue("on its way: ${at()}", at()[0] > 20f && at()[2] < 1.5f)
        pass(1_000)
        assertEquals(listOf(200f, 90f, 1f), at())
        assertFalse(stage.running)
        // The same size elsewhere: the plates themselves go there, with everything else, and don't jump.
        stage.can = SetupMove.QUIET // only the plates, no soft light around them
        val from = topOf(picture())
        stage.stand(PlateStack.Place(200f, 150f, 1f), there = true, ms = 900f)
        repeat(6) {
            pass(128)
            val top = topOf(picture())
            assertEquals("the plates are where the camera is", from + stage.now.top - 90f, top.toFloat(), 1f)
            if (it == 0) assertTrue("neither here nor there yet: $top", top in from + 5..from + 55)
        }
        pass(1_000)
        assertEquals(from + 60, topOf(picture()))
        stage.stand(PlateStack.Place(200f, 150f, 1f), there = false, ms = 0f)
        assertEquals("no room for it", 0f, stage.glassUp, 0f)
    }

    @Test fun theCodeLiesDownAsYourPlate() {
        stage.preview(SetupStage.Scene(plates = 1, held = code))
        stage.previewAfter(3_000f)
        assertEquals(code, stage.holding)
        val r = stage.heldAt!!
        assertTrue("$r is on the screen", r.left >= 0 && r.top >= 0 && r.right <= 960 && r.bottom <= 480)
        stage.preview(SetupStage.Scene(plates = 2))
        stage.previewAfter(400f)
        val halfway = picture()
        stage.previewAfter(3_000f)
        assertNull(stage.holding)
        assertEquals(2, stage.plateCount)
        assertFalse("it's still on its way", halfway.sameAs(picture()))
        val still = picture()
        stage.previewAfter(1_000f)
        assertTrue("then nothing moves any more", still.sameAs(picture()))
    }

    /** Your name comes a moment after the sign-in, while the code is on its way down: it still becomes your plate. */
    @Test fun aNameOnTheWayDownDoesntCutItShort() {
        stage.preview(SetupStage.Scene(plates = 1, held = code))
        stage.previewAfter(3_000f)
        stage.preview(SetupStage.Scene(plates = 2, camera = SetupStage.Camera.BIG))
        stage.previewAfter(150f)
        stage.preview(SetupStage.Scene(plates = 2, camera = SetupStage.Camera.BIG, names = listOf("", "Alex")))
        // All the way down there's a plate there: it never fades, and yours lights up as it lands.
        repeat(42) { i ->
            stage.previewAfter(16f)
            assertTrue("${150 + 16 * (i + 1)} ms: ${stage.heldUp}", stage.heldUp > .99f)
        }
        stage.previewAfter(120f)
        assertEquals("landed", 0f, stage.heldUp, 0f)
        assertTrue("and lit", stage.litNow(1) > .99f)
    }

    /** The lamp's light on its way up has no edge anywhere, and is weaker where it lands than halfway. */
    @Test fun theLightOnItsWayUpHasNoEdges() {
        val p = StagePaint.Shaft(193f, 228f).picture
        fun at(x: Int, y: Int) = p.getPixel(x, y).ushr(24)
        val mid = p.width / 2
        assertTrue("light in the middle, ${at(mid, p.height / 2)}", at(mid, p.height / 2) in 50..110)
        assertTrue("weaker where it lands, ${at(mid, 2)}", at(mid, 2) in 30 until at(mid, p.height / 2))
        assertTrue("it begins softly at the line, ${at(mid, p.height - 1)}", at(mid, p.height - 1) < 8)
        for (y in 0 until p.height) assertTrue("nothing at its sides, row $y", at(0, y) < 6 && at(p.width - 1, y) < 6)
        for (y in 0 until p.height - 1) for (x in 0 until p.width - 1)
            assertTrue("no edge at $x, $y", kotlin.math.abs(at(x, y) - at(x + 1, y)) < 14 && kotlin.math.abs(at(x, y) - at(x, y + 1)) < 14)
    }

    /** On a square screen the lamp has the words on its way: its line goes out here and comes on there. The room's light stays. */
    @Test fun whereItWouldPassTheWordsTheLineGoesOut() {
        val lamp = SetupLamp(a)
        stage.shape = StageShape.of(480f, 480f)
        stage.lamp = lamp
        stage.preview(SetupStage.Scene(plates = 1))
        stage.previewAfter(3_000f)
        assertEquals(1f, lamp.shows, 0f)
        stage.preview(SetupStage.Scene(plates = 1, held = code))
        stage.previewAfter(200f)
        assertEquals("out before it's far, at ${lamp.y}", 0f, lamp.shows, 0f)
        assertTrue("${lamp.y}", lamp.y < 180f)
        stage.previewAfter(260f)
        assertEquals("still out on its way, at ${lamp.y}", 0f, lamp.shows, 0f)
        stage.previewAfter(1_500f)
        assertEquals(1f, lamp.shows, 0f)
        assertEquals(376f, lamp.y, 0f)
        stage.preview(SetupStage.Scene(plates = 1, camera = SetupStage.Camera.KEYBOARD))
        stage.previewAfter(1_500f)
        assertEquals("nor is it there where somebody types", 0f, lamp.shows, 0f)
        stage.preview(SetupStage.Scene(plates = 1))
        stage.previewAfter(1_500f)
        assertEquals(1f, lamp.shows, 0f)
    }

    /** The welcome switches it on; the first step finds it on, and it never goes out on the way there. */
    @Test fun theWelcomesLampGoesOnIntoSetup() {
        val lamp = SetupLamp(a)
        stage.lamp = lamp
        stage.lampComes(still = false)
        assertEquals("under the welcome's stack", 480f to 463f, lamp.x to lamp.y)
        pass(3_000)
        assertEquals(.2f, lamp.level, 0f)
        assertEquals(1f, lamp.lit, 0f)
        stage.show(SetupStage.Scene())
        val mark = dev.glassworks.ui.PlateStack.Place(480f - 60 * 1.86f, 158f - 60 * 1.86f, 1.86f)
        var x = 480f
        for (i in 0..20) {
            stage.alongWelcome(i * .05f, mark)
            assertEquals("on all the way, at ${lamp.x}", 1f, lamp.lit, 0f)
            assertTrue("it goes one way, $x to ${lamp.x}", lamp.x <= x)
            x = lamp.x
        }
        stage.alongWelcome(null)
        assertEquals(236f to 463f, lamp.x to lamp.y)
    }

    @Test fun theSameSceneAgainMovesNothing() {
        stage.show(SetupStage.Scene(plates = 1))
        stage.show(SetupStage.Scene(plates = 1, held = code))
        pass(200)
        val s = picture()
        stage.show(SetupStage.Scene(plates = 1, held = code.copy()))
        assertTrue(s.sameAs(picture()))
    }

    /** Somebody who takes "Use a different one" at once is ahead of the light for the home that was found. */
    @Test fun aHomeLeftAtOnceDoesNotLightItsPlateLater() {
        pass(50)
        for (then in listOf(SetupStage.Scene(), SetupStage.Scene(seeks = true))) {
            stage.show(SetupStage.Scene(seeks = true))
            pass(400)
            stage.show(SetupStage.Scene(plates = 1))
            pass(250)
            assertEquals("the last ring is still on its way in", 0f, stage.litNow(0), 0f)
            stage.show(then)
            pass(900)
            assertEquals("$then", 0f, stage.litNow(0), 0f)
        }
        stage.show(SetupStage.Scene(plates = 2))
        pass(50)
        stage.show(SetupStage.Scene(plates = 1))
        pass(900)
        assertEquals("one is still there", listOf(1f, 0f), (0..1).map(stage::litNow))
    }

    @Test fun onlyALookThatGoesOnKeepsDrawing() {
        pass(50)
        stage.show(SetupStage.Scene(seeks = true))
        pass(1_900) // Robolectric ends what never ends after its second round
        assertTrue("it looks for something", stage.running)
        stage.show(SetupStage.Scene(plates = 1))
        pass(1_900)
        stage.sweep() // it begins to count anew, so what ends now ends by itself
        pass(1_000)
        assertFalse("and then it's found, and rests: ${stage.busyWith()}", stage.running)
        stage.visibility = View.GONE
        stage.show(SetupStage.Scene(seeks = true))
        assertFalse("nobody sees it", stage.running)
    }

    /** The screen draws setup every other second: the same tiles again start nothing. */
    @Test fun theSameTilesAgainDrawNothing() {
        pass(50)
        stage.show(SetupStage.Scene(plates = 2))
        stage.tiles(listOf(LineIcon.MIC, LineIcon.MUSIC))
        stage.turnOn(booleanArrayOf(true, false))
        pass(1_900)
        assertFalse(stage.busyWith(), stage.running)
        stage.turnOn(booleanArrayOf(true, false))
        assertFalse("nothing new", stage.running)
        stage.turnOn(booleanArrayOf(true, true))
        assertTrue("one more lands", stage.running)
    }

    /** The light goes low when something is wrong, and comes back where it was. */
    @Test fun theLightIsHowFarItIs() {
        fun at(s: SetupStage.Scene): Float { stage.preview(s); stage.previewAfter(3_000f); return stage.lampLevel }
        assertEquals(.2f, at(SetupStage.Scene()), .001f)
        assertEquals(.09f, at(SetupStage.Scene(trouble = true)), .001f)
        assertEquals(.5f, at(SetupStage.Scene(plates = 1)), .001f)
        assertEquals(.8f, at(SetupStage.Scene(plates = 2)), .001f)
        assertEquals(1f, at(SetupStage.Scene(plates = 3, camera = SetupStage.Camera.END)), .001f)
    }

    /** The light behind it stands under the stack, or in the middle at the end, and only reaches further once the plate has landed. */
    @Test fun theLampGoesAlong() {
        val lamp = SetupLamp(a)
        stage.lamp = lamp
        stage.preview(SetupStage.Scene(plates = 1, held = code))
        stage.previewAfter(3_000f)
        assertEquals(236f to 463f, lamp.x to lamp.y)
        assertEquals(.5f, lamp.level, 0f)
        stage.preview(SetupStage.Scene(plates = 2))
        stage.previewAfter(600f)
        assertEquals("your plate is still on its way", .5f, lamp.level, 0f)
        stage.previewAfter(300f)
        assertEquals(.8f, lamp.level, 0f)
        stage.preview(SetupStage.Scene(plates = 3, camera = SetupStage.Camera.END))
        stage.previewAfter(500f)
        assertTrue("on its way, ${lamp.x}", lamp.x > 240f && lamp.x < 476f)
        stage.previewAfter(3_000f)
        assertEquals(480f to 463f, lamp.x to lamp.y)
        assertEquals("it lies low under the last words", .49f, lamp.flat, 0f)
    }

    /** After "Get started" the empty plates' glass comes up all the way over, not in the last moment. */
    @Test fun theGlassComesUpWhileThePlatesTravel() {
        stage.preview(SetupStage.Scene())
        val mark = PlateStack.Place(480 - 60 * 1.86f, 158 - 60 * 1.86f, 1.86f)
        fun up(at: Float): Float { stage.alongWelcome(at, mark); return stage.glassUp }
        assertEquals(0f, up(0f), 0f)
        assertEquals(.5f, up(.48f), .01f)
        assertEquals(1f, up(.88f), .001f)
        var was = 0f
        for (i in 0..60) { val now = up(i / 60f); assertTrue("at ${i / 60f}: $was, then $now", now >= was && now - was < .04f); was = now }
        stage.alongWelcome(0f, mark)
        val there = stage.box
        stage.alongWelcome(1f, mark)
        val arrived = picture()
        stage.alongWelcome(null)
        assertTrue("it's where the stack stands, $there", arrived.sameAs(picture()))
    }

    /** Empty plates are clear glass: your home's, lit, is seen through both of them. */
    @Test fun yourHomeShowsThroughTheEmptyPlates() {
        stage.preview(SetupStage.Scene())
        stage.previewAfter(1_000f)
        // Where all three lie over each other.
        fun there() = light(picture(), 221, 240, 30, 6)
        val empty = there()
        stage.preview(SetupStage.Scene(plates = 1))
        stage.previewAfter(3_000f)
        val lit = there()
        assertTrue("$empty, then $lit", lit > empty + 25)
    }

    /** The light that goes up through the plates while the panel looks swells and fades: no plate is ever switched on or off. */
    @Test fun theLightInThePlatesNeverJumps() {
        stage.preview(SetupStage.Scene())
        stage.previewAfter(1_000f)
        stage.preview(SetupStage.Scene(seeks = true))
        stage.previewAfter(1_000f)
        val most = step(200)
        assertTrue("one frame changes the stack by $most of 255", most < 1.2f)
        assertTrue("and it does move", most > .01f)
    }

    /** A theme's light comes in over the plates one after the other, also without a jump. */
    @Test fun aNewLightComesInGently() {
        stage.preview(SetupStage.Scene(plates = 2))
        stage.previewAfter(3_000f)
        SetupLight.of("#fbbf6b", "#2dd4bf")!!.let { stage.previewTurn(it) }
        val most = step(150)
        assertTrue("one frame changes the stack by $most of 255", most in .01f..6f)
    }

    /** Android 8 keeps its mask only while the path generation stays the same. */
    private class Paths(private val hardware: Boolean = false) : Canvas(Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888)) {
        val drawn = mutableMapOf<Int, RectF>()
        val roundRects = mutableListOf<Paint.Style>()

        override fun isHardwareAccelerated() = hardware

        override fun drawPath(path: Path, paint: Paint) {
            drawn[path.generationId] = RectF().also { path.computeBounds(it, false) }
            super.drawPath(path, paint)
        }

        override fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float, rx: Float, ry: Float, paint: Paint) {
            roundRects.add(paint.style)
            super.drawRoundRect(left, top, right, bottom, rx, ry, paint)
        }
    }

    @Test fun theStackAndItsTilesKeepTheirPathsWhenTheyMoveAndFade() {
        val canvas = Paths()
        stage.preview(SetupStage.Scene(plates = 2))
        stage.tiles(listOf(LineIcon.MUSIC, LineIcon.HOME))
        stage.turnOn(booleanArrayOf(true, true))
        stage.previewAfter(800f)
        val home = stage.box
        val start = PlateStack.Place(home.left + 83.25f, home.top + 15.5f, home.unit)
        fun paths(t: Float): Set<Int> {
            canvas.drawn.clear()
            stage.alongWelcome(t, start)
            stage.draw(canvas)
            return canvas.drawn.keys.toSet()
        }
        val here = paths(.4f)
        val landing = canvas.drawn.values.toList()
        // Three plates and two tiles, each with a face and an underside, plus the icons.
        assertTrue("all five pieces drew", here.size >= 10)
        assertEquals(here, paths(.6f))
        assertEquals(here, paths(1f))
        assertEquals(here, paths(1f))
        stage.letGo()
        assertTrue("setup released both masks of every piece", (here - paths(1f)).size >= 10)
        assertEquals("the same outlines as a first draw at rest", landing, canvas.drawn.values.toList())
    }

    @Test fun aTileFirstSeenInTheAirKeepsItsMaskAtTheLandingPosition() {
        val canvas = Paths()
        val paint = StagePaint()
        val tile = StagePaint.Pose()
        for (lift in listOf(12.75f, 4.25f, 0f)) {
            tile.lie(220f, 150f, 1f, 16f, .24f)
            tile.slide(0f, -lift)
            paint.mark(canvas, tile, 1f, 1f)
        }
        assertEquals(150f, canvas.drawn.values.single().centerY(), .001f)
    }

    @Test fun aNewerWindowKeepsTheExactEdgeBetweenPixels() {
        val canvas = Paths(hardware = true)
        val paint = StagePaint()
        val tile = StagePaint.Pose()
        fun at(y: Float) {
            tile.lie(220f, 150f, 1f, 16f, .24f)
            tile.slide(0f, y - 150f)
            paint.mark(canvas, tile, 1f, 1f)
        }
        at(150f)
        at(149f)
        assertEquals("a whole pixel uses the same mask", 1, canvas.drawn.size)
        at(148.75f)
        at(148.75f)
        assertEquals(2, canvas.drawn.size)
        assertEquals(148.75f, canvas.drawn.values.last().centerY(), .001f)
    }

    /** One frame of glass, including the stroked paths. Each tile icon has a path of its own. */
    private class GlassFrame : Canvas(Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888)) {
        val fills = mutableSetOf<Path>()
        val strokes = mutableSetOf<Path>()
        val squares = mutableListOf<Paint.Style>()
        private var faces = 0
        private var plateSides = 0

        override fun isHardwareAccelerated() = true

        override fun drawPath(path: Path, paint: Paint) {
            if (paint.style == Paint.Style.FILL) fills.add(path) else strokes.add(path)
        }

        override fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float, rx: Float, ry: Float, paint: Paint) {
            squares.add(paint.style)
            if (left == 0f && paint.style == Paint.Style.FILL && paint.shader == null) faces++
            if (left > 0f && paint.style == Paint.Style.STROKE) plateSides++
        }

        fun outlined(tiles: Int, clear: Boolean = false): Set<Path> {
            assertTrue(squares.isEmpty())
            // Clear glass only strokes its underside. A tile fills its shadow and strokes its face and icon.
            assertEquals((if (clear) 3 else 6) + 2 * tiles, fills.size)
            assertEquals(6 + 2 * tiles, strokes.size)
            return strokes - fills
        }

        fun passing(icons: Set<Path>) {
            assertTrue(fills.isEmpty())
            assertEquals("only the icons need paths", icons, strokes)
            assertEquals("each plate and tile has one solid face", 3 + icons.size, faces)
            assertEquals("all three plates have depth", 3, plateSides)
        }
    }

    private fun glassAfter(ms: Float = 0f): GlassFrame {
        if (ms > 0f) stage.previewAfter(ms)
        return GlassFrame().also { stage.draw(it) }
    }

    private val rest = SetupStage.Scene(plates = 3)
    private val big = rest.copy(camera = SetupStage.Camera.BIG)

    private fun fullStack(): Set<Path> {
        stage.tiles(LineIcon.entries.take(SetupStage.MOST_TILES))
        stage.turnOn(BooleanArray(SetupStage.MOST_TILES) { true })
        stage.preview(rest)
        stage.previewAfter(2_000f)
        return glassAfter().outlined(SetupStage.MOST_TILES).also { assertEquals(SetupStage.MOST_TILES, it.size) }
    }

    @Test @Config(sdk = [27]) fun onlyTheZoomDrawsTheStackAndTilesWithoutTheirMasks() {
        val icons = fullStack()
        stage.preview(big)
        glassAfter().outlined(icons.size)
        glassAfter(.01f).outlined(icons.size)
        glassAfter(400f).passing(icons)
        glassAfter(900f).outlined(icons.size)
    }

    @Test @Config(sdk = [27]) fun reversingHalfwayKeepsTheRestingMasksUntilTheStackIsBack() {
        val icons = fullStack()
        stage.preview(big)
        glassAfter(500f).passing(icons)
        stage.preview(rest)
        glassAfter().passing(icons)
        glassAfter(.01f).passing(icons)
        glassAfter(400f).passing(icons)
        glassAfter(400f).outlined(icons.size)
    }

    @Test @Config(sdk = [27]) fun theDelayBeforeALiftKeepsTheCurrentSizeAndItsWayOfDrawing() {
        val icons = fullStack()
        stage.preview(rest.copy(held = code))
        glassAfter(10f).outlined(icons.size)
        glassAfter(10f).outlined(icons.size)
        glassAfter(60f).passing(icons)
        stage.preview(rest)
        glassAfter(1_000f).outlined(icons.size)
        stage.preview(big)
        glassAfter(500f).passing(icons)
        stage.preview(rest.copy(held = code))
        glassAfter(10f).passing(icons)
        glassAfter(10f).passing(icons)
        glassAfter(60f).passing(icons)
        stage.preview(rest)
        glassAfter(1_000f).outlined(icons.size)
    }

    @Test @Config(sdk = [27]) fun theWelcomeHandsTheGlassItsMasksOnlyOnLanding() {
        stage.preview(SetupStage.Scene())
        val mark = PlateStack.Place(368.4f, 46.4f, 1.86f)
        for (t in listOf(.28f, .5f, .76f)) {
            stage.alongWelcome(t, mark)
            glassAfter().passing(emptySet())
        }
        stage.alongWelcome(.9f, mark)
        glassAfter().outlined(0, clear = true)
        stage.alongWelcome(null)
        glassAfter().outlined(0, clear = true)
    }

    @Test @Config(sdk = [29, 34]) fun newerWindowsKeepTheOutlinesEvenAsTheGlassAndRingsGrow() {
        val icons = fullStack()
        stage.preview(big)
        glassAfter(500f).outlined(icons.size)
        val paint = StagePaint()
        val frame = GlassFrame()
        paint.ring(frame, paint.changing.lie(220f, 160f, 2f), .8f, 2f, paint.Tones(SetupLight.BRAND), plain = false)
        assertTrue(frame.squares.isEmpty())
        assertEquals(1, frame.strokes.size)
    }

    @Test fun projectedLightRunsFromItsOwnTopToItsFoot() {
        val m = Matrix()
        val face = StageSquare()
        fun check(top: Float, bottom: Float, end: Float) {
            face.vertical(m, top, bottom)
            val points = floatArrayOf(0f, 0f, 0f, 1f)
            m.mapPoints(points)
            assertEquals(top, points[0], .001f)
            assertEquals(top, points[1], .001f)
            assertEquals(end, points[2], .001f)
            assertEquals(end, points[3], .001f)
        }
        check(13.5f, 47.25f, 47.25f)
        check(13.5f, 13.75f, 14.5f)
    }

    @Test @Config(sdk = [27]) fun aZeroSizeRingLeavesTheCanvasAlone() {
        val paint = StagePaint()
        val frame = GlassFrame()
        val save = frame.saveCount
        paint.ring(frame, StagePaint.Pose().lie(220f, 160f, 0f), 1f, 2f, paint.Tones(SetupLight.BRAND), plain = false)
        assertEquals(save, frame.saveCount)
        assertTrue(frame.squares.isEmpty() && frame.strokes.isEmpty())
    }

    @Test fun theZoomKeepsTheLightAndDepthOfTheGlass() {
        val paint = StagePaint(Ramp.Factory(pictures = true))
        val tones = paint.Tones(SetupLight.BRAND)
        val glass = StagePaint.Glass(sweep = .4f)
        fun render(pose: StagePaint.Pose) = Bitmap.createBitmap(440, 320, Bitmap.Config.ARGB_8888).also {
            paint.glass(Canvas(it), pose.lie(220.5f, 160.5f, 4f), glass, 4f, tones)
        }
        val still = render(StagePaint.Pose())
        val moving = render(paint.changing)
        for (x in 130..310 step 10) for (y in 115..205 step 10) {
            val a = still.getPixel(x, y)
            val b = moving.getPixel(x, y)
            for (shift in 0..24 step 8) {
                assertEquals("light at $x, $y", (a ushr shift and 255).toFloat(), (b ushr shift and 255).toFloat(), 2f)
            }
        }
        // Halfway along the near edge the face ends at y=220 and the underside at y=228.
        assertTrue(Color.alpha(moving.getPixel(324, 227)) > 200)
        assertTrue(Color.alpha(moving.getPixel(324, 229)) < 20)
    }

    @Test @Config(sdk = [27]) fun expandingRingsNeedNoNewPathMasks() {
        val paint = StagePaint()
        val tones = paint.Tones(SetupLight.BRAND)
        val ring = StagePaint.Pose()
        val paths = GlassFrame()
        for (scale in listOf(1f, 1.4f, 1.95f)) {
            ring.lie(220f, 160f, 2f).grow(scale)
            paint.ring(paths, ring, .8f, 2f, tones, plain = false)
        }
        assertEquals(List(9) { Paint.Style.STROKE }, paths.squares)
        paths.squares.clear()
        paint.ring(paths, ring, .8f, 2f, tones, plain = true)
        assertEquals(listOf(Paint.Style.STROKE), paths.squares)
        assertTrue(paths.strokes.isEmpty() && paths.fills.isEmpty())
    }

    @Test @Config(sdk = [27, 34]) fun theRingKeepsItsSoftEdgesAndTakesItsLightFromBelow() {
        checkRing(StagePaint(Ramp.Factory(pictures = false)))
        checkRing(StagePaint(Ramp.Factory(pictures = true)))
    }

    private fun checkRing(paint: StagePaint) {
        val tones = paint.Tones(SetupLight.BRAND)
        val ring = StagePaint.Pose().lie(220.5f, 160.5f, 4f)
        val image = Bitmap.createBitmap(440, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        fun alpha(x: Int, y: Int) = Color.alpha(image.getPixel(x, y))
        paint.ring(canvas, ring, 1f, 4f, tones, plain = false)
        assertEquals("empty center", 0, alpha(220, 160))
        assertTrue("light increases toward the bottom", alpha(324, 220) > 2 * alpha(324, 100))
        assertEquals("level across the ring", alpha(116, 220), alpha(324, 220))
        assertTrue("the two softer strokes", alpha(324, 224) > alpha(324, 228) && alpha(324, 228) > 0)
        assertEquals(0, alpha(324, 235))
        image.eraseColor(Color.TRANSPARENT)
        paint.ring(canvas, ring, 1f, 4f, tones, plain = true)
        assertEquals("the point is rounded off", 0, alpha(220, 40))
        assertTrue("the top of the curve", alpha(220, 51) > 0)
        assertTrue(alpha(324, 220) > 0)
        // Two pixels down is just past the edge of the .83-unit stroke at this tilt.
        assertTrue("partly covered edge", alpha(324, 222).toFloat() / alpha(324, 220) in 0.26f..0.55f)
        assertEquals("only the fine line", 0, alpha(324, 224))
    }

    /** The two edges and corner radii from SetupStage.bits, at a fixed place on the canvas. */
    private fun StagePaint.Pose.orbit(angle: Float, z: Float) {
        val c = z * cos(angle); val s = z * sin(angle)
        floatArrayOf(2f * c, 1.2f * s, -1.4f * s, 1.3f * c, 60.5f, 420.5f, .25f, .25f).copyInto(v)
    }

    @Test fun theOrbitingGlassTurnsWithoutNewPaths() {
        val paint = StagePaint()
        val canvas = Paths(hardware = true)
        for ((i, piece) in paint.sparks.withIndex()) {
            val z = 2.7f + 2.2f * ((i * 37 % 10) / 10f)
            for (seconds in listOf(0f, 1f, 3f)) {
                piece.orbit(seconds * (.4f + i * .09f) + i, z)
                canvas.roundRects.clear()
                paint.bit(canvas, piece, .8f, Color.BLUE, 1f)
                assertEquals("piece $i at $seconds s", listOf(Paint.Style.FILL, Paint.Style.STROKE), canvas.roundRects)
            }
        }
        assertTrue(canvas.drawn.isEmpty())
    }

    @Test fun aTiltedPieceKeepsItsColorFadeAndWhiteRim() {
        val paint = StagePaint()
        val piece = paint.sparks.first()
        // At the tightest turn the edges meet at 73.48 degrees. Enlarge the piece to see the rim's width.
        piece.orbit(-.894f, 384f)
        val image = Bitmap.createBitmap(1024, 800, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val tones = paint.Tones(SetupLight.BRAND)
        fun check(a: Float, color: Int, face: Int, rim: Int) {
            // Leave a gradient on both the fill and the stroke, as a plate drawn just before the piece would.
            paint.glass(canvas, piece, StagePaint.Glass(), 1f, tones)
            image.eraseColor(Color.TRANSPARENT)
            paint.bit(canvas, piece, a, color, 80f)
            assertEquals("face", face, image.getPixel(510, 397))
            assertEquals("rounded corner", Color.TRANSPARENT, image.getPixel(60, 420))
            // At 80 px/dp the rim extends 48 px from each edge. Raw edge lengths give only 46 px.
            // Sample 47 px out from each edge, then just beyond the rim.
            assertEquals("upper rim", rim, image.getPixel(272, 203))
            assertEquals("lower rim", rim, image.getPixel(240, 613))
            assertEquals(Color.TRANSPARENT, image.getPixel(272, 200))
            assertEquals(Color.TRANSPARENT, image.getPixel(240, 616))
        }
        check(.8f, Color.RED, Color.argb(126, 255, 0, 0), Color.argb(153, 255, 255, 255))
        check(.4f, Color.BLUE, Color.argb(63, 0, 0, 255), Color.argb(77, 255, 255, 255))
        check(0f, Color.BLUE, Color.TRANSPARENT, Color.TRANSPARENT)
    }

    @Test fun theMaskKeepsUpWithThePlateSizeAndCorners() {
        val canvas = Paths()
        val paint = StagePaint()
        val pose = StagePaint.Pose()
        fun mark(width: Float, radius: Float): Int {
            canvas.drawn.clear()
            paint.mark(canvas, pose.stand(240f, 200f, width, 120f, radius), 1f, 1f)
            val (id, bounds) = canvas.drawn.entries.single()
            assertEquals("mask already at drawing size", width, bounds.width(), .001f)
            assertEquals(120f, bounds.height(), .001f)
            return id
        }
        val small = mark(100f, 8f)
        val big = mark(200f, 8f)
        assertTrue(small != big)
        assertTrue("only the corner radius changed", big != mark(200f, 20f))
    }

    @Test fun turningBackHalfwayStartsFromTheColorInFlight() {
        stage.preview(SetupStage.Scene(plates = 2))
        val brand = picture()
        val home = SetupLight.of("#fbbf6b", "#2dd4bf")!!
        stage.turnTo(home, ms = 0f)
        val arrived = picture()
        assertFalse("a zero-duration turn lights the plates immediately", brand.sameAs(arrived))
        stage.turnTo(SetupLight.BRAND, ms = 0f)
        assertTrue(brand.sameAs(picture()))

        stage.previewTurn(home)
        stage.previewAfter(1_000f)
        val halfway = picture()
        assertFalse("the plates are mid-turn", brand.sameAs(halfway) || arrived.sameAs(halfway))
        stage.previewTurn(SetupLight.BRAND)
        val reversing = picture()
        assertFalse("the new turn starts between the two colors", brand.sameAs(reversing) || arrived.sameAs(reversing))
        stage.previewAfter(2_100f)
        assertTrue("back to the original colors", brand.sameAs(picture()))
        assertEquals(1, stage.toneSets)
        stage.previewTurn(home)
        stage.previewAfter(2_100f)
        assertTrue("the same home as the instant turn", arrived.sameAs(picture()))
    }

    @Test fun turningBackBeforeTheFirstPlateMovesKeepsOnlyOneSetOfGradients() {
        stage.preview(SetupStage.Scene(plates = 2))
        val brand = picture()
        stage.previewTurn(SetupLight.of("#fbbf6b", "#2dd4bf")!!)
        stage.previewAfter(100f)
        assertTrue("the first plate has not moved", brand.sameAs(picture()))
        stage.previewTurn(SetupLight.BRAND)
        repeat(21) {
            stage.previewAfter(100f)
            assertTrue("the color stays the same", brand.sameAs(picture()))
        }
        assertEquals("only the final gradients remain", 1, stage.toneSets)
    }

    @Test fun lettingGoAndDrawingAgainKeepsTheColorOfEachPlate() {
        stage.preview(SetupStage.Scene(plates = 2))
        stage.previewTurn(SetupLight.of("#fbbf6b", "#2dd4bf")!!)
        stage.previewAfter(1_000f)
        val halfway = picture()
        stage.letGo()
        assertEquals(0, stage.toneSets)
        assertTrue("redrawing an interrupted turn", halfway.sameAs(picture()))
        stage.previewAfter(2_100f)
        val finished = picture()
        assertFalse(halfway.sameAs(finished))
        stage.letGo()
        assertEquals(0, stage.toneSets)
        assertTrue("redrawing at rest", finished.sameAs(picture()))
        assertEquals(1, stage.toneSets)
    }

    /** With animations off it is each scene's last picture at once. */
    @Test fun withoutAnimationsItsThereAtOnce() {
        Settings.Global.putFloat(a.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        stage.show(SetupStage.Scene())
        stage.show(SetupStage.Scene(plates = 1, seeks = true, held = code))
        val s = picture()
        assertFalse(stage.running)
        stage.previewAfter(5_000f)
        assertTrue("nor does the light in its plates", s.sameAs(picture()))
    }

    /** The picture of the dashboard is under this: setup may not stay in front of it because Android ended the animations. */
    @Test fun theLastPlateOpensAlsoWithoutFrames() {
        val frames = SetupStage::class.java.getDeclaredField("frames").apply { isAccessible = true }.get(stage) as android.animation.ValueAnimator
        fun open(): () -> Int { var times = 0; stage.fold(); stage.show(SetupStage.Scene(plates = 3, camera = SetupStage.Camera.END)); stage.unfold(null, each = {}, done = { times++ }); return { times } }
        fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        var done = open()
        frames.cancel()
        later(1_000)
        assertEquals("not before its time", 0, done())
        later(4_000)
        assertEquals("and then once", 1, done())

        done = open()
        frames.cancel()
        stage.visibility = View.GONE // nobody sees it: the screen is off
        later(10_000)
        assertEquals(0, done())
        stage.visibility = View.VISIBLE
        frames.cancel()
        later(5_000)
        assertEquals("it goes on as the screen wakes", 1, done())
        ShadowChoreographer.setPaused(false)
    }

    /** Pocket's setup ends with what comes along: it can't wait for frames that Android ended, and slow ones aren't cut short. */
    @Test fun whatComesAlongAlsoArrivesWithoutFrames() {
        val frames = SetupStage::class.java.getDeclaredField("frames").apply { isAccessible = true }.get(stage) as android.animation.ValueAnimator
        fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        var done = 0
        var far = 0f
        fun go() { done = 0; far = 0f; stage.along(900f, { far = it }) { done++ } }
        stage.show(SetupStage.Scene(plates = 2))
        pass(3_000)

        go()
        pass(400)
        assertTrue("on its way: $far", far in .3f.. .6f)
        frames.cancel()
        later(1_000)
        assertEquals("not at once", 0, done)
        later(4_000)
        assertEquals("and then once", 1, done)

        go()
        pass(400)
        stage.awake = false
        later(10_000)
        assertEquals("it waits for the screen", 0, done)
        stage.awake = true
        pass(200)
        assertTrue("and goes on from there: $far", done == 0 && far in .5f.. .9f)
        pass(1_000)
        assertEquals(1, done)

        go()
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(200))
        // Robolectric ends even an infinite animator after two rounds: a flash starts it anew.
        fun slowly() { repeat(6) { later(200) }; stage.flash() }
        repeat(3) { slowly() }
        assertTrue("a frame every 200 ms is slow, and after 3.6 s it's still on its way: $far", done == 0 && far in .6f.. .95f)
        repeat(3) { slowly() }
        assertEquals(1, done)
        later(10_000)
        assertEquals("never twice", 1, done)
    }

    /** What a dashboard looks like is known a moment after its name: its picture comes up through the blank one, not at once. */
    @Test fun aPictureThatIsKnownLaterFadesIn() {
        fun of(color: Int) = Bitmap.createBitmap(96, 48, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }
        fun held(color: Int, name: String = "Home") = SetupStage.Scene(plates = 2, held = SetupStage.Held.Dashboard(of(color), name))
        /** How much green there is, of all of it. */
        fun green(): Float { val b = picture(); val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height); return px.sumOf { (Color.green(it) - Color.red(it)).coerceAtLeast(0).toLong() }.toFloat() }
        stage.show(held(Color.BLACK))
        pass(4_000)
        val none = green()
        stage.show(held(Color.GREEN))
        pass(160)
        val some = green()
        pass(3_000)
        val all = green()
        assertTrue("$none, $some, $all", some > none + all * .05f && some < all * .9f)
        stage.show(held(Color.BLACK))
        pass(100)
        stage.show(held(Color.BLACK, "Energy"))
        pass(3_000)
        assertEquals("another one in the middle of it turns the plate, and stays", none, green(), all * .02f)
    }

    /** The panel's screen goes off: no frames, whatever it was at. What changed meanwhile is there, whole, and a look that goes on goes on with the screen. */
    @Test fun withTheScreenOffItDrawsNothing() {
        fun dark(what: String, goesOn: Boolean, meanwhile: () -> Unit = {}) {
            stage.awake = false
            meanwhile()
            pass(200)
            assertFalse("$what, in the dark", stage.running)
            stage.awake = true
            if (goesOn) {
                // Robolectric ends even an infinite animator after two rounds. Check it during the second.
                val before = picture()
                pass(1_500)
                assertTrue("$what runs again: ${stage.busyWith()}", stage.running)
                assertFalse("$what moves again", before.sameAs(picture()))
            } else {
                pass(3_000)
                assertFalse("$what comes to rest: ${stage.busyWith()}", stage.running)
            }
        }
        stage.show(SetupStage.Scene(seeks = true))
        pass(500)
        assertTrue(stage.running)
        dark("it looks for a home", goesOn = true)
        dark("the code comes", goesOn = false) { stage.show(SetupStage.Scene(plates = 1, held = code)); assertEquals("there at once", 1f, stage.heldUp, 0f) }
        val rests = picture()
        dark("it rests", goesOn = false)
        assertTrue("and is as it was", rests.sameAs(picture()))
        stage.show(SetupStage.Scene(plates = 2))
        pass(200)
        dark("on its way down", goesOn = false)
        assertEquals("your plate is there", 1f, stage.litNow(1), 0f)
        assertEquals("and the code isn't", 0f, stage.heldUp, 0f)
        stage.show(SetupStage.Scene(plates = 3, camera = SetupStage.Camera.END))
        dark("the end floats", goesOn = true)
        var done = 0
        stage.unfold(null, {}, { done++ })
        pass(200)
        assertEquals(0, done)
        stage.awake = false
        assertEquals("the dashboard doesn't wait for the screen", 1, done)
        assertFalse(stage.running)
    }

    /** The code has just been scanned and lies down, and the next thing comes up before it's there. */
    @Test fun whatComesUpIsntTakenAwayByWhatWentDown() {
        for (can in listOf(SetupMove.QUIET, SetupMove.ALL)) for (after in listOf(40L, 200L, 380L)) {
            stage.can = can
            stage.show(SetupStage.Scene())
            stage.show(SetupStage.Scene(plates = 1, held = code))
            pass(2_500)
            stage.show(SetupStage.Scene(plates = 2))
            pass(after)
            val next = SetupStage.Held.Dashboard(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888), "Home")
            stage.show(SetupStage.Scene(plates = 2, held = next))
            pass(2_500)
            val held = SetupStage::class.java.getDeclaredField("held").apply { isAccessible = true }.get(stage)
            assertEquals("after $after ms with $can", next, held)
            assertTrue("and its plate is lit", stage.litNow(1) > .99f)
        }
    }

    /** Resetting mid-landing clears press (gap), glow, and every other animation Num so the next run matches a fresh stage. */
    @Test fun resetMidLandingMatchesAFreshStage() {
        val lamp = SetupLamp(a)
        stage.lamp = lamp
        stage.tiles(listOf(LineIcon.MIC, LineIcon.MUSIC))
        stage.turnOn(booleanArrayOf(true, true))
        stage.preview(SetupStage.Scene(seeks = true, linked = true))
        stage.previewAfter(200f)
        // Triggers found(s): after 500 ms land(0, s) raises glow/flash/sweep and press() squeezes gap.
        stage.preview(SetupStage.Scene(plates = 1))
        stage.previewAfter(560f)

        fun num(target: SetupStage, name: String): Float =
            (SetupStage::class.java.getDeclaredField(name).apply { isAccessible = true }.get(target) as StageClock.Num).now

        assertTrue("press squeezed gap before reset", num(stage, "gap") < 18.5f)
        assertTrue("landing glow active before reset", num(stage, "glow") > .3f)

        stage.reset()

        val fresh = SetupStage(a).also {
            it.measure(exactly(960), exactly(480))
            it.layout(0, 0, 960, 480)
            it.lamp = SetupLamp(a)
        }
        fun render(target: SetupStage) = Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888).also { b ->
            Canvas(b).let { it.drawColor(0xFF0A0B0F.toInt()); target.draw(it) }
        }

        // Every stage Num and visible state matches a freshly created stage.
        for (field in listOf("camX", "camY", "camU", "gap", "camA", "glow", "seeking", "labels", "floats", "sparks", "level", "lampOn", "lampX", "lampY", "lampLong", "lampShows", "lampFlat", "up", "upA", "picture", "cone", "lum", "opened", "turn", "upFlash", "upSweep", "full", "turned")) {
            assertEquals("reset field $field", num(fresh, field), num(stage, field), 0f)
        }
        assertFalse("stopped after reset", stage.running)
        assertEquals(0, stage.plateCount)
        assertEquals(0, stage.lit)
        assertNull(stage.holding)
        assertEquals(0f, lamp.level, 0f)
        assertEquals(1f, lamp.lit, 0f)
        val nothing = Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888).also { it.eraseColor(0xFF0A0B0F.toInt()) }
        assertTrue("without a scene there's no stack, reset", nothing.sameAs(render(stage)))
        assertTrue("without a scene there's no stack, fresh", nothing.sameAs(render(fresh)))

        // Next scene starts clean: neither squeezed gap nor lingering glow leaks into the next stack.
        val next = SetupStage.Scene(plates = 1)
        stage.preview(next)
        fresh.preview(next)
        assertTrue("next stack after reset matches fresh stage", render(fresh).sameAs(render(stage)))
    }
}
