/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A section's cards of 2 and 3 fixed rows side by side, so no card of one row sizes the rows they share: two rows, then
 * a picture card of three in the first column, three rows and then two in the second. Home Assistant's rows are 56 px
 * each, so the picture starts 8 px under the card above it and ends with the card beside it. A camera's picture was
 * drawn 37 px too low there, past the section's end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StaggeredRowsTest {
    @get:Rule val pictures = PictureLoads()

    @get:Rule val mainThread = MainThreadChecks()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The section's grid, with [picture]'s options on its picture card, whose picture has come. */
    private fun section(picture: String): HaGridLayout {
        val store = EntityStore()
        store.putLocal(EntityState("camera.porch", "idle", mapOf("friendly_name" to "Front Porch")))
        store.putLocal(EntityState("sensor.power", "12", mapOf("friendly_name" to "Power")))
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        activity.setContentView(vv)
        fun tile(rows: Int) = """{"type": "tile", "entity": "sensor.power", "grid_options": {"columns": 6, "rows": $rows}}"""
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "sections", "max_columns": 2,
            "sections": [{"type": "grid", "cards": [
                {"type": "heading", "heading": "Kitchen"}, ${tile(2)}, ${tile(3)}, {$picture}, ${tile(2)}]}]}]}""")), null)
        fun pass() {
            val (w, h) = activity.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
            vv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, w, h)
            ShadowLooper.idleMainLooper()
        }
        pass()
        val card = all(vv).filterIsInstance<PictureCardView>().single()
        PictureCardView::class.java.getDeclaredMethod("showBitmap", Bitmap::class.java).apply { isAccessible = true }
            .invoke(card, Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888))
        pass()
        pass()
        return all(vv).filterIsInstance<HaGridLayout>().single { it.childCount == 5 }
    }

    /** [css] px down the page, within the px its edge is rounded by. */
    private fun assertPx(what: String, css: Int, px: Int) = assertTrue("$what: $px px, Home Assistant has ${css * dp}", Math.abs(px - css * dp) <= 1f)

    private fun check() {
        val rows = """"grid_options": {"columns": 6, "rows": 3}"""
        val camera = """"type": "picture-entity", "entity": "camera.porch""""
        val image = """"image": "/local/porch.jpg""""
        val cards = listOf(
            "$camera, $rows",
            "$camera, \"show_state\": false, $rows",
            "$camera, \"show_name\": false, \"show_state\": false, $rows",
            "$camera, \"camera_view\": \"live\", $rows",
            "$camera, \"aspect_ratio\": \"16:9\", $rows",
            "$camera, \"fit_mode\": \"contain\", $rows",
            "$camera, \"layout_options\": {\"grid_columns\": 2, \"grid_rows\": 3}",
            "\"type\": \"picture-glance\", \"title\": \"Porch\", \"camera_image\": \"camera.porch\", \"entities\": [], $rows",
            "\"type\": \"picture-glance\", \"camera_image\": \"camera.porch\", \"entities\": [\"sensor.power\"], $rows",
        )
        for (json in cards) {
            val grid = section(json)
            val (_, two, three, picture, last) = List(5) { grid.getChildAt(it) }
            assertPx("$json: the picture's top, from the first card's", 128, picture.top - two.top)
            assertPx("$json: its height", 184, picture.height)
            assertPx("$json: the last card's top", 192, last.top - three.top)
            assertEquals("$json: the picture ends with the card beside it", last.bottom, picture.bottom)
            assertTrue("$json: inside its section", picture.bottom <= grid.height)
            val card = all(picture).filterIsInstance<PictureCardView>().single()
            // Not a live camera's still: Home Assistant doesn't crop that to the card, so how it fits isn't held here.
            if ("\"live\"" !in json) {
                val img = all(card).filterIsInstance<ImageView>().first()
                assertEquals("$json: the picture from the card's top", card.paddingTop, img.top)
                assertEquals("$json: to its bottom", card.height - card.paddingBottom, img.bottom)
            }
            for (t in all(card).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }) {
                val at = IntArray(2).also(t::getLocationInWindow)[1] - IntArray(2).also(card::getLocationInWindow)[1]
                assertTrue("$json: \"${t.text}\" inside the card", at >= 0 && at + t.height <= card.height)
            }
        }
    }

    @Test @Config(qualifiers = "w860dp-h900dp-mdpi") fun aPictureStartsUnderTheCardAboveIt() = check()

    @Test @Config(qualifiers = "w860dp-h900dp-213dpi") fun aPictureStartsUnderTheCardAboveItAt1_33() = check()

    @Test @Config(qualifiers = "w860dp-h900dp-hdpi") fun aPictureStartsUnderTheCardAboveItAt1_5() = check()

    @Test @Config(qualifiers = "w860dp-h900dp-xhdpi") fun aPictureStartsUnderTheCardAboveItAt2() = check()

    @Test @Config(qualifiers = "w860dp-h900dp-420dpi") fun aPictureStartsUnderTheCardAboveItAt2_625() = check()
}
