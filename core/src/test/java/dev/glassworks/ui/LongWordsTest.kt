/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.manage.SettingsNav
import dev.glassworks.settings.SettingsSidebar
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Languages with longer words than English: a name keeps its words whole ([WholeWords]), and a row that's too narrow stacks ([TightRow]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LongWordsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val g by lazy { Glass(app) }

    @Before fun inter() {
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
    }

    private fun measure(v: View, width: Int) {
        v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun lines(v: TextView) = (0 until v.layout.lineCount).map { v.text.substring(v.layout.getLineStart(it), v.layout.getLineEnd(it)).trim() }

    @Test fun aLongWordGetsSmallerLettersAndItsSizeBackWhereItFits() {
        val name = g.name(16.5f).apply { text = "Erscheinungsbild" }
        val full = name.textSize
        val word = name.paint.measureText(name.text.toString())
        measure(name, (word * 0.85f).toInt())
        assertEquals(listOf("Erscheinungsbild"), lines(name))
        assertTrue("smaller", name.textSize < full)
        measure(name, word.toInt() + 2)
        assertEquals(full, name.textSize)
    }

    @Test fun wordsStillWrapBetweenThem() {
        val name = g.name(16.5f).apply { text = "Home Assistant" }
        val full = name.textSize
        measure(name, name.paint.measureText("Assistant").toInt() + 4)
        assertEquals(listOf("Home", "Assistant"), lines(name))
        assertEquals("both fit on their own line", full, name.textSize)
    }

    @Test fun aRowThatIsTooNarrowStacksAndComesBack() {
        val parts = listOf("Aqara (para ZHA)", "Silicon Labs (para Zigbee2MQTT)").map { g.text(14.5f).apply { text = it } }
        val row = TightRow(app, 0).apply { parts.forEach { addView(it) } }
        val wide = parts.sumOf { it.paint.measureText(it.text.toString()).toInt() + 2 }
        measure(row, wide + 20)
        assertEquals(LinearLayout.HORIZONTAL, row.orientation)
        measure(row, wide - 20)
        assertEquals(LinearLayout.VERTICAL, row.orientation)
        parts.forEach { assertEquals("${it.text}", 1, it.layout.lineCount); assertTrue(it.right <= row.width) }
        measure(row, wide + 20)
        assertEquals(LinearLayout.HORIZONTAL, row.orientation)
        assertEquals(parts[0].right, parts[1].left)
    }

    @Test fun aFieldBesideALongButtonKeepsItsShare() {
        val field = View(app)
        val button = g.text(15f).apply { text = "Configurar conjunto de datos" }
        val row = TightRow(app, 8, share = 0.4f).apply { addView(field, LinearLayout.LayoutParams(0, 20, 1f)); addView(button) }
        val word = button.paint.measureText(button.text.toString()).toInt() + 2
        measure(row, word * 2)
        assertEquals(LinearLayout.HORIZONTAL, row.orientation)
        measure(row, word + 10)
        assertEquals(LinearLayout.VERTICAL, row.orientation)
        assertEquals("the field has the whole width", row.width, field.width)
    }

    @Test fun theSidebarKeepsItsWordsWhole() {
        val page = SettingsNav.Item("appearance", "Erscheinungsbild")
        val bar = SettingsSidebar(app).apply { bind(SettingsNav(listOf(page), emptyList(), emptyList(), emptyList()), null, overview = false, frame = "S1 Plus") }
        fun row() = texts(bar).single { it.text.toString() == page.title }
        measure(bar, 2000)
        // The row's own padding stays as it is; take away a fifth of the word's room.
        val word = row().paint.measureText(page.title)
        measure(bar, (2000 - row().width + word * 0.8f).toInt())
        assertEquals(listOf(page.title), lines(row()))
    }

    private fun texts(v: View): List<TextView> =
        if (v is ViewGroup) (0 until v.childCount).flatMap { texts(v.getChildAt(it)) } else listOfNotNull(v as? TextView)
}
