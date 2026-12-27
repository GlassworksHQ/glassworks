/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.setup.SetupLamp
import dev.glassworks.setup.StageShape
import dev.glassworks.theme.Themes
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The lights alone, to look for grain and stripes at 1:1 (#4709), and what a slow panel shows until they're baked (#4708). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UplightGrainMockups {
    @get:Rule val lightInPlace = LightInPlace()
    @Before fun setUp() { assumeTrue(Mockup.dir != null) }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun s1() = lights(1440, 720)
    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi") fun wide1024() = lights(1024, 600)
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun square() = lights(480, 480)

    private val homes = listOf("ours" to SetupLight.BRAND, "amber" to SetupLight.of("#fbbf6b", "#2dd4bf")!!, "pale" to SetupLight.of("#f5e6c8", "#c9dde8")!!)

    private fun lights(w: Int, h: Int) {
        each(w, h, "")
        // No memory for a whole one: the sketch stays.
        val whole = Uplight.picture
        Uplight.picture = { pw, ph, px -> if (pw * ph > 20_000) throw OutOfMemoryError("mock-up") else whole(pw, ph, px) }
        try { each(w, h, "-sketch") } finally { Uplight.picture = whole }
    }

    private fun each(w: Int, h: Int, what: String) {
        fun save(name: String, v: View) { Mockup.layout(v, w, h); Mockup.idle(); Mockup.layout(v, w, h); Mockup.save("grain-$name-${w}x$h$what", v, w, h) }
        for ((name, home) in homes) {
            val a = Mockup.activity()
            val lamp = SetupLamp(a)
            val all = FrameLayout(a).apply { lamp.into(this) }
            a.setContentView(all, ViewGroup.LayoutParams(-1, -1))
            val dp = a.resources.displayMetrics.density
            val shape = StageShape.of(w / dp, h / dp)
            lamp.glass(w.toFloat(), h.toFloat(), shape)
            lamp.place(shape.lamp.x * dp, shape.lamp.y * dp)
            lamp.level(1f)
            lamp.lamp(home)
            save("setup-$name", all)
        }
        val night = Themes.GLASSWORKS.dark.ground
        for ((name, colors) in listOf("ours" to LampLight.GLASSWORKS, "pale" to LampLight(0xfff5e6c8.toInt(), 0xffc9dde8.toInt()))) {
            val a = Mockup.activity()
            val dp = a.resources.displayMetrics.density
            val light = Uplight(a).apply { setBackgroundColor(night) }
            a.setContentView(light, ViewGroup.LayoutParams(-1, -1))
            // As a settings page has it (LitPage.wash).
            val wide = 1080f * dp
            val box = (330f + 42f) * dp
            light.lamp(UplightMath.Wash(wide, 330f * dp, 42f * dp, listOf(
                UplightMath.Layer(.04f * wide, 0f, .50f * wide, .98f * box, .38f, colors.b),
                UplightMath.Layer(-.03f * wide, 0f, .40f * wide, .62f * box, .72f, colors.a),
                UplightMath.Layer(0f, 0f, .18f * wide, .24f * box, .66f, 0xfff5faff.toInt()),
            ), colors, UplightMath.Level(.36f, .3f)), w / 2f, h - 40f * dp, 210f * dp)
            save("settings-$name", light)
            val offline = Uplight(a).apply { setBackgroundColor(night); color = colors; lamps(listOf(true)) }
            a.setContentView(offline, ViewGroup.LayoutParams(-1, -1))
            save("offline-$name", offline)
        }
    }
}
