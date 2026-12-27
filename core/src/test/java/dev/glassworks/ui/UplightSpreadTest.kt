/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import dev.glassworks.theme.Themes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs

/** How Uplight's color spread draws without offscreen layers or per-frame shaders (#4726). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UplightSpreadTest {
    private val bakeOn = Uplight.bakeOn
    private val picture = Uplight.picture
    private val homeLight = checkNotNull(SetupLight.of("#fbbf6b", "#2dd4bf"))
    private val pale = LampLight(0xfff5e6c8.toInt(), 0xffc9dde8.toInt())
    private val middle = 0xffe8d5b5.toInt()

    @Before fun setUp() {
        Uplight.bakeOn = { it.run() }
        val plain = picture
        if (plain(1, 1, byteArrayOf(-1, 0, 0, -1)).getPixel(0, 0) == Color.BLUE) {
            Uplight.picture = { w, h, rgba ->
                for (i in rgba.indices step 4) { val r = rgba[i]; rgba[i] = rgba[i + 2]; rgba[i + 2] = r }
                plain(w, h, rgba)
            }
        }
    }

    @After fun tearDown() {
        Uplight.bakeOn = bakeOn
        Uplight.picture = picture
        ShadowChoreographer.setPaused(false)
    }

    private fun advance(ms: Int) = repeat(ms / 5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5)) }

    private fun attached(w: Int, h: Int): Uplight {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(5))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = Uplight(activity).apply { setBackgroundColor(Themes.GLASSWORKS.dark.ground) }
        activity.setContentView(view, ViewGroup.LayoutParams(w, h))
        advance(50)
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        return view
    }

    private fun setupWash(w: Float, h: Float, underStack: Boolean, home: SetupLight? = null, withLamp: Boolean = true): UplightMath.Wash {
        val room = if (home == null) UplightMath.setup(w, h, underStack = underStack)
        else UplightMath.setup(w, h, home = LampLight(home.a, home.b), middle = home.middle, underStack = underStack)
        if (!withLamp) return room
        val light = if (home == null) LampLight.GLASSWORKS else UplightThrow.colors(home.a, home.middle, home.b)
        val lamp = UplightThrow(
            width = if (underStack) w * 0.72f else w * 1.12f,
            above = if (underStack) h * 0.65f else h * 0.96f,
            below = if (underStack) h * 0.25f else h * 0.04f,
            under = underStack,
            thick = 4f,
            light = light,
        )
        return room.copy(lamp = lamp)
    }

    private class DrawProbe(bitmap: Bitmap) : Canvas(bitmap) {
        var saveLayers = 0
        val shaders: MutableSet<Shader> = Collections.newSetFromMap(IdentityHashMap())

        private fun record(paint: Paint?) { paint?.shader?.let(shaders::add) }

        override fun saveLayer(bounds: RectF?, paint: Paint?): Int { saveLayers++; return super.saveLayer(bounds, paint) }
        override fun saveLayer(left: Float, top: Float, right: Float, bottom: Float, paint: Paint?): Int { saveLayers++; return super.saveLayer(left, top, right, bottom, paint) }
        override fun saveLayerAlpha(bounds: RectF?, alpha: Int): Int { saveLayers++; return super.saveLayerAlpha(bounds, alpha) }
        override fun saveLayerAlpha(left: Float, top: Float, right: Float, bottom: Float, alpha: Int): Int { saveLayers++; return super.saveLayerAlpha(left, top, right, bottom, alpha) }
        override fun drawRect(rect: RectF, paint: Paint) { record(paint); super.drawRect(rect, paint) }
        override fun drawRect(r: Rect, paint: Paint) { record(paint); super.drawRect(r, paint) }
        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) { record(paint); super.drawRect(left, top, right, bottom, paint) }
        override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) { record(paint); super.drawRoundRect(rect, rx, ry, paint) }
        override fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float, rx: Float, ry: Float, paint: Paint) { record(paint); super.drawRoundRect(left, top, right, bottom, rx, ry, paint) }
        override fun drawOval(oval: RectF, paint: Paint) { record(paint); super.drawOval(oval, paint) }
        override fun drawPath(path: Path, paint: Paint) { record(paint); super.drawPath(path, paint) }
    }

    @Test fun spreadingReusesItsShadersAndDrawsWithoutAnOffscreenLayer() {
        for (withLamp in listOf(true, false)) for (level in listOf(1f, 0.8f)) {
            val view = attached(480, 280)
            val ours = setupWash(480f, 280f, underStack = false, home = null, withLamp = withLamp)
            val home = setupWash(480f, 280f, underStack = false, home = homeLight, withLamp = withLamp)
            val lineY = if (withLamp) 268f else 280f
            view.lamp(ours, 118f, 280f, 120f, line = lineY)
            view.level(level)
            view.draw(Canvas(Bitmap.createBitmap(480, 280, Bitmap.Config.ARGB_8888)))

            view.prepare(home)
            view.lamp(home, 118f, 280f, 120f, revealMs = 1700, line = lineY)
            advance(5)

            var baseline: Set<Shader>? = null
            var last = 0
            for (percent in listOf(10, 20, 50, 75, 90)) {
                advance((percent - last) * 17)
                last = percent
                val probe = DrawProbe(Bitmap.createBitmap(480, 280, Bitmap.Config.ARGB_8888))
                view.draw(probe)
                assertEquals("no saveLayer (withLamp=$withLamp level=$level at $percent%)", 0, probe.saveLayers)
                assertTrue("draws with shaders (withLamp=$withLamp level=$level at $percent%)", probe.shaders.isNotEmpty())
                val first = baseline
                if (first == null) {
                    baseline = probe.shaders
                } else {
                    val created = probe.shaders.filter { s -> first.none { it === s } }
                    assertTrue(
                        "new shaders created at $percent% (withLamp=$withLamp level=$level): ${created.map { it.javaClass.simpleName }}",
                        created.isEmpty(),
                    )
                }
            }
        }
    }

    private fun maxChannelDiff(a: Bitmap, b: Bitmap): Int {
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        val pa = IntArray(a.width * a.height)
        val pb = IntArray(b.width * b.height)
        a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        var worst = 0
        for (i in pa.indices) {
            val c1 = pa[i]
            val c2 = pb[i]
            worst = maxOf(
                worst,
                abs(((c1 ushr 16) and 255) - ((c2 ushr 16) and 255)),
                abs(((c1 ushr 8) and 255) - ((c2 ushr 8) and 255)),
                abs((c1 and 255) - (c2 and 255)),
            )
        }
        return worst
    }

    private fun maxChannelDiffInfo(a: Bitmap, b: Bitmap): String {
        val pa = IntArray(a.width * a.height)
        val pb = IntArray(b.width * b.height)
        a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        var worst = 0
        var at = 0
        for (i in pa.indices) {
            val c1 = pa[i]; val c2 = pb[i]
            val d = maxOf(
                abs(((c1 ushr 16) and 255) - ((c2 ushr 16) and 255)),
                abs(((c1 ushr 8) and 255) - ((c2 ushr 8) and 255)),
                abs((c1 and 255) - (c2 and 255)),
            )
            if (d > worst) { worst = d; at = i }
        }
        val x = at % a.width; val y = at / a.width
        return "diff=$worst at ($x,$y) rest=${Integer.toHexString(pa[at])} got=${Integer.toHexString(pb[at])}"
    }

    private fun meanChannelDiff(a: Bitmap, b: Bitmap): Double {
        val pa = IntArray(a.width * a.height)
        val pb = IntArray(b.width * b.height)
        a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        var sum = 0L
        for (i in pa.indices) {
            val c1 = pa[i]; val c2 = pb[i]
            sum += abs(((c1 ushr 16) and 255) - ((c2 ushr 16) and 255))
            sum += abs(((c1 ushr 8) and 255) - ((c2 ushr 8) and 255))
            sum += abs((c1 and 255) - (c2 and 255))
        }
        return sum.toDouble() / (pa.size * 3)
    }

    private fun render(view: Uplight): Bitmap =
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun sameColorSpreadKeepsTheRoomLevelConstantWherePicturesOverlap() {
        for (level in listOf(1f, 0.8f, 0.3f)) for (withLamp in listOf(true, false)) {
            val w = 320; val h = 188
            val view = attached(w, h)
            val ours = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = null, withLamp = withLamp)
            // Identical layers and baked pixels, distinct wash identity so Front runs.
            val samePixels = ours.copy(color = LampLight(ours.color.a, ours.color.b xor 1))
            val lineY = if (withLamp) h - 8f else h.toFloat()
            val slitW = if (withLamp) 80f else 0f
            view.draws = Uplight.Draws.ROOM
            view.lamp(ours, w * 0.25f, h.toFloat(), slitW, line = lineY)
            view.level(level)
            val rest = render(view)

            view.prepare(samePixels)
            view.lamp(samePixels, w * 0.25f, h.toFloat(), slitW, revealMs = 1700, line = lineY)
            advance(5)
            var last = 0
            // At scale != 1 (level < 1), ComposeShader on API 34 drops paint filtering against dithered texels (~3 steps);
            // mean difference stays well under 1 step, proving the overlap never raises or shifts the room level.
            val peakLimit = if (level == 1f) 3 else 5
            for (percent in listOf(10, 25, 50, 75, 90)) {
                advance((percent - last) * 17)
                last = percent
                val frame = render(view)
                val diff = maxChannelDiff(rest, frame)
                val mean = meanChannelDiff(rest, frame)
                assertTrue("room level shifted (${maxChannelDiffInfo(rest, frame)}, mean=$mean) at $percent% (level=$level withLamp=$withLamp)", diff <= peakLimit && mean < 2.5)
            }
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun restingPixelsBeforeAndAfterSpreadMatchFreshRest() {
        val themes = listOf(null, homeLight, SetupLight(pale.a, middle, pale.b))
        for (level in listOf(1f, 0.8f, 0.3f)) for (underStack in listOf(false, true)) {
            val w = if (underStack) 240 else 320
            val h = if (underStack) 240 else 188
            val x = if (underStack) w / 2f else w * 0.25f
            val y = if (underStack) h * 0.59f else h.toFloat()
            val lineY = if (underStack) y else h - 8f

            val fresh = attached(w, h)
            val moving = attached(w, h)
            for (t in themes) {
                val wash = setupWash(w.toFloat(), h.toFloat(), underStack = underStack, home = t, withLamp = true)
                fresh.lamp(wash, x, y, 80f, line = lineY)
                fresh.level(level)
                val expected = render(fresh)

                moving.prepare(wash)
                moving.lamp(wash, x, y, 80f, revealMs = 1700, line = lineY)
                moving.level(level)
                render(moving)
                advance(2_000)
                val actual = render(moving)
                assertTrue("rest differs after spread (level=$level underStack=$underStack home=$t)", expected.sameAs(actual))
            }
        }
        // Settings wash (limit == null, no UplightThrow) stays pixel-identical at rest too.
        val settingsView = attached(320, 200)
        val settingsFresh = attached(320, 200)
        for (theme in listOf(Themes.GLASSWORKS, Themes.DUNE)) for (level in listOf(1f, 0.5f)) {
            val light = LampLight.of(theme)
            val wash = UplightMath.Wash(
                320f, 160f, 40f,
                listOf(
                    UplightMath.Layer(12f, 0f, 160f, 190f, .38f, light.b),
                    UplightMath.Layer(-10f, 0f, 128f, 120f, .72f, light.a),
                    UplightMath.Layer(0f, 0f, 58f, 48f, .66f, 0xfff5faff.toInt()),
                ),
                light, UplightMath.Level(.36f, .3f),
            )
            settingsFresh.lamp(wash, 160f, 180f, 120f); settingsFresh.level(level)
            settingsView.lamp(wash, 160f, 180f, 120f, revealMs = 700); settingsView.level(level)
            render(settingsView); advance(900)
            assertTrue("settings rest differs ($theme level=$level)", render(settingsFresh).sameAs(render(settingsView)))
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun interruptedAndDarkSpreadsSettleToIdenticalRestPixels() {
        val w = 320; val h = 188
        val ours = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = null, withLamp = true)
        val home = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = homeLight, withLamp = true)
        val warm = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = SetupLight(pale.a, middle, pale.b), withLamp = true)
        val x = w * 0.25f; val y = h.toFloat(); val lineY = h - 8f

        val freshWarm = attached(w, h).apply { lamp(warm, x, y, 80f, line = lineY); level(0.8f) }
        val expectedWarm = render(freshWarm)

        val interrupted = attached(w, h)
        interrupted.lamp(ours, x, y, 80f, line = lineY); interrupted.level(0.8f); render(interrupted)
        interrupted.prepare(home); interrupted.lamp(home, x, y, 80f, revealMs = 1700, line = lineY); render(interrupted)
        advance(500)
        render(interrupted)
        interrupted.prepare(warm); interrupted.lamp(warm, x, y, 80f, revealMs = 1700, line = lineY); render(interrupted)
        advance(2_000)
        assertTrue("interrupted spread settles to exact rest", expectedWarm.sameAs(render(interrupted)))

        val darkened = attached(w, h)
        darkened.lamp(ours, x, y, 80f, line = lineY); darkened.level(0.8f); render(darkened)
        darkened.prepare(warm); darkened.lamp(warm, x, y, 80f, revealMs = 1700, line = lineY); render(darkened)
        advance(500)
        render(darkened)
        darkened.awake = false
        assertTrue("screen-off mid-spread settles to exact rest", expectedWarm.sameAs(render(darkened)))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun spreadAdvancesFromLampToFarCornerWithoutJumpingAtEnd() {
        val w = 480; val h = 280
        val view = attached(w, h)
        val ours = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = null, withLamp = true)
        val home = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = homeLight, withLamp = true)
        val x = w * 0.246f; val y = h.toFloat(); val lineY = h - 8f
        view.lamp(ours, x, y, 100f, line = lineY)
        val start = render(view)
        view.prepare(home)
        view.lamp(home, x, y, 100f, revealMs = 1700, line = lineY)
        advance(5)
        advance(170) // 10%
        val early = render(view)
        assertFalse("near lamp changes early", start.getPixel(x.toInt(), h - 40) == early.getPixel(x.toInt(), h - 40))
        assertEquals("far corner stays untouched early", start.getPixel(w - 10, 10), early.getPixel(w - 10, 10))
        advance(1_495) // ~98%: front covers the entire glass before t = 1
        val almostDone = render(view)
        advance(200) // past 100%: front is gone
        val done = render(view)
        val endJump = maxChannelDiff(almostDone, done)
        assertTrue("end of spread jumped by $endJump", endJump <= 5)
        val cornerBefore = almostDone.getPixel(w - 10, 10)
        val cornerAfter = done.getPixel(w - 10, 10)
        for (shift in listOf(16, 8, 0)) {
            assertTrue("far corner jumped at shift $shift", abs(((cornerBefore ushr shift) and 255) - ((cornerAfter ushr shift) and 255)) <= 2)
        }
    }
}
