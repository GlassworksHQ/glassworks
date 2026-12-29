/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.ui.CardGlass
import dev.glassworks.engine.vitro.ui.CssBackgroundDrawable
import dev.glassworks.engine.vitro.ui.MediaSourceResolver
import dev.glassworks.engine.vitro.ui.VitroView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageDitherTest {
    private val linear = "linear-gradient(180deg, #1c3a5c, #0a0b0f)"
    private val radial = "radial-gradient(circle at 50% 0%, #1c3a5c, #0a0b0f)"
    private val glow = "radial-gradient(circle at 20% 0%, rgba(34,46,77,0.44), transparent)"

    // Android 10 and 11 compile the dither stage out of Skia's GPU pipeline.
    // Keep the real shaders and color filters, but reproduce that omission on a bitmap.
    private fun pixels(d: Drawable, hardware: Boolean = true, height: Int = 1024, offset: Int = 0): Bitmap {
        val bitmap = Bitmap.createBitmap(64, height, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, bitmap.width, bitmap.height)
        d.draw(object : Canvas(bitmap) {
            init { translate(0f, -offset.toFloat()) }
            override fun isHardwareAccelerated() = hardware
            override fun drawRect(rect: RectF, paint: Paint) {
                super.drawRect(rect, if (hardware) Paint(paint).apply { isDither = false } else paint)
            }
        })
        return bitmap
    }

    private fun host() = VitroView(RuntimeEnvironment.getApplication(), EntityStore(), Color.BLACK)

    private fun page(spec: String, glass: Boolean = false, host: VitroView = host()): Drawable {
        val theme = testTheme().copy(
            background = CssBackground.parseThemeBackground(spec, 0),
            vars = if (glass) mapOf(CardGlass.VARIABLE to "blur(8px)") else emptyMap(),
        )
        val content = View(host.context)
        host.backdropController.apply(theme, content)
        return host.backdrop.background ?: content.background
    }

    private fun checkRuns(spec: String) {
        val b = pixels(page(spec))
        val runs = mutableListOf<Int>()
        for (x in 28..36) {
            var start = 0
            for (y in 1 until b.height) {
                if (b.getPixel(x, y) != b.getPixel(x, y - 1)) {
                    runs.add(y - start)
                    start = y
                }
            }
            runs.add(b.height - start)
        }
        val median = runs.sorted()[runs.size / 2]
        assertTrue("$spec has a median flat run of $median px", median <= 2)
    }

    @Test @Config(sdk = [29, 30])
    fun fixedPageBreaksUpBands() {
        checkRuns("$linear fixed")
        checkRuns("$radial fixed")
        checkRuns("$glow fixed, $glow fixed, $radial fixed")
        checkRuns("$glow fixed #0a0b0f")
    }

    @Test @Config(sdk = [29, 30])
    fun scrollingPageBreaksUpBandsAndPatternTravelsWithContent() {
        checkRuns(linear)
        checkRuns(radial)
        checkRuns("$glow, $glow, $radial")
        val d = page(linear)
        d.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val start = pixels(d)
        val moved = pixels(d, offset = 137)
        val region = start.height - 137
        assertTrue(Bitmap.createBitmap(start, 0, 137, start.width, region).sameAs(
            Bitmap.createBitmap(moved, 0, 0, moved.width, region),
        ))
        assertTrue(start.sameAs(pixels(d)))
    }

    @Test
    fun scrollAboveFixedLeavesBothDrawablesUnchanged() {
        val host = host()
        val content = View(host.context)
        val theme = testTheme().copy(background = CssBackground.parseThemeBackground("$linear, $radial fixed", 0))
        host.backdropController.apply(theme, content)
        assertTrue(pixels(original(linear)).sameAs(pixels(content.background)))
        assertTrue(pixels(original(radial)).sameAs(pixels(host.backdrop.background)))
    }

    private fun original(spec: String) = CssBackgroundDrawable(
        requireNotNull(CssBackground.parse(spec)), RuntimeEnvironment.getApplication().resources.displayMetrics.density,
    )

    private fun unchanged(spec: String, glass: Boolean = false) {
        assertTrue(spec, pixels(original(spec)).sameAs(pixels(page(spec, glass))))
    }

    @Test
    fun excludedPagesKeepTheirPixels() {
        unchanged("$linear fixed", glass = true)
        unchanged("$glow fixed, $radial")
        unchanged("$glow fixed")
        unchanged("$glow fixed rgba(10,11,15,0.5)")
        unchanged("$glow fixed, $glow fixed, $glow fixed, $radial fixed")
        unchanged("linear-gradient(#1c3a5c, #111222 50%, #101115 50%, #0a0b0f) fixed")
        unchanged("linear-gradient(#1c3a5c, #fff) fixed")
        unchanged("linear-gradient(#101115, #101115) fixed")
        unchanged("$linear 0 0 / 32px 32px fixed")
    }

    @Test
    fun resizeRechecksHardStopsAndChangingThemeReplacesThePaint() {
        val host = host()
        val spec = "linear-gradient(#1c3a5c, #111222 256px, #101115 50%, #0a0b0f) fixed"
        val d = page(spec, host = host)
        val before = original(spec)
        val tall = pixels(d, height = 2048)
        assertFalse(tall.sameAs(pixels(before, height = 2048)))
        assertTrue(pixels(d, height = 256).sameAs(pixels(before, height = 256)))
        assertTrue(tall.sameAs(pixels(d, height = 2048)))
        val light = "linear-gradient(#eee, #fff) fixed"
        assertTrue(pixels(original(light)).sameAs(pixels(page(light, host = host))))
    }

    @Test
    fun photoUnderGlowKeepsItsPixels() {
        val css = requireNotNull(CssBackground.parse("$glow fixed, url(/local/photo.jpg) fixed", allowImages = true))
        val photo = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val image = css.layers.last() as CssBackground.Image
        val decoded = mapOf(image.style.image to MediaSourceResolver.DecodedBitmap(photo, 32, 32))
        val before = pixels(CssBackgroundDrawable(css, 1f, decoded))
        val after = pixels(CssBackgroundDrawable(css, 1f, decoded, ditherPage = true))
        assertTrue(Color.blue(after.getPixel(16, 16)) > 100)
        assertTrue(before.sameAs(after))
    }

    @Test
    fun softwareFadesAndFiltersUseOriginalPaint() {
        val spec = "$linear fixed"
        val before = original(spec)
        val after = page(spec)
        assertTrue(pixels(before, false).sameAs(pixels(after, false)))
        before.alpha = 100
        after.alpha = 100
        assertTrue(pixels(before).sameAs(pixels(after)))
        before.alpha = 255
        after.alpha = 255
        val filter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        before.colorFilter = filter
        after.colorFilter = filter
        assertTrue(pixels(before).sameAs(pixels(after)))
    }

    @Test @Config(sdk = [28, 31, 34])
    fun otherHardwareKeepsItsPixels() {
        unchanged("$linear fixed")
        unchanged("$glow fixed, $radial fixed")
    }
}
