/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.provider.Settings
import dev.glassworks.theme.Themes
import dev.glassworks.ui.UplightMath.Layer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Duration

/** The light alone, at the film's lamp positions. Set -Ps1MockupDir to keep the pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UplightMockups {
    private val bake = Uplight.bakeOn
    private val picture = Uplight.picture
    private val pale = LampLight(0xfff5e6c8.toInt(), 0xffc9dde8.toInt())
    private val middle = 0xffe8d5b5.toInt()

    @Before fun start() = uplightInPlace()
    @After fun stop() {
        ShadowChoreographer.setPaused(false)
        Uplight.bakeOn = bake
        Uplight.picture = picture
    }

    private fun light() = Uplight(Mockup.activity()).apply { setBackgroundColor(Themes.GLASSWORKS.dark.ground) }

    @Test fun offlineSlitsAndHalosAreUnchanged() {
        val view = light()
        Mockup.layout(view, 480, 240)
        val b = Bitmap.createBitmap(480, 240, Bitmap.Config.ARGB_8888)
        view.lamps(listOf(true, false))
        view.draw(Canvas(b))
        val bytes = ByteBuffer.allocate(b.byteCount)
        b.copyPixelsToBuffer(bytes)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes.array()).joinToString("") { "%02x".format(it) }
        // The whole drawing at a8a37eb4f3, including the slit, both halos and the unlit track.
        assertEquals("6763de6982530feac19aaf570684e4c01333ac00c532dcf586f3a289109db961", hash)
    }

    @Test fun setup() {
        val view = light()
        fun glass(w: Int, h: Int, x: Float, y: Float) {
            for (home in listOf(null, pale)) {
                val wash = UplightMath.setup(w.toFloat(), h.toFloat(), home = home, middle = middle)
                view.lamp(wash, x, y, 0f)
                val name = if (home == null) "ours" else "home"
                if (Mockup.dir != null) Mockup.save("$name-${w}x$h", view, w, h)
                else {
                    Mockup.layout(view, w, h)
                    view.draw(Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)))
                }
                assertEquals(wash.color, view.colorNow)
            }
        }
        glass(1440, 720, 354f, 720f)
        glass(480, 480, 240f, 282f)
        glass(800, 1280, 400f, 690f)
        glass(390, 760, 195f, 420f)
    }

    @Test fun theLightContinuesBelowTheStackOnASquarePanelWithSystemBars() {
        val view = light()
        val y = 408 * .59f
        view.lamp(UplightMath.setup(480f, 408f, underStack = true), 240f, y, 0f)
        Mockup.layout(view, 480, 408)
        val b = Bitmap.createBitmap(480, 408, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(b))
        // Average across the lamp to see the falloff through the noise.
        fun blue(row: Int) = (224 until 256).sumOf { b.getPixel(it, row) and 255 } / 32f
        check(blue(320) > 30f)
        for (row in y.toInt() until 407) assertEquals("row $row", blue(row), blue(row + 1), 3f)
        if (Mockup.dir != null) Mockup.save("ours-480x408", view, 480, 408)
    }

    /** Settings' 300 dp column. Its light reaches behind the list. */
    @Test fun settings() {
        val view = light()
        val dp = view.resources.displayMetrics.density
        val w = 980f * dp
        // The gradients use the mock-up's box. Extending the fade below the slit doesn't stretch them.
        val h = (440f + 44f) * dp
        val colors = LampLight.GLASSWORKS
        val wash = UplightMath.Wash(w, 440f * dp, 240f * dp, listOf(
            Layer(.04f * w, 0f, .50f * w, .98f * h, .38f, colors.b),
            Layer(-.03f * w, 0f, .40f * w, .62f * h, .72f, colors.a),
            Layer(0f, 0f, .18f * w, .24f * h, .66f, 0xfff5faff.toInt()),
        ), colors, UplightMath.Level(.36f, .3f))
        val x = 1440f - 150f * dp
        val y = 720f - 16f * dp
        view.lamp(wash, x, y, 169f * dp)
        Mockup.layout(view)
        val b = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        var count = 0
        Uplight.bakeOn = { count++; it.run() }
        var last = 0.0
        for (level in listOf(.1f, .5f, 1f)) {
            view.level(level)
            view.draw(canvas)
            val brightness = Themes.luminance(b.getPixel(x.toInt(), y.toInt() - 64))
            check(brightness > last)
            last = brightness
            if (Mockup.dir != null) Mockup.save("settings-${(level * 100).toInt()}", view)
        }
        // At full level the first 32 dp above the blue side should still be within a few steps of night.
        val top = (y - wash.above).toInt()
        for (row in top..top + (32 * dp).toInt()) {
            assertEquals("blue at row $row", 15f, (b.getPixel(1300, row) and 255).toFloat(), 3f)
        }
        view.level(.5f)
        view.draw(canvas)
        val half = b.getPixel(1215, 620)
        view.turn(0, false)
        view.draw(canvas)
        if (Mockup.dir != null) Mockup.save("settings-off", view)
        val night = Themes.GLASSWORKS.dark.ground
        assertEquals(night, b.getPixel(1215, 620))
        assertEquals(night, b.getPixel(1270, 685))
        assertEquals(night, b.getPixel(1215, 718))
        assertEquals(0xff333437.toInt(), b.getPixel(1215, 696))
        view.turn(0, true)
        view.draw(canvas)
        assertEquals(half, b.getPixel(1215, 620))
        view.turn(0, false)
        view.level(0f)
        view.turn(0, true)
        view.draw(canvas)
        assertNotEquals(night, b.getPixel(1215, 620))
        assertNotEquals(half, b.getPixel(1215, 620))
        view.level(1f)
        view.draw(canvas)
        val sky = b.getPixel(900, 620)
        check(android.graphics.Color.blue(sky) > android.graphics.Color.red(sky))
        view.lamp(wash, x, y, 169f * dp, maxHeight = 72f)
        view.draw(canvas)
        assertEquals(Themes.GLASSWORKS.dark.ground, b.getPixel(x.toInt(), y.toInt() - 80))
        assertEquals(1, count)
    }

    @Test fun offEndsTheRevealAndWaitsForOnToBakeUnlessPrepared() {
        val view = attached(240, 240)
        val b = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        fun blue(): Int {
            view.draw(canvas)
            return b.getPixel(120, 136) and 255
        }
        val ours = UplightMath.setup(240f, 240f)
        val home = UplightMath.setup(240f, 240f, home = pale, middle = middle)
        var count = 0
        Uplight.bakeOn = { count++; it.run() }
        view.lamp(ours, 120f, 136f, 0f)
        view.turn(0, false, animate = false)
        assertEquals(15, blue())
        assertEquals(0, count)
        view.turn(0, true, animate = false)
        val full = blue()
        view.lamp(home, 120f, 136f, 0f, revealMs = 1700)
        blue()
        advance(350)
        assertNotEquals(home.color, view.colorNow)
        view.turn(0, false)
        assertEquals(home.color, view.colorNow)
        advance(100)
        check(blue() in 16 until full)
        advance(450)
        assertEquals(15, blue())
        view.lamp(ours, 120f, 136f, 0f)
        assertEquals(15, blue())
        assertEquals(2, count)
        view.turn(0, true)
        advance(150)
        check(blue() in 16 until full)
        advance(850)
        assertEquals(full, blue())
        assertEquals(3, count)
        Settings.Global.putFloat(view.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        view.turn(0, false)
        view.prepare(home)
        view.lamp(home, 120f, 136f, 0f)
        assertEquals(15, blue())
        view.turn(0, true)
        check(blue() > 15)
        assertEquals(4, count)
    }

    @Test fun movingDuringTheRevealDoesNotBakeAgain() {
        val view = attached(480, 480)
        val b = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        val ours = UplightMath.setup(480f, 480f, .09)
        val home = UplightMath.setup(480f, 480f, .09, pale, middle)
        view.lamp(ours, 240f, 132f, 0f)
        view.draw(canvas)
        val start = b.getPixel(240, 132)
        var count = 0
        Uplight.bakeOn = { count++; it.run() }
        view.prepare(home)
        view.draw(canvas)
        assertEquals(ours.color, view.colorNow)
        assertEquals(start, b.getPixel(240, 132))
        view.lamp(home, 240f, 132f, 0f, revealMs = 1700)
        for (y in listOf(132, 392, 282)) {
            if (y == 392) view.lamp(home, 240f, y.toFloat(), 0f) else view.place(240f, y.toFloat(), 0f)
            advance(300)
            view.draw(canvas)
            assertNotEquals(ours.color, view.colorNow)
            assertNotEquals(home.color, view.colorNow)
            assertNotEquals(start, b.getPixel(240, y))
        }
        advance(900)
        assertEquals(home.color, view.colorNow)
        assertEquals(1, count)
        view.prepare(ours)
        view.lamp(ours, 240f, 282f, 0f, revealMs = 700)
        advance(750)
        assertEquals(ours.color, view.colorNow)
        view.prepare(home)
        view.release()
        view.lamp(home, 240f, 282f, 0f)
        view.draw(canvas)
        assertEquals(4, count)
    }

    @Test fun onlyTheLatestPreparationCanBeUsedAndItCanStillBeInFlight() {
        val view = light()
        Mockup.layout(view, 240, 240)
        val canvas = Canvas(Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888))
        val ours = UplightMath.setup(240f, 240f, .09)
        val home = UplightMath.setup(240f, 240f, .09, pale, middle)
        view.lamp(ours, 120f, 120f, 0f)
        view.draw(canvas)
        val jobs = mutableListOf<Runnable>()
        Uplight.bakeOn = { jobs.add(it) }
        view.prepare(home.copy(limit = .07))
        view.prepare(home)
        view.prepare(home)
        view.lamp(home, 120f, 120f, 0f)
        view.draw(canvas)
        assertEquals(2, jobs.size)
        jobs[0].run()
        assertEquals(ours.color, view.colorNow)
        jobs[1].run()
        assertEquals(home.color, view.colorNow)
        view.draw(canvas)
        assertEquals(2, jobs.size)
    }

    @Test fun theLowestLevelStillCoversBothSides() {
        val view = light()
        Mockup.layout(view, 960, 480)
        val b = Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888)
        view.lamp(UplightMath.setup(960f, 480f, .165), 128f, 480f, 0f)
        view.level(0f)
        view.draw(Canvas(b))
        for (x in 0 until 960) assertNotEquals("column $x", Themes.GLASSWORKS.dark.ground, b.getPixel(x, 479))
    }

    @Test fun aLampNearEitherSideFadesToNightAtTheEdgeOfItsPicture() {
        val view = light()
        Mockup.layout(view)
        val b = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        val wash = UplightMath.setup(1440f, 720f)
        for (x in listOf(72f, 1368f)) {
            view.lamp(wash, x, 720f, 0f, maxHeight = 80f)
            view.level(0f)
            view.draw(Canvas(b))
            val direction = if (x < 720f) 1 else -1
            val edge = (x + direction * wash.width * wash.level.scale(0f) / 2).toInt()
            for (y in 0 until 720 step 20) for (dx in -1..1) {
                assertEquals("edge $edge at $y", Themes.GLASSWORKS.dark.ground, b.getPixel(edge + dx, y))
            }
            assertNotEquals(Themes.GLASSWORKS.dark.ground, b.getPixel(edge - direction * 200, 700))
            if (x == 72f && Mockup.dir != null) Mockup.save("edge-1440x720-5", view)
        }
        view.place(354f, 712f, 0f)
        view.draw(Canvas(b))
        assertNotEquals(Themes.GLASSWORKS.dark.ground, b.getPixel(354, 719))
    }

    @Test fun theSlitFollowsTheCurrentLightWhenTheHomeAppears() {
        val view = attached(480, 480)
        val b = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        fun slit(): Int {
            view.draw(Canvas(b))
            return b.getPixel(158, 282)
        }
        view.lamp(UplightMath.setup(480f, 480f), 240f, 282f, 180f)
        val start = slit()
        view.lamp(UplightMath.setup(480f, 480f, home = pale, middle = middle), 240f, 282f, 180f, revealMs = 1700)
        assertEquals(start, slit())
        advance(850)
        val halfway = slit()
        advance(900)
        assertNotEquals(start, halfway)
        assertNotEquals(halfway, slit())
    }

    @Config(sdk = [28, 34])
    @Test fun theVeilMatchesTheLayerWhileTheLampMovesAndDims() {
        val w = 960
        val h = 480
        val veil = attached(w, h)
        val layer = attached(w, h)
        // Keep the night ground below the reference layer, as it was when only the wash went into it.
        layer.background = object : ColorDrawable(Themes.GLASSWORKS.dark.ground) {
            override fun draw(canvas: Canvas) = Unit
        }
        val ours = UplightMath.setup(w.toFloat(), h.toFloat())
        val home = UplightMath.setup(w.toFloat(), h.toFloat(), home = pale, middle = middle)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        var bakes = 0
        Uplight.bakeOn = { bakes++; it.run() }
        val reference = IntArray(w * h)
        val actual = IntArray(w * h)
        for (view in listOf(veil, layer)) {
            // The reference view scales as usual but leaves all dimming to the canvas layer.
            val level = if (view == layer) ours.level.copy(alpha = 1f) else ours.level
            view.lamp(ours.copy(level = level), 236f, 480f, 0f)
            view.level(.8f)
            view.draw(c)
            if (view == veil) b.getPixels(reference, 0, w, 0, 0, w, h)
            view.prepare(home.copy(level = level))
            view.lamp(home.copy(level = level), 236f, 480f, 0f, revealMs = 1700)
        }
        fun compare(frame: String) {
            veil.draw(c)
            b.getPixels(actual, 0, w, 0, 0, w, h)
            var worst = 0
            var outliers = 0
            for (i in actual.indices) {
                var difference = 0
                for (shift in 0..16 step 8) {
                    val delta = (actual[i] shr shift and 255) - (reference[i] shr shift and 255)
                    difference = maxOf(difference, kotlin.math.abs(delta))
                }
                worst = maxOf(worst, difference)
                if (difference > 2) outliers++
            }
            check(worst <= 3 && outliers <= 10) { "$frame: worst $worst, $outliers pixels over two" }
        }
        fun compareLayer(level: Float) {
            layer.level(level)
            veil.level(level)
            c.drawColor(Themes.GLASSWORKS.dark.ground)
            val save = c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), Math.round(255 * ours.level.opacity(level)))
            layer.draw(c)
            c.restoreToCount(save)
            b.getPixels(reference, 0, w, 0, 0, w, h)
            compare("level $level")
        }
        advance(5)
        compare("start")
        for (ms in listOf(255, 595, 595)) {
            advance(ms)
            assertNotEquals(ours.color, veil.colorNow)
            assertNotEquals(home.color, veil.colorNow)
            for (level in listOf(.3f, .8f, 1f)) compareLayer(level)
        }
        // Moving up exposes the translucent lower edge. The old picture mustn't pop out at the end.
        veil.place(410f, 464f, 0f)
        layer.place(410f, 464f, 0f)
        compareLayer(.8f)
        advance(220)
        veil.draw(c)
        b.getPixels(reference, 0, w, 0, 0, w, h)
        advance(60)
        compare("end")
        assertEquals(home.color, veil.colorNow)
        assertEquals(4, bakes)
    }

    @Config(sdk = [28, 34])
    @Test fun aRevealLeavesNightAloneAndRequiresAPlainNightBackground() {
        val view = attached(240, 120)
        val b = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val night = Themes.GLASSWORKS.dark.ground
        val ours = UplightMath.setup(240f, 120f)
        val home = UplightMath.setup(240f, 120f, home = pale, middle = middle)
        Uplight.picture = { w, h, _ ->
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                // One half night and one half transparent, like the very edge of the picture.
                Canvas(this).drawRect(0f, 0f, w / 2f, h.toFloat(), Paint().apply { color = night })
            }
        }
        view.lamp(ours, 60f, 80f, 0f)
        view.draw(c)
        view.lamp(home, 60f, 80f, 0f, revealMs = 1700)
        view.draw(c)
        advance(850)
        assertNotEquals(home.color, view.colorNow)
        for (level in listOf(0f, .3f, .8f, 1f)) {
            view.level(level)
            view.draw(c)
            assertEquals("night at $level", night, b.getPixel(30, 70))
            assertEquals("transparent at $level", night, b.getPixel(90, 70))
            assertEquals("outside at $level", night, b.getPixel(60, 110))
        }
        view.setBackgroundColor(0xff335577.toInt())
        view.draw(c)
        assertEquals(home.color, view.colorNow)
        view.lamp(ours, 60f, 80f, 0f, revealMs = 1700)
        view.draw(c)
        assertEquals(ours.color, view.colorNow)
    }

    @Test fun reveal() {
        if (Mockup.dir == null) return
        fun glass(w: Int, h: Int, x: Float, y: Float, limit: Double) {
            val view = attached(w, h)
            view.lamp(UplightMath.setup(w.toFloat(), h.toFloat(), limit), x, y, 0f)
            Mockup.save("reveal-${w}x$h-0", view, w, h)
            val home = UplightMath.setup(w.toFloat(), h.toFloat(), limit, pale, middle)
            view.prepare(home)
            view.lamp(home, x, y, 0f, revealMs = 1700)
            advance(5) // first frame
            var last = 0
            for (percent in listOf(15, 35, 60, 100)) {
                advance((percent - last) * 17)
                Mockup.save("reveal-${w}x$h-$percent", view, w, h)
                last = percent
            }
        }
        glass(1440, 720, 354f, 720f, .165)
        glass(480, 480, 240f, 282f, .09)
    }

    private fun advance(ms: Int) = repeat(ms / 5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5)) }

    private fun attached(w: Int, h: Int): Uplight {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(5))
        val a = Mockup.activity()
        val view = Uplight(a).apply { setBackgroundColor(Themes.GLASSWORKS.dark.ground) }
        a.setContentView(view, android.view.ViewGroup.LayoutParams(w, h))
        advance(50)
        Mockup.layout(view, w, h)
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
        Settings.Global.putFloat(view.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        return view
    }

    @Test fun theHomeWaitsForItsPictureThenSpreadsFromTheLamp() {
        val view = attached(480, 480)
        val b = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        val ours = UplightMath.setup(480f, 480f, .09)
        val home = UplightMath.setup(480f, 480f, .09, pale, middle)
        view.lamp(ours, 240f, 282f, 0f)
        view.draw(canvas)
        val near = b.getPixel(240, 282)
        val far = b.getPixel(15, 15)
        lateinit var bakeHome: Runnable
        Uplight.bakeOn = { bakeHome = it }
        view.lamp(home, 240f, 282f, 0f, revealMs = 1700)
        view.draw(canvas)
        assertEquals(near, b.getPixel(240, 282))
        assertEquals(ours.color, view.colorNow)
        check(view.isAttachedToWindow && Motion.animatorsOn(view.context))
        bakeHome.run()
        assertEquals("before the first frame", ours.color, view.colorNow)
        advance(255) // At 15% the soft edge is still short of the far corner.
        view.draw(canvas)
        assertNotEquals(ours.color, view.colorNow)
        assertNotEquals("during the reveal", home.color, view.colorNow)
        assertNotEquals(near, b.getPixel(240, 282))
        assertEquals(far, b.getPixel(15, 15))
        advance(1500)
        view.draw(canvas)
        assertEquals(home.color, view.colorNow)
        assertNotEquals(far, b.getPixel(15, 15))

        Settings.Global.putFloat(view.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        Uplight.bakeOn = { it.run() }
        view.lamp(ours, 240f, 282f, 0f, revealMs = 1700)
        view.draw(canvas)
        assertEquals(ours.color, view.colorNow)
        assertEquals(near, b.getPixel(240, 282))
        view.level(0f, 550)
        view.draw(canvas)
        val dim = b.getPixel(240, 282)
        assertNotEquals(near, dim)
        Settings.Global.putFloat(view.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        view.level(1f, 550)
        advance(95)
        view.draw(canvas)
        assertNotEquals(dim, b.getPixel(240, 282))
        assertNotEquals(near, b.getPixel(240, 282))
        view.level(0f)
        advance(640)
        view.draw(canvas)
        assertEquals(dim, b.getPixel(240, 282))
    }
}
