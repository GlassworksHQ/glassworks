/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.pageRtl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27, 28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SwitchRingsTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val saved = HaLocale.current
    private val both = listOf(false, true)

    @After fun close() {
        HaLocale.set(saved, notify = false)
        controller.close()
    }

    private fun toggle(dpi: Int, dark: Boolean, vars: Map<String, String> = emptyMap()): HaSwitchView {
        val context = controller.get().createConfigurationContext(Configuration().apply { densityDpi = dpi })
        return HaSwitchView(testContext(context, theme = testTheme(dark), cardVars = vars)).apply {
            measure(0, 0)
            layout(0, 0, measuredWidth, measuredHeight)
        }
    }

    private class Picture(val bitmap: Bitmap, val ring: Path)

    /** Replace just the ring with the old, freshly built path when drawing the reference. */
    private fun picture(view: HaSwitchView, dark: Boolean, border: Float, reference: Boolean): Picture {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        val bitmap = Bitmap.createBitmap(view.width + 24, view.height + 24, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(if (dark) 0xff212121.toInt() else Color.WHITE)
        val canvas = object : Canvas(bitmap) {
            lateinit var ring: Path
            override fun drawPath(path: Path, paint: Paint) {
                ring = path
                if (!reference) return super.drawPath(path, paint)
                val r = h / 2f
                val old = Path().apply {
                    fillType = Path.FillType.EVEN_ODD
                    addRoundRect(0f, 0f, w, h, r, r, Path.Direction.CW)
                    addRoundRect(border, border, w - border, h - border, r - border, r - border, Path.Direction.CW)
                }
                super.drawPath(old, paint)
            }
        }
        canvas.translate(12f, 12f)
        val save = canvas.saveLayerAlpha(0f, 0f, w, h, (255 * view.alpha).toInt())
        view.draw(canvas)
        canvas.restoreToCount(save)
        return Picture(bitmap, canvas.ring)
    }

    @Test fun everyStateMatchesTheOriginalRingAtFourDensities() {
        for (dpi in listOf(160, 240, 320, 480)) {
            val border = (dpi / 160).toFloat()
            val shared = picture(toggle(dpi, false), false, border, reference = false).ring
            for (dark in both) for (on in both) for (rtl in both) {
                HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
                val view = toggle(dpi, dark)
                assertEquals(38 * dpi / 160, view.width)
                assertEquals(rtl, pageRtl(view))
                view.setOn(on)
                checkStates(view, dark, border, shared, "$dpi dpi, dark=$dark, on=$on, rtl=$rtl")
            }
        }
    }

    private fun checkStates(view: HaSwitchView, dark: Boolean, border: Float, shared: Path, description: String) {
        for (enabled in both) for (pressed in both) {
            view.isEnabled = enabled
            view.isPressed = pressed
            val expected = picture(view, dark, border, reference = true)
            val actual = picture(view, dark, border, reference = false)
            val case = "$description, enabled=$enabled, pressed=$pressed"
            assertTrue(case, expected.bitmap.sameAs(actual.bitmap))
            assertSame(case, shared, actual.ring)
        }
    }

    @Test @Config(sdk = [29]) fun androidTenStillUsesTheAnalyticRing() {
        var analytic = 0
        val canvas = object : Canvas(Bitmap.createBitmap(128, 96, Bitmap.Config.ARGB_8888)) {
            override fun drawDoubleRoundRect(outer: RectF, rx: Float, ry: Float, inner: RectF, ix: Float, iy: Float, paint: Paint) {
                analytic++
            }
        }
        toggle(160, false).draw(canvas)
        assertEquals(1, analytic)
    }

    @Test fun themeSizeAndBorderChangesDoNotReuseAStaleMask() {
        fun show(width: Int, height: Int, border: Int, color: String): Picture {
            val view = toggle(160, false, mapOf(
                "ha-entity-toggle-switch-width" to "${width}px", "ha-entity-toggle-switch-size" to "${height}px",
                "wa-form-control-border-width" to "${border}px", "ha-switch-border-color" to color,
            ))
            assertEquals(width, view.width)
            assertEquals(height, view.height)
            val expected = picture(view, false, border.toFloat(), reference = true)
            return picture(view, false, border.toFloat(), reference = false).also {
                assertTrue(expected.bitmap.sameAs(it.bitmap))
            }
        }
        val first = show(42, 24, 1, "red")
        val originalPoints = first.ring.approximate(0.1f)
        val blue = show(42, 24, 1, "blue")
        assertSame(first.ring, blue.ring)
        assertFalse(first.bitmap.sameAs(blue.bitmap))
        assertNotSame(first.ring, show(42, 24, 2, "red").ring)
        assertNotSame(first.ring, show(42, 26, 1, "red").ring)
        for (width in 50..57) assertNotSame(first.ring, show(width, 24, 1, "red").ring)
        assertTrue("eviction must leave recorded paths intact", originalPoints.contentEquals(first.ring.approximate(0.1f)))
        val again = show(42, 24, 1, "red")
        assertNotSame(first.ring, again.ring)
        assertTrue(first.bitmap.sameAs(again.bitmap))
    }
}
