/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.baselineAt
import dev.glassworks.engine.vitro.cards.MoreInfoSheetHeader
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A line a fallback face makes taller than its box (#3072): GeckoView keeps the line box on the first font's metrics,
 * so a Hebrew More Info title sits on the baseline a Latin one does. Android sized the line to Noto Sans Hebrew and
 * started it at the box's top, 4 device px lower, its final nun cut at the box's bottom.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FallbackLineBoxTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val previousLocale = HaLocale.current

    @After fun tearDown() {
        HaLocale.set(previousLocale, notify = false)
        HaDisplay.reset()
        HaText.reset()
    }

    private fun ctx(lang: String): VitroCardContext {
        HaLocale.set(previousLocale.copy(language = lang), notify = false)
        return VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), false),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The header's title view for [name] in [lang], laid out in a 580 CSS px dialog at 1.5x. */
    private fun title(lang: String, name: String): GeckoCutText {
        val header = MoreInfoSheetHeader(ctx(lang), wideHeader = true, isShowingHistory = { false }, onClose = {}, onHistory = {})
        header.setTitle("climate.salon", EntityState("climate.salon", "cool", mapOf("friendly_name" to name)), null)
        header.bar.measure(MeasureSpec.makeMeasureSpec(870, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(102, MeasureSpec.EXACTLY))
        header.bar.layout(0, 0, 870, 102)
        return all(header.bar).filterIsInstance<GeckoCutText>().first { it.text.toString() == name }
    }

    /** Where [t] draws its baseline, px down from its own top: on its CSS line box when it shifts one. */
    private fun drawnBaseline(t: GeckoCutText): Int {
        val shift = t.lineBoxShiftPx
        return if (shift != 0) t.extendedPaddingTop + t.layout.getLineBaseline(0) + shift else t.baseline
    }

    @Test fun aHebrewTitleSitsOnTheBaselineALatinOneDoes() {
        val latin = title("en", "Air conditioner")
        val hebrew = title("he", "מזגן")
        // The 20 px name on its 24 px line, 36 device px.
        assertEquals(36, hebrew.height)
        assertTrue("Noto Sans Hebrew makes Android's line taller than the box (${hebrew.layout.height} px)", hebrew.layout.height > hebrew.height)
        // Roboto's 28 + 8 device px centered on the 36 px line: the baseline 28 px down, on both.
        assertEquals(28, drawnBaseline(latin))
        assertEquals(28, drawnBaseline(hebrew))
    }

    @Test fun aHebrewTitleOnALeftToRightPageSitsThereToo() {
        // The page's direction moves the title across, never down: an English page's Hebrew name draws on the same rows.
        assertEquals(28, drawnBaseline(title("en", "מזגן")))
    }

    /** A one-line Hebrew text 20 CSS px on a 24 px box at 1.5x, centered, as [title] lays it out; [span] over its first letter. */
    private fun line(span: Any?): GeckoCutText = GeckoCutText(activity).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 20f)
        includeFontPadding = false
        maxLines = 1
        gravity = android.view.Gravity.CENTER_VERTICAL
        text = android.text.SpannableString("מזגן").apply { span?.let { setSpan(it, 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } }
        measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(36, MeasureSpec.EXACTLY))
        layout(0, 0, 600, 36)
    }

    /**
     * [baselineAt] puts the line it's drawn on where it's told, in every script: a face taller than the box is put back on
     * its line box as it's drawn, and once is enough. Plain views and boxes with room are placed by Android's baseline.
     */
    @Test fun aTextIsPlacedByTheBaselineItsDrawnOn() {
        fun text(view: TextView, words: String, height: Int) = view.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 20f)
            includeFontPadding = false
            maxLines = 1
            gravity = android.view.Gravity.CENTER_VERTICAL
            text = words
            measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            layout(0, 0, 600, height)
        }
        var corrected = 0
        for (words in listOf("Cloudy", "מעונן", "غائم", "มีเมฆมาก", "多雲")) for (height in listOf(36, 60)) {
            val cut = text(GeckoCutText(activity), words, height) as GeckoCutText
            if (cut.lineBoxShiftPx != 0) corrected++
            cut.baselineAt(50)
            assertEquals("$words in $height px", 50, cut.top + drawnBaseline(cut))
            val plain = text(TextView(activity), words, height)
            plain.baselineAt(50)
            assertEquals("$words in $height px, a plain view", 50, plain.top + plain.baseline)
        }
        assertTrue("some of them correct their own line", corrected > 0)
    }

    /**
     * A span that may size its line (a larger size, an image) isn't fallback growth (#3102): GeckoView sizes that line
     * from the span's own inline box, so it isn't put back on the view's font. The ellipsis's own run changes no metric.
     */
    @Test fun aLineASpanSizesIsntCenteredOnTheViewsFont() {
        ctx("he")
        assertTrue("the plain Hebrew line shifts onto Roboto's box", line(null).lineBoxShiftPx != 0)
        assertEquals("a larger letter sizes the line itself", 0, line(android.text.style.RelativeSizeSpan(1.5f)).lineBoxShiftPx)
        assertEquals("so does an image", 0, line(android.text.style.ImageSpan(android.graphics.drawable.ColorDrawable(0).apply { setBounds(0, 0, 10, 60) })).lineBoxShiftPx)
        assertTrue("the ellipsis's run doesn't", line(dev.glassworks.engine.vitro.ui.GeckoMarkerRun()).lineBoxShiftPx != 0)
    }

    @Test fun aSmallerUnitOrShortImageKeepsTheHebrewBaseline() {
        ctx("he")
        val baseline = drawnBaseline(line(null))
        val unit = line(android.text.style.RelativeSizeSpan(0.7f))
        val icon = line(android.text.style.ImageSpan(android.graphics.drawable.ColorDrawable(0).apply { setBounds(0, 0, 10, 10) }))
        assertEquals("a smaller unit", baseline, drawnBaseline(unit))
        assertEquals("an image within the ascent", baseline, drawnBaseline(icon))
    }

    @Test fun shiftingTheBaselineAboveOrBelowTheFontSizesTheLine() {
        ctx("he")
        assertEquals("superscript raises the ascent", 0, line(android.text.style.SuperscriptSpan()).lineBoxShiftPx)
        assertEquals("subscript lowers the descent", 0, line(android.text.style.SubscriptSpan()).lineBoxShiftPx)
    }

    @Test fun overlappingSizesAreMeasuredTogether() {
        ctx("he")
        val view = line(null)
        val text = android.text.SpannableString("מזגן")
        fun grewWith(scale: Float): Boolean {
            text.setSpan(android.text.style.RelativeSizeSpan(scale), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val layout = android.text.StaticLayout.Builder.obtain(text, 0, text.length, view.paint, 600)
                .setIncludePad(false).setUseLineSpacingFromFallbacks(true).build()
            return dev.glassworks.engine.vitro.ui.fallbackGrew(layout, view)
        }
        assertFalse("large letter", grewWith(1.5f))
        assertTrue("its unit span brings it back within the font", grewWith(0.5f))
    }

    /** Only the first line's spans count: a larger letter on a later line, or a horizontal scale, leaves line 0 grown. */
    @Test fun aSpanOffTheFirstLineOrOnlyWideningItLeavesTheFallbackGrowth() {
        ctx("he")
        val view = line(null)
        fun grew(text: CharSequence): Boolean {
            val l = android.text.StaticLayout.Builder.obtain(text, 0, text.length, view.paint, 600).setIncludePad(false).setUseLineSpacingFromFallbacks(true).build()
            return dev.glassworks.engine.vitro.ui.fallbackGrew(l, view)
        }
        val two = "מזגן\nמזגן"
        assertTrue("two plain Hebrew lines: the first grew", grew(two))
        val later = android.text.SpannableString(two).apply { setSpan(android.text.style.RelativeSizeSpan(1.5f), 5, 6, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        assertTrue("a larger letter on the second line", grew(later))
        val scaled = android.text.SpannableString("מזגן").apply { setSpan(android.text.style.ScaleXSpan(1.2f), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        assertTrue("a horizontal scale", grew(scaled))
        val first = android.text.SpannableString(two).apply { setSpan(android.text.style.RelativeSizeSpan(1.5f), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        assertFalse("a larger letter on the first line sizes it itself", grew(first))
    }

    @Test fun aLatinTitleStaysWhereAndroidPutsIt() {
        // Its own font fits the line: no fallback grew it, and nothing moves.
        assertEquals(0, title("en", "Air conditioner").lineBoxShiftPx)
    }
}
