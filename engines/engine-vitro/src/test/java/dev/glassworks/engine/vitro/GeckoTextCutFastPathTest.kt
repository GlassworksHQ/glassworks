/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssFontFeatures
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.ui.Inter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil
import kotlin.math.floor

/**
 * [GeckoTextCut]'s shortcuts give the answers its full measure gives: [GeckoTextCut.surelyFits] says a text fits only
 * where [GeckoTextCut.keep] keeps it whole, over a corpus of names, fonts, sizes and densities and every box around
 * each text's edge; the "…" kept per font and the advances kept per text are the ones measured afresh, as the copied
 * TextPaint measured them before the scratch paint.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 34], application = Application::class)
class GeckoTextCutFastPathTest {
    private val names = listOf(
        "A", "Porch", "Kitchen", "Hall Lamp", "Pati", "Living Room Ceiling Light", "Bedroom Ceiling Fan", "Garage Door",
        "WWWWWWWWWWWW", "iiiiiiiiiiiiiiiiiiii", "1234567890", "Ålesund Café ñandú", "Küche Deckenlampe",
        "Αθήνα σαλόνι", "Привет мир", "温度センサー", "Thermostat 🌡️", "éé combining",
        "fi fl ffi office", " leading space", "trailing space ", "AV To Ty kerning", "P",
    )

    private fun fonts(): List<Typeface> {
        val app = RuntimeEnvironment.getApplication()
        return listOf(
            VitroFonts.system(400), VitroFonts.system(500), VitroFonts.system(700),
            VitroFonts.typeface(app, Inter.REGULAR, 14f),
        )
    }

    private val sizes = listOf(12f, 14f, 18.9f, 21f, 24f, 31.5f)
    private val densities = listOf(1f, 1.5f, 2f, 2.625f)

    /** A paint as Vitro's texts have it: linear, unhinted ([cssTypeface]). */
    private fun paint(face: Typeface, size: Float) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        cssTypeface = face
        textSize = size
    }

    @Test
    fun aTextSaidToFitIsOneGeckoKeepsWholeAtEveryBox() {
        var fast = 0
        var checked = 0
        var combos = 0
        var combosWithAFastBox = 0
        for (face in fonts()) for (size in sizes) for (density in densities) for (name in names) {
            combos++
            val p = paint(face, size)
            val au = GeckoTextCut.appUnitsPerDevPx(density)
            val adv = GeckoTextCut.advances(name, p, au)
            val marker = GeckoTextCut.markerWidth(p, au)
            val android = p.measureText(name, 0, name.length)
            // Every whole px box up to well past the text (a row's name box is whole px), and every hundredth of a px
            // across the stretch where the two measures meet (an exact CSS box is a fraction).
            val boxes = (0..ceil(android + 40f).toInt()).map { it.toFloat() } +
                (0..2000).map { android - 5f + it * 0.01f }.filter { it >= 0f }
            var any = false
            for (box in boxes) {
                checked++
                if (!GeckoTextCut.surelyFits(android, name.length, p, box, density)) continue
                fast++
                any = true
                // keep()'s own answer on the advances it measures, at the box as it rounds it.
                val slow = GeckoTextCut.keep(name, adv, GeckoTextCut.toAppUnits(box, au), marker)
                assertEquals("\"$name\" ${face.weight} $size px at $density in $box px: the shortcut says whole", GeckoTextCut.WHOLE, slow)
            }
            if (any) combosWithAFastBox++
        }
        // The shortcut is taken: every text has boxes wide enough for it.
        assertEquals("every text finds boxes it surely fits ($checked boxes, $fast fast)", combos, combosWithAFastBox)
    }

    @Test
    fun theShortcutHoldsAtItsOwnEdgeWithTheFullMeasure() {
        // At the narrowest box the shortcut takes, keep() itself (the measure at 32x through the paint) keeps it whole.
        for (face in fonts()) for (size in sizes) for (density in densities) for (name in names) {
            val p = paint(face, size)
            val android = p.measureText(name, 0, name.length)
            var lo = 0f
            var hi = android * 2f + 100f
            assertTrue(GeckoTextCut.surelyFits(android, name.length, p, hi, density))
            repeat(40) {
                val mid = (lo + hi) / 2f
                if (GeckoTextCut.surelyFits(android, name.length, p, mid, density)) hi = mid else lo = mid
            }
            assertEquals("\"$name\" at its shortcut's edge, $hi px", GeckoTextCut.WHOLE, GeckoTextCut.keep(name, p, hi, density))
            // The margin is small: within a px and a few hundredths a char of Android's own width.
            assertTrue("\"$name\": edge $hi for $android px", hi - android < 1f + name.length * 0.06f * size / 12f)
        }
    }

    @Test
    fun noShortcutForWhatItCantBound() {
        val p = paint(VitroFonts.system(400), 21f)
        assertTrue(GeckoTextCut.surelyFits(100f, 10, p, 400f, 1.5f))
        // Letter spacing is rounded per cluster in Gecko: keep() decides.
        val spaced = paint(VitroFonts.system(400), 21f).apply { setCssLetterSpacing(0.05f) }
        assertFalse(GeckoTextCut.surelyFits(100f, 10, spaced, 400f, 1.5f))
        // A hinted paint's advances aren't its outline's.
        val hinted = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = VitroFonts.system(400); textSize = 21f; hinting = Paint.HINTING_ON }
        assertFalse(GeckoTextCut.surelyFits(100f, 10, hinted, 400f, 1.5f))
        assertFalse("an empty text", GeckoTextCut.surelyFits(0f, 0, p, 400f, 1.5f))
        assertFalse("no room", GeckoTextCut.surelyFits(100f, 10, p, 100f, 1.5f))
    }

    /** The "…" as markerWidth measured it before its cache: through a TextPaint copied for it. */
    private fun freshMarker(paint: Paint, au: Int): Int {
        val p = TextPaint(paint).apply {
            textSize = GeckoTextCut.freetypeSize(paint.textSize) * 32f
            if (paint.letterSpacing != 0f) fontFeatureSettings = cssFontFeatures(paint.fontFeatureSettings, paint.letterSpacing)
            letterSpacing = 0f
        }
        val w = FloatArray(1)
        p.getTextWidths(GeckoTextCut.ELLIPSIS, 0, 1, w)
        return floor(au * w[0].toDouble() / 32f + 0.5).toInt()
    }

    /** The advances as advances() measured them before its scratch paint: through a TextPaint copied for it. */
    private fun freshAdvances(text: String, paint: Paint, au: Int): IntArray {
        val p = TextPaint(paint).apply {
            textSize = GeckoTextCut.freetypeSize(paint.textSize) * 32f
            if (paint.letterSpacing != 0f) fontFeatureSettings = cssFontFeatures(paint.fontFeatureSettings, paint.letterSpacing)
            letterSpacing = 0f
        }
        val w = FloatArray(text.length)
        p.getTextWidths(text, 0, text.length, w)
        val spacing = GeckoTextCut.letterSpacing(paint, au)
        return IntArray(text.length) { val g = floor(au * w[it].toDouble() / 32f + 0.5).toInt(); if (w[it] != 0f) g + spacing else g }
    }

    @Test
    fun theKeptMarkerIsTheOneMeasuredAfreshForEachFontSizeAndDensity() {
        // Asked in turns, so a key that left something out would hand one font's "…" to another.
        repeat(2) {
            for (face in fonts()) for (size in sizes) for (density in densities) {
                val p = paint(face, size)
                val au = GeckoTextCut.appUnitsPerDevPx(density)
                assertEquals("${face.weight} $size px at $density", freshMarker(p, au), GeckoTextCut.markerWidth(p, au))
                p.setCssLetterSpacing(0.03f)
                assertEquals("spaced ${face.weight} $size px at $density", freshMarker(p, au), GeckoTextCut.markerWidth(p, au))
            }
        }
    }

    @Test
    fun theScratchPaintMeasuresAsACopyDid() {
        // A spaced paint (features changed on the copy) and then a plain one: nothing carries over from the scratch.
        val plain = paint(VitroFonts.system(400), 21f)
        val spaced = paint(VitroFonts.system(500), 18f).apply { setCssLetterSpacing(0.05f) }
        val featured = paint(VitroFonts.system(400), 21f).apply { fontFeatureSettings = "\"tnum\"" }
        for (au in listOf(40, 60)) repeat(2) {
            for (p in listOf(spaced, plain, featured, plain)) for (name in names) {
                assertArrayEquals("\"$name\"", freshAdvances(name, p, au), GeckoTextCut.advances(name, p, au))
            }
        }
    }

    @Test
    fun cachedAdvancesAreTheAdvancesAndTheirOwnArray() {
        val au = 40
        val small = paint(VitroFonts.system(400), 21f)
        val large = paint(VitroFonts.system(400), 120f)
        val bold = paint(VitroFonts.system(700), 120f)
        for (t in (0..59).map { "%02d".format(it) } + listOf("12", "AM", "PM", ":")) {
            for (p in listOf(small, large, bold, small)) {
                assertArrayEquals(t, GeckoTextCut.advances(t, p, au), GeckoTextCut.cachedAdvances(t, p, au))
            }
        }
        val a = GeckoTextCut.cachedAdvances("42", large, au)
        a[0] = -1
        assertArrayEquals("a caller's change stays its own", GeckoTextCut.advances("42", large, au), GeckoTextCut.cachedAdvances("42", large, au))
    }
}
