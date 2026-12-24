/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.radio.RadioMode
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RadioTechPickerTest {
    private fun View.chips(): List<TextView> = when (this) {
        is TextView -> listOfNotNull(takeIf { isClickable })
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).chips() }
        else -> emptyList()
    }

    @Before fun loadFont() {
        Inter.load = { RepoFiles.inModule("src/main/res/font/inter.ttf").readBytes() }
    }

    @Test
    @Config(qualifiers = "w480dp-h854dp-port-250dpi")
    fun setupFitsAboveContinueOnPortraitPanel() {
        // The 750 x 1334 setup overlay at 250 dpi leaves 497 x 284 px after the button gap.
        val picker = RadioTechPicker(RuntimeEnvironment.getApplication(), compactHeader = true)
        picker.measure(View.MeasureSpec.makeMeasureSpec(497, View.MeasureSpec.EXACTLY), 0)
        assertTrue("Picker height was ${picker.measuredHeight}", picker.measuredHeight <= 284)
    }

    @Test fun rolesFitWhenResizingFromWideToNarrowAndBack() {
        val picker = RadioTechPicker(RuntimeEnvironment.getApplication())
        val chips = picker.chips()
        assertEquals(listOf("Coordinator", "Repeater", "Border router", "Repeater"), chips.map { it.text })
        for (width in listOf(840, 508, 498, 390, 300, 840)) {
            picker.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
            picker.layout(0, 0, width, picker.measuredHeight)
            for (chip in chips) {
                val room = chip.width - chip.compoundPaddingLeft - chip.compoundPaddingRight
                assertEquals(1, chip.lineCount)
                assertTrue("${chip.contentDescription} at ${width}px", chip.layout.getLineWidth(0) <= room)
            }
            if (width == 300) assertTrue(picker.getChildAt(1).top > picker.getChildAt(0).bottom)
            if (width == 840) assertEquals(picker.getChildAt(0).top, picker.getChildAt(1).top)
        }
        chips[2].performClick()
        assertEquals(RadioMode.THREAD, picker.chosen)
    }
}
