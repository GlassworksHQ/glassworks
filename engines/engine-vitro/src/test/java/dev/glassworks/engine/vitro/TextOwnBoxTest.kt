/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.text.Layout
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.LegendItem
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.GeckoCutText
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil

/** A text shown whole in the box it asked for ([TextWithRoomTest]) asks for no px more: a row that just fits stays as it is (#4530). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextOwnBoxTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

    private fun texts(v: View): List<TextView> = if (v.visibility != View.VISIBLE) emptyList() else if (v is TextView) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { texts(v.getChildAt(it)) } else emptyList()
    private fun shown(t: TextView) = t.layout.let { l -> if (l.getEllipsisCount(0) > 0) l.text.toString().take(l.getEllipsisStart(0)) + "\u2026" else l.text.toString() }
    private fun <V : View> at(width: Int, v: V) = v.apply { measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), free); layout(0, 0, measuredWidth, measuredHeight) }

    private fun subtitle(text: String) = texts(HeadingCardView(testContext(activity), LovelaceParser.parseCard(JSONObject().put("type", "heading").put("heading_style", "subtitle").put("heading", text)))).first() as GeckoCutText

    @Test fun itAsksForAndroidsWidth() {
        for (text in listOf("Guest room", "Office climate", "Garden lights", "Attic climate", "Office today", "Kitchen", "Hallway")) {
            val t = subtitle(text)
            val wants = ceil(Layout.getDesiredWidth(text, t.paint)).toInt() + t.paddingLeft + t.paddingRight
            for (spec in listOf(free, MeasureSpec.makeMeasureSpec(900, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(wants, MeasureSpec.EXACTLY), free)) {
                t.measure(spec, free)
                assertEquals(text, wants, t.measuredWidth)
                assertEquals(text, shown(t))
            }
            t.measure(MeasureSpec.makeMeasureSpec(wants - 2, MeasureSpec.EXACTLY), free)
            assertTrue("$text has less room now", '\u2026' in shown(t))
        }
    }

    /** A parent that gives the old px again without asking, once the font is another one: the text is cut in them as any other. */
    @Test fun anotherFontHasntAsked() {
        val changes = mapOf<String, (GeckoCutText) -> Unit>(
            "size" to { it.setTextSize(TypedValue.COMPLEX_UNIT_PX, it.textSize * 1.004f) },
            "letter spacing" to { it.letterSpacing += 0.002f },
            "typeface" to { it.typeface = Typeface.create(it.typeface, Typeface.BOLD) },
        )
        for ((what, change) in changes) for (text in listOf("Guest room", "Office climate")) {
            val t = subtitle(text)
            t.measure(free, free)
            val old = MeasureSpec.makeMeasureSpec(t.measuredWidth, MeasureSpec.EXACTLY)
            t.measure(old, free)
            assertEquals(text, shown(t))
            change(t)
            t.measure(old, free)
            val fresh = subtitle(text).also(change).apply { measure(old, free) }
            assertEquals("$text, another $what", shown(fresh), shown(t))
            assertTrue("$text, another $what: ${shown(t)}", '\u2026' in shown(t))
        }
    }

    /** "Guest room" is 111 px wide and laid out in 112: its line still begins at the box's left. */
    @Test fun itsLineStaysInItsBox() {
        for (gravity in listOf(Gravity.LEFT, Gravity.CENTER_HORIZONTAL, Gravity.RIGHT)) {
            val t = subtitle("Guest room").apply { this.gravity = gravity or Gravity.CENTER_VERTICAL }
            t.measure(free, free)
            t.measure(MeasureSpec.makeMeasureSpec(t.measuredWidth, MeasureSpec.EXACTLY), free)
            assertEquals("Guest room", shown(t))
            assertEquals("$gravity", 0f, t.layout.getLineLeft(0) + t.textOriginPx, 0.05f)
            t.text = "Hall"
            t.measure(MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY), free)
            assertEquals("another text's line is its own", 0f, t.textOriginPx, 0f)
        }
    }

    @Test fun aCenteredHebrewNameKeepsItsRightEdgeInAWiderLayout() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            fun draw(alignment: Int): Bitmap {
                // At an odd box width Android centers the wider line one px past the right edge.
                val width = 45
                val t = subtitle("אורח").apply {
                    gravity = alignment or Gravity.CENTER_VERTICAL
                    centreExactly = true
                    textScaleX = 45.5f / Layout.getDesiredWidth(text, paint)
                    // TextView measures maxEms in line heights. Give the centered line a 45 px
                    // intrinsic width so Android cuts it, then layOutWhole fits it in 46 px.
                    setLineHeight(45)
                    if (alignment == Gravity.CENTER_HORIZONTAL) maxEms = 1
                }
                t.measure(free, free)
                t.layout(0, 0, t.measuredWidth, t.measuredHeight)
                val box = width - t.compoundPaddingLeft - t.compoundPaddingRight
                assertEquals(Layout.DIR_RIGHT_TO_LEFT, t.layout.getParagraphDirection(0))
                assertEquals(box + 1, t.layout.width)
                assertEquals("אורח", shown(t))
                if (alignment == Gravity.CENTER_HORIZONTAL) {
                    assertEquals(width, t.width)
                    // Up to API 34 Android puts half the letter spacing right of the first letter, where Home Assistant has none.
                    assertEquals(-1f + t.letterSpacing * t.textSize / 2, t.textOriginPx, 0.001f)
                }
                return Bitmap.createBitmap(width, t.height, Bitmap.Config.ARGB_8888).also {
                    val canvas = Canvas(it)
                    // Put the uncut reference's right edge at the same place as the centered view's.
                    canvas.translate((width - t.width).toFloat(), 0f)
                    t.draw(canvas)
                }
            }
            assertTrue(draw(Gravity.RIGHT).sameAs(draw(Gravity.CENTER_HORIZONTAL)))
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
        }
    }

    @Test fun aCenteredNameFillsItsOwnBox() {
        fun draw(gravity: Int): Bitmap {
            val t = subtitle("Guest room").apply {
                this.gravity = gravity or Gravity.CENTER_VERTICAL
                centreExactly = true
            }
            t.measure(free, free)
            at(t.measuredWidth, t)
            assertEquals("Guest room", shown(t))
            assertEquals(t.width - t.compoundPaddingLeft - t.compoundPaddingRight + 1, t.layout.width)
            return Bitmap.createBitmap(t.width, t.height, Bitmap.Config.ARGB_8888).also { t.draw(Canvas(it)) }
        }
        assertTrue("the same pixels in the same box", draw(Gravity.LEFT).sameAs(draw(Gravity.CENTER_HORIZONTAL)))
    }

    /** By less than a px: Home Assistant's page in GeckoView cuts the same letters at 213 dpi (#3493). */
    @Test @Config(qualifiers = "213dpi") fun aValueAndItsUnitThatJustDontFitAreCut() {
        for ((width, texts, cut) in listOf(
            Triple(190, "Kitchen" to "%", listOf("Kitch\u2026", "%")),
            Triple(262, "Unavailable" to "\u00b0C", listOf("Unavailab\u2026", "\u00b0C")),
            Triple(237, "Entrance" to "kWh", listOf("Entran\u2026", "k\u2026")),
        )) {
            val (value, unit) = texts
            val store = EntityStore().apply { putLocal(EntityState("sensor.a", value, mapOf("friendly_name" to "N", "unit_of_measurement" to unit))) }
            val page = dev.glassworks.engine.vitro.ui.dashboardContext(activity, null) // GeckoView's 1.333 px, not Android's 1.331
            val card = at(width, EntityCardView(testContext(page, store = store), LovelaceParser.parseCard(JSONObject("""{"type":"entity","entity":"sensor.a"}"""))))
            assertEquals(listOf("N") + cut, texts(card).map { shown(it) })
        }
    }

    @Test @Config(qualifiers = "mdpi") fun aLegendThatJustFitsKeepsItsRows() {
        val legend = ChartLegendView(testContext(activity)).apply { setItems(listOf("Bedroom", "Heating up", "Partly cloudy", "100", "Vacation").mapIndexed { i, name -> LegendItem("s$i", name, -1, null) }) }
        assertEquals("two rows", 92, at(253, legend).height)
        assertEquals("all five names", 5, texts(at(181, legend)).size)
    }
}
