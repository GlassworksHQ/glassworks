/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Application
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.DrawnTextSource
import dev.glassworks.engine.vitro.cards.EntityRowView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the device dump reads of the texts a view draws on its own canvas (#4409). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CanvasTextsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f; color = Color.RED }

    private fun view(description: String? = null, draw: (Canvas) -> Unit) = object : View(app) {
        override fun onDraw(canvas: Canvas) = draw(canvas)
    }.apply { contentDescription = description; layout(0, 0, 300, 200) }

    private fun one(draw: (Canvas) -> Unit) = CanvasTexts.read(view(draw = draw)).texts.single()

    @Test
    fun aTextIsReadWhereItsDrawn() {
        val wide = paint.measureText("21.5")
        val left = one { it.drawText("21.5", 40f, 90f, paint) }
        assertEquals("21.5", left.text)
        assertEquals(listOf(40f, 40f + wide, 90f, 20f), listOf(left.left, left.right, left.baseline, left.paint.textSize))
        assertEquals(Color.RED, left.paint.color)
        val centered = TextPaint(paint).apply { textAlign = Paint.Align.CENTER }
        assertEquals(150f - wide / 2, one { it.drawText("21.5", 150f, 90f, centered) }.left, 0.01f)
        val right = TextPaint(paint).apply { textAlign = Paint.Align.RIGHT }
        assertEquals(150f - wide, one { it.drawText("21.5", 150f, 90f, right) }.left, 0.01f)
    }

    /** A dial draws in CSS px on a scaled canvas: its texts are read in the view's px, at the size they show. */
    @Test
    fun aScaledCanvasIsReadAsItShows() {
        val t = one { it.scale(1.5f, 1.5f); it.translate(10f, 20f); it.drawText("°C", 0f, 30f, paint) }
        assertEquals(15f, t.left, 0.01f)
        assertEquals(15f + 1.5f * paint.measureText("°C"), t.right, 0.01f)
        assertEquals(75f, t.baseline, 0.01f)
        assertEquals(30f, t.paint.textSize, 0.01f)
    }

    /** White space and a direction mark at either end aren't read, and don't move the text. */
    @Test
    fun whatNobodySeesIsLeftOut() {
        val t = one { it.drawText("  Heat \u200E", 40f, 90f, paint) }
        assertEquals("Heat", t.text)
        assertEquals(40f + paint.measureText("  "), t.left, 0.5f)
        val clear = TextPaint(paint).apply { color = Color.TRANSPARENT }
        assertEquals(emptyList<String>(), CanvasTexts.read(view {
            it.drawText("clear", 40f, 90f, clear)
            it.drawText(" ", 40f, 90f, paint)
            it.drawText("below", 40f, 400f, paint)
            it.clipRect(0, 0, 100, 100)
            it.drawText("clipped", 150f, 90f, paint)
        }).texts.map { it.text })
    }

    /** On a right-to-left line the leading space is at the right: the text itself starts where it's drawn. */
    @Test
    fun aRightToLeftTextsLeadingSpaceIsAtItsRight() {
        val word = "\u05E9\u05DC\u05D5\u05DD"
        val t = one { it.drawText("\u200F\u00A0\u00A0$word", 40f, 90f, paint) }
        assertEquals(word, t.text)
        assertEquals(40f, t.left, 0.5f)
        assertEquals(40f + paint.measureText(word), t.right, 0.5f)
    }

    @Test
    fun aLayoutsLinesAreReadOneByOne() {
        val layout = StaticLayout.Builder.obtain("one\ntwo", 0, 7, paint, 200).build()
        assertEquals(listOf("one", "two"), CanvasTexts.read(view { layout.draw(it) }).texts.map { it.text })
    }

    /** A picture's state badge reports its name and draws its value and unit besides: each is read once. */
    @Test
    fun whatAViewReportsItselfIsntReadTwice() {
        class Badge(said: String) : View(app), DrawnTextSource {
            val name = StaticLayout.Builder.obtain(said, 0, said.length, paint, 200).build()
            override fun onDraw(canvas: Canvas) {
                canvas.drawText("21", 40f, 40f, paint)
                canvas.translate(10f, 100f)
                name.draw(canvas)
            }
            override fun drawnTexts() = listOf(EntityRowView.DrawnText(name.text, name, 10, 100, paint, 200, 60))
        }
        for (said in listOf("Black ink", "Sensor 21", "Black ink\nof the 21 printers")) {
            val badge = Badge(said).apply { contentDescription = "$said: 21%" }
            assertEquals(said, listOf(said.replace("\n", " "), "21") to emptyList<String>(), dump(slot(badge)).let { (t, d) -> t.map { it.getString("visible") } to d })
        }
    }

    private fun slot(vararg views: View) = FrameLayout(app).apply {
        views.forEach(::addView)
        measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        layout(0, 0, 300, 200)
    }

    /** What the dump reads of [slot]: the texts it shows, and what's only described. */
    private fun dump(slot: View, host: View? = null, over: Rect? = null): Pair<List<JSONObject>, List<String>> {
        val texts = JSONArray()
        val described = JSONArray()
        VitroDump.appendTextsAndDescribed(slot, 0, 2f, texts, described, host, over)
        return (0 until texts.length()).map(texts::getJSONObject) to (0 until described.length()).map { described.getJSONObject(it).getString("text") }
    }

    private fun shown(slot: View) = dump(slot).first.map { it.getString("visible") }

    /** A long line in a small dial is cut by the dial's own clip: only the characters that show are read, as on the web. */
    @Test
    fun aClippedTextIsReadAsFarAsItShows() {
        val text = "Currently 21.5"
        val cut = 40f + paint.measureText("Currently") + 1f
        val dial = view("Dial") { it.save(); it.clipRect(0f, 0f, cut, 200f); it.drawText(text, 40f, 90f, paint); it.restore() }
        val read = dump(slot(dial)).first.single()
        assertEquals("Currently", read.getString("visible"))
        assertEquals(text, read.getString("text"))
        assertEquals(true, read.getJSONObject("box").let { it.getInt("x") + it.getInt("w") } <= cut + 1)
        assertEquals("under a scale too", listOf("Currently"), shown(slot(view("Dial") {
            it.scale(0.5f, 0.5f); it.clipRect(0f, 0f, cut, 200f); it.drawText(text, 40f, 90f, paint)
        })))
    }

    /** Text behind an open menu or sheet isn't read, as the web probe leaves it out; the menu's own is. */
    @Test
    fun aTextBehindAnOpenMenuIsLeftOut() {
        val dial = view("Dial") { it.drawText("21", 40f, 90f, paint); it.drawText("Heat", 40f, 180f, paint) }
        val over = Rect(0, 60, 300, 110)
        assertEquals(listOf("Heat"), dump(slot(dial), host = View(app), over = over).first.map { it.getString("visible") })
        assertEquals(listOf("21", "Heat"), dump(slot(dial.also { (it.parent as FrameLayout).removeView(it) }), host = dial, over = over).first.map { it.getString("visible") })
    }

    /** A view whose text can't be read isn't excused by its description: what the web shows is then missing, and fails. */
    @Test
    fun aViewThatDrawsUnreadTextIsntDescribed() {
        val turned = view("21 degrees") { it.rotate(30f); it.drawText("21", 100f, 50f, paint) }
        assertEquals(emptyList<JSONObject>() to emptyList<String>(), dump(slot(turned)))
    }

    /** The dump gives a drawn text like any other, and the description only where nothing is drawn. */
    @Test
    fun theDumpMeasuresADrawnTextAndDescribesTheRest() {
        val slot = FrameLayout(app)
        slot.addView(view("Load 41%") { it.drawText("41%", 39.6f, 90f, paint) })
        slot.addView(view("Only a picture") { it.drawColor(Color.BLUE) })
        slot.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        slot.layout(0, 0, 300, 200)
        val texts = JSONArray()
        val described = JSONArray()
        VitroDump.appendTextsAndDescribed(slot, 3, 2f, texts, described)
        val t = texts.getJSONObject(0)
        assertEquals(1, texts.length())
        assertEquals("41%", t.getString("visible"))
        assertEquals(3, t.getInt("slot"))
        assertEquals(10.0, t.getDouble("size"), 0.01)
        assertEquals("#ffff0000", t.getString("color"))
        val box: JSONObject = t.getJSONObject("box")
        assertEquals(40, box.getInt("x"))
        assertEquals(Math.round(39.6f + paint.measureText("41%")), box.getInt("x") + box.getInt("w"))
        assertEquals(true, box.getInt("y") < 90 && box.getInt("y") + box.getInt("h") > 90)
        assertEquals(listOf("Only a picture"), (0 until described.length()).map { described.getJSONObject(it).getString("text") })
    }
}
