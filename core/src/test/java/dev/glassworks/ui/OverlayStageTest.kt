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
        val derived = LampLight.forOverlay(gray)
        assertEquals(LampLight.NEUTRAL, derived)
        assertEquals(0.72f, derived.gain, 0.001f)

        val graphite = LampLight.forOverlay(Themes.GRAPHITE.dark)
        assertEquals(LampLight.NEUTRAL, graphite)
    }

    @Test fun untouchedHaDerivesNeighborWhileNamedAndCustomKeepBothPickedLights() {
        // Untouched Home Assistant dark: blue primary + stock orange -> +35° OKLCH blue neighbor via Themes.haPalette.
        val haDark = Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
        val haDerived = Themes.haPalette(haDark, accentChosen = false)
        val derived = LampLight.forOverlay(haDerived)
        assertEquals(1f, derived.gain, 0.001f)
        assertTrue("untouched HA lamp stays in one hue family: gap=${hueGap(derived.a, derived.b)}", hueGap(derived.a, derived.b) < 45f)

        val (haLineA, haLineB) = OverlayStage.lineColors(haDerived, haDerived.ground)
        assertTrue("untouched HA line avoids stock orange: gap=${hueGap(haLineA, haLineB)}", hueGap(haLineA, haLineB) < 45f)
        assertTrue(Themes.contrast(haLineA, haDerived.ground) >= 3.0)
        assertTrue(Themes.contrast(haLineB, haDerived.ground) >= 3.0)

        // Custom theme with opposite hues keeps both hues in both the dark glow AND the light line.
        val customDark = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
        val customLamp = LampLight.forOverlay(customDark)
        assertTrue("custom dark glow keeps opposite hues: gap=${hueGap(customLamp.a, customLamp.b)}", hueGap(customLamp.a, customLamp.b) > 100f)

        val customLight = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        val (customA, customB) = OverlayStage.lineColors(customLight, customLight.ground)
        assertTrue("custom opposite hues stay opposite: gap=${hueGap(customA, customB)}", hueGap(customA, customB) > 100f)
        assertTrue(Themes.contrast(customA, customLight.ground) >= 3.0)
        assertTrue(Themes.contrast(customB, customLight.ground) >= 3.0)

        // Aurora dark keeps its teal and violet (~82° apart) in both lamp and line.
        val auroraLamp = LampLight.forOverlay(Themes.AURORA.dark)
        assertTrue("Aurora lamp keeps teal + violet: gap=${hueGap(auroraLamp.a, auroraLamp.b)}", hueGap(auroraLamp.a, auroraLamp.b) > 75f)
    }

    @Test fun wordsReadOnEveryGrayGround() {
        for (g in 0..255) {
            val ground = (0xff shl 24) or (g shl 16) or (g shl 8) or g
            val look = OverlayStage.StageLook(Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), ground))
            for ((name, c) in listOf("ink" to look.ink, "muted" to look.mu, "hint" to look.hint)) {
                assertTrue("$name on gray $g: ${Themes.contrast(c, ground)}", Themes.contrast(c, ground) >= 4.5)
            }
        }
    }

    /** Every ground on a 16-step grid, with black, white and Home Assistant's lights: words on the ground and its tint, Stop, the pill. */
    @Test fun wordsAndStopReadOnEveryGroundWithItsTint() {
        val grounds = (0 until 4096).map { (0xff shl 24) or ((it shr 8) * 17 shl 16) or ((it shr 4 and 15) * 17 shl 8) or (it and 15) * 17 } +
            listOf(0xff647888.toInt(), 0xff767676.toInt())
        val lights = listOf(0xff000000.toInt() to 0xff000000.toInt(), -1 to -1, 0xff03a9f4.toInt() to 0xffff9800.toInt())
        for (ground in grounds) for ((a, b) in lights) {
            val l = OverlayStage.StageLook(Themes.Palette(a, b, ground))
            val veil = if (l.isLight) listOf(ground, l.tinted(l.dayLineB, 0.0314f), l.tinted(l.dayLineA, 0.0549f)) else listOf(ground)
            val pairs = listOf(l.ink, l.mu, l.hint).flatMap { c -> veil.map { c to it } } +
                listOf(l.primaryFg to l.primaryBg, l.ink to l.raised, l.raisedMu to l.raised)
            for ((c, on) in pairs) {
                val r = Themes.contrast(c, on)
                assertTrue("%08x on %08x (ground %08x, lights %08x %08x): %.2f".format(c, on, ground, a, b, r), r >= 4.5)
            }
        }
    }

    @Test @Config(sdk = [34]) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun criticalWordsStandOnTheSameGroundOverAnyDashboard() {
        val stage = OverlayStage(RuntimeEnvironment.getApplication(), OverlayStage.Veil.FULL, opaqueFull = true)
        val bitmap = Bitmap.createBitmap(64, 128, Bitmap.Config.ARGB_8888)
        for (p in listOf(Themes.DUNE.light, Themes.AURORA.dark, Themes.Palette(-1, -1, 0xff767676.toInt()))) {
            val look = stage.applyTheme(p)
            stage.measure(View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(128, View.MeasureSpec.EXACTLY))
            stage.layout(0, 0, 64, 128)
            for (behind in listOf(Color.WHITE, Color.BLACK)) {
                bitmap.eraseColor(behind)
                stage.getChildAt(0).draw(Canvas(bitmap))
                assertEquals(look.ground, bitmap.getPixel(32, 0))
                for (y in 0 until bitmap.height) {
                    val surface = bitmap.getPixel(32, y)
                    assertTrue(Themes.contrast(look.ink, surface) >= 4.5)
                    assertTrue(Themes.contrast(look.mu, surface) >= 4.5)
                }
            }
        }
    }

    @Test fun ordinaryLightHomesKeepTheirWholeTint() {
        for (g in listOf(0xfffafafa.toInt(), -1, 0xfff4ede2.toInt())) {
            assertEquals(1f, OverlayStage.StageLook(Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), g)).tint, 0f)
        }
    }

    @Test fun identicalAccentColorsStayInOneWarmFamily() {
        val warm = Themes.Palette(0xfff59e0b.toInt(), 0xfff59e0b.toInt(), 0xff14110e.toInt())
        val derived = LampLight.forOverlay(warm)
        assertEquals(1f, derived.gain, 0.001f)
        assertEquals(warm.a, derived.a)
    }

    @Test fun explicitLightParameterOverridesDerivedLight() {
        val stage = OverlayStage(RuntimeEnvironment.getApplication(), OverlayStage.Veil.ASSIST)
        val custom = LampLight(0xff44eeaa.toInt(), 0xff118866.toInt(), gain = 0.85f)
        val look = stage.applyTheme(Themes.GRAPHITE.dark, light = custom)
        assertEquals(custom, look.light)
        assertEquals(0.85f, look.light.gain, 0.001f)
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
        // Native graphics rasterizes pixels on API 26+. The 2 px line ends 18 dp above the foot; without it only the tint is there.
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            val y = 240 - 18 - 1
            val linePx = bmp.getPixel(240, y)
            stage.setLamp(scaleY = 0.88f, glowAlpha = 1f, slitAlpha = 0f, slitFrac = 1f, barAlpha = 1f)
            stage.draw(Canvas(bmp))
            val tintPx = bmp.getPixel(240, y)
            assertTrue("accent line stands out from the tint", Themes.contrast(linePx, tintPx) >= 2.5)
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
            val l = OverlayStage.StageLook(p)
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

    @Test fun lampViewFitsOnlyItsFootStripAndInvalidatesAloneOnUpdates() {
        val window = CountedWindow(Robolectric.buildActivity(Activity::class.java).setup().get())
        val stage = OverlayStage(window.context, OverlayStage.Veil.ASSIST)
        stage.applyTheme(Themes.GLASSWORKS.dark)
        stage.setPresence(1f)
        window.addView(stage, android.widget.FrameLayout.LayoutParams(960, 480))
        window.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        window.layout(0, 0, 960, 480)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

        assertTrue("dark lamp shorter than stage (${stage.lamp.height} < ${stage.height})", stage.lamp.height < stage.height)
        assertEquals("lamp sits at the foot", stage.height, stage.lamp.bottom)
        assertEquals("lamp centered horizontally", stage.width, stage.lamp.left + stage.lamp.right)

        window.frames = 0
        window.invalidated.clear()
        stage.setLamp(scaleY = 0.78f, glowAlpha = 0.94f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        assertTrue("lamp update drew", window.frames > 0)
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            assertEquals("only the lamp view was invalidated", setOf<View>(stage.lamp), window.invalidated)
        }

        // Switching to a light theme shrinks the lamp view down to the thin bottom line.
        stage.applyTheme(Themes.Palette(0xff03a9f4.toInt(), 0xff0065c8.toInt(), 0xfffafafa.toInt()))
        window.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        window.layout(0, 0, 960, 480)
        assertTrue("light lamp far shorter than stage (${stage.lamp.height} << ${stage.height})", stage.lamp.height < stage.height / 10)
        assertTrue("light lamp narrower than stage (${stage.lamp.width} < ${stage.width / 2})", stage.lamp.width < stage.width / 2)
        assertEquals("light lamp sits at the foot", stage.height, stage.lamp.bottom)
        assertEquals("light lamp centered horizontally", stage.width, stage.lamp.left + stage.lamp.right)
    }
}
