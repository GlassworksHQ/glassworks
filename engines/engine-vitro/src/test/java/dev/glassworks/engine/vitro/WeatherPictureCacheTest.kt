/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.view.View
import android.view.animation.ScaleAnimation
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.WeatherIconView
import dev.glassworks.engine.vitro.ui.HaWeatherSvg
import dev.glassworks.engine.vitro.ui.VitroImageCache
import java.lang.management.ManagementFactory
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WeatherPictureCacheTest {
    private class Probe : Canvas(Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)) {
        var paths = 0
        var pictures = 0
        var last: Bitmap? = null

        override fun drawPath(path: Path, paint: Paint) {
            paths++
        }

        override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) {
            pictures++
            last = bitmap
        }
    }

    private fun icon(side: Int = 72) = WeatherIconView(RuntimeEnvironment.getApplication()).apply {
        layout(0, 0, side, side)
        setCondition("rainy")
    }

    @Test fun warmFramesReuseOnePictureWithoutReadingThemeOrDrawingPaths() {
        val view = icon()
        val colors = object : HashMap<String, String>() {
            var reads = 0
            override fun get(key: String): String? {
                reads++
                return super.get(key)
            }
        }
        view.themeVars = colors
        val canvas = Probe()
        repeat(100) { view.draw(canvas) }
        val first = canvas.last
        colors.reads = 0
        canvas.paths = 0
        canvas.pictures = 0
        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val start = bean.currentThreadAllocatedBytes
        repeat(100) { view.draw(canvas) }
        val bytes = bean.currentThreadAllocatedBytes - start
        println("Warm draws x100 reads=${colors.reads} paths=${canvas.paths} pictures=${canvas.pictures} bytes=$bytes")
        assertEquals(0, colors.reads)
        assertEquals(0, canvas.paths)
        assertEquals(100, canvas.pictures)
        assertTrue("allocated $bytes bytes", bytes < 100 * 64)
        icon().draw(canvas)
        assertSame(first, canvas.last)
    }

    @Test fun scalingTheParentAfterRecordingFiltersTheStoredPicture() {
        val view = icon()
        val parent = FrameLayout(view.context).apply {
            addView(view)
            pivotX = 0f
            pivotY = 0f
        }
        val source = bitmap(view)
        val recording = Picture()
        view.draw(recording.beginRecording(view.width, view.height))
        recording.endRecording()

        // Only the parent changes. Replay the original drawing without asking the icon to draw again.
        parent.scaleX = 1.5f
        parent.scaleY = 1.5f
        fun scaled(draw: (Canvas) -> Unit): Bitmap {
            val out = Bitmap.createBitmap(108, 108, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.concat(parent.matrix)
            draw(canvas)
            return out
        }
        val filtered = scaled { it.drawBitmap(source, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG)) }
        val nearest = scaled { it.drawBitmap(source, 0f, 0f, Paint().apply { isFilterBitmap = false }) }
        assertTrue("scale must distinguish the two sampling modes", !filtered.sameAs(nearest))
        val replay = scaled { it.drawPicture(recording) }
        assertTrue("recorded icon should use filtered sampling", filtered.sameAs(replay))
    }

    @Test fun transformedAndOversizedPicturesStillDrawTheOriginalPaths() {
        val view = icon()
        val parent = FrameLayout(view.context).apply { addView(view) }
        fun paths(canvas: Probe = Probe()) {
            view.draw(canvas)
            assertEquals(6, canvas.paths)
            assertEquals(0, canvas.pictures)
        }
        view.draw(Probe())
        paths(Probe().apply { scale(1.5f, 1.5f) })
        paths(Probe().apply { rotate(45f) })
        paths(Probe().apply { skew(0f, 0.125f) })
        paths(Probe().apply { translate(0.5f, 0f) })
        parent.scaleY = 1.1f
        paths()
        parent.scaleY = 1f
        parent.animation = ScaleAnimation(1f, 2f, 1f, 2f)
        paths()
        parent.clearAnimation()
        view.layout(0, 0, 73, 72)
        paths()
        view.layout(0, 0, 257, 257)
        paths()
        view.layout(0, 0, 72, 72)
        val moved = Probe().apply { translate(3f, 5f) }
        view.draw(moved)
        assertEquals(1, moved.pictures)
        view.setCondition("exceptional")
        view.draw(moved)
        assertEquals(1, moved.paths)
    }

    @Test fun twoLargePicturesFillTheBudgetAndLowMemoryEvictsEvenForLiveViews() {
        val sun = icon(256).apply { setCondition("sunny") }
        val moon = icon(256).apply { setCondition("clear-night") }
        val rain = icon(256)
        val first = bitmap(sun)
        val second = bitmap(moon)
        assertEquals(512 * 1024, first.allocationByteCount + second.allocationByteCount)
        assertSame(first, bitmap(sun))
        val third = bitmap(rain)
        assertSame(first, bitmap(sun))
        assertNotSame(second, bitmap(moon))
        val latestMoon = bitmap(moon)
        val fourth = bitmap(rain)
        assertNotSame(third, fourth)
        VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertNotSame(fourth, bitmap(rain))
        assertNotSame(latestMoon, bitmap(moon))
    }

    private fun bitmap(icon: WeatherIconView) = checkNotNull(Probe().apply { icon.draw(this) }.last)

    @Test fun actualSizeAndDensityBothMatter() {
        val app = RuntimeEnvironment.getApplication()
        val view = icon()
        val first = bitmap(view)
        view.layout(0, 0, 48, 48)
        assertEquals(48, bitmap(view).width)
        view.layout(0, 0, 72, 72)
        assertSame(first, bitmap(view))
        val config = Configuration(app.resources.configuration).apply { densityDpi += 80 }
        val denser = WeatherIconView(app.createConfigurationContext(config)).apply {
            layout(0, 0, 72, 72)
            setCondition("rainy")
        }
        assertNotSame(first, bitmap(denser))
    }

    @Test fun scalingAndFractionalTranslationArePixelIdenticalToDrawingPaths() {
        val view = icon()
        val expected = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
        val actual = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
        val svg = checkNotNull(HaWeatherSvg.forCondition("rainy"))
        for (scale in listOf(0.9f, 1f, 1.2f, 2f)) for (offset in listOf(0f, 0.5f)) {
            fun target(image: Bitmap): Canvas {
                image.eraseColor(0)
                return Canvas(image).apply {
                    translate(offset, offset)
                    scale(scale, scale)
                }
            }
            svg.draw(target(expected), 72f, 72f, view.context)
            view.draw(target(actual))
            assertTrue("scale=$scale offset=$offset", expected.sameAs(actual))
        }
    }

    private class Comparison(val background: Int) {
        var frames = 0
        var maxDifference = 0
        var pixels = 0
        var roundedTwice = 0

        fun compare(expected: Bitmap, actual: Bitmap, before: IntArray, after: IntArray, label: String) {
            frames++
            pixels += before.size
            if (expected.sameAs(actual)) return
            // The raster itself must match exactly. On an opaque surface Skia may round twice
            // where translucent path edges overlap, once per blend in the direct draw.
            assertTrue(label, background != 0)
            val side = expected.width
            expected.getPixels(before, 0, side, 0, 0, side, side)
            actual.getPixels(after, 0, side, 0, 0, side, side)
            for (i in before.indices) if (before[i] != after[i]) {
                var difference = 0
                for (shift in 0..24 step 8) {
                    val delta = abs(((before[i] ushr shift) and 255) - ((after[i] ushr shift) and 255))
                    difference = maxOf(difference, delta)
                }
                if (difference > 1) roundedTwice++
                maxDifference = maxOf(maxDifference, difference)
            }
        }
    }

    @Test fun compareWithDirectDrawsAcrossDensitiesThemesDirectionsAndTimeOfDay() {
        val app = RuntimeEnvironment.getApplication()
        val overrides = mapOf(
            "weather-icon-cloud-front-color" to "#657182", "weather-icon-cloud-back-color" to "#223344",
            "weather-icon-rain-color" to "#1122aa", "weather-icon-sun-color" to "#cc7711",
            "weather-icon-moon-color" to "#99aaff", "weather-icon-snow-color" to "#accdef",
            "weather-icon-snow-stroke-color" to "#aaddee",
        )
        val comparisons = listOf(Comparison(0), Comparison(0xff1c1c1c.toInt()), Comparison(0xfffafafa.toInt()))
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            val config = Configuration(app.resources.configuration).apply { densityDpi = dpi }
            val context = app.createConfigurationContext(config)
            val side = (48 * context.resources.displayMetrics.density).roundToInt()
            val view = WeatherIconView(context).apply { layout(0, 0, side, side) }
            fun image() = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { density = dpi }
            val expected = image()
            val actual = image()
            val direct = Canvas(expected)
            val target = Canvas(actual)
            val before = IntArray(side * side)
            val after = IntArray(side * side)
            for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                view.layoutDirection = direction
                for (condition in HaWeatherSvg.CONDITIONS) for (night in listOf(false, true)) {
                    view.setCondition(condition, night)
                    for (vars in listOf(emptyMap(), overrides)) {
                        view.themeVars = vars
                        val svg = checkNotNull(HaWeatherSvg.forCondition(condition, night, vars))
                        for (comparison in comparisons) {
                            actual.eraseColor(comparison.background)
                            expected.eraseColor(comparison.background)
                            svg.draw(direct, side.toFloat(), side.toFloat(), context)
                            view.draw(target)
                            comparison.compare(expected, actual, before, after, "$dpi $condition night=$night direction=$direction")
                        }
                    }
                }
            }
        }
        for (result in comparisons) {
            println("Background ${result.background}, ${result.frames} frames, max channel difference ${result.maxDifference}, " +
                "${result.roundedTwice} of ${result.pixels} pixels differ by more than one")
            assertTrue("max channel difference ${result.maxDifference}", result.maxDifference <= 2)
        }
    }
}
