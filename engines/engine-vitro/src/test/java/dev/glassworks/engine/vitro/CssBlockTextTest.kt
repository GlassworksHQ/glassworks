/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.util.TypedValue
import android.view.View
import dev.glassworks.engine.vitro.cards.CssBlockText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #2680: [CssBlockText] gives TalkBack the whole text while it shows GeckoView's lines, and takes that description back
 * when it shows the whole text again. A description its caller set is the caller's: never replaced, never cleared.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: a word wider than its box
class CssBlockTextTest {
    private fun block(text: String) = CssBlockText(RuntimeEnvironment.getApplication()).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f)
        this.text = text
    }

    /** Measures [v] at [px] wide: a word wider than that puts it on GeckoView's lines. */
    private fun measure(v: View, px: Int) =
        v.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))

    private fun lined(v: CssBlockText) = v.text.toString() != "Downstairs lights"

    @Test
    fun withoutACallersDescriptionTheLinesReadAsTheWholeTextUntilItIsWholeAgain() {
        val v = block("Downstairs lights")
        measure(v, 40)
        assertTrue("a word wider than 40 px puts it on GeckoView's lines", lined(v))
        assertEquals("Downstairs lights", v.contentDescription?.toString())
        measure(v, 2000)
        assertEquals("Downstairs lights", v.text.toString())
        assertNull("whole again: its own description goes", v.contentDescription)
        // Lined again, then new text: the description it made for the old text goes with it.
        measure(v, 40)
        v.text = "Hall"
        assertNull(v.contentDescription)
    }

    @Test
    fun aCallersDescriptionSurvivesTheLinesWideningAndNewText() {
        val v = block("Downstairs lights")
        v.contentDescription = "Lights, downstairs"
        measure(v, 40)
        assertTrue(lined(v))
        assertEquals("the lines don't replace it", "Lights, downstairs", v.contentDescription?.toString())
        measure(v, 2000)
        assertEquals("whole again: still the caller's", "Lights, downstairs", v.contentDescription?.toString())
        measure(v, 40)
        v.text = "Upstairs lights"
        assertEquals("new text: still the caller's", "Lights, downstairs", v.contentDescription?.toString())
    }

    @Test
    fun aDescriptionSetWhileLinedIsTheCallersAndClearingItHandsBackToTheLines() {
        val v = block("Downstairs lights")
        measure(v, 40)
        v.contentDescription = "Lights, downstairs"
        measure(v, 2000)
        assertEquals("Lights, downstairs", v.contentDescription?.toString())
        // The caller clears it: the view describes its lines again, and takes that back when it's whole.
        v.contentDescription = null
        measure(v, 40)
        assertEquals("Downstairs lights", v.contentDescription?.toString())
        measure(v, 2000)
        assertNull(v.contentDescription)
        // Cleared while the lines show, which stay as they are: TalkBack reads the whole text from the view at once.
        measure(v, 40)
        v.contentDescription = "Lights, downstairs"
        v.contentDescription = null
        assertEquals("Downstairs lights", v.contentDescription?.toString())
    }
}
