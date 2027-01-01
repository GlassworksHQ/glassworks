/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.NativeCut
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import java.io.File
import kotlin.math.ceil

/**
 * [NativeCut] keeps what Android's own ellipsis keeps (a one-line StaticLayout ellipsized at its end, as a TextView with
 * `maxLines = 1` and `ellipsize = END` lays out a text too wide for it), and stays within the parity gate's slack of
 * GeckoView's cut ([GeckoTextCut.keep]) over a corpus of names, fonts and sizes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 34], application = Application::class)
class NativeCutTest {
    @Before
    fun inter() {
        // HA's font, as the app loads it: without it the host falls back to a stand-in that measures whole px.
        Inter.load = { File(RepoFiles.root, "core/src/main/res/font/inter.ttf").readBytes() }
    }

    private val names = listOf(
        "Porch", "Kitchen", "Hall Lamp", "Living Room Ceiling Light", "Bedroom Ceiling Fan", "Garage Door",
        "WWWWWWWWWWWW", "iiiiiiiiiiiiiiiiiiii", "1234567890", "Ålesund Café ñandú", "Küche Deckenlampe",
        "fi fl ffi office", "AV To Ty kerning", "Kitchen ceiling light 1", "Living room temperature 3",
    )

    private fun fonts(): List<Typeface> {
        val app = RuntimeEnvironment.getApplication()
        return listOf(VitroFonts.system(400), VitroFonts.system(700), VitroFonts.typeface(app, Inter.REGULAR, 14f))
    }

    private val sizes = listOf(12f, 14f, 21f, 24f)

    private fun paint(face: Typeface, size: Float) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        cssTypeface = face
        textSize = size
    }

    /** What a one-line StaticLayout ellipsized at its end keeps in [box] px: WHOLE, or the chars before its "…". */
    private fun android(text: String, p: TextPaint, box: Int): Int {
        val l = StaticLayout.Builder.obtain(text, 0, text.length, p, box)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).setMaxLines(1)
            .setEllipsize(TextUtils.TruncateAt.END).setEllipsizedWidth(box).build()
        return if (l.getEllipsisCount(0) == 0) GeckoTextCut.WHOLE else l.getEllipsisStart(0)
    }

    @Test
    fun keepsWhatAndroidsEllipsisKeeps() {
        var checked = 0
        val off = ArrayList<String>()
        for (face in fonts()) for (size in sizes) for (name in names) {
            // Android's own cut, without the edges NativeCut leaves to Gecko (a paint with no density).
            val p = paint(face, size).apply { density = 0f }
            val width = p.measureText(name)
            for (box in 1..ceil(width + 2f).toInt()) {
                val native = NativeCut.keep(name, p, box.toFloat())
                val android = android(name, p, box)
                // A box too narrow for one character and the "…": Android shows a lone "…" (or nothing), Vitro clips.
                if (native == GeckoTextCut.CLIP) {
                    assertTrue("\"$name\" ${face.weight} $size px in $box: CLIP where Android keeps $android", android == 0 || android == GeckoTextCut.WHOLE && width > box)
                    continue
                }
                checked++
                if (native != android) off += "\"$name\" ${face.weight} $size px in $box px: native $native, Android $android"
            }
        }
        assertTrue("$checked boxes", checked > 1000)
        assertTrue("NativeCut and Android's own ellipsis differ: ${off.take(10)} (${off.size} of $checked)", off.isEmpty())
    }

    /**
     * Against GeckoView's cut ([GeckoTextCut.keep]), at every whole px box around each text's edge: how many answers
     * the device gate's slack ([dev.glassworks.engine.vitro.parity.ParityGates.cutWithinSlack]) lets through, and
     * which ones it wouldn't. Two kinds fall outside, rarely: a cut across a ligature ("ffi" is one cluster of three
     * chars, Android giving its width to the "f"), and a text Gecko finds fits where Android's float width runs past
     * the box by a fraction of a px, cut two characters short with a "…" narrower than they were. Those the device run
     * still reports.
     */
    @Test
    fun staysWithinTheGatesSlackOfGeckosCut() {
        var compared = 0
        var exact = 0
        val outside = ArrayList<String>()
        // Inter, the font HA's text is drawn in.
        val inter = VitroFonts.typeface(RuntimeEnvironment.getApplication(), Inter.REGULAR, 14f)
        for (size in sizes + listOf(18.9f, 31.5f)) for (name in names) for (density in listOf(1f, 1.5f, 2f, 2.625f)) {
            val p = paint(inter, size)
            val width = p.measureText(name)
            for (box in 1..ceil(width + 2f).toInt()) {
                val native = NativeCut.keep(name, p, box.toFloat())
                val gecko = GeckoTextCut.keep(name, p, box.toFloat(), density)
                compared++
                if (native == gecko) { exact++; continue }
                // A box with no room for a letter on one side only: a lone "…" against a letter and the "…".
                if (native == GeckoTextCut.CLIP || gecko == GeckoTextCut.CLIP) {
                    if (maxOf(native, gecko) > 2) outside += "\"$name\" $size px at $density in $box px: native $native, Gecko $gecko (clip)"
                    continue
                }
                val within = if (native == GeckoTextCut.WHOLE || gecko == GeckoTextCut.WHOLE) {
                    // One side whole: it barely fits, a character past the other's stem, or no wider than its cut and
                    // a glyph.
                    val stem = name.take(minOf(native, gecko)).trimEnd()
                    val cutWidth = p.measureText(stem + GeckoTextCut.ELLIPSIS)
                    name.length - stem.length <= 1 || width - cutWidth <= cutWidth / (stem.length + 1)
                } else {
                    val a = name.take(native).trimEnd(); val b = name.take(gecko).trimEnd()
                    abs(a.length - b.length) <= 2
                }
                if (!within) outside += "\"$name\" $size px at $density in $box px: native $native, Gecko $gecko"
            }
        }
        val byText = outside.groupingBy { it.substringBefore(" px").substringBeforeLast(' ') }.eachCount()
        println("NATIVECUT $compared boxes against Gecko's cut, $exact the same, ${outside.size} outside the gate's slack, by text and size: $byText")
        assertTrue("$compared boxes", compared > 5000)
        assertTrue("outside the gate's slack: ${outside.size} of $compared, ${outside.take(12)}", outside.size * 100 < compared)
    }

    /**
     * Whether a label gets its "…" at all is GeckoView's call: where Android keeps no character before the "…" but
     * GeckoView keeps one, the label shows "L…", not "Last" cut off bare (device parity run, an entities row at 150 px).
     */
    @Test
    fun clipOrEllipsisFollowsGecko() {
        for (face in listOf(VitroFonts.system(400), VitroFonts.system(500))) for (size in listOf(14f, 21f, 28f)) {
            val p = paint(face, size)
            for (name in listOf("Last changed", "Next alarm", "Wohnzimmer", "iPad", "W", "Back", "Path")) {
                val first = p.measureText(name, 0, 1) + p.measureText(GeckoTextCut.ELLIPSIS)
                var box = p.measureText(GeckoTextCut.ELLIPSIS) - 1f
                while (box < maxOf(first, p.measureText(name)) + 2f) {
                    val gecko = GeckoTextCut.keep(name, p, box, p.density)
                    val native = NativeCut.keep(name, p, box)
                    if (gecko == GeckoTextCut.CLIP || native == GeckoTextCut.CLIP)
                        assertEquals("$name at $size px in a $box px box", gecko, native)
                    // Whole on one side and cut on the other, never: within a px of the box, Gecko says.
                    if (gecko == GeckoTextCut.WHOLE || native == GeckoTextCut.WHOLE)
                        assertEquals("$name at $size px in a $box px box", gecko, native)
                    // A width given rounded up to a whole px (an entity row's BoringLayout width) answers the same.
                    val rounded = ceil(p.measureText(name))
                    assertEquals("$name at $size px in a $box px box, width $rounded", native, NativeCut.keep(name, p, box, rounded))
                    box += 0.05f
                }
            }
        }
    }

    @Test
    fun wholeClipAndClusters() {
        val p = paint(VitroFonts.system(400), 21f)
        val name = "Kitchen"
        val width = p.measureText(name)
        assertEquals("fits", GeckoTextCut.WHOLE, NativeCut.keep(name, p, width + NativeCut.FIT_EDGE_PX))
        assertEquals("an empty text", GeckoTextCut.WHOLE, NativeCut.keep("", p, 0f))
        // A known width is used as given: no measure.
        assertEquals(GeckoTextCut.WHOLE, NativeCut.keep(name, p, 10f, width = 5f))
        // The "K" as the cut measures it, in its text (its advance there, kerning and all).
        val w = FloatArray(name.length).also { p.getTextWidths(name, 0, name.length, it) }
        val first = w[0] + p.measureText(GeckoTextCut.ELLIPSIS)
        assertEquals("no room for a letter and the …", GeckoTextCut.CLIP, NativeCut.keep(name, p, first - 1.5f))
        assertEquals("a letter and the …", 1, NativeCut.keep(name, p, first + 1f))
        // Only blanks before the "…" are no character: clipped.
        assertEquals(GeckoTextCut.CLIP, NativeCut.keep("   Kitchen", p, p.measureText("  ") + p.measureText(GeckoTextCut.ELLIPSIS)))
        // A surrogate pair stays whole: never cut between its halves.
        val emoji = "A🌡B long name"
        for (box in 1..ceil(p.measureText(emoji)).toInt()) {
            val k = NativeCut.keep(emoji, p, box.toFloat())
            assertTrue("$box px kept $k", k != 2)
        }
    }

    /** #5688: Whether a space stays before the "…" follows GeckoView's exact advances and unspaced marker. */
    @Test
    fun spaceEdgeFollowsGecko() {
        for (face in listOf(VitroFonts.system(400), VitroFonts.system(500))) for (size in listOf(14f, 21f, 28f)) {
            val p = paint(face, size).apply { letterSpacing = 0.1f / 14f }
            for (name in listOf("Pause all pumps", "Pause, all pumps", "Pause\u00A0all pumps", "Pause  all pumps")) {
                val space = name.indexOfFirst { it.isWhitespace() }
                val au = GeckoTextCut.appUnitsPerDevPx(p.density)
                val adv = GeckoTextCut.advances(name, p, au)
                val edge = ((0..space).sumOf { adv[it] } + GeckoTextCut.markerWidth(p, au)).toFloat() / au
                var box = edge - 2f
                while (box <= edge + 2f) {
                    assertEquals("$name at $size px in $box px", GeckoTextCut.keep(name, p, box, p.density), NativeCut.keep(name, p, box))
                    box += 0.1f
                }
            }
        }
    }
}
