/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.TargetPickerItems
import dev.glassworks.engine.vitro.panels.TargetPickerView
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** HA's Add target sheet and bottom-start popover on a Hebrew panel (#3027). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TargetPickerRtlTest {
    private val previous = HaLocale.current
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val anchor = Rect(1230, 200, 1416, 248)
    private val picks = mutableListOf<String>()

    @After fun restore() = HaLocale.set(previous, notify = false)

    private fun picker(sheet: Boolean = true, lang: String = "he", at: Rect = anchor): TargetPickerView {
        HaLocale.set(FrontendLocale(language = lang), notify = false)
        val inputs = TargetPickerItems.Inputs(
            mapOf("light.kitchen" to JSONObject("""{"state":"on","attributes":{"friendly_name":"2. Ceiling"}}""")),
            JSONObject("""{"light.kitchen":{"original_name":"2. Ceiling","area_id":"hall"}}"""),
            JSONObject(),
            JSONObject("""{"hall":{"area_id":"hall","name":"Hall","floor_id":"ground"}}"""),
            JSONObject("""{"ground":{"floor_id":"ground","name":"Ground floor","level":0}}"""),
            JSONArray(), emptyMap(), { key, _ -> if (key == "component.light.title") "Light" else HaText.ui(key) },
        )
        return TargetPickerView(testContext(activity), sheet, at, { inputs }, { _, id -> picks.add(id) }, {})
    }

    private fun TargetPickerView.place(w: Int = 1440) {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, 1080)
    }

    private fun all(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(all(view.getChildAt(i)))
    }

    @Test fun popoverFollowsTheButtonStartAndShiftsInsideTheViewport() {
        val rtl = picker(sheet = false).apply { place() }
        assertEquals(anchor.right, rtl.sheetSurface.right)
        val nearLeft = Rect(2, 200, 170, 248)
        assertEquals(12, picker(sheet = false, at = nearLeft).apply { place() }.sheetSurface.left)
        val ltr = picker(sheet = false, lang = "en", at = Rect(24, 200, 210, 248)).apply { place() }
        assertEquals(24, ltr.sheetSurface.left)
    }

    @Test fun chipsStartAtTheRightOfTheSheetEvenWhenTheyFit() {
        val p = picker().apply { place() }
        assertEquals(270, p.sheetSurface.left)
        val scroll = p.chipsRow as HorizontalScrollView
        val row = scroll.getChildAt(0) as ViewGroup
        assertEquals(scroll.width - 24, row.getChildAt(0).right)
        assertTrue(row.getChildAt(0).left > row.getChildAt(1).right)
        p.place(360)
        assertTrue(row.width > scroll.width)
        assertEquals(row.width - scroll.width, scroll.scrollX)
    }

    @Test fun latinSearchIsRightAlignedBetweenMagnifierAndClearAndStillPicksTheMatch() {
        val p = picker().apply { type("ceil"); place() }
        val field = p.searchField as ViewGroup
        val input = all(field).filterIsInstance<EditText>().single()
        val glass = all(field).filterIsInstance<MdiIconView>().single { it.icon == "mdi:magnify" }
        val clear = all(field).filterIsInstance<MdiIconView>().single { it.icon == "mdi:close" }.parent as View
        assertTrue(glass.left > input.right)
        assertTrue(clear.right <= input.left)
        assertEquals("ceil", input.text.toString())
        // Android scrolls a single-line editor to its visible origin immediately before drawing.
        input.onPreDraw()
        assertEquals(input.width.toFloat(), input.layout.getLineRight(0) - input.scrollX, 1f)
        clear.performClick()
        assertEquals("", input.text.toString())
        p.type("ceil")
        assertTrue(p.pickActive())
        assertEquals(listOf("light.kitchen"), picks)
    }

    @Test fun numberedNameAndContextReadFromTheRightWithTheDomainAtTheLeft() {
        val p = picker().apply { place() }
        val row = all(p.rowList).single { it.contentDescription == "2. Ceiling" } as ViewGroup
        val labels = all(row).filterIsInstance<TextView>().associateBy { it.text.toString() }
        for (label in listOf("2. Ceiling", "Hall", "Light")) {
            val layout = labels.getValue(label).layout
            assertEquals(label, Layout.DIR_RIGHT_TO_LEFT, layout.getParagraphDirection(0))
            assertEquals(label, layout.width.toFloat(), layout.getLineRight(0), 1f)
        }
        val texts = labels.getValue("2. Ceiling").parent as View
        assertTrue(row.getChildAt(0).left > texts.right)
        assertTrue(labels.getValue("Light").right < texts.left)
    }

    @Test fun nestedAreaAndItsDashedConnectorStartOnTheRight() {
        val p = picker().apply { place() }
        val row = all(p.rowList).single { it.contentDescription == "Hall" } as ViewGroup
        assertEquals(72, row.width - row.getChildAt(0).right)
        val image = Bitmap.createBitmap(row.width, row.height, Bitmap.Config.ARGB_8888)
        row.draw(Canvas(image))
        // ha-tree-indicator's vertical stroke is 28 CSS px in. Check only its upper half.
        fun dotted(x: Int) = (0 until row.height / 2).any { image.getPixel(x, it) != 0 }
        assertTrue(dotted(row.width - 42))
        assertTrue(!dotted(42))
    }
}
