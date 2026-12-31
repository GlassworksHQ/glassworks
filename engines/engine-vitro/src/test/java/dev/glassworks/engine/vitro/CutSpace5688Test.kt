/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoCutTransforms
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.NativeCut
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.dashboardContext
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil

/**
 * #5688: A cut one-line name keeps the space before its "…" whenever Gecko keeps it ("Pause …" instead of "Pause…"),
 * and drops it when Gecko drops it, across all five panel densities, LTR and RTL, scripts, NBSP, double spaces,
 * punctuation, and every card family sharing [NativeCut] / [GeckoCutText].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CutSpace5688Test {
    private val densities = listOf(
        "160dpi" to 1f,
        "213dpi" to 213f / 160f,
        "240dpi" to 1.5f,
        "320dpi" to 2f,
        "420dpi" to 2.625f,
    )

    private val store = EntityStore().apply {
        putLocal(EntityState("switch.a", "on", mapOf("friendly_name" to "Pause all pumps")))
        putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Pause all pumps")))
    }

    @After fun resetLocale() = HaLocale.set(FrontendLocale(), notify = false)

    private fun shown(t: TextView): String {
        val l = t.layout
        val text = l.text.toString().replace("\uFEFF", "")
        return if (l.getEllipsisCount(0) > 0) text.take(l.getEllipsisStart(0)) + "…" else text
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** Gecko's exact advance width (device px) of [text][0 until keep] plus Gecko's unspaced ellipsis marker. */
    private fun geckoNeedPx(text: CharSequence, keep: Int, paint: Paint, density: Float): Float {
        val au = GeckoTextCut.appUnitsPerDevPx(density)
        val adv = GeckoTextCut.advances(text, paint, au)
        var sum = 0L
        for (i in 0 until keep) sum += adv[i]
        return (sum + GeckoTextCut.markerWidth(paint, au)).toFloat() / au
    }

    private fun cutView(page: android.content.Context, text: String, sizeCss: Float = 14f, weight: Int = 500, lsCss: Float = 0.1f, pagePara: Boolean = true): GeckoCutText =
        GeckoCutText(page).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            pageParagraph = pagePara
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeCss)
            cssTypeface = VitroFonts.typeface(page, weight, sizeCss)
            if (lsCss != 0f) setCssLetterSpacing(lsCss / sizeCss)
            this.text = text
        }

    private fun measureExact(tv: GeckoCutText, boxPx: Float) {
        val w = ceil(boxPx).toInt()
        tv.exactBox = if (boxPx == w.toFloat()) null else boxPx
        tv.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        tv.layout(0, 0, tv.measuredWidth, tv.measuredHeight)
    }

    /** Exact #5688 reproduction: Mushroom entity card "Pause all pumps" at 119 CSS px (1x, 1.33x, 2x) and exact space-edge boxes across all 5 densities. */
    @Test fun mushroomEntityCardKeepsSpaceBeforeEllipsisAtAllFiveDensities() {
        // Exact 119 CSS px card widths where Gecko keeps "Pause …" and Android's ellipsis alone kept "Pause…".
        for ((q, cardW) in listOf("160dpi" to 119, "213dpi" to 158, "320dpi" to 238)) {
            RuntimeEnvironment.setQualifiers("+$q")
            val page = dashboardContext(Robolectric.buildActivity(Activity::class.java).setup().get(), null)
            val card = TileCardView(
                testContext(page, store, theme = testTheme()),
                LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-entity-card","entity":"switch.a","name":"Pause all pumps","icon":"mdi:pause"}""")),
            )
            repeat(2) {
                card.measure(MeasureSpec.makeMeasureSpec(cardW, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                card.layout(0, 0, cardW, card.measuredHeight)
            }
            val tv = all(card).filterIsInstance<GeckoCutText>().first { it.text.toString() == "Pause all pumps" }
            assertEquals("$q cardW=$cardW", "Pause …", shown(tv))
        }
        // Tight and exact space-edge boxes at all 5 densities: matches GeckoTextCut.keep on both sides of the space.
        for ((q, d) in densities) {
            RuntimeEnvironment.setQualifiers("+$q")
            val page = dashboardContext(Robolectric.buildActivity(Activity::class.java).setup().get(), null)
            val tv = cutView(page, "Pause all pumps")
            val needSpace = geckoNeedPx(tv.text, 6, tv.paint, d)
            measureExact(tv, needSpace + 0.05f)
            assertEquals("$q just enough for space", "Pause …", shown(tv))
            measureExact(tv, needSpace - 0.1f)
            assertEquals("$q just short of space", "Pause…", shown(tv))
        }
    }

    /** Punctuation + space, NBSP, double space / double NBSP, CJK + space / ideographic space, weights & sizes at all 5 densities. */
    @Test fun spaceBeforeEllipsisMatchesGeckoAcrossScriptsPunctuationAndWhitespace() {
        data class Case(val label: String, val text: String, val keepWithSpace: Int, val sizeCss: Float = 14f, val weight: Int = 500, val lsCss: Float = 0.1f)
        val cases = listOf(
            Case("latin_400_12", "Pause all pumps", 6, sizeCss = 12f, weight = 400, lsCss = 0f),
            Case("latin_700_20", "Pause all pumps", 6, sizeCss = 20f, weight = 700, lsCss = 0f),
            Case("latin_400_24", "Pause all pumps", 6, sizeCss = 24f, weight = 400, lsCss = 0f),
            Case("comma_space", "Pause, all pumps", 7),
            Case("colon_space", "Pause: all pumps", 7),
            Case("dash_space", "Pause - all pumps", 8),
            Case("dot_space", "Pause. all pumps", 7),
            Case("nbsp", "Pause\u00A0all pumps", 6),
            Case("two_spaces_1", "Pause  all pumps", 6),
            Case("two_spaces_2", "Pause  all pumps", 7),
            Case("two_nbsp_2", "Pause\u00A0\u00A0all pumps", 7),
            Case("cjk_space", "寝室 照明ランプ", 3, weight = 400, lsCss = 0f),
            Case("cjk_ideog_space", "寝室\u3000照明ランプ", 3, weight = 400, lsCss = 0f),
        )
        for ((q, d) in densities) {
            RuntimeEnvironment.setQualifiers("+$q")
            val page = dashboardContext(Robolectric.buildActivity(Activity::class.java).setup().get(), null)
            for (c in cases) {
                val tv = cutView(page, c.text, c.sizeCss, c.weight, c.lsCss)
                val need = geckoNeedPx(c.text, c.keepWithSpace, tv.paint, d)
                // Just enough room for the space (often 1-2 px below Android's float+ellip width): keeps the space.
                measureExact(tv, need + 0.05f)
                assertEquals("$q ${c.label} fits space", c.text.substring(0, c.keepWithSpace) + "…", shown(tv))
                // Just short of the space: drops the space.
                measureExact(tv, need - 0.1f)
                assertEquals("$q ${c.label} short of space", c.text.substring(0, c.keepWithSpace - 1) + "…", shown(tv))
                // NativeCut directly agrees on both sides.
                assertEquals("$q ${c.label} NativeCut fits", c.keepWithSpace, NativeCut.keep(c.text, tv.paint, need + 0.05f))
                assertEquals("$q ${c.label} NativeCut short", c.keepWithSpace - 1, NativeCut.keep(c.text, tv.paint, need - 0.1f))
            }
        }
    }

    /** RTL Hebrew & Arabic (in RTL page) and mixed bidi (Hebrew in LTR page, Latin in RTL page) keep the space at all 5 densities. */
    @Test fun rtlAndMixedBidiKeepSpaceBeforeEllipsisAtAllFiveDensities() {
        for ((q, d) in densities) {
            RuntimeEnvironment.setQualifiers("+$q")
            val page = dashboardContext(Robolectric.buildActivity(Activity::class.java).setup().get(), null)

            // Hebrew in RTL page: "שלום עולם גדול" -> keeps "שלום " when space fits, "שלום" when tight.
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            run {
                val text = "שלום עולם גדול"
                val tv = cutView(page, text, weight = 400, lsCss = 0f)
                val need = geckoNeedPx(text, 5, tv.paint, d)
                measureExact(tv, need + 0.05f)
                assertEquals("$q hebrew RTL fits space", "שלום …", shown(tv).trimStart('\u200E', '\u200F'))
                measureExact(tv, need - 0.1f)
                assertEquals("$q hebrew RTL short of space", "שלום…", shown(tv).trimStart('\u200E', '\u200F'))
            }

            // Arabic in RTL page: "مرحبا بالعالم" -> keeps "مرحبا " when space fits, "مرحبا" when tight.
            HaLocale.set(FrontendLocale(language = "ar"), notify = false)
            run {
                val text = "مرحبا بالعالم"
                val tv = cutView(page, text, weight = 400, lsCss = 0f)
                val need = geckoNeedPx(text, 6, tv.paint, d)
                measureExact(tv, need + 0.05f)
                assertEquals("$q arabic RTL fits space", "مرحبا …", shown(tv).trimStart('\u200E', '\u200F'))
                measureExact(tv, need - 0.1f)
                assertEquals("$q arabic RTL short of space", "مرحبا…", shown(tv).trimStart('\u200E', '\u200F'))
            }

            // Latin in RTL page: "Pause all pumps" -> visual right is "pumps", space before it stays when it fits.
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            run {
                val text = "Pause all pumps"
                val tv = cutView(page, text, weight = 500, lsCss = 0.1f)
                val au = GeckoTextCut.appUnitsPerDevPx(d)
                val adv = GeckoTextCut.advances(text, tv.paint, au)
                val need = ((9 until text.length).sumOf { adv[it] } + GeckoTextCut.markerWidth(tv.paint, au)).toFloat() / au
                measureExact(tv, need + 0.05f)
                assertEquals("$q latin RTL fits space", " pumps…", shown(tv).replace("\u200E", "").replace("\u200F", ""))
                measureExact(tv, need - 0.1f)
                assertEquals("$q latin RTL short of space", "pumps…", shown(tv).replace("\u200E", "").replace("\u200F", ""))
            }

            // Hebrew in LTR page: "שלום עולם" -> visual left is "עולם", space after it stays when it fits.
            HaLocale.set(FrontendLocale(language = "en"), notify = false)
            run {
                val text = "שלום עולם"
                val tv = cutView(page, text, weight = 400, lsCss = 0f)
                val au = GeckoTextCut.appUnitsPerDevPx(d)
                val adv = GeckoTextCut.advances(text, tv.paint, au)
                val need = ((4 until text.length).sumOf { adv[it] } + GeckoTextCut.markerWidth(tv.paint, au)).toFloat() / au
                measureExact(tv, need + 0.05f)
                assertEquals("$q hebrew LTR fits space", " עולם…", shown(tv).replace("\u200E", "").replace("\u200F", ""))
                measureExact(tv, need - 0.1f)
                assertEquals("$q hebrew LTR short of space", "עולם…", shown(tv).replace("\u200E", "").replace("\u200F", ""))
            }
        }
    }

    /** The single shared fix reaches Tile, Mushroom shell, button-card, Heading, and EntityRowView without per-card patches. */
    @Test fun sharedFixReachesTileMushroomButtonHeadingAndEntityRow() {
        RuntimeEnvironment.setQualifiers("+160dpi")
        val page = dashboardContext(Robolectric.buildActivity(Activity::class.java).setup().get(), null)
        val ctx = testContext(page, store, theme = testTheme())

        // 1. Tile card
        val tile = TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"switch.a","name":"Pause all pumps"}""")))
        val tileTv = all(tile).filterIsInstance<GeckoCutText>().first { it.text.toString() == "Pause all pumps" }
        val tileNeed = ceil(geckoNeedPx("Pause all pumps", 6, tileTv.paint, 1f)).toInt()
        tile.measure(MeasureSpec.makeMeasureSpec(tileNeed + 100, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        tile.layout(0, 0, tile.measuredWidth, tile.measuredHeight)
        val tileChrome = tile.measuredWidth - tileTv.width
        val tileW = tileNeed + tileChrome
        repeat(2) { tile.measure(MeasureSpec.makeMeasureSpec(tileW, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED); tile.layout(0, 0, tileW, tile.measuredHeight) }
        assertEquals("tile", "Pause …", shown(tileTv))

        // 2. Mushroom shell card (light)
        val mush = MushroomLightCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-light-card","entity":"light.a","name":"Pause all pumps"}""")))
        val mushTv = all(mush).filterIsInstance<GeckoCutText>().first { it.text.toString() == "Pause all pumps" }
        mush.measure(MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        mush.layout(0, 0, 200, mush.measuredHeight)
        val mushNeed = ceil(geckoNeedPx("Pause all pumps", 6, mushTv.paint, 1f)).toInt()
        val mushW = mushNeed + (mush.measuredWidth - mushTv.width)
        repeat(2) { mush.measure(MeasureSpec.makeMeasureSpec(mushW, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED); mush.layout(0, 0, mushW, mush.measuredHeight) }
        assertEquals("mushroom shell", "Pause …", shown(mushTv))

        // 3. Heading card
        val heading = HeadingCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"heading","heading":"Pause all pumps"}""")))
        val headTv = all(heading).filterIsInstance<GeckoCutText>().first { it.text.toString() == "Pause all pumps" }
        val headNeed = ceil(geckoNeedPx("Pause all pumps", 6, headTv.paint, 1f)).toInt()
        val headW = headNeed + heading.paddingLeft + heading.paddingRight
        repeat(2) { heading.measure(MeasureSpec.makeMeasureSpec(headW, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED); heading.layout(0, 0, headW, heading.measuredHeight) }
        assertEquals("heading", "Pause …", shown(headTv))

        // 4. Custom button-card
        val btn = CustomButtonCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:button-card","entity":"switch.a","name":"Pause all pumps","show_icon":false}""")))
        val btnTv = all(btn).filterIsInstance<GeckoCutText>().first { it.text.toString() == "Pause all pumps" }
        // Measure narrow so the centered #name fills the card's inner width and reveals its exact chrome.
        btn.measure(MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        btn.layout(0, 0, 40, btn.measuredHeight)
        val btnNeed = ceil(geckoNeedPx("Pause all pumps", 6, btnTv.paint, 1f)).toInt()
        val btnW = btnNeed + (40 - btnTv.width)
        repeat(2) { btn.measure(MeasureSpec.makeMeasureSpec(btnW, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED); btn.layout(0, 0, btnW, btn.measuredHeight) }
        assertEquals("button-card", "Pause …", shown(btnTv))

        // 5. Entities card plain row (EntityRowView -> RowText -> NativeCut)
        val entities = EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":["switch.a"]}""")))
        val row = all(entities).filterIsInstance<EntityRowView>().first()
        val rowPaint = EntityRowView.paint(ctx)
        val rowNeed = ceil(geckoNeedPx("Pause all pumps", 6, rowPaint, 1f)).toInt()
        entities.measure(MeasureSpec.makeMeasureSpec(260, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        entities.layout(0, 0, 260, entities.measuredHeight)
        val rowNameW = row.drawnTexts().first().layout.width
        val entW = rowNeed + (260 - rowNameW)
        repeat(2) { entities.measure(MeasureSpec.makeMeasureSpec(entW, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED); entities.layout(0, 0, entW, entities.measuredHeight) }
        val rowShown = row.drawnTexts().first().layout.text.toString().replace("\uFEFF", "")
        assertEquals("entity row", "Pause …", rowShown)
    }

    /** Fitting names and mid-word cuts never leave Android's fast path. */
    @Test fun fittingNamesAndMidWordCutsKeepAndroidFastPath() {
        RuntimeEnvironment.setQualifiers("+160dpi")
        val page = dashboardContext(Robolectric.buildActivity(Activity::class.java).setup().get(), null)
        // Fitting name
        val fits = cutView(page, "Pause all pumps")
        measureExact(fits, 200f)
        assertEquals("Pause all pumps", shown(fits))
        assertFalse("fitting name stays on Android fast path", GeckoCutTransforms.isCut(fits.transformationMethod))
        // Mid-word cut (well away from any space)
        val mid = cutView(page, "Kitchen ceiling light")
        measureExact(mid, 88f)
        assertTrue("mid-word cut is ellipsized: ${shown(mid)}", shown(mid).endsWith("…"))
        assertFalse("mid-word cut does not touch space edge: ${shown(mid)}", shown(mid).endsWith(" …"))
        assertFalse("mid-word cut stays on Android fast path", GeckoCutTransforms.isCut(mid.transformationMethod))
    }
}
