/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.panels.TargetPickerView
import dev.glassworks.engine.vitro.ui.MdiIconView
import kotlin.math.roundToInt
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

/**
 * HA 20261125.1, history-panel-picker-layout. After Add target, read getBoundingClientRect() on the
 * search input and Hall's ha-combo-box-item and the computed .handle::after style in ha-bottom-sheet.
 * Compare each CSS edge rounded to the nearest device pixel. Text alone misses an indented row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TargetPickerLayoutTest {
    @Test fun nestedAreasMirrorTheIndentAndTheTreeWhileBrandsReserveTheirOwnSlot() {
        val root = ParityFiles.committed
        val cases = ParityCase.loadAll(root)
        for (frame in ParityFrame.load().filter { it.id == "s1" || it.id == "tablet" }) {
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            val renderer = ParityRenderer(activity, frame, root, ParityShared.load(root))
            for (theme in listOf("dark", "light")) {
                fun picker(kind: String): TargetPickerView {
                    val case = cases.single { it.id == "history-panel-picker-$kind-$theme" }
                    val render = renderer.render(case, ParityReference.find(root, frame, case))
                    return ParityViews.all(render.root).filterIsInstance<TargetPickerView>().single()
                }
                val brands = picker("brand")
                checkStart(brands, "Porch", 64, frame.density)
                checkStart(brands, "Relay", 16, frame.density)
                val nested = picker("nested")
                for (name in listOf("Hall", "Kitchen")) {
                    val row = checkStart(nested, name, 88, frame.density)
                    checkTree(row, frame.density, last = name == "Kitchen")
                    row.layoutDirection = View.LAYOUT_DIRECTION_RTL
                    row.measure(View.MeasureSpec.makeMeasureSpec(row.width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(row.height, View.MeasureSpec.EXACTLY))
                    row.layout(row.left, row.top, row.right, row.bottom)
                    checkStart(nested, name, 88, frame.density)
                    checkTree(row, frame.density, last = name == "Kitchen")
                }
            }
        }
    }

    private fun checkStart(picker: View, name: String, start: Int, density: Float): ViewGroup {
        val row = ParityViews.all(picker).single { it.contentDescription == name } as ViewGroup
        val label = ParityViews.all(row).filterIsInstance<TextView>().single { it.text.toString() == name }
        val x = ParityViews.offsetIn(row, label).first.toInt()
        val rtl = row.layoutDirection == View.LAYOUT_DIRECTION_RTL
        assertEquals("$name label, rtl=$rtl", (start * density).roundToInt(), if (rtl) row.width - x - label.width else x)
        return row
    }

    private fun checkTree(row: View, density: Float, last: Boolean) {
        val image = Bitmap.createBitmap(row.width, row.height, Bitmap.Config.ARGB_8888)
        row.draw(Canvas(image))
        fun ink(start: Int, y: Int): Boolean {
            val offset = (start * density).toInt()
            val x = if (row.layoutDirection == View.LAYOUT_DIRECTION_RTL) row.width - 1 - offset else offset
            val py = (y * density).toInt()
            return image.getPixel(x, py) != image.getPixel(0, py)
        }
        assertTrue("vertical dash", ink(28, 1))
        assertFalse("dash gap", ink(28, 3))
        assertTrue("branch toward the icon", ink(37, 24))
        assertEquals("only the last branch ends halfway", !last, ink(28, 33))
    }

    @Test fun searchAndUnassignedAreaMatchTheSheetAndPopover() {
        val root = ParityFiles.committed
        val cases = ParityCase.loadAll(root)
        val frames = ParityFrame.load()
        for (id in listOf("s1", "tablet")) {
            val frame = frames.single { it.id == id }
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val renderer = ParityRenderer(activity, frame, root, ParityShared.load(root))
            for (theme in listOf("dark", "light")) {
                val case = cases.single { it.id == "history-panel-picker-layout-$theme" }
                val render = renderer.render(case, ParityReference.find(root, frame, case))
                val picker = ParityViews.all(render.root).filterIsInstance<TargetPickerView>().single()
                val views = ParityViews.all(picker).toList()
                val field = views.filterIsInstance<EditText>().single().parent as View
                val row = views.single { it.contentDescription == "Hall" } as ViewGroup
                val icon = ParityViews.all(row).filterIsInstance<MdiIconView>().single()
                val label = ParityViews.all(row).filterIsInstance<TextView>().single()
                fun check(name: String, want: Any, got: Any) {
                    val key = "${frame.id} $theme $name"
                    assertEquals(key, want, got)
                }
                fun box(name: String, view: View, left: Int, top: Float, width: Int, height: Int) {
                    val (x, y) = ParityViews.offsetIn(render.root, view)
                    val d = frame.density
                    check(name, Rect((left * d).roundToInt(), (top * d).roundToInt(),
                        ((left + width) * d).roundToInt(), ((top + height) * d).roundToInt()),
                        Rect(x.toInt(), y.toInt(), x.toInt() + view.width, y.toInt() + view.height))
                }
                if (frame.id == "s1") {
                    val sheet = field.parent as ViewGroup
                    val radii = (sheet.background as GradientDrawable).cornerRadii!!.toList()
                    check("sheet corners", List(4) { 20f * frame.density } + List(4) { 0f }, radii)
                    val handle = sheet.getChildAt(0)
                    val fill = handle.background as GradientDrawable
                    box("sheet", sheet, 180, 48f, 600, 432)
                    box("handle", handle, 460, 54f, 40, 4)
                    check("handle radius", 8f * frame.density, fill.cornerRadius)
                    check("handle color", if (theme == "dark") 0x1FE1E1E1 else 0x1F000000, fill.color!!.defaultColor)
                    check("handle opacity", 1f, handle.alpha)
                    box("search", field, 196, 64f, 568, 40)
                    // GeckoView floors each 1 px border on the 32 px chips separator to 1 device px at 1.5x (50 px = 33.33 CSS px),
                    // placing the area row at 504 device px (336.0 CSS px, matching device parity chromePos = 0.0 px).
                    box("area", row, 180, 336f, 600, 48)
                    box("icon", icon, 196, 348f, 24, 24)
                } else {
                    val popover = (field.parent as View).background as GradientDrawable
                    check("popover radius", 8f * frame.density, popover.cornerRadius)
                    box("search", field, 29, 281f, 374, 40)
                    box("area", row, 17, 553.359375f, 398, 48)
                    box("icon", icon, 33, 565.359375f, 24, 24)
                }
                // ha-combo-box-item: 16 px padding, 24 px SVG, 16 px gap. No floor tree indent.
                val start = ParityViews.offsetIn(row, label).first
                check("area label", 56f * frame.density, start)
            }
        }
    }
}
