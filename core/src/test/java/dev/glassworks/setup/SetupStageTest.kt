/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import dev.glassworks.testing.FreshFrames
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.SetupLight
import dev.glassworks.ui.Uplight
import java.time.Duration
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
    /** On its own thread the light now and then ended the test run, in Robolectric's native code. */
    @Before fun lightInPlace() { Uplight.bakeOn = { it.run() } }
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

    /** One cone from the plate to the card: nothing of it beside the card, no edge where it begins or ends. */
    @Test fun theBeamIsAConeWithSoftSides() {
        val b = StagePaint.Beam(x = 236f, half = 29.7f, foot = 396f, xTop = 236f, halfTop = 103f, top = 294f, u = 1.1f, dp = 1f)
        val p = b.picture!!
        fun at(x: Int, y: Int) = p.getPixel(x - b.left.toInt(), y - b.above.toInt()).ushr(24)
        assertTrue("light inside, ${at(236, 340)}", at(236, 340) in 40..110)
        assertTrue("none beside the card, ${at(236 - 125, 300)}", at(236 - 125, 300) < 3 && at(236 + 125, 300) < 3)
        assertTrue("it narrows, ${at(236 - 90, 370)}", at(236 - 90, 370) < 3)
        for (x in listOf(236, 260)) for (y in 285 until 415) assertTrue("no edge at $x, $y: ${at(x, y)}, ${at(x, y + 1)}", kotlin.math.abs(at(x, y) - at(x, y + 1)) < 24)
        assertTrue("a thin bright line under the card", at(236, 299) > at(236, 318) + 20)
    }

    /** The screen draws setup every other second, and at any news: the same scene is no news. */
    @Test fun theSameSceneAgainMovesNothing() {
        stage.show(SetupStage.Scene(plates = 1))
        stage.show(SetupStage.Scene(plates = 1, held = code))
        pass(200)
        val s = picture()
        stage.show(SetupStage.Scene(plates = 1, held = code.copy()))
        assertTrue(s.sameAs(picture()))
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
        stage.tiles(listOf(dev.glassworks.ui.LineIcon.MIC, dev.glassworks.ui.LineIcon.MUSIC))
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
        assertEquals(236f to 480f, lamp.x to lamp.y)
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
        assertEquals(480f to 480f, lamp.x to lamp.y)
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
}
