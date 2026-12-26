package dev.glassworks.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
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

    @Test fun setup() {
        val view = light()
        fun glass(w: Int, h: Int, x: Float, y: Float, limit: Double) {
            for (home in listOf(null, pale)) {
                val wash = UplightMath.setup(w.toFloat(), h.toFloat(), y, limit, home, middle)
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
        glass(1440, 720, 354f, 720f, .165)
        glass(480, 480, 240f, 282f, .09)
        glass(800, 1280, 400f, 650f, .098)
        glass(390, 844, 195f, 410f, .12)
    }

    /** Settings' 300 dp column. Its light reaches behind the list. */
    @Test fun settings() {
        val view = light()
        val dp = view.resources.displayMetrics.density
        val w = 980f * dp
        val h = (440f + 44f) * dp
        val colors = LampLight.GLASSWORKS
        val wash = UplightMath.Wash(w, 440f * dp, 44f * dp, listOf(
            Layer(.04f * w, 0f, .50f * w, .98f * h, .38f, colors.b),
            Layer(-.03f * w, 0f, .40f * w, .62f * h, .72f, colors.a),
            Layer(0f, 0f, .18f * w, .24f * h, .66f, 0xfff5faff.toInt()),
        ), colors, UplightMath.Level(.36f, .3f))
        val x = 1440f - 150f * dp
        val y = 720f - 16f * dp
        view.lamp(wash, x, y, 138f * dp)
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
        val sky = b.getPixel(900, 620)
        check(android.graphics.Color.blue(sky) > android.graphics.Color.red(sky))
        view.lamp(wash, x, y, 138f * dp, maxHeight = 72f)
        view.draw(canvas)
        assertEquals(Themes.GLASSWORKS.dark.ground, b.getPixel(x.toInt(), y.toInt() - 80))
        assertEquals(1, count)
    }

    @Test fun theHomeWaitsForItsPictureThenSpreadsFromTheLamp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val a = Mockup.activity()
        val view = Uplight(a).apply { setBackgroundColor(Themes.GLASSWORKS.dark.ground) }
        a.setContentView(view)
        val clock = shadowOf(Looper.getMainLooper())
        fun frames(n: Int) = repeat(n) { clock.idleFor(Duration.ofMillis(16)) }
        frames(3)
        Mockup.layout(view, 480, 480)
        val b = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        val ours = UplightMath.setup(480f, 480f, 282f, .09)
        val home = UplightMath.setup(480f, 480f, 282f, .09, pale, middle)
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
        Settings.Global.putFloat(view.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        view.lamp(ours, 240f, 282f, 0f)
        view.draw(canvas)
        val near = b.getPixel(240, 282)
        val far = b.getPixel(15, 15)
        lateinit var bakeHome: Runnable
        Uplight.bakeOn = { bakeHome = it }
        view.lamp(home, 240f, 282f, 0f, reveal = true)
        view.draw(canvas)
        assertEquals(near, b.getPixel(240, 282))
        assertEquals(ours.color, view.colorNow)
        check(view.isAttachedToWindow && Motion.animatorsOn(view.context))
        bakeHome.run()
        assertEquals("before the first frame", ours.color, view.colorNow)
        frames(46)
        view.draw(canvas)
        assertNotEquals(ours.color, view.colorNow)
        assertNotEquals("during the reveal", home.color, view.colorNow)
        assertNotEquals(near, b.getPixel(240, 282))
        assertEquals(far, b.getPixel(15, 15))
        frames(70)
        view.draw(canvas)
        assertEquals(home.color, view.colorNow)
        assertNotEquals(far, b.getPixel(15, 15))

        Settings.Global.putFloat(view.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        Uplight.bakeOn = { it.run() }
        view.lamp(ours, 240f, 282f, 0f, reveal = true)
        view.draw(canvas)
        assertEquals(ours.color, view.colorNow)
        assertEquals(near, b.getPixel(240, 282))
        view.level(0f, 550)
        view.draw(canvas)
        val dim = b.getPixel(240, 282)
        assertNotEquals(near, dim)
        Settings.Global.putFloat(view.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        view.level(1f, 550)
        frames(6)
        view.draw(canvas)
        assertNotEquals(dim, b.getPixel(240, 282))
        assertNotEquals(near, b.getPixel(240, 282))
        view.level(0f)
        frames(40)
        view.draw(canvas)
        assertEquals(dim, b.getPixel(240, 282))
    }
}
