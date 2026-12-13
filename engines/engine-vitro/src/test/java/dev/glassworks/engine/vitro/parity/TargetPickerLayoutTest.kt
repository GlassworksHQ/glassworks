/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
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
 * The host text comparison alone misses a shifted picker or an indented row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TargetPickerLayoutTest {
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
                    val handle = sheet.getChildAt(0)
                    val fill = handle.background as GradientDrawable
                    box("sheet", sheet, 180, 48f, 600, 432)
                    box("handle", handle, 460, 54f, 40, 4)
                    check("handle radius", 8f * frame.density, fill.cornerRadius)
                    check("handle color", if (theme == "dark") 0x1FE1E1E1 else 0x1F000000, fill.color!!.defaultColor)
                    check("handle opacity", 1f, handle.alpha)
                    box("search", field, 196, 64f, 568, 40)
                    box("area", row, 180, 336.359375f, 600, 48)
                    box("icon", icon, 196, 348.359375f, 24, 24)
                } else {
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
