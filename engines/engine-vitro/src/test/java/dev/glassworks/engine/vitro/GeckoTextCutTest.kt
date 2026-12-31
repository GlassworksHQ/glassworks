/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.text.TextUtils
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Gecko's one-line cut ([GeckoTextCut], [GeckoCutText]) on cards of the device parity run where GeckoView kept one
 * character more than Vitro (#1382's "web keeps one more"). Each case's numbers are what the run measured on the
 * emulator (API 29, density 1.5, GeckoView 159), in app units (40 a device px): every character's advance as
 * GeckoView laid it out, the box Vitro gives the text, and the "…" as Gecko shapes it. Android, on the same box,
 * reserves `Paint.measureText("…")`, which rounds up to a whole px, and kept one character less.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GeckoTextCutTest {
    /** What Android's TextUtils.ellipsize keeps on [box] app units: characters up to (box - ceiled "…"). */
    private fun androidKeep(adv: IntArray, box: Long, ceiledMarkerPx: Int): Int {
        var x = 0L
        var n = 0
        while (n < adv.size && x + adv[n] <= box - ceiledMarkerPx * 40L) x += adv[n++]
        return n
    }

    private fun shown(text: String, keep: Int) = when (keep) {
        GeckoTextCut.WHOLE -> text
        GeckoTextCut.CLIP -> "(clipped) $text"
        else -> text.take(keep) + "…"
    }

    @Test
    fun theHistoryLegendKeepsLivin() {
        // w150/s-history-graph-base: 12 px Roboto in a 50 px box. Gecko's "…" is 482 (12.05 px), Android's 13 px.
        val text = "Living room"
        val adv = intArrayOf(388, 175, 349, 175, 398, 404, 179, 237, 411, 411, 631)
        assertEquals("Livin…", shown(text, GeckoTextCut.keep(text, adv, 50L * 40, 482)))
        assertEquals("Livi…", shown(text, androidKeep(adv, 50L * 40, 13)))
    }

    @Test
    fun theGlassTileKeepsKitchenPe() {
        // w150/x-sections-tile-cardmod-glass: 14 px Roboto Medium in a 129 px box; "Pe" ends at 4377, before
        // 5160 - 765 (Gecko's 19.125 px "…"), after 5160 - 800 (Android's 20).
        val text = "Kitchen Pendant"
        val adv = intArrayOf(594, 218, 284, 491, 511, 499, 511, 230, 540, 499, 511, 525, 483, 511, 292)
        assertEquals("Kitchen Pe…", shown(text, GeckoTextCut.keep(text, adv, 129L * 40, 765)))
        assertEquals("Kitchen P…", shown(text, androidKeep(adv, 129L * 40, 20)))
    }

    @Test
    fun theGlanceKeepsPat() {
        // w150/s-glance-columns-3: 14 px Roboto in a 46 px box, Gecko's "…" 562 (14.05 px), Android's 15.
        val text = "Patio Heater"
        val adv = intArrayOf(525, 457, 275, 204, 479, 208, 599, 445, 457, 275, 445, 285)
        assertEquals("Pat…", shown(text, GeckoTextCut.keep(text, adv, 46L * 40, 562)))
        assertEquals("Pa…", shown(text, androidKeep(adv, 46L * 40, 15)))
    }

    @Test
    fun theEntitiesRowKeepsUpstairsGuestBedroomRe() {
        // w324/m-entities-sensor: 14 px Roboto in Vitro's 272 px name box (GeckoView's is 272.35).
        val text = "Upstairs Guest Bedroom Reading Nook Temperature Next To The Window"
        val adv = intArrayOf(
            545, 472, 434, 275, 457, 204, 285, 434, 208, 572, 463, 445, 434, 275, 208, 523, 445, 474, 276, 479, 479, 737,
            208, 518, 445, 457, 474, 204, 464, 472, 208, 599, 479, 479, 426, 208, 461, 445, 737, 472, 445, 268, 457, 275,
            463, 277, 445, 208, 599, 445, 417, 275, 208, 461, 479, 208, 501, 463, 445, 208, 745, 204, 464, 474, 479, 631,
        )
        assertEquals("Upstairs Guest Bedroom Re…", shown(text, GeckoTextCut.keep(text, adv, 272L * 40, 562)))
        assertEquals("Upstairs Guest Bedroom R…", shown(text, androidKeep(adv, 272L * 40, 15)))
    }

    @Test
    fun theEntitiesTitleKeepsLivingWithItsLetterSpacing() {
        // w150/s-entities-title-living-room: 24 px Roboto with ha-card's `letter-spacing: -0.012em` in a 118 px box,
        // Gecko's "…" 963 (24.075 px). GeckoView's advances carry the spacing, -17 app units a character; the same
        // glyphs without it (Vitro's title before it set the spacing) are 17 wider each, and "g" no longer fits.
        val text = "Living Room"
        val adv = intArrayOf(759, 333, 681, 333, 778, 792, 340, 870, 804, 804, 1246)
        assertEquals("Living…", shown(text, GeckoTextCut.keep(text, adv, 118L * 40, 963)))
        assertEquals("Livin…", shown(text, GeckoTextCut.keep(text, IntArray(adv.size) { adv[it] + 17 }, 118L * 40, 963)))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun letterSpacingIsAddedAfterEachClusterInWholeAppUnits() {
        // -0.012em of 24 CSS px is -0.288 px, -17.28 app units: Gecko resolves it to -17 once (NSToCoordRound) and
        // adds it after each cluster. The "…" takes none.
        val paint = android.text.TextPaint().apply { textSize = 36f }
        val text = "Living Room"
        val plain = GeckoTextCut.advances(text, paint, 40)
        val marker = GeckoTextCut.markerWidth(paint, 40)
        paint.letterSpacing = -0.012f
        assertEquals(-17, GeckoTextCut.letterSpacing(paint, 40))
        val spaced = GeckoTextCut.advances(text, paint, 40)
        for (i in text.indices) assertEquals("'${text[i]}'", plain[i] - 17, spaced[i])
        assertEquals(marker, GeckoTextCut.markerWidth(paint, 40))
        // 0.1 px on 14 px (Mushroom's and the tile's names) rounds to 6 app units a character; 0.4 px on 12 px to 24.
        assertEquals(6, GeckoTextCut.letterSpacing(android.text.TextPaint().apply { textSize = 21f; letterSpacing = 0.1f / 14f }, 40))
        assertEquals(24, GeckoTextCut.letterSpacing(android.text.TextPaint().apply { textSize = 18f; letterSpacing = 0.4f / 12f }, 40))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLetterSpacedTextIsMeasuredWithoutItsLigatures() {
        // Gecko shapes letter-spaced text with no optional ligatures (#1362); its glyphs are measured as drawn, apart.
        val paint = android.text.TextPaint().apply { textSize = 21f }
        paint.setCssLetterSpacing(0.1f / 14f)
        val spaced = GeckoTextCut.advances("Office", paint, 40)
        val apart = GeckoTextCut.advances("Office", android.text.TextPaint().apply {
            textSize = 21f
            fontFeatureSettings = dev.glassworks.engine.vitro.ui.NO_OPTIONAL_LIGATURES
        }, 40)
        for (i in spaced.indices) assertEquals(apart[i] + 6, spaced[i])
    }

    @Test
    fun noRoomForALetterAndTheMarkerClipsTheText() {
        // w150/mushroom-template-cut-in-stack: an 8 px box. GeckoView drops the "…" and clips "A"; Android drew "…".
        val text = "Armed · night"
        val adv = intArrayOf(565, 301, 737, 457, 481, 215, 243, 215, 473, 221, 482, 472, 286)
        assertEquals(GeckoTextCut.CLIP, GeckoTextCut.keep(text, adv, 8L * 40, 593))
    }

    @Test
    fun oneAppUnitOverIsCutAndAnExactFitIsNot() {
        // TextOverflow cuts a line that ends past its box by a single app unit ("Bins go out tonight", 176.025 px in a
        // 176 px box), and keeps whole a line that ends right on it.
        val text = "abcd"
        val adv = intArrayOf(1760, 1760, 1760, 1761)
        assertEquals(GeckoTextCut.WHOLE, GeckoTextCut.keep(text, adv, 7041, 500))
        assertEquals(3, GeckoTextCut.keep(text, adv, 7040, 500))
        // A character that ends exactly at (box - "…") stays (MeasureCharClippedText stops on "> maxAdvance"), and
        // goes one app unit sooner.
        assertEquals(3, GeckoTextCut.keep(text, adv, 5280 + 500, 500))
        assertEquals(2, GeckoTextCut.keep(text, adv, 5280 + 499, 500))
    }

    @Test
    fun aClusterIsKeptOrCutWhole() {
        // A surrogate pair: its low half has no advance of its own and goes with its high half.
        val text = "a😀bc"
        val adv = intArrayOf(400, 800, 0, 400, 400)
        assertEquals(1, GeckoTextCut.keep(text, adv, 1500, 500))
        assertEquals(3, GeckoTextCut.keep(text, adv, 1700, 500))
    }

    @Test
    fun appUnitsAndTheFreetypeSize() {
        assertEquals(40, GeckoTextCut.appUnitsPerDevPx(1.5f))
        assertEquals(60, GeckoTextCut.appUnitsPerDevPx(1f))
        assertEquals(30, GeckoTextCut.appUnitsPerDevPx(2f))
        // 12.6 CSS px at 1.5 is 18.9 device px, which FreeType sets as 18.90625 (#1379).
        assertEquals(18.90625f, GeckoTextCut.freetypeSize(18.9f), 0f)
        assertEquals(21f, GeckoTextCut.freetypeSize(21f), 0f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aTextViewShowsAndroidsCutWithinTheGatesSlackAndKeepsItsWholeText() {
        val context = RuntimeEnvironment.getApplication()
        val density = context.resources.displayMetrics.density
        val text = "Kitchen Pendant"
        fun laidOut(view: TextView, width: Int): TextView {
            view.layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            view.text = text
            view.textSize = 14f
            view.maxLines = 1
            view.ellipsize = TextUtils.TruncateAt.END
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            return view
        }
        // Every box from "K…" to the whole name: the view keeps the characters Android's own ellipsis keeps (since
        // 2026-12-03, NativeCut), within the device gate's two characters of GeckoView's cut (ParityGates.CUT_SLACK_CHARS).
        val whole = TextView(context).apply { textSize = 14f }.paint.measureText(text)
        for (width in 20..(whole.toInt() + 2)) {
            val view = laidOut(GeckoCutText(context), width)
            val plain = laidOut(TextView(context), width).layout
            val androidKeeps = if (plain.getEllipsisCount(0) > 0) plain.getEllipsisStart(0) else GeckoTextCut.WHOLE
            // Android pads its cut text with U+FEFF to keep its length; nothing that's read.
            val shows = view.layout.text.toString().replace("﻿", "")
            val expected = when {
                androidKeeps == GeckoTextCut.WHOLE -> text
                // No letter before the "…": GeckoView drops the marker and clips the text at its box.
                androidKeeps == 0 -> text
                // Space edge (#5688): Gecko's exact advances and unspaced marker decide whether the space stays.
                dev.glassworks.engine.vitro.ui.NativeCut.atSpaceEdge(text, androidKeeps) ->
                    when (val k = GeckoTextCut.keep(text, view.paint, width.toFloat(), density)) {
                        GeckoTextCut.WHOLE, GeckoTextCut.CLIP -> text
                        else -> text.take(k) + "…"
                    }
                else -> text.take(androidKeeps) + "…"
            }
            assertEquals("at $width px", expected, shows)
            val geckoKeeps = GeckoTextCut.keep(text, view.paint, width.toFloat(), density)
            if (androidKeeps != GeckoTextCut.WHOLE && geckoKeeps != GeckoTextCut.WHOLE && androidKeeps > 0 && geckoKeeps > 0) {
                assertTrue("at $width px: Android keeps $androidKeeps, Gecko $geckoKeeps", kotlin.math.abs(androidKeeps - geckoKeeps) <= 2)
            }
            assertEquals("TalkBack and setTextIfChanged see the whole text", text, view.text.toString())
        }
    }
}
