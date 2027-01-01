/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomTitleCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Mushroom 5's title card: its sizes and spacing, the theme's `--mush-title-*` overrides, alignment, the chevron. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class MushroomTitleCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun card(config: String, themeVars: String = "{}"): MushroomTitleCardView {
        val theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject("""{"themes": {"t": $themeVars}}""")), true, "t")
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = theme, resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        return MushroomTitleCardView(ctx, LovelaceParser.parseCard(JSONObject(config)))
    }

    private fun lines(v: MushroomTitleCardView) = (0 until v.childCount).map { v.getChildAt(it) as TextView }

    private fun layout(v: View) {
        val w = (500 * activity.resources.displayMetrics.density).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    @Test
    fun aTitleAndSubtitleAreMushroomsDefault96Px() {
        val v = card("""{"type": "custom:mushroom-title-card", "title": "Living room", "subtitle": "Lights and blinds"}""")
        layout(v)
        val dp = activity.resources.displayMetrics.density
        // 24 padding + 32 title line + 8 spacing + 24 subtitle line + 8 padding.
        assertEquals(96f, v.measuredHeight / dp, 1f)
        val (title, subtitle) = lines(v)
        assertEquals(24f, title.textSize / dp, 0.5f)
        assertEquals(16f, subtitle.textSize / dp, 0.5f)
        assertEquals(32f, title.measuredHeight / dp, 1f)
        assertEquals(24f, subtitle.measuredHeight / dp, 1f)
    }

    @Test
    fun aNullTitleOrSubtitleLeavesOnlyTheOtherLineWithoutSpacing() {
        fun checkLine(config: String, expected: String, lineHeight: Int) {
            val v = card(config)
            layout(v)
            assertEquals(listOf(expected), lines(v).map { it.text.toString() })
            assertEquals(24f + lineHeight + 8f, v.height / activity.resources.displayMetrics.density, 1f)
        }
        checkLine("""{"type": "custom:mushroom-title-card", "title": null, "subtitle": "Lights"}""", "Lights", 24)
        checkLine("""{"type": "custom:mushroom-title-card", "title": "Kitchen", "subtitle": null}""", "Kitchen", 32)
    }

    @Test
    fun literalNullIsTextButFalsyValuesOmitTheLine() {
        val v = card("""{"type": "custom:mushroom-title-card", "title": "null", "subtitle": false}""")
        assertEquals(listOf("null"), lines(v).map { it.text.toString() })
        val empty = card("""{"type": "custom:mushroom-title-card", "title": 0, "subtitle": null}""")
        assertTrue(lines(empty).isEmpty())
    }

    @Test
    fun theThemesMushroomVariablesAndTheAlignmentApply() {
        val v = card("""{"type": "custom:mushroom-title-card", "title": "Hi", "alignment": "center"}""",
            """{"mush-title-font-size": "18px", "mush-title-padding": "4px 8px"}""")
        val dp = activity.resources.displayMetrics.density
        val title = lines(v).single()
        assertEquals(18f, title.textSize / dp, 0.5f)
        assertEquals(4f, v.paddingTop / dp, 0.5f)
        assertEquals(8f, v.paddingLeft / dp, 0.5f)
        assertTrue(title.gravity and android.view.Gravity.CENTER_HORIZONTAL == android.view.Gravity.CENTER_HORIZONTAL)
        assertArrayEquals(floatArrayOf(24f, 12f, 8f, 12f), MushroomTitleCardView.paddingDp("24px 12px 8px"), 0f)
        assertNull(MushroomTitleCardView.paddingDp("10% 2px"))
    }

    @Test
    fun aTapActionAddsTheChevron() {
        fun chevrons(v: MushroomTitleCardView) = lines(v).map { t -> (t.text as Spanned).getSpans(0, t.text.length, ImageSpan::class.java).size }
        assertEquals(listOf(1, 0), chevrons(card("""{"type": "custom:mushroom-title-card", "title": "A", "subtitle": "B",
            "title_tap_action": {"action": "navigate", "navigation_path": "/x"}}""")))
        assertEquals(listOf(0), chevrons(card("""{"type": "custom:mushroom-title-card", "title": "A", "title_tap_action": {"action": "none"}}""")))
    }

    @Test @Config(qualifiers = "mdpi") fun justifiedTitleAtMdpi() = checkJustifiedTitle()
    @Test @Config(qualifiers = "hdpi") fun justifiedTitleAtHdpi() = checkJustifiedTitle()
    @Test @Config(qualifiers = "420dpi") fun justifiedTitleAt420dpi() = checkJustifiedTitle()

    private fun checkJustifiedTitle() {
        val words = List(10) { "HHHH" }.joinToString(" ")
        val v = card("""{"type":"custom:mushroom-title-card","title":"$words","alignment":"justify"}""")
        layout(v)
        val title = lines(v).single()
        val dp = activity.resources.displayMetrics.density
        assertTrue(title.letterSpacing != 0f && title.lineCount > 1)
        val image = Bitmap.createBitmap(title.width, title.height, Bitmap.Config.ARGB_8888)
        title.draw(Canvas(image))
        fun lastInk(line: Int) = (title.width - 1 downTo 0).first { x ->
            (title.layout.getLineTop(line) until title.layout.getLineBottom(line)).any { y -> image.getPixel(x, y) ushr 24 > 96 }
        }
        assertTrue("first line at $dp ends at ${lastInk(0)} of ${title.width}", title.width - lastInk(0) < 6 * dp)
        assertTrue("last line stays short", title.width - lastInk(title.lineCount - 1) > 12 * dp)
    }

    /** `.align-justify`, and `renderArrow` where the page reads right to left. */
    @Test
    fun justifiedTextAndTheArrowInHebrew() {
        val justified = lines(card("""{"type": "custom:mushroom-title-card", "title": "Hi", "alignment": "justify"}""")).single()
        assertEquals(android.text.Layout.JUSTIFICATION_MODE_INTER_WORD, justified.justificationMode)
        val config = """{"type": "custom:mushroom-title-card", "title": "Hi", "alignment": "%s", "title_tap_action": {"action": "navigate", "navigation_path": "/x"}}"""
        fun gravity(alignment: String) = lines(card(config.format(alignment))).single().gravity and android.view.Gravity.HORIZONTAL_GRAVITY_MASK
        fun arrow(): android.graphics.Bitmap = lines(card(config.format("start"))).single().let { t ->
            ((t.text as Spanned).getSpans(0, t.text.length, ImageSpan::class.java).single().drawable as android.graphics.drawable.BitmapDrawable).bitmap
        }
        val right = arrow()
        assertEquals(android.view.Gravity.LEFT, gravity("start") and android.view.Gravity.LEFT)
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
        try {
            assertEquals(android.view.Gravity.RIGHT, gravity("start"))
            assertEquals(android.view.Gravity.LEFT, gravity("end"))
            val title = card(config.format("start")).also(::layout)
            assertEquals(android.text.Layout.DIR_RIGHT_TO_LEFT, lines(title).single().layout.getParagraphDirection(0))
            org.junit.Assert.assertFalse("the arrow points left", right.sameAs(arrow()))
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(), notify = false)
        }
    }

    /** `white-space: pre-wrap` alone (#3935): a word wider than the card isn't broken, and nothing cuts it. */
    @Test
    fun aWordWiderThanTheCardStaysWholeAndRunsPastIt() {
        val word = "Schlafzimmertemperatur"
        fun options(alignment: String) =
            """{"type": "custom:mushroom-title-card", "title": "Die $word heute", "alignment": "$alignment", "title_tap_action": {"action": "navigate", "navigation_path": "/x"}}"""
        /** The card at [width] px, 200 px from the left of a 700 px page. */
        fun page(v: MushroomTitleCardView, width: Int): android.widget.FrameLayout {
            val page = android.widget.FrameLayout(activity).apply { setBackgroundColor(android.graphics.Color.BLACK) }
            page.addView(v, android.widget.FrameLayout.LayoutParams(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = 200 })
            activity.setContentView(page)
            repeat(2) {
                page.measure(View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
                page.layout(0, 0, 700, 400)
            }
            return page
        }
        fun shownLines(t: TextView) = (0 until t.lineCount).map { t.text.substring(t.layout.getLineStart(it), t.layout.getLineEnd(it)).trim() }
        /** The columns of the page with ink on them, on the title's line [line]. */
        fun ink(page: View, t: TextView, line: Int): IntRange {
            val b = android.graphics.Bitmap.createBitmap(700, 400, android.graphics.Bitmap.Config.ARGB_8888)
            page.draw(android.graphics.Canvas(b))
            val top = (t.parent as View).top + t.top
            val columns = (0 until 700).filter { x ->
                (top + t.layout.getLineTop(line) until top + t.layout.getLineBottom(line)).any { y -> android.graphics.Color.red(b.getPixel(x, y)) > 60 }
            }
            return columns.first()..columns.last()
        }
        for (alignment in listOf("start", "center", "end")) {
            val card = card(options(alignment))
            val title = lines(card).single()
            val page = page(card, 160)
            assertEquals(alignment, listOf("Die", word), shownLines(title).take(2))
            assertEquals("$alignment: heute and the arrow", 3, title.lineCount)
            val wide = title.paint.measureText(word)
            val drawn = ink(page, title, 1)
            assertEquals("$alignment: from the box's start", 212f, drawn.first.toFloat(), 3f)
            assertEquals("$alignment: to its last letter", 212f + wide, drawn.last.toFloat(), 4f)
            assertTrue("past the card", drawn.last > 360 + 20)
        }
        val card = card(options("start"))
        page(card, 160)
        (card.parent as android.view.ViewGroup).removeView(card)
        page(card, 480)
        assertEquals("wide enough: one line", 1, lines(card).single().lineCount)
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
        try {
            val hebrew = card(options("start"))
            val drawn = ink(page(hebrew, 160), lines(hebrew).single(), 1)
            assertEquals("from the right in Hebrew", 348f, drawn.last.toFloat(), 3f)
            assertTrue("past the card's left", drawn.first < 200)
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(), notify = false)
        }
    }
}
