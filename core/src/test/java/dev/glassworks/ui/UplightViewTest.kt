/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Looper
import android.provider.Settings
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
import java.time.Duration

/** How the lamp glides, changes pictures and recovers when there is no memory for one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UplightViewTest {
    private val bakeOn = Uplight.bakeOn
    private val picture = Uplight.picture

    /** A late light from another thread can draw a frame in the next test. */
    @Before fun setUp() { Uplight.bakeOn = { it.run() } }

    @After fun tearDown() { Uplight.bakeOn = bakeOn; Uplight.picture = picture }

    /** The picture the view actually drew, including its size and dimming. */
    private data class Frame(val bitmap: Bitmap, val box: RectF, val alpha: Int)

    private fun Uplight.frame(): Frame? {
        var frame: Frame? = null
        draw(object : Canvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)) {
            override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
                frame = Frame(bitmap, RectF(dst), paint!!.alpha)
            }
        })
        return frame
    }

    private fun Runnable.paint(): Bitmap {
        lateinit var result: Bitmap
        Uplight.picture = { w, h, bytes -> picture(w, h, bytes).also { result = it } }
        run()
        return result
    }

    @Test fun aPictureThatFinishesAfterDetachIsRecycledEvenIfTheSameLampIsBack() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = Uplight(activity)
        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        view.lamp(UplightMath.setup(200f, 100f), 50f, 100f, 0f)
        fun attach() {
            activity.setContentView(view)
            view.layout(0, 0, 200, 100)
            assertNull(view.frame())
        }
        attach()
        activity.setContentView(View(activity))
        assertFalse(view.isAttachedToWindow)
        attach()
        val late = jobs.first().paint()
        assertNull(view.frame())
        assertTrue(late.isRecycled)
        val current = jobs[1].paint()
        assertSame(current, view.frame()!!.bitmap)
        view.release()
        assertFalse(current.isRecycled)
    }

    @Test fun placingTheLampWaitsOnlyForBothLayersOfTheSketch() = firstLight(prepareFirst = true)

    @Test fun theFirstFrameCanUseASketchPreparedBeforeIt() = firstLight(prepareFirst = false)

    private fun firstLight(prepareFirst: Boolean) {
        val view = Uplight(RuntimeEnvironment.getApplication())
        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        val lamp = UplightThrow(200f, 96f, 4f, under = false, thick = 2f, light = LampLight.GLASSWORKS)
        val wash = UplightMath.setup(200f, 100f).copy(lamp = lamp)
        if (prepareFirst) { view.prepare(wash); assertTrue(view.preparing) }
        view.layout(0, 0, 200, 100)
        view.lamp(wash, 50f, 100f, 0f)
        if (prepareFirst) assertNull(view.frame()) else view.prepare(wash)
        assertTrue(view.preparing)
        val layers = mutableListOf<Bitmap>()
        Uplight.picture = { w, h, bytes ->
            if (layers.size < 2) assertTrue("the sketch still needs a layer", view.preparing)
            else {
                assertFalse("the sketch can draw before the full light", view.preparing)
                assertSame(layers[1], view.frame()!!.bitmap)
            }
            picture(w, h, bytes).also { layers.add(it) }
        }
        jobs.single().run()
        assertEquals(4, layers.size)
        assertFalse(view.preparing)
        assertSame(layers[3], view.frame()!!.bitmap)
        assertFalse("a previous frame can still be drawing the sketch", layers[1].isRecycled)
    }

    @Test fun aLateSetupLightRecyclesBothLayers() {
        val view = Uplight(RuntimeEnvironment.getApplication())
        val jobs = mutableListOf<Runnable>()
        val layers = mutableListOf<Bitmap>()
        Uplight.bakeOn = { jobs.add(it) }
        Uplight.picture = { w, h, bytes -> picture(w, h, bytes).also { layers.add(it) } }
        val lamp = UplightThrow(200f, 96f, 4f, under = false, thick = 2f, light = LampLight.GLASSWORKS)
        view.layout(0, 0, 200, 100)
        view.lamp(UplightMath.setup(200f, 100f).copy(lamp = lamp), 50f, 100f, 0f)
        view.frame()
        view.release()
        jobs.single().run()
        assertEquals("a sketch of both and both", 4, layers.size)
        assertTrue(layers.all { it.isRecycled })
    }

    @Test fun onlyTheSupersededPreparationIsRecycled() {
        val view = Uplight(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 200, 100)
        val ours = UplightMath.setup(200f, 100f)
        val home = UplightMath.setup(200f, 100f, home = LampLight(0xffff0000.toInt(), 0xff00ffff.toInt()))
        view.lamp(ours, 50f, 100f, 0f)
        val first = view.frame()!!
        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        view.prepare(home.copy(limit = .09))
        view.prepare(home)
        val ready = jobs[1].paint()
        val late = jobs[0].paint()
        assertTrue(late.isRecycled)
        assertFalse(ready.isRecycled)
        assertEquals(first, view.frame())
        view.lamp(home, 50f, 100f, 0f)
        assertSame(ready, view.frame()!!.bitmap)
        assertFalse(first.bitmap.isRecycled)
        assertEquals(2, jobs.size)
    }

    @Test fun offlineLampsStartFreshEvenInTheMiddleOfAReveal() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = Uplight(activity)
        activity.setContentView(view)
        view.layout(0, 0, 200, 100)
        // Match the offline bitmap's dimensions so a leftover picture would fit.
        val warm = LampLight(0xffffcc88.toInt(), 0xffff9977.toInt())
        val start = UplightMath.setup(200f, 100f, home = warm).copy(width = 183f, above = 80f, below = 5f)
        val home = start.copy(color = LampLight(0xffff0000.toInt(), 0xff00ffff.toInt()))
        view.lamp(start, 50f, 100f, 0f)
        val full = view.frame()!!
        view.level(.3f)
        view.lamp(home, 50f, 100f, 0f, revealMs = 1700)
        view.frame()
        assertEquals(home.color, view.color)
        assertNotEquals(home.color, view.colorNow)

        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        view.lamps(listOf(true))
        assertEquals(LampLight.GLASSWORKS, view.color)
        assertEquals(view.color, view.colorNow)
        assertNull(view.frame())
        val offline = jobs.single().paint()
        assertEquals(full.bitmap.width, offline.width)
        assertEquals(full.bitmap.height, offline.height)
        assertSame(offline, view.frame()!!.bitmap)
        Uplight.bakeOn = { it.run() }
        view.lamp(start, 50f, 100f, 0f)
        val back = view.frame()!!
        assertEquals(full.box, back.box)
        assertEquals(full.alpha, back.alpha)
    }

    @Test fun textOverASingleLampLowersItsLightAsFarAsTheColorNeedsWithoutANewPicture() {
        val view = Uplight(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 1440, 720)
        var count = 0
        Uplight.bakeOn = { count++; it.run() }
        view.lamps(listOf(true))
        val full = view.frame()!!
        val text = Uplight.Over(460f, 980f, 535f, 0xffe4e4e7.toInt())
        view.over = text
        val ours = view.frame()!!
        assertSame(full.bitmap, ours.bitmap)
        assertEquals(1, count)
        assertEquals("it stands on the same foot", full.box.bottom, ours.box.bottom, 0f)
        assertEquals(full.box.width(), ours.box.width(), 0f)
        assertTrue("${ours.box}", ours.box.height() / full.box.height() in 0.8f..0.97f)
        view.over = text.copy(bottom = 400f)
        assertEquals("text far enough up changes nothing", full, view.frame())
        view.over = text
        view.color = LampLight(0xffffffff.toInt(), 0xffffffff.toInt())
        assertTrue("white is brighter, so it stays lower", view.frame()!!.box.height() < ours.box.height() * 0.85f)

        view.lamps(listOf(true, false))
        val two = view.frame()!!
        view.over = null
        assertEquals("a row of lamps keeps its light", view.frame(), two)
    }

    /** What the view shows right before each picture as large as [w] or larger is there, and how many pictures there were. */
    private fun Uplight.watch(w: Int): Pair<MutableList<Frame?>, MutableList<Bitmap>> {
        val seen = mutableListOf<Frame?>()
        val pictures = mutableListOf<Bitmap>()
        Uplight.picture = { pw, ph, bytes -> if (pw >= w) seen += frame(); picture(pw, ph, bytes).also { pictures += it } }
        return seen to pictures
    }

    @Test fun aSketchIsThereUntilTheLightIs() {
        val view = Uplight(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 1440, 720)
        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        val (seen, pictures) = view.watch(200)
        fun check(what: String) {
            assertNull("$what: only the slit until then", view.frame())
            seen.clear(); pictures.clear()
            jobs.removeAt(0).run()
            val rough = seen.single()!!
            val full = view.frame()!!
            assertEquals(what, 2, pictures.size)
            assertTrue("$what: a small part of the work: ${rough.bitmap.width}x${rough.bitmap.height}", rough.bitmap.width * rough.bitmap.height * 36 <= full.bitmap.width * full.bitmap.height)
            assertSame(pictures[0], rough.bitmap)
            assertSame(pictures[1], full.bitmap)
            assertEquals("$what: as large and as bright as the light", full.copy(bitmap = rough.bitmap), rough)
            assertEquals("$what: then it's gone", full.bitmap.allocationByteCount, view.keeps)
        }
        view.lamps(listOf(true))
        check("offline")
        val settings = UplightMath.Wash(1000f, 330f, 42f, listOf(UplightMath.Layer(0f, 0f, 500f, 360f, .7f, 0xff38bdf8.toInt())), LampLight.GLASSWORKS, UplightMath.Level(.36f, .3f))
        view.lamp(settings, 700f, 600f, 200f)
        check("settings")
        view.lamp(settings.copy(above = 200f), 700f, 600f, 200f)
        check("a page with a lower light")

        // Of the same size the old light stays, so nothing else is needed.
        val before = view.frame()
        view.lamp(settings.copy(above = 200f, color = LampLight(-1, -1)), 700f, 600f, 200f)
        assertEquals(before, view.frame())
        seen.clear(); pictures.clear()
        jobs.removeAt(0).run()
        assertEquals(listOf(before), seen)
        assertEquals(1, pictures.size)
        assertTrue(jobs.isEmpty())
    }

    @Test fun aSketchOfAnotherLightIsNeverShown() {
        val view = Uplight(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 1440, 720)
        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        view.lamps(listOf(true))
        view.frame()
        view.color = LampLight(-1, -1)
        view.frame()
        val (seen, _) = view.watch(200)
        jobs[0].run()
        assertEquals("the first color's never came", listOf(null), seen)
        assertNull(view.frame())
        jobs[1].run()
        assertTrue(seen.last() != null && view.frame() != null)
    }

    private val page = UplightMath.Wash(1000f, 330f, 42f, listOf(UplightMath.Layer(0f, 0f, 500f, 360f, .7f, 0xff38bdf8.toInt())), LampLight.GLASSWORKS, UplightMath.Level(.36f, .3f))

    @Test fun preparingHomeDoesNotHideTheSketchThatIsOnScreen() {
        val view = Uplight(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 200, 100)
        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        val brand = UplightMath.setup(200f, 100f)
        val home = UplightMath.setup(200f, 100f, home = LampLight(0xffff0000.toInt(), 0xff00ffff.toInt()))
        view.lamp(brand, 50f, 100f, 0f)
        assertNull(view.frame())
        view.prepare(home)
        // Let the next light finish while the foreground has only a sketch.
        var prepared = false
        Uplight.picture = { w, h, bytes ->
            if (w >= 200 && !prepared) {
                prepared = true
                val sketch = view.frame()!!
                assertFalse("the next color must not hold up this one", view.preparing)
                jobs[1].run()
                assertEquals(sketch, view.frame())
            }
            picture(w, h, bytes)
        }
        jobs[0].run()
        assertTrue(prepared)
        view.lamp(home, 50f, 100f, 0f)
        assertTrue(view.frame() != null)
        assertEquals(2, jobs.size)
    }

    @Test fun aSketchForAnotherColorCannotReleaseTheFirstFrame() {
        val view = Uplight(RuntimeEnvironment.getApplication())
        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        view.layout(0, 0, 200, 100)
        view.lamp(UplightMath.setup(200f, 100f), 50f, 100f, 0f)
        assertNull(view.frame())
        view.prepare(UplightMath.setup(200f, 100f, home = LampLight(0xffff0000.toInt(), 0xff00ffff.toInt())))
        Uplight.picture = { w, h, bytes ->
            assertTrue(view.preparing)
            assertNull(view.frame())
            picture(w, h, bytes)
        }
        jobs.removeAt(1).run()
        assertTrue("only the next color is ready", view.preparing)
        Uplight.picture = picture
        jobs.single().run()
        assertFalse(view.preparing)
    }

    @Test fun clearingTheStoreAlsoForgetsLightsStillBeingBaked() {
        val app = RuntimeEnvironment.getApplication()
        val store = UplightStore(app).apply { open = true }
        val view = Uplight(app).apply { this.store = store; layout(0, 0, 1440, 720); lamp(page, 700f, 600f, 200f) }
        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        fun leavePage() {
            assertNull(view.frame())
            view.release()
        }
        leavePage()
        app.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        jobs.removeAt(0).run()
        assertEquals(0, store.keeps)
        leavePage()
        store.open = false
        store.open = true
        jobs.removeAt(0).run()
        assertEquals(0, store.keeps)
        leavePage()
        jobs.single().run()
        assertTrue(store.keeps > 0)
        store.open = false
    }

    @Test fun backOnAPageItsLightIsThereInTheFirstFrame() {
        val app = RuntimeEnvironment.getApplication()
        val store = UplightStore(app).apply { open = true }
        fun lamp(wash: UplightMath.Wash) = Uplight(app).apply { this.store = store; layout(0, 0, 1440, 720); lamp(wash, 700f, 600f, 200f) }
        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        val first = lamp(page)
        first.frame()
        jobs.removeAt(0).run()
        val full = first.frame()!!
        first.release()
        assertNull("the page itself keeps nothing", first.keeps.takeIf { it > 0 })
        assertEquals(full, first.frame())
        assertEquals("nor does another page like it bake", full, lamp(page).frame())
        assertTrue(jobs.isEmpty())
        // Another color or size is another light.
        assertNull(lamp(page.copy(color = LampLight(-1, -1))).frame())
        assertNull(lamp(page.copy(above = 200f)).frame())
        assertEquals(2, jobs.size)

        // One that was still baking when its page went is kept too.
        val left = lamp(page.copy(above = 250f))
        left.frame()
        left.release()
        jobs.removeAt(2).run()
        val late = left.frame()!!
        assertFalse(late.bitmap.isRecycled)
        assertEquals(2, jobs.size)

        store.open = false
        assertEquals(0, store.keeps)
        first.release()
        assertNull(first.frame())
        assertEquals("closed, it's baked again", 3, jobs.size)
        val pictures = first.watch(200).second
        first.release()
        jobs[2].run()
        assertTrue("and what comes too late isn't kept", pictures.size == 2 && pictures.all { it.isRecycled })
        assertEquals(0, store.keeps)
    }

    @Test fun theStoreKeepsAFewLightsAndNoneWhileMemoryIsShort() {
        val app = RuntimeEnvironment.getApplication()
        val store = UplightStore(app).apply { open = true }
        val view = Uplight(app).apply { this.store = store; layout(0, 0, 1440, 720) }
        fun show(n: Int): Frame { view.lamp(page.copy(width = 1500f, above = 400f + n), 700f, 600f, 200f); return view.frame()!! }
        val all = (0..4).map(::show)
        assertTrue("${store.keeps}", store.keeps in UplightStore.MOST_BYTES * 2 / 3..UplightStore.MOST_BYTES)
        assertSame("the last ones", all[3].bitmap, show(3).bitmap)
        assertTrue("the first is gone, but nobody recycled it", show(0).bitmap !== all[0].bitmap && !all[0].bitmap.isRecycled)
        app.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        assertTrue(store.keeps > 0)
        val now = view.frame()
        app.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(0, store.keeps)
        assertEquals("what's on screen stays", now, view.frame())
    }

    @Test fun turningTheLampOffAndOnKeepsItsLevel() {
        val view = Uplight(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 200, 100)
        view.lamp(UplightMath.setup(200f, 100f), 50f, 100f, 0f)
        val full = view.frame()!!
        view.level(.3f)
        val dim = view.frame()!!
        assertTrue(dim.alpha < full.alpha && dim.box.width() < full.box.width())
        view.turn(0, false)
        assertNull(view.frame())
        view.turn(0, true)
        assertEquals(dim, view.frame())
    }

    @Test @Config(sdk = [25])
    fun androidSevenSwapsImmediatelyEvenWithMotionOn() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val view = Uplight(activity)
        activity.setContentView(view)
        view.layout(0, 0, 200, 100)
        assertTrue(view.isAttachedToWindow && Motion.animatorsOn(activity))
        val c = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        val ours = UplightMath.setup(200f, 100f)
        val home = UplightMath.setup(200f, 100f, home = LampLight(0xffff0000.toInt(), 0xff00ffff.toInt()))
        view.lamp(ours, 50f, 100f, 0f)
        view.draw(c)
        assertEquals(ours.color, view.colorNow)
        view.lamp(home, 50f, 100f, 0f, revealMs = 1700)
        view.draw(c)
        assertEquals(home.color, view.colorNow)
    }

    /** On a 32-bit panel memory is short: a set of colors is under 3 MB, and the old one is let go once the new one is there. */
    @Test fun theOldColorsPicturesAreLetGo() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = Uplight(activity)
        activity.setContentView(view)
        view.layout(0, 0, 1440, 720)
        val c = Canvas(Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888))
        val lamp = UplightThrow(1440f * 1.12f, 720 * .96f, 28f, under = false, thick = 5f, light = LampLight.GLASSWORKS)
        val ours = UplightMath.setup(1440f, 720f).copy(lamp = lamp)
        val home = UplightMath.setup(1440f, 720f, home = LampLight(0xffff0000.toInt(), 0xff00ffff.toInt())).copy(lamp = lamp.copy(light = LampLight(0xffff0000.toInt(), 0xffaa0000.toInt())))
        view.lamp(ours, 350f, 720f, 290f, line = 695f)
        view.draw(c)
        val one = view.keeps
        assertTrue("$one bytes", one in 2_000_000..2_900_000)
        view.prepare(home)
        assertEquals("the next one is ready", (2 * one.toLong()).toDouble(), view.keeps.toDouble(), 20_000.0)
        view.lamp(home, 350f, 720f, 290f, revealMs = 1700, line = 695f)
        view.draw(c)
        assertEquals("both, while they spread", (2 * one.toLong()).toDouble(), view.keeps.toDouble(), 20_000.0)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        view.draw(c)
        assertEquals(home.color, view.colorNow)
        assertEquals("then only the new one", (one.toLong()).toDouble(), view.keeps.toDouble(), 20_000.0)
        view.lamp(ours, 350f, 720f, 290f, revealMs = 1700, line = 695f)
        view.draw(c)
        view.prepare(home)
        assertTrue("another change during the reveal: ${view.keeps}", view.keeps <= 5_800_000)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theLampLineBelongsOnlyToTheLampLayer() {
        val view = Uplight(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 200, 100)
        val lamp = UplightThrow(224f, 96f, 10f, under = false, thick = 4f, light = LampLight.GLASSWORKS)
        view.lamp(UplightMath.setup(200f, 100f).copy(lamp = lamp), 50f, 100f, 60f, line = 90f)
        fun alpha(layer: Uplight.Draws): Int {
            view.draws = layer
            val bitmap = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            return bitmap.getPixel(50, 90) ushr 24
        }
        assertTrue(alpha(Uplight.Draws.ROOM) < 200)
        assertEquals(255, alpha(Uplight.Draws.LAMP))
        assertEquals(255, alpha(Uplight.Draws.BOTH))
    }

    /** The panel's screen goes off while a home's colors spread: they're there, and in the dark new ones come without a way there. */
    @Test fun inTheDarkNewColorsAreThereAtOnce() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = Uplight(activity)
        activity.setContentView(view)
        view.layout(0, 0, 200, 100)
        val c = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        val ours = UplightMath.setup(200f, 100f)
        val home = UplightMath.setup(200f, 100f, home = LampLight(0xffff0000.toInt(), 0xff00ffff.toInt()))
        view.lamp(ours, 50f, 100f, 0f)
        view.draw(c)
        view.lamp(home, 50f, 100f, 0f, revealMs = 1700)
        view.draw(c)
        assertNotEquals("they spread", home.color, view.colorNow)
        view.awake = false
        assertEquals(home.color, view.colorNow)
        view.lamp(ours, 50f, 100f, 0f, revealMs = 1700)
        view.draw(c)
        assertEquals(ours.color, view.colorNow)
        view.awake = true
        view.lamp(home, 50f, 100f, 0f, revealMs = 1700)
        view.draw(c)
        assertNotEquals("with the screen on they spread again", home.color, view.colorNow)
    }

    @Test fun preparingAFailedForegroundLightRetriesOnceWithoutWaitingForWake() {
        val view = Uplight(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 200, 100)
        val c = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        val wash = UplightMath.setup(200f, 100f)
        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        Uplight.picture = { _, _, _ -> throw OutOfMemoryError("test") }
        view.lamp(wash, 50f, 100f, 0f)
        view.draw(c)
        jobs.single().run()
        repeat(3) { view.draw(c) }
        assertEquals(1, jobs.size)
        Uplight.picture = picture
        repeat(3) { view.prepare(wash) }
        assertEquals(2, jobs.size)
        jobs.last().run()
        view.retry()
        repeat(3) { view.draw(c) }
        assertEquals(2, jobs.size)
    }

    @Test fun foregroundAndPreparedLightsRetryIndependentlyAndReleaseForgetsBoth() {
        var tries = 0
        var memory = false
        Uplight.bakeOn = { tries++; it.run() }
        Uplight.picture = { w, h, _ ->
            if (!memory) throw OutOfMemoryError("test")
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        val view = Uplight(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 200, 100)
        val c = Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        val ours = UplightMath.setup(200f, 100f)
        val home = UplightMath.setup(200f, 100f, home = LampLight(0xffff0000.toInt(), 0xff00ffff.toInt()))
        view.lamp(ours, 50f, 100f, 0f)
        repeat(3) { view.draw(c); view.prepare(home) }
        assertEquals(2, tries)
        memory = true
        view.retry()
        repeat(3) { view.draw(c) }
        assertEquals(4, tries)
        assertEquals(ours.color, view.colorNow)
        view.lamp(home, 50f, 100f, 0f)
        view.draw(c)
        assertEquals(home.color, view.colorNow)
        assertEquals(4, tries)

        memory = false
        view.prepare(ours)
        view.lamp(ours, 50f, 100f, 0f)
        view.draw(c)
        assertEquals(5, tries)
        memory = true
        view.retry()
        view.draw(c)
        assertEquals(6, tries)
        assertEquals(ours.color, view.colorNow)
        memory = false
        view.prepare(home)
        view.release()
        view.retry()
        assertEquals(7, tries)
    }

    @Test fun aLightWithoutMemoryIsTriedAgainOnceWhenThePanelWakes() {
        var tries = 0
        var memory = false
        Uplight.bakeOn = { tries++; it.run() }
        Uplight.picture = { w, h, _ -> if (memory) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) else throw OutOfMemoryError("test") }
        val lamp = Uplight(RuntimeEnvironment.getApplication()).apply {
            lamps(listOf(true))
            measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
            layout(0, 0, 200, 100)
        }
        fun draw() = repeat(3) { lamp.draw(Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))) }
        draw()
        assertEquals("not on every draw", 1, tries)
        lamp.retry()
        draw()
        assertEquals(2, tries)
        memory = true
        lamp.retry()
        draw()
        assertEquals("then it has its light", 3, tries)
        lamp.retry()
        draw()
        assertEquals(3, tries)
    }

    @Test fun theLightGlidesOnlyWhereItMayAndDrawsNothingAtRest() {
        val window = CountedWindow(Robolectric.buildActivity(Activity::class.java).setup().get())
        val lamp = Uplight(window.context).apply { lamps(listOf(true)) }
        window.addView(lamp)
        fun framesIn(ms: Long): Int { window.frames = 0; shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); return window.frames }
        framesIn(1_000)
        lamp.glide()
        assertEquals("not while it mustn't", 0, framesIn(3_000))
        lamp.drifting = true
        assertEquals("nor by itself", 0, framesIn(600_000))
        lamp.glide()
        val n = framesIn(3_000)
        assertTrue("$n", n in 25..31)
        assertEquals(0, framesIn(600_000))
        lamp.glide()
        framesIn(500)
        lamp.drifting = false
        assertEquals("cut short, it rests at once and nothing is left waiting", 1, framesIn(600_000))
    }

    @Test fun switchingToASingleWashStopsTheGlideAndKeepsItStill() {
        val window = CountedWindow(Robolectric.buildActivity(Activity::class.java).setup().get())
        val lamp = Uplight(window.context).apply { lamps(listOf(true)); drifting = true }
        window.addView(lamp)
        val main = shadowOf(Looper.getMainLooper())
        lamp.glide()
        main.idleFor(Duration.ofMillis(500))
        assertTrue(window.frames > 1)
        lamp.lamp(UplightMath.setup(200f, 100f), 50f, 100f, 0f)
        main.idleFor(Duration.ofMillis(100))
        window.frames = 0
        main.idleFor(Duration.ofSeconds(3))
        assertEquals(0, window.frames)
        lamp.glide()
        main.idleFor(Duration.ofSeconds(3))
        assertEquals(0, window.frames)
    }

    /** The longest glide on the S1's 1440x720, step by step: no pixel changes by more than an eye can tell in motion. */
    @Test fun noStepOfTheGlideShows() {
        val lw = 1318f
        val lh = 612f
        val steps = (Uplight.GLIDE_MS / Uplight.GLIDE_STEP_MS).toInt()
        val spots = Uplight.SPOTS.toList()
        val (from, to) = (spots + spots.first()).zipWithNext().maxBy { (a, b) -> kotlin.math.abs(a - b) }
        val c = FloatArray(4)
        val math = UplightMath()
        val fine = 100_000 // places the light between pixels
        fun color(x: Int, y: Int, swing: Float, out: FloatArray) {
            val h = lh * (1 - 0.02f * kotlin.math.abs(swing))
            val u = (x - 720 - lw * Uplight.DRIFT * swing) / lw + 0.5f
            val v = 1 - (720 - y) / h
            if (u < 0 || u >= 1 || v < 0) out.fill(0f) else math.colorAt((u * fine).toInt(), (v * fine).toInt(), fine, fine, out)
        }
        var most = 0f
        for (y in 100 until 720 step 12) for (x in 60 until 1380 step 12) {
            var before: FloatArray? = null
            for (i in 0..steps) {
                color(x, y, from + (to - from) * Uplight.eased(i / steps.toFloat()), c)
                before?.let { b -> for (n in 0..2) most = maxOf(most, 255 * kotlin.math.abs(c[n] - b[n])) }
                before = c.copyOf()
            }
        }
        println("the glide's largest step changes a pixel by $most of 255")
        assertTrue("$most", most <= 4f)
    }
}
