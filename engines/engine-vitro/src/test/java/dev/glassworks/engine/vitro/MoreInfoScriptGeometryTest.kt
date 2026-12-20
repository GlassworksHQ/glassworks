/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** more-info-script.ts on HA 20261125.1 in GeckoView at 1.5×. Coordinates relative to the panel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoScriptGeometryTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun descendants(v: View): List<View> = listOf(v) +
        if (v is ViewGroup) (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else emptyList()

    private fun panel(mode: String = "queued", count: Int = 2): View {
        val store = EntityStore()
        val id = "script.goodnight"
        store.putLocal(EntityState(id, if (count == 0) "off" else "on", mapOf(
            "friendly_name" to "Goodnight", "current" to count, "mode" to mode,
        )))
        val sheet = MoreInfoSheet(testContext(activity, store)) {}
        sheet.show(id)
        val dm = activity.resources.displayMetrics
        sheet.measure(MeasureSpec.makeMeasureSpec(dm.widthPixels, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dm.heightPixels, MeasureSpec.EXACTLY))
        sheet.layout(0, 0, sheet.measuredWidth, sheet.measuredHeight)
        return sheet.surface
    }

    private fun View.label(text: String) = descendants(this).filterIsInstance<TextView>().single { it.text == text }

    private fun View.runStart(text: String): Float {
        val label = label(text)
        return label.x + label.layout.getPrimaryHorizontal(0)
    }

    @Test fun idleAndNeverAreCenteredOnTheirFractionalAdvances() {
        val panel = panel("single", 0)
        // Both parents start at x=36. GeckoView keeps the line origins at 391.55 and 403.2.
        assertEquals(355.55f, panel.runStart("Idle"), 0.05f)
        assertEquals(367.20f, panel.runStart("Never"), 0.05f)
        val time = panel.label("Never")
        assertEquals(237, GeckoSnap.topIn(time, panel) + time.baseline)
    }

    @Test fun theActionsKeepTheTextOriginBetweenPixels() {
        val panel = panel()
        assertEquals(167.125f, panel.runStart("Cancel all"), 0.05f)
        assertEquals(194.75f, panel.runStart("Run"), 0.05f)
    }

    @Test fun theQueueUsesTheFirstLineOfTheReservedSlot() {
        val panel = panel()
        val queue = panel.label("1 queued")
        assertEquals(32, queue.height)
        assertEquals(391.90f, panel.runStart("1 queued"), 0.05f)
        assertEquals(339, GeckoSnap.topIn(panel.label("Run").parent as View, panel))
        assertEquals(304, GeckoSnap.topIn(queue, panel) + queue.baseline)
    }

    private fun checkButtons(panel: View, cancel: String, stopLeft: Int, playLeft: Int) {
        fun icon(text: String): View {
            val button = panel.label(text).parent as ViewGroup
            assertEquals(text, button.contentDescription)
            return button.getChildAt(0)
        }
        val stop = icon(cancel)
        val play = icon("Run")
        // The GPU interpolates an alpha layer at a fractional origin, smearing even a crisp path.
        assertEquals(stop.x.toInt().toFloat(), stop.x, 0f)
        assertEquals(stop.y.toInt().toFloat(), stop.y, 0f)
        val bitmap = Bitmap.createBitmap(stop.width, stop.height, Bitmap.Config.ARGB_8888)
        stop.draw(Canvas(bitmap))
        val ink = (0 until stop.width).filter { Color.alpha(bitmap.getPixel(it, stop.height / 2)) > 0 }
        assertEquals((stopLeft until stopLeft + 15).toList(), ink.map { it + stop.x.toInt() })
        val rows = (0 until stop.height).filter { Color.alpha(bitmap.getPixel(stop.width / 2, it)) > 0 }
        assertEquals((362..376).toList(), rows.map { it + GeckoSnap.topIn(stop, panel) + stop.translationY.toInt() })
        assertEquals(playLeft.toFloat(), play.x + play.width / 3f, 0.01f)
    }

    @Test fun queuedDialog() = checkButtons(panel(), "Cancel all", 139, 169)

    @Test fun idleDialog() = checkButtons(panel("single", 0), "Cancel", 153, 169)

    @Test @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    fun parallelSheet() = checkButtons(panel("parallel"), "Cancel all", 192, 221)
}
