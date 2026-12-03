/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.fonts.Sfnt
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Web fonts laid out on CSS line boxes as GeckoView lays them out (device parity run, `font-cardmod` and
 * `font-markdown`): a face's own vertical metrics ([Sfnt.metrics], [CssLineBoxSpan.registerWebFace]), and a one-line
 * text whose font overflows its line box centered on it ([GeckoCutText.lineBoxShiftPx]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WebFontLineBoxTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val fonts = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/fixtures/fonts")

    @Test
    fun aFacesMetricsAreReadFromItsTables() {
        val pacifico = Sfnt.metrics(File(fonts, "pacifico.ttf").readBytes())
        assertNotNull(pacifico)
        pacifico!!
        assertEquals(1000, pacifico.unitsPerEm)
        assertEquals(1303 to -453, pacifico.hheaAscent to pacifico.hheaDescent)
        assertEquals(Triple(1303, -453, 0), Triple(pacifico.typoAscent, pacifico.typoDescent, pacifico.typoLineGap))
        assertTrue(pacifico.useTypo)
        // A WOFF, as Vitro keeps it: the sfnt it unwraps to.
        val bitter = Sfnt.metrics(Sfnt.toSfnt(File(fonts, "bitter-vf.woff").readBytes())!!)
        assertEquals(935 to -265, bitter!!.hheaAscent to bitter.hheaDescent)
        // Not a font: nothing.
        assertEquals(null, Sfnt.metrics("<html>not found</html>".toByteArray()))
    }

    @Test
    fun aUseTypoMetricsWebFaceRoundsItsAscentAndDescentAsGeckoView() {
        // Comic Neue (USE_TYPO_METRICS, 900 / -250 units of 1000) at 14 px, 1.5x: 18.9 and 5.25 device px. FreeType's
        // rounding out gives 19 + 6; GeckoView rounds the typo ones: 19 + 5, as HA's page drew its text box (24 px).
        val m = Sfnt.metrics(File(fonts, "comic-neue-400.ttf").readBytes())!!
        CssLineBoxSpan.registerWebFace(m.unitsPerEm, m.hheaAscent, m.hheaDescent, m.typoAscent, m.typoDescent, m.typoLineGap, m.useTypo)
        assertEquals(listOf(19, 5), CssLineBoxSpan.geckoAscentDescent(18.9f, 5.25f, 21f).toList())
        // Its `line-height: normal` (an h3, 16.38 px): 28 device px where the rounded-out metrics made it 30, as the
        // markdown card's heading stood 2 px taller in Vitro.
        val h3 = 16.38f * 1.5f
        assertEquals(28f, CssLineBoxSpan.normalLine(0.9f * h3, 0.25f * h3, h3)[0])
        // A face nobody registered keeps FreeType's rounding out.
        assertEquals(listOf(17, 6), CssLineBoxSpan.geckoAscentDescent(16.1f, 5.1f, 21f).toList())
    }

    /** A one-line, vertically centered text of [typeface] at [sizePx] in a box [boxPx] tall, laid out. */
    private fun line(typeface: Typeface, sizePx: Float, boxPx: Int): GeckoCutText = GeckoCutText(activity).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx)
        this.typeface = typeface
        includeFontPadding = false
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        text = "Off"
        measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(boxPx, View.MeasureSpec.EXACTLY))
        layout(0, 0, 400, boxPx)
    }

    @Test
    fun aTallWebFontsLineIsCenteredOnItsLineBox() {
        // Pacifico's 1.76 em at 12 px, 1.5x (18 device px): 23 + 8 px of content area on a tile's 1.2 line (22 px).
        // GeckoView centers it, half the overflow above and half below: its baseline (22 - 31) / 2 + 23 = 18.5, so 19
        // px down. Android starts it at the top, its baseline 23 px down, and clips its descenders.
        val pacifico = Typeface.createFromFile(File(fonts, "pacifico.ttf"))
        val tv = line(pacifico, 18f, 22)
        assertTrue("the text overflows its box", tv.layout.height > 22)
        assertEquals(19, tv.layout.getLineBaseline(0) + tv.lineBoxShiftPx)
    }

    @Test
    fun aLineWhoseFontFitsItsBoxWithinAPxStaysWhereAndroidPutsIt() {
        // HA's own font on the same line: its content area overflows by a px at most, which is rounding, not a tall
        // face; Android's place stands (the rest of the device run matched it there).
        val inter = Typeface.createFromFile(File(RepoFiles.root, "core/src/main/res/font/inter.ttf"))
        assertEquals(0, line(inter, 18f, 22).lineBoxShiftPx)
        assertEquals(0, line(inter, 24f, 29).lineBoxShiftPx)
    }
}
