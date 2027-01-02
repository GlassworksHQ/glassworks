/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.EnterCodeView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.roundToInt

/**
 * A square panel whose Android counts bars that aren't there: it says 480 x 396, and the page is 480 x 480. Home Assistant's
 * page asks for its own height (`max-height: 450px`), and has three columns of keys.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h396dp")
class DialogShapeTest(private val density: Float) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}x")
        fun densities() = listOf(1f, 1.33f, 1.5f, 2f, 2.625f)
    }

    private fun code(pageHeight: Int, pageWidth: Int = 480, title: String = "Disarm"): EnterCodeView {
        RuntimeEnvironment.setQualifiers("+${(density * 160).roundToInt()}dpi")
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val dp = activity.resources.displayMetrics.density
        fun exactly(css: Int) = View.MeasureSpec.makeMeasureSpec((css * dp).roundToInt(), View.MeasureSpec.EXACTLY)
        val vv = VitroView(activity, EntityStore(), 0xFF000000.toInt())
        vv.useTestSession()
        activity.setContentView(FrameLayout(activity).apply { addView(vv) })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[]}]}""")), null)
        ShadowLooper.idleMainLooper()
        // After the test's own window has laid it out, at Android's 396: a full-screen window gives the page all of it.
        vv.measure(exactly(pageWidth), exactly(pageHeight))
        vv.layout(0, 0, vv.measuredWidth, vv.measuredHeight)
        val ctx = vv.cardContext(vv.headerTheme(), 0)!!
        return EnterCodeView(ctx, numeric = true, title = title, submitText = "Disarm", onSubmit = {}, onCancel = {}).apply {
            measure(exactly(pageWidth), exactly(pageHeight))
            layout(0, 0, measuredWidth, measuredHeight)
        }
    }

    @Test
    fun theKeypadGoesByThePagesOwnHeightAndFitsInIt() {
        val view = code(480)
        assertEquals(3, view.columns)
        for ((name, key) in view.keys) {
            val at = IntArray(2).also(key::getLocationInWindow)
            val from = IntArray(2).also(view::getLocationInWindow)
            val x = at[0] - from[0]
            assertTrue("$name from $x to ${x + key.width} of ${view.width}", x >= 0 && x + key.width <= view.width)
        }
    }

    @Test
    fun aPageThatIsLowHasSixColumns() = assertEquals(6, code(440).columns)

    private val longTitle = "Disarm the alarm of the house and of the garden house behind it"

    /** Where [key] is in the dialog's window, px. */
    private fun EnterCodeView.at(key: View) = Rect().also { key.getDrawingRect(it); offsetDescendantRectToMyCoords(key, it) }
    private fun css(px: Int) = px / RuntimeEnvironment.getApplication().resources.displayMetrics.density

    /** Every key whole inside the dialog, none scrolled out of it, none over another, and round. */
    private fun checkWhole(view: EnterCodeView, page: String) {
        val scroll = view.panel.getChildAt(1) as ScrollView
        assertTrue("$page: nothing scrolls, ${scroll.getChildAt(0).height} in ${scroll.height}", scroll.getChildAt(0).height <= scroll.height)
        val inside = view.at(scroll)
        val keys = view.keys.mapValues { view.at(it.value) }
        assertEquals(12, keys.size)
        for ((name, key) in keys) {
            assertTrue("$page: $name at $key in $inside", inside.contains(key))
            // Each edge is rounded by itself.
            assertTrue("$page: $name is ${css(key.width())} x ${css(key.height())}", minOf(key.width(), key.height()) >= 44 * density - 1f)
            assertEquals("$page: $name is round", key.width().toFloat(), key.height().toFloat(), 1f)
            for ((other, place) in keys) if (other != name) assertFalse("$page: $name over $other", Rect.intersects(key, place))
        }
    }

    @Test
    fun everyKeyIsWholeOnALowPage() {
        for ((w, h) in listOf(480 to 480, 480 to 451, 480 to 542, 960 to 480, 960 to 540, 480 to 440, 480 to 320, 640 to 360, 320 to 320, 360 to 280))
            for (title in listOf("Disarm", longTitle)) checkWhole(code(h, w, title), "$w x $h")
    }

    @Test
    fun theGapsCloseBeforeTheKeysGetSmaller() {
        val square = code(480).keys.values.toList()
        assertEquals("the keys keep their size at 480 x 480", 56f, css(square[0].height), 1f)
        assertEquals("10 px apart", 66f, css(square[3].top - square[0].top), 1f)
        val lower = code(456).keys.values.toList()
        assertTrue("and get smaller on a lower page", css(lower[0].height) < 53f)
        assertEquals("8 px apart", 8f, css(lower[3].top - lower[0].bottom), 1f)
    }

    @Test
    fun aPageWithRoomKeepsHomeAssistantsKeypad() {
        for ((w, h) in listOf(480 to 800, 480 to 543, 720 to 1280, 1080 to 720, 960 to 420)) for (title in listOf("Disarm", longTitle)) {
            val view = code(h, w, title)
            checkWhole(view, "$w x $h")
            val keys = view.keys.values.toList()
            assertEquals("$w x $h", 56f, css(keys[0].height), 1f / density)
            assertEquals("$w x $h", 80f, css(keys[1].left - keys[0].left), 1f / density)
            assertEquals("$w x $h", 80f, css(keys[view.columns].top - keys[0].top), 1f / density)
        }
    }

    @Test
    fun aLongTitleStaysOnOneLine() = assertEquals(code(480).headerChromeView.height, code(480, title = longTitle).headerChromeView.height)
}
