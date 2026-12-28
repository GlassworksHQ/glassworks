/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import dev.glassworks.testing.FreshFrames
import dev.glassworks.theme.Themes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.abs
import kotlin.math.min

/**
 * Shared full-screen [OverlayStage]: theme ground veil, single shared bottom [Uplight], neutral white fallback for
 * monochrome homes, zero glow bitmaps on light homes, WCAG contrast across all themes, and zero frames at rest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class OverlayStageTest {
    @get:Rule val frames = FreshFrames()

    private val bakeOn = Uplight.bakeOn
    private val picture = Uplight.picture

    @Before fun setUp() {
        Uplight.bakeOn = { it.run() }
        val plain = picture
        if (plain(1, 1, byteArrayOf(-1, 0, 0, -1)).getPixel(0, 0) == Color.BLUE) {
            Uplight.picture = { w, h, rgba ->
                for (i in rgba.indices step 4) {
                    val r = rgba[i]; rgba[i] = rgba[i + 2]; rgba[i + 2] = r
                }
                plain(w, h, rgba)
            }
        }
    }

    @After fun tearDown() {
        Uplight.bakeOn = bakeOn
        Uplight.picture = picture
    }

    private fun hueGap(a: Int, b: Int): Float {
        val d = abs(UplightMath.hue(a) - UplightMath.hue(b))
        return min(d, 360f - d)
    }

    @Test fun grayHomesGetNeutralWhiteLightInsteadOfGlassworksSkyAndViolet() {
        val gray = Themes.Palette(0xff9ca3af.toInt(), 0xff6b7280.toInt(), 0xff111214.toInt())
        val derived = OverlayStage.deriveLight(gray)
        assertTrue("neutral fallback", derived.neutral)
        assertEquals(OverlayStage.NEUTRAL_LIGHT, derived)
        assertEquals(0.72f, derived.gain, 0.001f)

        val graphite = OverlayStage.deriveLight(Themes.GRAPHITE.dark)
        assertTrue("Graphite dark is monochrome", graphite.neutral)
        assertEquals(OverlayStage.NEUTRAL_LIGHT, graphite)
    }

    @Test fun oppositeHuesStayInOneCleanFamilyWithoutMud() {
        // Home Assistant dark: blue primary + orange accent (~165° apart).
        val haDark = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
        val derived = OverlayStage.deriveLight(haDark)
        assertFalse(derived.neutral)
        assertEquals(1f, derived.gain, 0.001f)
        assertTrue("lamp stays in one hue family: gap=${hueGap(derived.lamp.a, derived.lamp.b)}", hueGap(derived.lamp.a, derived.lamp.b) < 45f)

        val (lineA, lineB) = OverlayStage.lineColors(haDark, haDark.ground)
        assertTrue("line avoids blue-orange mud: gap=${hueGap(lineA, lineB)}", hueGap(lineA, lineB) < 70f)
        assertTrue(Themes.contrast(lineA, haDark.ground) >= 3.0)
        assertTrue(Themes.contrast(lineB, haDark.ground) >= 3.0)
    }

    @Test fun identicalAccentColorsDeepenAsLightClimbs() {
        val warm = Themes.Palette(0xfff59e0b.toInt(), 0xfff59e0b.toInt(), 0xff14110e.toInt())
        val derived = OverlayStage.deriveLight(warm)
        assertFalse(derived.neutral)
        assertTrue("second stop deepens instead of staying flat", derived.lamp.a != derived.lamp.b)
    }

    @Test fun explicitLightParameterOverridesDerivedLight() {
        val stage = OverlayStage(RuntimeEnvironment.getApplication(), OverlayStage.Veil.ASSIST)
        val custom = LampLight(0xff44eeaa.toInt(), 0xff118866.toInt())
        val look = stage.applyTheme(Themes.GRAPHITE.dark, light = custom, gain = 0.85f)
        assertEquals(custom, look.light.lamp)
        assertEquals(0.85f, look.light.gain, 0.001f)
        assertTrue(look.light.neutral)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun lightHomeBakesZeroGlowBitmapsAndDrawsAccentLineAndTint() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val stage = OverlayStage(a, OverlayStage.Veil.FULL)
        val haLight = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        stage.applyTheme(haLight)
        stage.setPresence(1f)
        stage.setLamp(scaleY = 0.88f, glowAlpha = 1f, slitAlpha = 1f, slitFrac = 1f, barAlpha = 1f)
        a.setContentView(stage)
        stage.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY))
        stage.layout(0, 0, 480, 240)
        val bmp = Bitmap.createBitmap(480, 240, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(bmp))

        assertEquals("light home bakes zero glow bitmaps", 0, stage.lampBytes)
        // Native graphics rasterizes pixels on API 26+; verify the 2 px accent line is drawn at bottom center.
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            val linePx = bmp.getPixel(240, 239)
            assertTrue("2 px accent line visible on light ground", Color.blue(linePx) > Color.red(linePx))
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun darkHomeBakesSingleLampBitmapAndReleasesToZeroBytes() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val stage = OverlayStage(a, OverlayStage.Veil.ASSIST)
        stage.applyTheme(Themes.GLASSWORKS.dark)
        stage.setPresence(1f)
        stage.setLamp(scaleY = 0.80f, glowAlpha = 1f, slitAlpha = 1f, slitFrac = 1f, barAlpha = 1f)
        a.setContentView(stage)
        stage.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY))
        stage.layout(0, 0, 480, 240)
        val bmp = Bitmap.createBitmap(480, 240, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(bmp))

        assertTrue("dark home bakes lamp bitmap", stage.lampBytes > 0)
        stage.releaseLamp()
        assertEquals("release drops lamp memory to zero", 0, stage.lampBytes)
    }

    @Test fun stageTextMeetsContrastAcrossAllBuiltInAndCustomThemes() {
        val extras = listOf(
            Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xff111111.toInt()),
            Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt()),
            Themes.Palette(0xff9ca3af.toInt(), 0xff6b7280.toInt(), 0xff111214.toInt()),
            Themes.Palette(0xfffde68a.toInt(), 0xfffef3c7.toInt(), 0xfffffbeb.toInt()),
        )
        val all = Themes.ALL.flatMap { listOf(it.dark, it.light) } + extras
        for (p in all) {
            val l = OverlayStage.StageLook(p, OverlayStage.deriveLight(p))
            val tag = Themes.hex(p.ground)
            assertTrue("$tag ink on ground", Themes.contrast(l.ink, l.ground) >= 4.5)
            assertTrue("$tag muted on ground", Themes.contrast(l.mu, l.ground) >= 4.5)
            assertTrue("$tag hint on ground", Themes.contrast(l.hint, l.ground) >= 4.5)
            assertTrue("$tag primary button", Themes.contrast(l.primaryFg, l.primaryBg) >= 4.5)
            assertTrue("$tag dayLineA on ground", Themes.contrast(l.dayLineA, l.ground) >= 3.0)
            assertTrue("$tag dayLineB on ground", Themes.contrast(l.dayLineB, l.ground) >= 3.0)
        }
    }

    @Test fun stageDrawsZeroFramesAtRest() {
        val window = CountedWindow(Robolectric.buildActivity(Activity::class.java).setup().get())
        val stage = OverlayStage(window.context, OverlayStage.Veil.FULL)
        stage.applyTheme(Themes.GLASSWORKS.dark)
        stage.setPresence(1f)
        stage.setLamp(scaleY = 0.88f, glowAlpha = 1f)
        window.addView(stage)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        window.frames = 0
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals("no frames while resting on stage", 0, window.frames)
    }
}
