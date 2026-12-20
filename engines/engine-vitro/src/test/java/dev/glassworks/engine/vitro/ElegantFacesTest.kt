/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.fonts.Sfnt
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.testing.RepoFiles
import java.io.File
import org.json.JSONObject
import android.view.View.MeasureSpec
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.ui.Inter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every Vitro text takes Android's elegant faces, as GeckoView does (#3133): an Arabic run draws in Noto Naskh Arabic,
 * lower on the baseline than the compact "UI" face, while a Latin line keeps its baseline and height to the px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ElegantFacesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** A 14 sp line laid out 300 px wide, the flag forced to [elegant]. */
    private fun line(text: String, elegant: Boolean, family: String = "Roboto"): TextView = TextView(activity).apply {
        textSize = 14f
        cssTypeface = VitroFonts.typeface(activity, Inter.REGULAR, 14f, fontFamily = family)
        includeFontPadding = false
        isElegantTextHeight = elegant
        this.text = text
        measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layout(0, 0, 300, measuredHeight)
    }

    @Test fun vitrosTextsTakeTheElegantFaces() {
        val face = VitroFonts.typeface(activity, Inter.REGULAR, 14f)
        assertTrue(TextView(activity).apply { cssTypeface = face }.paint.isElegantTextHeight)
    }

    @Test fun canvasTextTakesTheElegantFaces() {
        val face = VitroFonts.typeface(activity, Inter.REGULAR, 14f)
        assertTrue(Paint().apply { cssTypeface = face }.isElegantTextHeight)
    }

    @Test fun aLatinLineKeepsItsBaselineAndHeight() {
        for (family in listOf("Roboto", "Inter")) {
            val on = line("Kitchen ceiling light", elegant = true, family = family)
            val off = line("Kitchen ceiling light", elegant = false, family = family)
            assertEquals("$family baseline", off.baseline, on.baseline)
            assertEquals("$family height", off.height, on.height)
        }
    }

    @Test fun anArabicRunSitsLowerInTheElegantFace() {
        fun inkTop(v: TextView) = Rect().also { v.paint.getTextBounds(v.text.toString(), 0, v.text.length, it) }.top
        val on = line("الإلكترونيات", elegant = true)
        val off = line("الإلكترونيات", elegant = false)
        assertTrue("its ink starts lower (${inkTop(on)} > ${inkTop(off)})", inkTop(on) > inkTop(off))
    }

    private val fonts = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/fixtures/fonts")

    @Test fun metricsFollowThePrimaryFace() {
        val faces = mapOf(
            "Inter" to VitroFonts.typeface(activity, 400, 14f, fontFamily = "Inter"),
            "Pacifico" to Typeface.createFromFile(File(fonts, "pacifico.ttf")),
            "serif" to Typeface.SERIF,
            "monospace" to Typeface.MONOSPACE,
        )
        val changes = mutableListOf<String>()
        for ((name, face) in faces) {
            val p = Paint().apply { textSize = 36f; cssTypeface = face }
            val standard = Paint(p).apply { isElegantTextHeight = false }
            fun metrics(paint: Paint) = paint.fontMetrics.let { listOf(it.ascent, it.descent, it.top, it.bottom) }
            if (metrics(standard) != metrics(p)) changes += "$name: ${metrics(standard)} to ${metrics(p)}"
        }
        assertTrue(changes.toString(), changes.isEmpty())
    }

    @Test fun comicNeueKeepsItsGeckoLineMetrics() {
        val file = File(fonts, "comic-neue-400.ttf")
        val m = requireNotNull(Sfnt.metrics(file.readBytes()))
        CssLineBoxSpan.registerWebFace(m.unitsPerEm, m.hheaAscent, m.hheaDescent, m.typoAscent, m.typoDescent, m.typoLineGap, m.useTypo)
        val paint = Paint().apply { textSize = 21f; cssTypeface = Typeface.createFromFile(file) }
        val fm = paint.fontMetrics
        assertEquals(listOf(19, 5), CssLineBoxSpan.geckoAscentDescent(-fm.ascent, fm.descent, paint.textSize).toList())
    }

    @Test fun sectionTitleKeepsItsPaddedHeight() {
        val dashboard = VitroView(activity, EntityStore(), android.graphics.Color.BLACK)
        dashboard.useTestSession(accessToken = { FakeHaServer.TOKEN })
        dashboard.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","type":"sections",
            "sections":[{"type":"grid","title":"Kitchen","cards":[{"type":"markdown","content":"Lights"}]}]}]}""")), null)
        activity.setContentView(dashboard)
        repeat(3) { org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
        val title = all(dashboard).filterIsInstance<TextView>().first { it.text.toString() == "Kitchen" }
        val reference = TextView(activity).apply {
            text = title.text
            textSize = 15f
            typeface = title.typeface
            measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }
        assertEquals("section height", reference.measuredHeight, title.measuredHeight)
        assertEquals("section baseline", reference.baseline, title.baseline)
    }
}
