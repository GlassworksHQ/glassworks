/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.content.pm.ApplicationInfo
import android.text.Layout
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.GeckoCutText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #2828: HA's text takes the page's direction (CSS's inherited `direction`, which HA sets from the language), never its
 * first strong letter. A [GeckoCutText] wider than its text (a tile's or an entities row's name) shows a right-to-left
 * name in a left-to-right dashboard as a left-to-right paragraph, from its left edge, as GeckoView does. The app declares
 * no `supportsRtl`, as ours don't, so these tests don't set it: Android then ignores a view's `textDirection`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class GeckoCutTextDirectionTest {
    @After fun reset() {
        HaLocale.set(FrontendLocale(), notify = false)
        val info = RuntimeEnvironment.getApplication().applicationInfo
        info.flags = info.flags and ApplicationInfo.FLAG_SUPPORTS_RTL.inv()
    }

    /** A one-line name with HA's `text-overflow: ellipsis`, as the cards build it. */
    private fun name(text: CharSequence) = GeckoCutText(RuntimeEnvironment.getApplication()).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        this.text = text
    }

    /** Lays [v] out [px] wide, as a full-width box does. */
    private fun lay(v: View, px: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    /** What the view lays out: its text as shown, a direction mark included. */
    private fun shown(v: GeckoCutText) = v.layout.text.toString()

    private val rightToLeft = listOf("מנורת המטבח", "مصباح المطبخ", "2. (מנורה) במטבח")

    @Test
    fun aRightToLeftNameInALeftToRightDashboardStartsAtItsLeftEdge() {
        for (text in rightToLeft) {
            val v = name(text)
            lay(v, 400)
            assertEquals(View.LAYOUT_DIRECTION_LTR, v.layoutDirection)
            assertEquals("$text: a left-to-right paragraph", Layout.DIR_LEFT_TO_RIGHT, v.layout.getParagraphDirection(0))
            assertTrue("$text: at its left edge, ${v.layout.getLineLeft(0)}", v.layout.getLineLeft(0) < 0.5f)
            assertEquals("$text: behind a left-to-right mark", "\u200E$text", shown(v))
            assertEquals("$text: its text stays the caller's (TalkBack, setTextIfChanged)", text, v.text.toString())
        }
    }

    @Test
    fun aNameThatStartsLeftToRightNeedsNoMark() {
        for (text in listOf("Kitchen lamp", "Kitchen מנורה", "")) {
            val v = name(text)
            lay(v, 400)
            assertEquals(text, shown(v))
            if (text.isNotEmpty()) assertTrue("$text at its left edge", v.layout.getLineLeft(0) < 0.5f)
        }
    }

    @Test
    fun aNewTextTakesTheMarkItNeeds() {
        val v = name("Kitchen lamp")
        lay(v, 400)
        for (text in listOf("מנורת המטבח", "Kitchen lamp", "مصباح المطبخ", "מנורת המטבח")) {
            v.text = text
            lay(v, 400)
            assertEquals(text, v.text.toString())
            assertEquals(if (text.first() in 'A'..'z') text else "\u200E$text", shown(v))
            assertTrue("$text at its left edge", v.layout.getLineLeft(0) < 0.5f)
        }
    }

    /**
     * A view of several lines whose size the new text doesn't change isn't measured again: TextView lays the new text out
     * in place. It still shows behind the mark it needs.
     */
    @Test
    fun aNewTextInABoxOfFixedSizeTakesTheMarkWithNoMeasure() {
        val v = GeckoCutText(RuntimeEnvironment.getApplication()).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(400, 200)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f)
            maxLines = 3
            text = "Kitchen lamp"
        }
        v.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 400, 200)
        v.text = "מנורת המטבח"
        assertEquals("\u200Eמנורת המטבח", shown(v))
        assertEquals("מנורת המטבח", v.text.toString())
    }

    @Test
    fun aCutRightToLeftNameKeepsTheEllipsisAtTheRight() {
        // HA's `text-overflow: ellipsis` sets the "…" at the line's end edge, the right in a left-to-right page. The name
        // starts in Hebrew and goes on in Latin letters, which the host's fonts give real widths.
        val text = "מנורה Kitchen ceiling light by the window"
        val v = name(text)
        lay(v, 120)
        assertEquals(Layout.DIR_LEFT_TO_RIGHT, v.layout.getParagraphDirection(0))
        val s = shown(v)
        assertTrue("behind the mark: $s", s.startsWith('\u200E'))
        val line = v.layout
        val ellipsis = s.indexOf('…').takeIf { it >= 0 }
        if (ellipsis != null) {
            // Gecko's cut: the "…" is the line's rightmost glyph.
            val x = line.getPrimaryHorizontal(ellipsis)
            assertTrue("the … at $x, right of every kept letter", (1 until ellipsis).all { line.getPrimaryHorizontal(it) <= x + 0.5f })
        } else {
            // Android's own: its ellipsis goes at the end of a left-to-right line.
            assertTrue("Android cut it: \"$s\", ${line.getLineWidth(0)} px in ${line.width}", line.getEllipsisCount(0) > 0)
            assertEquals(Layout.DIR_LEFT_TO_RIGHT, line.getParagraphDirection(0))
        }
        assertEquals(text, v.text.toString())
    }

    /**
     * After inline content (an icon), a name no visible character of which fits shows its "…", and keeps its mark before
     * it: the cut keeps the zero-width mark as a character that fits. A dash (neutral, and wide in the host's fonts, which
     * have no Hebrew) leads, so no visible character fits.
     */
    @Test
    fun aNameAfterAnIconKeepsTheMarkBeforeItsEllipsis() {
        val v = name("  \u2014 מנורה Kitchen lamp").apply { afterInline = true; exactEllipsis = true }
        val ellipsis = v.paint.measureText("\u2026")
        lay(v, kotlin.math.ceil(ellipsis + 2f).toInt())
        // Android's own ellipsis pads the line with U+FEFF where the cut chars were.
        assertEquals("\u200E\u2026", shown(v).replace("\uFEFF", ""))
        assertEquals(Layout.DIR_LEFT_TO_RIGHT, v.layout.getParagraphDirection(0))
    }

    @Test
    fun aClippedNameTakesTheMarkToo() {
        val v = name("מנורת המטבח").apply { clip = true }
        lay(v, 400)
        assertEquals(Layout.DIR_LEFT_TO_RIGHT, v.layout.getParagraphDirection(0))
        assertTrue(v.layout.getLineLeft(0) < 0.5f)
        assertEquals("מנורת המטבח", v.text.toString())
    }

    /**
     * In a right-to-left page (HA's language, or a view laid out right to left) the paragraph stays its first strong
     * letter's: HA sets `direction: ltr` on some values there, so the page's direction isn't every text's (#2828).
     */
    @Test
    fun inARightToLeftPageANameKeepsItsFirstStrongDirection() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        for (text in listOf("Kitchen lamp", "מנורת המטבח")) {
            val v = name(text)
            lay(v, 400)
            assertEquals(View.LAYOUT_DIRECTION_LTR, v.layoutDirection)
            assertEquals("$text: no mark", text, shown(v))
        }
        HaLocale.set(FrontendLocale(), notify = false)
        val info = RuntimeEnvironment.getApplication().applicationInfo
        info.flags = info.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        for (text in listOf("Kitchen lamp", "מנורת המטבח")) {
            val v = name(text).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
            lay(v, 400)
            assertEquals(View.LAYOUT_DIRECTION_RTL, v.layoutDirection)
            assertEquals("$text: no mark in a right-to-left view", text, shown(v))
        }
    }

    /** A Hebrew dashboard's name that was set in an English one loses its mark at the next measure. */
    @Test
    fun aNewLanguageTakesTheMarkAwayAtTheNextMeasure() {
        val v = name("מנורת המטבח")
        lay(v, 400)
        assertEquals("\u200Eמנורת המטבח", shown(v))
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        // A new language draws the dashboard again, which lays every view out again.
        v.requestLayout()
        lay(v, 400)
        assertEquals("מנורת המטבח", shown(v))
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, v.layout.getParagraphDirection(0))
    }

    /**
     * #3035 review: in a right-to-left page a cut name keeps the cut it had (#3027 tracks those pages). "Kitchen מנורת
     * המטבח" starts with a Latin word, so it's a left-to-right paragraph; it keeps its logical start, not the letters
     * that fit from the left (the second word's end).
     */
    @Test
    fun inARightToLeftPageACutNameKeepsItsLogicalStart() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val v = name("Kitchen מנורת המטבח")
        lay(v, kotlin.math.ceil(v.paint.measureText("Kitchen מנורת")).toInt())
        val s = shown(v).replace("\uFEFF", "")
        assertTrue("the logical start: $s", s.startsWith("Kitchen מנ"))
        assertFalse("not the second word's end: $s", s.contains('ח'))
    }

    /**
     * #3035 review: the cut from the left keeps the spans over the whole text, as the logical cut does: a chart legend's
     * line box ([dev.glassworks.engine.vitro.cards.CssLineBoxSpan]) still sets the line's height.
     */
    @Test
    fun aCutFromTheLeftKeepsTheWholeTextsSpans() {
        val line = android.text.style.LineHeightSpan { _, _, _, _, _, _ -> }
        val text = android.text.SpannableString("מנורת המטבח").apply { setSpan(line, 0, length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE) }
        val v = name(text)
        lay(v, kotlin.math.ceil(v.paint.measureText("מנורת")).toInt())
        val s = v.layout.text
        assertTrue("cut from the left: $s", s.startsWith("\u200E") && s.contains('\u2026'))
        assertTrue("the line box is kept: $s", s is android.text.Spanned && s.getSpans(0, s.length, android.text.style.LineHeightSpan::class.java).contains(line))
    }

    /** A More Info select menu sets its own direction ([GeckoCutText.rtlEllipsis]): it takes no mark. */
    @Test
    fun aMenuThatSetsItsOwnDirectionTakesNoMark() {
        val menu = name("Kitchen lamp").apply { rtlEllipsis = true }
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        lay(menu, 400)
        assertFalse("no mark: ${shown(menu)}", shown(menu).first() == '\u200F' || shown(menu).first() == '\u200E')
    }
}
