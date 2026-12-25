/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.LogbookValueText
import dev.glassworks.engine.vitro.data.HaLocale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** An English message in a logbook row with no room for it, a letter a line, on a left-to-right page and a right-to-left one (#3027). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogbookValueTextTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val before = HaLocale.current

    @After fun tearDown() = HaLocale.set(before, notify = false)

    private fun value(language: String) = HaLocale.set(before.copy(language = language), notify = false).let {
        LogbookValueText(activity).apply { textSize = 14f; layoutParams = ViewGroup.LayoutParams(-2, -2); text = "Up and on" }
    }

    private fun LogbookValueText.at(width: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    /** Each line's left and right as drawn in the view. */
    private fun LogbookValueText.lines() = (0 until layout.lineCount).map { layout.getLineLeft(it) - scrollX to layout.getLineRight(it) - scrollX }

    @Test fun itsLettersShowAtTheRightOnARightToLeftPage() {
        val en = value("en").also { it.at(1) }
        val he = value("he").also { it.at(1) }
        assertEquals("as many lines", en.layout.lineCount, he.layout.lineCount)
        assertEquals(en.width, he.width)
        for ((left, right) in he.lines()) assertTrue("$left to $right in ${he.width}", left >= -0.5f && kotlin.math.abs(right - he.width) < 1f)
        assertEquals("a space takes no line of its own", "Upandon".length, he.layout.lineCount)
        // Measured again, the same; and with room, one line from the page's side.
        he.at(1)
        assertEquals(en.layout.lineCount, he.layout.lineCount)
        he.at(400)
        assertEquals(1, he.layout.lineCount)
        assertEquals(400f, he.lines().single().second, 1f)
    }

    /** A space at a line's end hangs past the box: that's no letter a line, and the words stay whole. */
    @Test fun aLineThatJustFitsStaysInWords() {
        for (language in listOf("en", "he")) {
            val v = value(language)
            v.at(kotlin.math.ceil(v.paint.measureText("Up and")).toInt())
            assertEquals(language, 2, v.layout.lineCount)
            assertTrue("$language: ${v.layout.text}", v.layout.text.contains("Up and on"))
            assertEquals(language, 0, v.scrollX)
        }
    }
}
