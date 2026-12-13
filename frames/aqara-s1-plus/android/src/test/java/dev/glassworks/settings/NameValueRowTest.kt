package dev.glassworks.settings

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.NameValueRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A slider row's name and value (#2144): side by side when they fit, the value under the name when they don't, and the
 * name never broken inside a word. German's "Erfassungsbereich" beside "2,5 m" broke mid-word at a phone's width.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text measurement
class NameValueRowTest {
    @Before fun interFromSources() = Mockup.interFromSources()

    /** [text]'s width in px as the row's [name] (16.5 sp) or value (15 sp) draws it. */
    private fun width(text: String, sp: Float): Int {
        val g = Glass(Mockup.activity())
        val t = g.text(sp, Glass.TX).apply { this.text = text }
        return kotlin.math.ceil(t.paint.measureText(text)).toInt()
    }

    private fun gap() = (16f * Mockup.activity().resources.displayMetrics.density).toInt()

    private fun row(name: String, value: String, widthPx: Int, widest: List<String> = listOf(value)): NameValueRow {
        val a = Mockup.activity()
        val g = Glass(a)
        val px = { dp: Float -> (dp * a.resources.displayMetrics.density).toInt() }
        val r = NameValueRow(a, g.text(16.5f, Glass.TX).apply { text = name }, g.text(15f, Glass.MU).apply { text = value }, px(16f), px(2f))
        r.widest = { widest }
        val host = FrameLayout(a).apply { addView(r, FrameLayout.LayoutParams(-1, -2)) }
        a.setContentView(host, ViewGroup.LayoutParams(widthPx, -2))
        host.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        host.layout(0, 0, widthPx, host.measuredHeight)
        return r
    }

    /** Every line of the name ends at a space or the end: no word broken across lines. */
    private fun wholeWords(r: NameValueRow) {
        val l = r.name.layout
        val t = r.name.text
        for (i in 0 until l.lineCount - 1) {
            val end = l.getLineEnd(i)
            assertTrue("'$t' breaks inside a word after '${t.subSequence(l.getLineStart(i), end)}'", end > 0 && t[end - 1].isWhitespace())
        }
    }

    @Test fun aLongNameOnAPhonePutsTheValueUnderItAndKeepsTheWordWhole() {
        // A row a little narrower than the name and the value side by side, as on a phone.
        val room = width("Erfassungsbereich", 16.5f) + gap() + width("2,5 m", 15f) - 20
        val r = row("Erfassungsbereich", "2,5 m", room, listOf("0 m", "3 m", "2,5 m"))
        assertTrue("stacked", r.stacked)
        assertEquals("one line", 1, r.name.layout.lineCount)
        wholeWords(r)
        assertTrue("the value is under the name", r.value.top >= r.name.bottom)
        assertEquals("the value starts where the name does", r.name.left, r.value.left)
    }

    @Test fun whenBothFitTheValueStaysOnTheRight() {
        val r = row("Presence range", "2.5 m", 1000, listOf("0 m", "3 m"))
        assertFalse("side by side", r.stacked)
        assertEquals(1, r.name.layout.lineCount)
        assertTrue("the value is right of the name", r.value.left >= r.name.right)
        assertEquals("the value ends at the row's end", r.width, r.value.right)
    }

    @Test fun theWidestValueDecidesSoDraggingDoesNotFlipTheRow() {
        // Room for the name beside "5 %", not beside "100 %": stacked at either value, from the start.
        val room = width("Bildschirmhelligkeit", 16.5f) + gap() + width("5 %", 15f) + 4
        val narrow = row("Bildschirmhelligkeit", "5 %", room, listOf("0 %", "100 %", "5 %"))
        val wideNow = row("Bildschirmhelligkeit", "100 %", room, listOf("0 %", "100 %", "100 %"))
        assertTrue("stacked at 5 %", narrow.stacked)
        assertTrue("stacked at 100 %", wideNow.stacked)
    }

    @Test fun aNameOfSeveralWordsWrapsBetweenThem() {
        val r = row("Bildschirm nach dieser Zeit ohne Bewegung ausschalten", "10 Min.", width("Bildschirm nach dieser", 16.5f) + 40)
        assertTrue(r.stacked)
        wholeWords(r)
    }

    @Test fun aMiddleValueWiderThanBothEndsDecidesToo() {
        // Room for the name beside "3 m", not beside "2,5 m": the middle value, among the candidates, stacks the row.
        val room = width("Erfassungsbereich", 16.5f) + gap() + width("3 m", 15f) + 4
        assertFalse("ends only: side by side", row("Erfassungsbereich", "3 m", room, listOf("0 m", "3 m")).stacked)
        assertTrue("with the middle value: stacked", row("Erfassungsbereich", "3 m", room, listOf("0 m", "2,5 m", "3 m")).stacked)
    }

    @Test fun aWordWiderThanTheRowIsDrawnSmallerNotBroken() {
        // Narrower than the word itself, but within the shrink's reach: one line, the word whole, the name smaller.
        val word = width("Erfassungsbereich", 16.5f)
        val r = row("Erfassungsbereich", "Aktuelle Sensoreinstellung", (word * 0.85f).toInt())
        assertTrue(r.stacked)
        assertEquals("one line", 1, r.name.layout.lineCount)
        wholeWords(r)
        val base = 16.5f * r.resources.displayMetrics.scaledDensity
        assertTrue("drawn smaller: ${r.name.textSize} < $base", r.name.textSize < base)
        assertTrue("not below ${NameValueRow.MIN_SCALE}", r.name.textSize >= base * NameValueRow.MIN_SCALE - 0.5f)
    }

    @Test fun withRoomTheNameKeepsItsSize() {
        val r = row("Erfassungsbereich", "2,5 m", 1000)
        assertEquals(16.5f * r.resources.displayMetrics.scaledDensity, r.name.textSize, 0.5f)
    }
}
