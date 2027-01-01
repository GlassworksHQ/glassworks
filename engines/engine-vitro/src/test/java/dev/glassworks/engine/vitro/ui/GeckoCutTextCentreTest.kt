/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.text.MeasuredText
import android.text.BoringLayout
import android.text.Layout
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ParagraphStyle
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineText
import dev.glassworks.engine.vitro.cards.MarkdownRenderer
import dev.glassworks.engine.vitro.cards.MdStyle
import dev.glassworks.engine.vitro.cards.MushroomInputNumberLayout
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for exact single-line centering ([GeckoTextCentre], [GeckoCutText.centreExactly], [CssLineText],
 * [GeckoWrapText], and [MushroomInputNumberLayout], #3002, #3003).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class GeckoCutTextCentreTest {
    /** Canvas that records the translated X pen position where each glyph run is actually drawn. */
    private class PenRecordingCanvas : Canvas(Bitmap.createBitmap(1024, 256, Bitmap.Config.ARGB_8888)) {
        val pens = ArrayList<Float>()

        private fun record(x: Float) {
            val v = FloatArray(9)
            @Suppress("DEPRECATION")
            matrix.getValues(v)
            pens += v[Matrix.MTRANS_X] + x
        }

        override fun drawText(text: String, x: Float, y: Float, paint: Paint) { record(x) }
        override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) { record(x) }
        override fun drawText(text: CharArray, index: Int, count: Int, x: Float, y: Float, paint: Paint) { record(x) }
        override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) { record(x) }
        override fun drawTextRun(
            text: CharArray, index: Int, count: Int, contextIndex: Int, contextCount: Int,
            x: Float, y: Float, isRtl: Boolean, paint: Paint,
        ) { record(x) }
        override fun drawTextRun(
            text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int,
            x: Float, y: Float, isRtl: Boolean, paint: Paint,
        ) { record(x) }
        override fun drawTextRun(
            text: MeasuredText, start: Int, end: Int, contextStart: Int, contextEnd: Int,
            x: Float, y: Float, isRtl: Boolean, paint: Paint,
        ) { record(x) }
    }

    private fun drawnPen(view: View, dx: Float = 0f): Float {
        val c = PenRecordingCanvas()
        c.translate(dx, 0f)
        view.draw(c)
        assertTrue("expected at least one text draw call", c.pens.isNotEmpty())
        return c.pens.first()
    }

    @Test fun aCentredLineWiderThanItsBoxKeepsAndroidsPlace() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val line = GeckoCutText(activity.get()).apply {
                layoutParams = ViewGroup.LayoutParams(90, 40)
                centreExactly = true
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setHorizontallyScrolling(false)
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                cssTypeface = VitroFonts.typeface(activity.get(), 400, 14f)
                text = "The current temperature in the living room"
            }
            line.measure(MeasureSpec.makeMeasureSpec(90, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
            line.layout(0, 0, 90, 40)
            val au = GeckoTextCut.appUnitsPerDevPx(activity.get().resources.displayMetrics.density)
            val advance = GeckoTextCut.advances(line.text, line.paint, au).sum().toFloat() / au
            assertTrue("the text is wider than the box ($advance px in 90)", advance > 90f)
            assertEquals("a cut line isn't moved (its ellipsized line ${line.layout.getLineMax(0)} px in 90)", 0f, line.textOriginPx, 0f)
        }
    }

    @Test fun aShortCentredLtrLineInOddWideBoxDrawsAtGeckosCentre() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val au = GeckoTextCut.appUnitsPerDevPx(ctx.resources.displayMetrics.density)
            val boxW = 435
            val line = GeckoCutText(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(boxW, 40)
                centreExactly = true
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setHorizontallyScrolling(false)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                cssTypeface = VitroFonts.typeface(ctx, 400, 21f)
                text = "Playing"
                setCssLetterSpacing(0.4f / 12f)
            }
            line.measure(MeasureSpec.makeMeasureSpec(boxW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
            line.layout(0, 0, boxW, 40)
            val advance = GeckoTextCut.advances(line.text, line.paint, au).sum().toFloat() / au
            val spacing = line.paint.letterSpacing * line.textSize
            val geckoLeft = (boxW - advance) / 2f
            // Minikin splits letter-spacing evenly before and after each glyph inside drawTextRun, so the first glyph
            // lands at pen + spacing / 2.
            val firstGlyph = drawnPen(line) + spacing / 2f
            assertEquals("recorded drawn glyph pen matches Gecko exact center (odd box)", geckoLeft, firstGlyph, 0.01f)
            assertTrue("offset is nonzero for letter-spaced short text in odd wide box", kotlin.math.abs(line.textOriginPx) > 0.05f)

            line.centreExactly = false
            line.layout(0, 0, boxW, 40)
            assertEquals(0f, line.textOriginPx, 0f)
        }
    }

    @Test fun aShortCentredRtlLineInWideBoxDrawsAtGeckosCentre() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
                val ctx = activity.get()
                val au = GeckoTextCut.appUnitsPerDevPx(ctx.resources.displayMetrics.density)
                val boxW = 435
                val line = GeckoCutText(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(boxW, 40)
                    centreExactly = true
                    pageParagraph = true
                    gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setHorizontallyScrolling(false)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                    cssTypeface = VitroFonts.typeface(ctx, 400, 21f)
                    text = "שלום"
                    setCssLetterSpacing(0.4f / 12f)
                }
                line.measure(MeasureSpec.makeMeasureSpec(boxW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
                line.layout(0, 0, boxW, 40)
                assertEquals(Layout.DIR_RIGHT_TO_LEFT, line.layout.getParagraphDirection(0))
                assertTrue("precondition: RTL textOriginPx is nonzero (${line.textOriginPx})", kotlin.math.abs(line.textOriginPx) > 0.05f)
                val advance = GeckoTextCut.advances(line.text, line.paint, au).sum().toFloat() / au
                val spacing = line.paint.letterSpacing * line.textSize
                val geckoLeft = (boxW - advance) / 2f + spacing
                val firstGlyph = drawnPen(line) + spacing / 2f
                assertEquals("recorded RTL drawn glyph pen matches Gecko exact center", geckoLeft, firstGlyph, 0.01f)
            }
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
        }
    }

    @Test fun cssLineTextDrawsCentredLineAtTextOriginPx() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val au = GeckoTextCut.appUnitsPerDevPx(ctx.resources.displayMetrics.density)
            val boxW = 436
            val line = CssLineText(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(boxW, 40)
                centreExactly = true
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setHorizontallyScrolling(false)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                cssTypeface = VitroFonts.typeface(ctx, 400, 21f)
                text = "Playing"
                setCssLetterSpacing(0.4f / 12f)
            }
            line.measure(MeasureSpec.makeMeasureSpec(boxW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
            line.layout(0, 0, boxW, 40)
            val advance = GeckoTextCut.advances(line.text, line.paint, au).sum().toFloat() / au
            val spacing = line.paint.letterSpacing * line.textSize
            val geckoLeft = (boxW - advance) / 2f
            assertTrue("precondition: offset is nonzero", kotlin.math.abs(line.textOriginPx) > 0.05f)
            val firstGlyph = drawnPen(line) + spacing / 2f
            assertEquals("CssLineText.onDraw honors textOriginPx", geckoLeft, firstGlyph, 0.01f)
        }
    }

    @Test fun multilineCssLineTextRecomputesCentreWhenTextChangesWithoutLayout() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val au = GeckoTextCut.appUnitsPerDevPx(ctx.resources.displayMetrics.density)
            val boxW = 436
            val line = CssLineText(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(boxW, 40)
                centreExactly = true
                gravity = Gravity.CENTER
                maxLines = Int.MAX_VALUE
                ellipsize = null
                setHorizontallyScrolling(false)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                cssTypeface = VitroFonts.typeface(ctx, 400, 21f)
                text = "Playing"
                setCssLetterSpacing(0.4f / 12f)
            }
            line.measure(MeasureSpec.makeMeasureSpec(boxW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
            line.layout(0, 0, boxW, 40)
            val firstOffset = line.textOriginPx
            assertTrue("precondition: first offset is nonzero ($firstOffset)", kotlin.math.abs(firstOffset) > 0.05f)
            val spacing = line.paint.letterSpacing * line.textSize

            // Pinned "Off" (21px, letterSpacing=0.4/12): BoringLayout.getLineMax is 32.0 (ceil), while
            // Layout.getLineExtent is 31.146875 (floor 31, odd) — fails by 1 px if BoringLayout's mMax is used.
            line.text = "Off"
            val adv = GeckoTextCut.advances("Off", line.paint, au).sum().toFloat() / au
            val geckoLeft = (boxW - adv) / 2f
            val firstGlyph = drawnPen(line) + spacing / 2f
            assertTrue("precondition: layout is BoringLayout", line.layout is BoringLayout)
            assertEquals("drawn pen recomputes centre after text swap without layout (Off)", geckoLeft, firstGlyph, 0.01f)
            assertNotEquals("textOriginPx updated during draw", firstOffset, line.textOriginPx)
        }
    }

    @Test fun boringLayoutWithStyleSpanUsesUnroundedExtent() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val au = GeckoTextCut.appUnitsPerDevPx(ctx.resources.displayMetrics.density)
            val boxW = 436
            val spanned = SpannableString("Off").apply {
                setSpan(StyleSpan(Typeface.NORMAL), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val line = GeckoCutText(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(boxW, 40)
                centreExactly = true
                gravity = Gravity.CENTER
                maxLines = Int.MAX_VALUE
                ellipsize = null
                setHorizontallyScrolling(false)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                cssTypeface = VitroFonts.typeface(ctx, 400, 21f)
                text = spanned
                setCssLetterSpacing(0.4f / 12f)
            }
            line.measure(MeasureSpec.makeMeasureSpec(boxW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
            line.layout(0, 0, boxW, 40)
            val adv = GeckoTextCut.advances("Off", line.paint, au).sum().toFloat() / au
            val spacing = line.paint.letterSpacing * line.textSize
            val geckoLeft = (boxW - adv) / 2f
            val firstGlyph = drawnPen(line) + spacing / 2f
            assertEquals("Spanned BoringLayout matches exact Gecko center", geckoLeft, firstGlyph, 0.01f)
            assertTrue("precondition: spanned layout is BoringLayout", line.layout is BoringLayout)
        }
    }

    @android.annotation.SuppressLint("NewApi")
    @Config(sdk = [35])
    @Test fun letterSpacedBoringLayoutMatchesTextLineNotGetRunAdvance() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val au = GeckoTextCut.appUnitsPerDevPx(ctx.resources.displayMetrics.density)
            val boxW = 436
            val line = GeckoCutText(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(boxW, 40)
                centreExactly = true
                gravity = Gravity.CENTER
                maxLines = Int.MAX_VALUE
                ellipsize = null
                setHorizontallyScrolling(false)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                cssTypeface = VitroFonts.typeface(ctx, 400, 21f)
                setCssLetterSpacing(0.4f / 12f)
                useBoundsForWidth = false
            }
            // TEXT_RUN_FLAG_LEFT_EDGE | RIGHT_EDGE was added in Android 15 (SDK 35, FLAG_LETTER_SPACING_JUSTIFICATION).
            // With useBoundsForWidth=false, pick a letter-spaced word where Paint.getRunAdvance and TextLine's
            // edge-flagged extent cross an even boundary so reverting StaticLayout back to getRunAdvance fails.
            val candidates = listOf("Off", "Play", "On", "Heat", "Cool", "Idle", "Open", "Away", "Auto", "Home", "Warm", "Fan", "Dry", "Eco", "Low", "High", "Stop", "Next", "Prev", "Mute", "Close")
            val sizes = listOf(14f, 16f, 18f, 21f, 24f)
            var chosen: String? = null
            var chosenSize = 0f
            outer@ for (sz in sizes) {
                line.setTextSize(TypedValue.COMPLEX_UNIT_PX, sz)
                line.cssTypeface = VitroFonts.typeface(ctx, 400, sz)
                for (ls in listOf(0.4f / 12f, 0.8f / 12f, 0.1f)) {
                    line.setCssLetterSpacing(ls)
                    for (word in candidates) {
                        line.text = word
                        line.measure(MeasureSpec.makeMeasureSpec(boxW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
                        line.layout(0, 0, boxW, 40)
                        val l = line.layout
                        if (l !is BoringLayout || l.useBoundsForWidth) continue
                        val start = l.getLineStart(0)
                        val end = l.getLineVisibleEnd(0)
                        val runAdv = line.paint.getRunAdvance(word, start, end, start, end, false, end)
                        val textLineExt = android.text.StaticLayout.Builder.obtain(word, start, end, line.paint, boxW)
                            .setMaxLines(1).setIncludePad(false).setUseBoundsForWidth(false).build().getLineMax(0)
                        if ((runAdv.toInt() and 1.inv()) != (textLineExt.toInt() and 1.inv())) {
                            chosen = word
                            chosenSize = sz
                            break@outer
                        }
                    }
                }
            }
            assertTrue("found letter-spaced BoringLayout word where getRunAdvance and TextLine cross an even boundary on SDK 35", chosen != null)
            val adv = GeckoTextCut.advances(chosen!!, line.paint, au).sum().toFloat() / au
            val geckoLeft = (boxW - adv) / 2f
            // API 35 trims the leading half. The pen is already at the first glyph.
            val firstGlyph = drawnPen(line)
            assertEquals("TextLine extent matches exact Gecko center ($chosen @ $chosenSize)", geckoLeft, firstGlyph, 0.01f)
        }
    }

    @Test fun cssLineSpannableRecomputesCentreWhenSwappedWithoutLayout() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val dp = ctx.resources.displayMetrics.density
            val au = GeckoTextCut.appUnitsPerDevPx(dp)
            val boxW = 436
            val style = MdStyle().apply {
                fontSize = 14f; fontWeight = 400; lineHeight = 20f; letterSpacing = 0.4f
            }
            val line = MarkdownRenderer.cssLine(ctx, dp, SpannableStringBuilder("Playing"), style) as CssLineText
            line.apply {
                layoutParams = ViewGroup.LayoutParams(boxW, 40)
                centreExactly = true
                gravity = Gravity.CENTER
                maxLines = Int.MAX_VALUE
                ellipsize = null
            }
            line.measure(MeasureSpec.makeMeasureSpec(boxW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
            line.layout(0, 0, boxW, 40)
            val firstOffset = line.textOriginPx
            val para = (line.text as Spanned).getSpans(0, line.text.length, ParagraphStyle::class.java).first()
            line.text = SpannableStringBuilder("Off").apply {
                setSpan(para, 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            }
            val adv = GeckoTextCut.advances("Off", line.paint, au).sum().toFloat() / au
            val spacing = line.paint.letterSpacing * line.textSize
            val geckoLeft = (boxW - adv) / 2f
            val firstGlyph = drawnPen(line) + spacing / 2f
            assertTrue("precondition: cssLine with ParagraphStyle is not BoringLayout (${line.layout.javaClass.simpleName})", line.layout !is BoringLayout)
            assertEquals("cssLine Spannable draws at exact center after swap without layout", geckoLeft, firstGlyph, 0.01f)
            assertNotEquals("cssLine textOriginPx updated during draw", firstOffset, line.textOriginPx)
        }
    }

    @Test fun geckoWrapTextCentresSingleLineExactlyAndSkipsWrapped() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val au = GeckoTextCut.appUnitsPerDevPx(ctx.resources.displayMetrics.density)
            val wrap = GeckoWrapText(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(435, 80)
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                nowrap = true
                centerLines = true
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                cssTypeface = VitroFonts.typeface(ctx, 400, 21f)
                text = "Playing"
                setCssLetterSpacing(0.4f / 12f)
            }
            wrap.measure(MeasureSpec.makeMeasureSpec(435, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(80, MeasureSpec.EXACTLY))
            wrap.layout(0, 0, 435, 80)
            assertTrue("precondition: odd-width GeckoWrapText textOriginPx is nonzero (${wrap.textOriginPx})", kotlin.math.abs(wrap.textOriginPx) > 0.05f)
            val advance = GeckoTextCut.advances(wrap.layout.text, wrap.paint, au).sum().toFloat() / au
            val spacing = wrap.paint.letterSpacing * wrap.textSize
            val geckoLeft = (435 - advance) / 2f
            val firstGlyph = drawnPen(wrap) + spacing / 2f
            assertEquals("GeckoWrapText recorded drawn pen matches exact center (odd box)", geckoLeft, firstGlyph, 0.01f)

            wrap.nowrap = false
            wrap.preLine = true
            wrap.text = "Thursday\n12 November"
            wrap.measure(MeasureSpec.makeMeasureSpec(435, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(120, MeasureSpec.EXACTLY))
            wrap.layout(0, 0, 435, 120)
            assertEquals("multi-line text keeps Android's line placement", 0f, wrap.textOriginPx, 0f)
        }
    }

    @Test fun mushroomInputNumberAccountsForCenterGravityInset() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val au = GeckoTextCut.appUnitsPerDevPx(ctx.resources.displayMetrics.density)
            val minus = View(ctx).apply { layoutParams = ViewGroup.LayoutParams(40, 40) }
            val value = TextView(ctx).apply {
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                cssTypeface = VitroFonts.typeface(ctx, 700, 21f)
                includeFontPadding = false
                text = "22.0"
                // "22.0" at 700/21px has an odd 43 px line extent; widening the box by 1 px to 44 makes
                // Gravity.CENTER apply Android's even-floor inset ((44 - 42) >> 1 = 1 px).
                minWidth = 44
            }
            val plus = View(ctx).apply { layoutParams = ViewGroup.LayoutParams(40, 40) }
            val row = MushroomInputNumberLayout(ctx, 20).apply {
                addView(minus)
                addView(value)
                addView(plus)
            }
            row.measure(MeasureSpec.makeMeasureSpec(370, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(63, MeasureSpec.EXACTLY))
            row.layout(0, 0, 370, 63)
            val extent = value.layout.getLineMax(0)
            val spacing = value.paint.letterSpacing * value.textSize
            val inset = GeckoTextCentre.androidCentredLeft(value.layout, value.width - value.compoundPaddingLeft - value.compoundPaddingRight, value.paint) - spacing / 2f
            assertTrue("precondition: odd-width line extent shifts Gravity.CENTER origin (extent=$extent, width=${value.width}, inset=$inset)", inset >= 0.5f)
            val advance = GeckoTextCut.advances(value.text, value.paint, au).sum().toFloat() / au
            val pen = drawnPen(value, dx = value.left + value.translationX)
            assertEquals("recorded value glyph center matches pill center", 370f / 2f, pen + advance / 2f, 0.01f)
        }
    }

    @Test fun geckoTextCentreCacheInvalidatesOnPaintDensityAndDirection() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val line = GeckoCutText(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(435, 40)
                gravity = Gravity.CENTER_HORIZONTAL
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                cssTypeface = VitroFonts.typeface(ctx, 400, 21f)
                text = "Playing"
                setCssLetterSpacing(0.4f / 12f)
            }
            line.measure(MeasureSpec.makeMeasureSpec(435, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
            line.layout(0, 0, 435, 40)
            val base = line.layout
            val wrapped = object : Layout(base.text, base.paint, base.width, base.alignment, base.spacingMultiplier, base.spacingAdd) {
                var dir = DIR_LEFT_TO_RIGHT
                override fun getLineCount(): Int = base.lineCount
                override fun getLineTop(line: Int): Int = base.getLineTop(line)
                override fun getLineDescent(line: Int): Int = base.getLineDescent(line)
                override fun getLineStart(line: Int): Int = base.getLineStart(line)
                override fun getParagraphDirection(line: Int): Int = dir
                override fun getLineContainsTab(line: Int): Boolean = base.getLineContainsTab(line)
                override fun getLineDirections(line: Int): Directions = base.getLineDirections(line)
                override fun getTopPadding(): Int = base.topPadding
                override fun getBottomPadding(): Int = base.bottomPadding
                override fun getEllipsisStart(line: Int): Int = base.getEllipsisStart(line)
                override fun getEllipsisCount(line: Int): Int = base.getEllipsisCount(line)
                override fun getLineMax(line: Int): Float = base.getLineMax(line)
            }
            val cache = GeckoTextCentre()
            val first = cache.offset(wrapped, line.text, 435, line.paint, 1.5f)
            val otherDensity = cache.offset(wrapped, line.text, 435, line.paint, 2.0f)
            assertNotEquals("cache invalidates on density change", first, otherDensity)
            val reset = cache.offset(wrapped, line.text, 435, line.paint, 1.5f)
            wrapped.dir = Layout.DIR_RIGHT_TO_LEFT
            val otherDir = cache.offset(wrapped, line.text, 435, line.paint, 1.5f)
            assertNotEquals("cache invalidates on direction change with same layout and text", reset, otherDir)
            wrapped.dir = Layout.DIR_LEFT_TO_RIGHT
            val origScaleX = line.paint.textScaleX
            line.paint.textScaleX = 1.25f
            val otherScale = cache.offset(wrapped, line.text, 435, line.paint, 1.5f)
            assertNotEquals("cache invalidates on textScaleX change", reset, otherScale)
            line.paint.textScaleX = origScaleX
            line.paint.typeface = Typeface.create(VitroFonts.typeface(ctx, 700, 21f), Typeface.BOLD)
            val otherFace = cache.offset(wrapped, line.text, 435, line.paint, 1.5f)
            assertNotEquals("cache invalidates on typeface change", reset, otherFace)

            // Verify fontFeatureSettings is part of the key too (digits under tnum vs pnum).
            line.paint.typeface = VitroFonts.typeface(ctx, 400, 21f)
            line.text = "1111"
            line.measure(MeasureSpec.makeMeasureSpec(435, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
            line.layout(0, 0, 435, 40)
            val digitCache = GeckoTextCentre()
            line.paint.fontFeatureSettings = "pnum"
            val pnum = digitCache.offset(line.layout, line.text, 435, line.paint, 1.5f)
            line.paint.fontFeatureSettings = "tnum"
            val tnum = digitCache.offset(line.layout, line.text, 435, line.paint, 1.5f)
            assertNotEquals("cache invalidates on fontFeatureSettings change", pnum, tnum)
        }
    }

    @android.annotation.SuppressLint("NewApi")
    @Config(sdk = [35])
    @Test fun sdk35UseBoundsForWidthKeepsBoringLayoutLineMax() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val au = GeckoTextCut.appUnitsPerDevPx(ctx.resources.displayMetrics.density)
            val boxW = 436
            val line = GeckoCutText(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(boxW, 40)
                centreExactly = true
                gravity = Gravity.CENTER
                maxLines = Int.MAX_VALUE
                ellipsize = null
                setHorizontallyScrolling(false)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                cssTypeface = VitroFonts.typeface(ctx, 400, 21f, italic = true)
                setCssLetterSpacing(0.4f / 12f)
                useBoundsForWidth = true
            }
            val chosen = listOf("Off", "Play", "Heat", "Cool", "Warm", "Open", "Away", "Home", "Auto", "Fan")
                .firstOrNull { sample ->
                    line.text = sample
                    line.measure(MeasureSpec.makeMeasureSpec(boxW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
                    line.layout(0, 0, boxW, 40)
                    val l = line.layout
                    if (l !is BoringLayout || !l.useBoundsForWidth) return@firstOrNull false
                    val boundsExtent = l.getLineMax(0)
                    val advExtent = android.text.StaticLayout.Builder.obtain(sample, 0, sample.length, line.paint, boxW)
                        .setMaxLines(1).setIncludePad(false).setUseBoundsForWidth(false).build().getLineMax(0)
                    (boundsExtent.toInt() and 1.inv()) != (advExtent.toInt() and 1.inv())
                }
            assertTrue("found an italic word where SDK 35 bounds and advance cross an even boundary", chosen != null)
            val adv = GeckoTextCut.advances(chosen!!, line.paint, au).sum().toFloat() / au
            val geckoLeft = (boxW - adv) / 2f
            // API 35 trims the leading half. The pen is already at the first glyph.
            val firstGlyph = drawnPen(line)
            assertEquals("SDK 35 useBoundsForWidth draws at exact Gecko center ($chosen)", geckoLeft, firstGlyph, 0.01f)
        }
    }
}
