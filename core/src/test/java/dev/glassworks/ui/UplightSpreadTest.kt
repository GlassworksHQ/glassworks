/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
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
import kotlin.math.hypot
import kotlin.math.roundToInt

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
        Uplight.warmedPrograms = 0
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
        Uplight.warmedPrograms = 0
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

    private data class ProgramKey(val draw: String, val shader: String, val filter: String, val modulate: Boolean)

    private class DrawProbe(bitmap: Bitmap) : Canvas(bitmap) {
        var saveLayers = 0
        val shaders: MutableSet<Shader> = Collections.newSetFromMap(IdentityHashMap())
        val keys = mutableListOf<ProgramKey>()
        var zeroAlphaDraws = 0
        private var probing = false

        private inline fun probe(draw: String, paint: Paint?, call: () -> Unit) {
            if (probing) { call(); return }
            probing = true
            try {
                paint?.shader?.let(shaders::add)
                if (paint != null && paint.alpha == 0) {
                    zeroAlphaDraws++
                } else {
                    val modulate = paint != null && paint.alpha < 255
                    keys += ProgramKey(draw, describeShader(paint?.shader), describeFilter(paint?.colorFilter), modulate)
                }
                call()
            } finally {
                probing = false
            }
        }

        override fun saveLayer(bounds: RectF?, paint: Paint?): Int { saveLayers++; return super.saveLayer(bounds, paint) }
        override fun saveLayer(left: Float, top: Float, right: Float, bottom: Float, paint: Paint?): Int { saveLayers++; return super.saveLayer(left, top, right, bottom, paint) }
        override fun saveLayerAlpha(bounds: RectF?, alpha: Int): Int { saveLayers++; return super.saveLayerAlpha(bounds, alpha) }
        override fun saveLayerAlpha(left: Float, top: Float, right: Float, bottom: Float, alpha: Int): Int { saveLayers++; return super.saveLayerAlpha(left, top, right, bottom, alpha) }
        override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) = probe("bitmap", paint) { super.drawBitmap(bitmap, src, dst, paint) }
        override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: Rect, paint: Paint?) = probe("bitmap", paint) { super.drawBitmap(bitmap, src, dst, paint) }
        override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) = probe("bitmap", paint) { super.drawBitmap(bitmap, left, top, paint) }
        override fun drawBitmap(bitmap: Bitmap, matrix: Matrix, paint: Paint?) = probe("bitmap", paint) { super.drawBitmap(bitmap, matrix, paint) }
        override fun drawRect(rect: RectF, paint: Paint) = probe("rect", paint) { super.drawRect(rect, paint) }
        override fun drawRect(r: Rect, paint: Paint) = probe("rect", paint) { super.drawRect(r, paint) }
        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = probe("rect", paint) { super.drawRect(left, top, right, bottom, paint) }
        override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) = probe(roundRectKind(rx, ry, paint), paint) { super.drawRoundRect(rect, rx, ry, paint) }
        override fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float, rx: Float, ry: Float, paint: Paint) = probe(roundRectKind(rx, ry, paint), paint) { super.drawRoundRect(left, top, right, bottom, rx, ry, paint) }
        override fun drawOval(oval: RectF, paint: Paint) = probe("oval", paint) { super.drawOval(oval, paint) }
        override fun drawPath(path: Path, paint: Paint) = probe("path", paint) { super.drawPath(path, paint) }

        private fun roundRectKind(rx: Float, ry: Float, paint: Paint): String = when {
            rx <= 0f && ry <= 0f -> "rect"
            paint.isAntiAlias -> "roundRect(aa)"
            else -> "roundRect"
        }

        private companion object {
            private val modeByNativeInt: Map<Int, String> by lazy {
                val field = PorterDuff.Mode::class.java.getDeclaredField("nativeInt").apply { isAccessible = true }
                PorterDuff.Mode.entries.associate { field.getInt(it) to it.name }
            }

            private fun field(obj: Any, name: String): Any? {
                var c: Class<*>? = obj.javaClass
                while (c != null) {
                    val f = runCatching { c.getDeclaredField(name) }.getOrNull()
                    if (f != null) {
                        f.isAccessible = true
                        return f.get(obj)
                    }
                    c = c.superclass
                }
                return null
            }

            private fun gradientStops(shader: Shader): String {
                val count = (field(shader, "mColorLongs") as? LongArray)?.size
                    ?: (field(shader, "mColors") as? IntArray)?.size
                    ?: return "multi"
                val tile = field(shader, "mTileMode")
                return if (count == 2 && tile == Shader.TileMode.CLAMP) "simple" else "multi"
            }

            private fun describeShader(shader: Shader?): String = when (shader) {
                null -> "none"
                is BitmapShader -> "bitmap"
                is RadialGradient -> "radial(${gradientStops(shader)})"
                is LinearGradient -> "linear(${gradientStops(shader)})"
                is SweepGradient -> "sweep"
                is ComposeShader -> {
                    val a = field(shader, "mShaderA") as? Shader
                    val b = field(shader, "mShaderB") as? Shader
                    val rawMode = field(shader, "mPorterDuffMode") ?: field(shader, "mXferMode") ?: field(shader, "mMode")
                    val mode = when (rawMode) {
                        is Int -> modeByNativeInt[rawMode] ?: "mode=$rawMode"
                        is PorterDuff.Mode -> rawMode.name
                        else -> rawMode?.toString() ?: "?"
                    }
                    "compose(${describeShader(a)},${describeShader(b)},$mode)"
                }
                else -> shader.javaClass.simpleName
            }

            private fun describeFilter(filter: ColorFilter?): String = when (filter) {
                null -> "none"
                is PorterDuffColorFilter -> {
                    val mode = runCatching { PorterDuffColorFilter::class.java.getMethod("getMode").invoke(filter) }.getOrNull()
                        ?: field(filter, "mMode")
                    "blend($mode)"
                }
                is BlendModeColorFilter -> "blend(${filter.mode})"
                else -> filter.javaClass.simpleName
            }
        }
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

            var fadeBaseline: Set<Shader>? = null
            var steadyBaseline: Set<Shader>? = null
            var last = 0
            for (percent in listOf(10, 20, 35, 50, 75, 90)) {
                advance((percent - last) * 17)
                last = percent
                val probe = DrawProbe(Bitmap.createBitmap(480, 280, Bitmap.Config.ARGB_8888))
                view.draw(probe)
                assertEquals("no saveLayer (withLamp=$withLamp level=$level at $percent%)", 0, probe.saveLayers)
                assertTrue("draws with shaders (withLamp=$withLamp level=$level at $percent%)", probe.shaders.isNotEmpty())
                if (percent < 32) {
                    val first = fadeBaseline
                    if (first == null) {
                        fadeBaseline = probe.shaders
                    } else {
                        // During fade-in (first ~31%), only goes's faded mask may change (at most 1 shader with a lamp, 0 without).
                        val created = probe.shaders.filter { s -> first.none { it === s } }
                        val maxNew = if (withLamp) 1 else 0
                        assertTrue(
                            "too many new shaders during fade at $percent% (withLamp=$withLamp level=$level): ${created.map { it.javaClass.simpleName }}",
                            created.size <= maxNew,
                        )
                    }
                } else {
                    val first = steadyBaseline
                    if (first == null) {
                        steadyBaseline = probe.shaders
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
            // At scale != 1 (level < 1), ComposeShader on API 34 drops paint filtering against dithered texels (~3 steps),
            // and holding masked paints at 254/255 adds ~1 step of u8 SRC_OVER rounding; mean stays under 3.0 steps.
            val peakLimit = if (level == 1f) 3 else 5
            for (percent in listOf(10, 25, 50, 75, 90)) {
                advance((percent - last) * 17)
                last = percent
                val frame = render(view)
                val diff = maxChannelDiff(rest, frame)
                val mean = meanChannelDiff(rest, frame)
                assertTrue("room level shifted (${maxChannelDiffInfo(rest, frame)}, mean=$mean) at $percent% (level=$level withLamp=$withLamp)", diff <= peakLimit && mean < 3.0)
            }
        }
        // With room + lamp together (Draws.BOTH), outside the mask stays constant during fade-in AND once the front
        // passes (50..90%, where mask = 1 around the lamp), the full room + lamp + bar matches rest.
        val w = 320; val h = 188
        val lx = w * 0.25f; val ly = h.toFloat(); val lineY = h - 8f
        val view = attached(w, h)
        val ours = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = null, withLamp = true)
        val samePixels = ours.copy(color = LampLight(ours.color.a, ours.color.b xor 1))
        view.draws = Uplight.Draws.BOTH
        view.lamp(ours, lx, ly, 80f, line = lineY)
        view.level(1f)
        val restBoth = render(view)
        view.prepare(samePixels)
        view.lamp(samePixels, lx, ly, 80f, revealMs = 1700, line = lineY)
        advance(5)
        var last = 0
        for (percent in listOf(10, 15, 25)) {
            advance((percent - last) * 17)
            last = percent
            val t = percent / 100f
            val p = Soft.smoothstep(t)
            val p2 = p * p
            val outer = (.34f + (1.80f - .34f) * p + .42f * p2 * p2) / ((.48f + 1f) / 2f)
            val frame = render(view)
            for (py in 0 until h step 2) for (px in 0 until w step 2) {
                val dx = (px - lx) / (.80f * w)
                val dy = (py - (ly + .04f * h)) / (1.15f * h)
                if (hypot(dx.toDouble(), dy.toDouble()) > outer + 0.03) {
                    val c1 = restBoth.getPixel(px, py); val c2 = frame.getPixel(px, py)
                    for (sh in listOf(16, 8, 0)) {
                        val d = abs(((c1 ushr sh) and 255) - ((c2 ushr sh) and 255))
                        assertTrue("BOTH outside mask shifted by $d at ($px,$py) $percent%", d <= 1)
                    }
                }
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
        // Holding masked paints at 254/255 adds 1 step on top of API 34 ComposeShader sampling when front finishes.
        assertTrue("end of spread jumped by $endJump", endJump <= 6)
        val cornerBefore = almostDone.getPixel(w - 10, 10)
        val cornerAfter = done.getPixel(w - 10, 10)
        for (shift in listOf(16, 8, 0)) {
            assertTrue("far corner jumped at shift $shift", abs(((cornerBefore ushr shift) and 255) - ((cornerAfter ushr shift) and 255)) <= 2)
        }
        // Large-letter wall layout (lamp at x = 128/960 of width) must also clear its far top-right corner before t = 1.
        val xlView = attached(w, h)
        val xlX = w * (128f / 960f)
        xlView.lamp(ours, xlX, h.toFloat(), 60f, line = lineY)
        render(xlView)
        xlView.prepare(home)
        xlView.lamp(home, xlX, h.toFloat(), 60f, revealMs = 1700, line = lineY)
        advance(5)
        advance(1_665) // 98%
        val xlAlmost = render(xlView)
        advance(200)
        val xlDone = render(xlView)
        val xlCornerBefore = xlAlmost.getPixel(w - 1, 0)
        val xlCornerAfter = xlDone.getPixel(w - 1, 0)
        for (shift in listOf(16, 8, 0)) {
            assertTrue(
                "WALL_XL far corner jumped (${Integer.toHexString(xlCornerBefore)} -> ${Integer.toHexString(xlCornerAfter)})",
                abs(((xlCornerBefore ushr shift) and 255) - ((xlCornerAfter ushr shift) and 255)) <= 3,
            )
        }
    }

    private fun renderView(v: View): Bitmap =
        Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    private fun overlayPair(w: Int, h: Int): Triple<FrameLayout, View, Uplight> {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(5))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity).apply { setBackgroundColor(Color.WHITE) }
        val night = View(activity).apply { background = ColorDrawable(Themes.GLASSWORKS.dark.ground) }
        val light = Uplight(activity)
        root.addView(night, FrameLayout.LayoutParams(w, h))
        root.addView(light, FrameLayout.LayoutParams(w, h))
        activity.setContentView(root, ViewGroup.LayoutParams(w, h))
        advance(50)
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        return Triple(root, night, light)
    }

    private fun mainRoomReference(w: Int, h: Int, ours: UplightMath.Wash, home: UplightMath.Wash, x: Float, y: Float, level: Float, seen: Float, t: Float): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        val nightPaint = Paint().apply { color = Themes.GLASSWORKS.dark.ground; alpha = (seen * 255).roundToInt() }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), nightPaint)

        val viewLayer = c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), (seen * 255).roundToInt())
        val scale = ours.level.scale(level)
        val half = ours.width * scale / 2f
        val box = RectF(x - half, y - ours.above * scale, x + half, y + ours.below * scale)
        val roomAlpha = (ours.level.opacity(level) * 0.70f * 255).roundToInt()
        val bw = ours.width.toInt()
        val bh = ours.height.toInt()
        val oldBmp = Uplight.picture(bw, bh, ours.bake(bw, bh, false))
        val newBmp = Uplight.picture(bw, bh, home.bake(bw, bh, false))

        val roomLayer = c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), roomAlpha)
        c.drawBitmap(oldBmp, null, box, Paint(Paint.FILTER_BITMAP_FLAG))
        val p = Soft.smoothstep(t)
        val p2 = p * p
        val maskScale = (.34f + (1.80f - .34f) * p + .42f * p2 * p2) / ((.48f + 1f) / 2f)
        val maskColors = IntArray(9) { i -> if (i == 0) 0xff000000.toInt() else ((1f - Soft.smoothstep((i - 1) / 7f)) * 255).roundToInt() shl 24 }
        val maskStops = FloatArray(9) { i -> if (i == 0) 0f else .48f + (1f - .48f) * ((i - 1) / 7f) }
        val mask = RadialGradient(0f, 0f, 1f, maskColors, maskStops, Shader.TileMode.CLAMP)
        val mMask = Matrix().apply { setScale(.80f * w * maskScale, 1.15f * h * maskScale); postTranslate(0f, .04f * h) }
        mask.setLocalMatrix(mMask)
        val img = BitmapShader(newBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        c.save()
        c.translate(x, y)
        box.offset(-x, -y)
        img.setLocalMatrix(Matrix().apply { setScale(box.width() / bw, box.height() / bh); postTranslate(box.left, box.top) })
        val brush = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            shader = ComposeShader(img, mask, PorterDuff.Mode.DST_IN)
            alpha = (255 * Soft.smoothstep(t * 3.2f)).roundToInt()
        }
        c.drawRect(box, brush)
        c.restore()
        c.restoreToCount(roomLayer)
        c.restoreToCount(viewLayer)
        return out
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun translucentOverlayFadeMatchesMainCompositingMidSpread() {
        val w = 240; val h = 140
        val x = w * 0.25f; val y = h.toFloat(); val lineY = h - 6f
        val ours = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = null, withLamp = true)
        val home = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = homeLight, withLamp = true)
        val samePixels = ours.copy(color = LampLight(ours.color.a, ours.color.b xor 1))

        for (level in listOf(0.2f, 1f)) {
            // Different colors against main's saveLayerAlpha reference at seen = 0.5 over white.
            val (root, night, light) = overlayPair(w, h)
            light.draws = Uplight.Draws.ROOM
            light.lamp(ours, x, y, 60f, line = lineY)
            light.level(level)
            renderView(root)
            night.alpha = 0.5f
            light.alpha = 0.5f
            light.prepare(home)
            light.lamp(home, x, y, 60f, revealMs = 1700, line = lineY)
            advance(5 + 850) // 50%
            val actual = renderView(root)
            val ref = mainRoomReference(w, h, ours, home, x, y, level, 0.5f, 0.5f)
            val diff = maxChannelDiff(ref, actual)
            assertTrue("overlay fade differed from main (${maxChannelDiffInfo(ref, actual)}) at level=$level", diff <= 2)

            // Same colors at seen = 0.5 over white: no visible front anywhere in the covered room.
            val (root2, night2, light2) = overlayPair(w, h)
            light2.draws = Uplight.Draws.ROOM
            light2.lamp(ours, x, y, 60f, line = lineY)
            light2.level(level)
            night2.alpha = 0.5f
            light2.alpha = 0.5f
            val restFaded = renderView(root2)
            light2.prepare(samePixels)
            light2.lamp(samePixels, x, y, 60f, revealMs = 1700, line = lineY)
            advance(5 + 850)
            val midFaded = renderView(root2)
            val sameDiff = maxChannelDiff(restFaded, midFaded)
            assertTrue("front visible during overlay fade (${maxChannelDiffInfo(restFaded, midFaded)}) at level=$level", sameDiff <= 2)
        }

        // Fade starting and ending mid-spread, plus an ancestor container fading mid-spread.
        val (root, night, light) = overlayPair(w, h)
        light.draws = Uplight.Draws.ROOM
        light.lamp(ours, x, y, 60f, line = lineY)
        light.level(0.2f)
        renderView(root)
        light.prepare(home)
        light.lamp(home, x, y, 60f, revealMs = 1700, line = lineY)
        advance(5 + 425) // 25%: opaque fast path
        val probeOpaque = DrawProbe(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        light.draw(probeOpaque)
        assertEquals("opaque mid-spread uses fast path", 0, probeOpaque.saveLayers)

        // Start overlay fade mid-spread (50%): switches to saveLayerAlpha matching main.
        night.alpha = 0.5f
        light.alpha = 0.5f
        advance(425) // 50%
        val fadedMid = renderView(root)
        val refMid = mainRoomReference(w, h, ours, home, x, y, 0.2f, 0.5f, 0.5f)
        assertTrue("mid-spread fade start (${maxChannelDiffInfo(refMid, fadedMid)})", maxChannelDiff(refMid, fadedMid) <= 2)

        // End fade mid-spread (75%): returns to opaque fast path (zero saveLayer).
        night.alpha = 1f
        light.alpha = 1f
        advance(425) // 75%
        val probeBack = DrawProbe(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        light.draw(probeBack)
        assertEquals("returning to alpha 1 restores fast path", 0, probeBack.saveLayers)

        // Ancestor fade: parent container at alpha = 0.5 also triggers slow path (saveLayer).
        root.alpha = 0.5f
        val probeAncestor = DrawProbe(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        light.draw(probeAncestor)
        assertTrue("ancestor alpha < 1 falls back to saveLayer", probeAncestor.saveLayers > 0)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun lampTipsAndSlitEdgesCrossfadeSmoothlyWithoutMidpointJump() {
        val red = SetupLight(0xffff0000.toInt(), 0xffff0000.toInt(), 0xffff0000.toInt())
        val blue = SetupLight(0xff0000ff.toInt(), 0xff0000ff.toInt(), 0xff0000ff.toInt())
        val w = 240; val h = 140
        val x = w / 2f; val y = h - 20f

        for (withLamp in listOf(true, false)) {
            // 1. Saturated red -> blue across p = 0.5: no jump at the bar's translucent tips or slit's AA edges.
            val view = attached(w, h)
            val fromWash = setupWash(w.toFloat(), h.toFloat(), underStack = !withLamp, home = red, withLamp = withLamp)
            val toWash = setupWash(w.toFloat(), h.toFloat(), underStack = !withLamp, home = blue, withLamp = withLamp)
            view.draws = Uplight.Draws.LAMP
            val slitW = 120f
            view.lamp(fromWash, x, y, slitW, line = y)
            render(view)
            view.prepare(toWash)
            view.lamp(toWash, x, y, slitW, revealMs = 1700, line = y)
            advance(5)
            val frames = mutableListOf<Bitmap>()
            var last = 0
            for (percent in listOf(48, 49, 50, 51, 52)) {
                advance((percent - last) * 17)
                last = percent
                frames += render(view)
            }
            val roi = Rect((x - slitW / 2f - 4f).toInt(), (y - 10f).toInt(), (x + slitW / 2f + 4f).toInt(), (y + 10f).toInt())
            fun roiMaxDiff(a: Bitmap, b: Bitmap): Int {
                var worst = 0
                for (py in roi.top until roi.bottom) for (px in roi.left until roi.right) {
                    val c1 = a.getPixel(px, py); val c2 = b.getPixel(px, py)
                    for (sh in listOf(16, 8, 0)) worst = maxOf(worst, abs(((c1 ushr sh) and 255) - ((c2 ushr sh) and 255)))
                }
                return worst
            }
            val steps = (0 until frames.lastIndex).map { roiMaxDiff(frames[it], frames[it + 1]) }
            val ordinary = maxOf(steps.first(), steps.last())
            assertTrue(
                "midpoint jump in line (withLamp=$withLamp, steps=$steps, ordinary=$ordinary)",
                steps[1] <= ordinary + 2 && steps[2] <= ordinary + 2,
            )

            // 2. Same colors on both sides: bar tips and slit edges keep constant brightness all move.
            // Keep the bar's cast clear of the bar ROI (above/below minimal) so this isolates the bar's own haze + line tips.
            val sameView = attached(w, h)
            val lineWash = if (withLamp) {
                val base = checkNotNull(fromWash.lamp)
                fromWash.copy(lamp = base.copy(width = 4f, above = 2f, below = 2f))
            } else {
                fromWash
            }
            val sameWash = lineWash.copy(color = LampLight(lineWash.color.a, lineWash.color.b xor 1))
            sameView.draws = Uplight.Draws.LAMP
            sameView.lamp(lineWash, x, y, slitW, line = y)
            val rest = render(sameView)
            sameView.prepare(sameWash)
            sameView.lamp(sameWash, x, y, slitW, revealMs = 1700, line = y)
            advance(5)
            var lastSame = 0
            for (percent in listOf(10, 25, 50, 75, 90)) {
                advance((percent - lastSame) * 17)
                lastSame = percent
                val frame = render(sameView)
                val diff = roiMaxDiff(rest, frame)
                // Three stacked u8 SRC_ATOP+ADD draws (hazeA, hazeB, line) can round by up to 1 step each (<= 3 vs ~32 when tips double up).
                assertTrue("line brightness shifted by $diff at $percent% (withLamp=$withLamp)", diff <= 3)
            }
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun oldPictureStaysStillOutsideTheMaskDuringFade() {
        val w = 390; val h = 760
        val lx = 195f; val ly = 316f
        val view = attached(w, h)
        // Use SetupLamp's PHONE geometry (l.width = 170, throw width = 170 * 5.2 = 884) so the cast reaches past the mask.
        fun phoneWash(home: SetupLight?): UplightMath.Wash {
            val room = if (home == null) UplightMath.setup(w.toFloat(), h.toFloat(), underStack = true)
            else UplightMath.setup(w.toFloat(), h.toFloat(), home = LampLight(home.a, home.b), middle = home.middle, underStack = true)
            val light = if (home == null) LampLight.GLASSWORKS else UplightThrow.colors(home.a, home.middle, home.b)
            return room.copy(lamp = UplightThrow(width = 170f * 5.2f, above = ly * 1.25f, below = 92f, under = true, thick = 3.5f, light = light))
        }
        val ours = phoneWash(null)
        val home = phoneWash(homeLight)
        view.draws = Uplight.Draws.BOTH
        view.lamp(ours, lx, ly, 170f, line = ly)
        val start = render(view)

        view.prepare(home)
        view.lamp(home, lx, ly, 170f, revealMs = 1700, line = ly)
        advance(5)
        var elapsed = 0
        var firstFade: Bitmap? = null
        // Check across the entire fade (t < 31.25%), including 12.5% (210 ms) where a 2-draw split dips most.
        // Compare against both the first fade frame (identical ComposeShader sampling -> <= 1) and rest at (25, 316).
        for (ms in listOf(85, 170, 210, 255, 340, 425, 510)) {
            advance(ms - elapsed)
            elapsed = ms
            val t = ms / 1700f
            val p = Soft.smoothstep(t)
            val p2 = p * p
            val outer = (.34f + (1.80f - .34f) * p + .42f * p2 * p2) / ((.48f + 1f) / 2f)
            val frame = render(view)
            val baseline = firstFade ?: frame.also { firstFade = it }
            var worst = 0
            var worstAt = ""
            for (py in 0 until h step 4) for (px in 0 until w step 4) {
                val dx = (px - lx) / (.80f * w)
                val dy = (py - (ly + .04f * h)) / (1.15f * h)
                // Outside the mask's outer edge (and clear of the lamp bar/haze itself).
                if (hypot(dx.toDouble(), dy.toDouble()) > outer + 0.03 && (abs(py - ly) > 30f || abs(px - lx) > 130f)) {
                    val c1 = baseline.getPixel(px, py); val c2 = frame.getPixel(px, py)
                    for (sh in listOf(16, 8, 0)) {
                        val d = abs(((c1 ushr sh) and 255) - ((c2 ushr sh) and 255))
                        if (d > worst) { worst = d; worstAt = "($px,$py) ${Integer.toHexString(c1)}->${Integer.toHexString(c2)}" }
                    }
                }
            }
            assertTrue("old picture shifted outside mask at ${ms}ms: diff=$worst at $worstAt", worst <= 1)
            // Explicitly check (25, 316) at 12.5% (210 ms) against both start and firstFade: no dip during fade.
            if (ms == 210) {
                val cStart = start.getPixel(25, 316)
                val cBase = baseline.getPixel(25, 316)
                val cNow = frame.getPixel(25, 316)
                for (sh in listOf(16, 8, 0)) {
                    assertTrue(
                        "(25,316) shifted vs fade start: ${Integer.toHexString(cBase)}->${Integer.toHexString(cNow)}",
                        abs(((cBase ushr sh) and 255) - ((cNow ushr sh) and 255)) <= 1,
                    )
                    // No darkening dip relative to rest (allowing up to 2 steps of API 34 nearest-vs-bilinear grain).
                    assertTrue(
                        "(25,316) dipped vs rest: ${Integer.toHexString(cStart)}->${Integer.toHexString(cNow)}",
                        ((cStart ushr sh) and 255) - ((cNow ushr sh) and 255) <= 2,
                    )
                }
            }
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun everyProgramKeyUsedDuringSpreadIsAlreadyLinkedBeforeItStarts() {
        for (withLamp in listOf(true, false)) for (level in listOf(1f, 0.8f, 0.2f)) {
            Uplight.warmedPrograms = 0
            val view = attached(480, 280)
            val ours = setupWash(480f, 280f, underStack = false, home = null, withLamp = withLamp)
            val home = setupWash(480f, 280f, underStack = false, home = homeLight, withLamp = withLamp)
            val lineY = if (withLamp) 268f else 280f
            view.lamp(ours, 118f, 280f, 120f, line = lineY)
            view.level(level)

            val restProbe = DrawProbe(Bitmap.createBitmap(480, 280, Bitmap.Config.ARGB_8888))
            view.draw(restProbe)
            val restKeys = restProbe.keys.toSet()
            assertTrue("rest draws keys (withLamp=$withLamp level=$level)", restKeys.isNotEmpty())

            // Early link: at most one new program key per frame, never using alpha == 0.
            view.warmSpread()
            val earlyKeys = LinkedHashSet<ProgramKey>()
            for (step in 0 until Uplight.WARM_STEPS) {
                val probe = DrawProbe(Bitmap.createBitmap(480, 280, Bitmap.Config.ARGB_8888))
                view.draw(probe)
                assertEquals("early link step $step must not draw alpha=0", 0, probe.zeroAlphaDraws)
                val added = probe.keys.filter { it !in restKeys && it !in earlyKeys }.distinct()
                assertTrue("more than 1 program linked on warm frame $step: $added", added.size <= 1)
                earlyKeys.addAll(added)
                advance(15)
            }
            assertEquals("all warm steps ran", Uplight.WARM_STEPS, Uplight.warmedPrograms)
            val known = restKeys + earlyKeys

            // Run the entire 1700 ms spread, sampled every 15 ms (~60 fps).
            view.prepare(home)
            view.lamp(home, 118f, 280f, 120f, revealMs = 1700, line = lineY)
            val firstUnlinked = LinkedHashSet<ProgramKey>()
            val midUnlinked = LinkedHashSet<ProgramKey>()
            val seenInMove = LinkedHashSet<ProgramKey>()
            var activeFrames = 0
            for (frame in 0..115) {
                advance(15)
                val probe = DrawProbe(Bitmap.createBitmap(480, 280, Bitmap.Config.ARGB_8888))
                view.draw(probe)
                assertEquals("no saveLayer on frame $frame (withLamp=$withLamp level=$level)", 0, probe.saveLayers)
                if (view.colorNow != ours.color && view.colorNow != home.color) activeFrames++
                for (k in probe.keys) {
                    if (k !in known) {
                        if (seenInMove.isEmpty() || activeFrames <= 1) firstUnlinked += k else midUnlinked += k
                    }
                    seenInMove += k
                }
            }
            assertTrue("spread played (withLamp=$withLamp level=$level)", activeFrames > 10)
            assertTrue(
                "unlinked keys during spread (withLamp=$withLamp level=$level) first=$firstUnlinked mid=$midUnlinked known=$known",
                firstUnlinked.isEmpty() && midUnlinked.isEmpty(),
            )
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun earlyLinkChangesNoPixelAndDrawsNothingOnceDone() {
        for (withLamp in listOf(true, false)) for (level in listOf(1f, 0.2f)) {
            Uplight.warmedPrograms = 0
            val w = 320; val h = 188
            val view = attached(w, h)
            val ours = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = null, withLamp = withLamp)
            val lineY = if (withLamp) h - 8f else h.toFloat()
            view.lamp(ours, w * 0.25f, h.toFloat(), 80f, line = lineY)
            view.level(level)

            val restBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val restProbe = DrawProbe(restBmp)
            view.draw(restProbe)
            val restDraws = restProbe.keys.size

            view.warmSpread()
            for (step in 0 until Uplight.WARM_STEPS) {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val probe = DrawProbe(bmp)
                view.draw(probe)
                assertEquals("step $step adds exactly 1 warm draw", restDraws + 1, probe.keys.size)
                assertEquals("step $step uses non-zero alpha", 0, probe.zeroAlphaDraws)
                assertTrue("step $step changed pixels (withLamp=$withLamp level=$level)", restBmp.sameAs(bmp))

                // A second draw in the same frame before the next vsync must not advance to the next warm step.
                val sameFrame = DrawProbe(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
                view.draw(sameFrame)
                assertEquals("at most 1 warm draw per frame (step $step)", restDraws, sameFrame.keys.size)
                advance(15)
            }

            // Once done, further frames and repeat warmSpread() calls draw nothing extra.
            val doneBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val doneProbe = DrawProbe(doneBmp)
            view.draw(doneProbe)
            assertEquals("no warm draws after completion", restDraws, doneProbe.keys.size)
            assertTrue("pixels match rest after completion", restBmp.sameAs(doneBmp))

            view.warmSpread()
            val repeatProbe = DrawProbe(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
            view.draw(repeatProbe)
            assertEquals("repeat warmSpread draws nothing once done", restDraws, repeatProbe.keys.size)
        }

        // Re-arms after trimMemory(TRIM_MEMORY_UI_HIDDEN) and after screen off -> wake, and yields if a move starts.
        Uplight.warmedPrograms = 0
        val w = 320; val h = 188
        val view = attached(w, h)
        val ours = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = null, withLamp = true)
        val home = setupWash(w.toFloat(), h.toFloat(), underStack = false, home = homeLight, withLamp = true)
        view.lamp(ours, w * 0.25f, h.toFloat(), 80f, line = h - 8f)
        val restProbe = DrawProbe(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        view.draw(restProbe)
        val restDraws = restProbe.keys.size

        view.warmSpread()
        repeat(Uplight.WARM_STEPS) { view.draw(DrawProbe(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))); advance(15) }
        assertEquals(Uplight.WARM_STEPS, Uplight.warmedPrograms)

        (view.context.applicationContext as Application).onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals("trimMemory UI_HIDDEN re-arms warming", 0, Uplight.warmedPrograms)
        view.warmSpread()
        val afterTrim = DrawProbe(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        view.draw(afterTrim)
        assertEquals("warms again after trimMemory", restDraws + 1, afterTrim.keys.size)
        assertEquals(1, Uplight.warmedPrograms)

        view.awake = false
        view.awake = true
        assertEquals("screen wake re-arms warming", 0, Uplight.warmedPrograms)
        view.warmSpread()
        repeat(2) { view.draw(DrawProbe(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))); advance(15) }
        assertEquals(2, Uplight.warmedPrograms)

        // Starting a spread mid-warm cancels warming and plays the move directly.
        view.prepare(home)
        view.lamp(home, w * 0.25f, h.toFloat(), 80f, revealMs = 1700, line = h - 8f)
        advance(200)
        view.draw(DrawProbe(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)))
        assertEquals("spread cancels in-progress warming", 2, Uplight.warmedPrograms)
        assertFalse("spread plays even if early link did not finish", view.colorNow == ours.color || view.colorNow == home.color)
    }
}
