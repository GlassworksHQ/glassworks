/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Per-text drawn color gate on the host harness (#3608): catches small texts in the wrong color (#4539, #4408)
 * while ignoring Chromium single-channel subpixel fringe, differing backgrounds, short (< 3 char) runs, masked
 * areas, and Chromium-vs-GeckoView default dark links.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HostTextColorTest {
    private val bg = Color.rgb(28, 28, 28)

    private fun textBitmap(bgColor: Int, fgColor: Int, strokeWidth: Float = 3f): Bitmap {
        val bmp = Bitmap.createBitmap(120, 40, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bgColor)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fgColor
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
        }
        // Horizontal and vertical bars simulating crisp text strokes inside (10..110, 8..32).
        c.drawLine(18f, 14f, 102f, 14f, p)
        c.drawLine(18f, 26f, 102f, 26f, p)
        c.drawLine(36f, 12f, 36f, 28f, p)
        c.drawLine(72f, 12f, 72f, 28f, p)
        return bmp
    }

    private fun entry(
        text: String = "Kitchen",
        haColor: String = "rgb(255, 82, 82)",
        vitroArgb: Int = Color.rgb(244, 244, 245),
        vitroAlpha: Float = 1f,
    ) = HostTextColor.Entry(
        text = text,
        slot = 0,
        haBoxPx = Rect(10, 8, 110, 32),
        vitroBoxPx = Rect(10, 8, 110, 32),
        haColor = haColor,
        vitroArgb = vitroArgb,
        vitroAlpha = vitroAlpha,
    )

    @Test
    fun wrongTextColorFailsLike4539() {
        val ha = textBitmap(bg, Color.rgb(255, 82, 82))
        val vitro = textBitmap(bg, Color.rgb(244, 244, 245))
        val f = HostTextColor.check(listOf(entry("Desk lamp", "rgb(255, 82, 82)", Color.rgb(244, 244, 245))), ha, vitro, emptyList(), 1.5f)
        assertNotNull("red vs white text must fail", f)
        assertTrue(f!!.delta > 150)
        assertTrue(f.why, f.why.contains("Desk lamp") && f.why.contains("#f4f4f5") && f.why.contains("#ff5252"))
    }

    @Test
    fun sameSetColorWithAllThreeChannelsOffFailsLike4408DoubleOpacity() {
        // #4408: both sides report rgb(225, 225, 225) with 0.7 opacity -> HA draws 166, Vitro draws 125 (double opacity).
        val ha = textBitmap(bg, Color.rgb(166, 166, 166))
        val vitro = textBitmap(bg, Color.rgb(125, 125, 125))
        val f = HostTextColor.check(
            listOf(entry("Fan only", "rgba(225, 225, 225, 0.7)", Color.argb(179, 225, 225, 225))),
            ha, vitro, emptyList(), 1.5f,
        )
        assertNotNull("all-3-channel opacity mismatch must fail even when set colors agree", f)
        assertTrue(f!!.delta in 35..45)
    }

    @Test
    fun chromiumSingleChannelSubpixelFringeDoesNotFail() {
        // Desktop Chromium LCD AA can tint one channel (225, 218, 200) against Vitro (221, 221, 221) while set colors match.
        val ha = textBitmap(bg, Color.rgb(225, 218, 200))
        val vitro = textBitmap(bg, Color.rgb(221, 221, 221))
        val f = HostTextColor.check(
            listOf(entry("Hallway", "rgb(225, 225, 225)", Color.rgb(225, 225, 225))),
            ha, vitro, emptyList(), 1.5f,
        )
        assertNull("subpixel fringe with matching set colors and <3 channels off must pass", f)
    }

    @Test
    fun matchingDrawnColorPassesEvenWhenSetColorOmitsOpacity() {
        val ha = textBitmap(bg, Color.rgb(166, 166, 166))
        val vitro = textBitmap(bg, Color.rgb(166, 166, 166))
        val f = HostTextColor.check(
            listOf(entry("Press", "rgb(225, 225, 225)", Color.argb(179, 225, 225, 225))),
            ha, vitro, emptyList(), 1.5f,
        )
        assertNull("identical drawn pixels must pass even when reported CSS color lacks ancestor opacity", f)
    }

    @Test
    fun differentBackgroundIsSkipped() {
        val ha = textBitmap(Color.rgb(28, 28, 28), Color.rgb(225, 225, 225))
        val vitro = textBitmap(Color.rgb(80, 80, 80), Color.rgb(40, 40, 40))
        val f = HostTextColor.check(listOf(entry("Label", "rgb(225, 225, 225)", Color.rgb(40, 40, 40))), ha, vitro, emptyList(), 1.5f)
        assertNull("text over a different background is skipped", f)
    }

    @Test
    fun geckoLinkColorMatchesChromiumDarkLinkButWrongLinkColorStillFails() {
        val ha = textBitmap(bg, Color.rgb(158, 158, 255))
        val vitroOk = textBitmap(bg, Color.rgb(0, 202, 219))
        val e = entry("https://homeassistant.local/news", "rgb(158, 158, 255)", Color.rgb(0, 202, 219))
        assertNull("GeckoView dark link #00cadb must pass against Chromium #9e9eff", HostTextColor.check(listOf(e), ha, vitroOk, emptyList(), 1.5f))

        val vitroBad = textBitmap(bg, Color.rgb(225, 225, 225))
        val f = HostTextColor.check(listOf(e), ha, vitroBad, emptyList(), 1.5f)
        assertNotNull("link drawn white instead of GeckoView cyan must fail", f)
        assertTrue(f!!.why, f.why.contains("GeckoView link"))
    }

    @Test
    fun maskedTextIsSkipped() {
        val ha = textBitmap(bg, Color.rgb(255, 82, 82))
        val vitro = textBitmap(bg, Color.rgb(244, 244, 245))
        val maskCss = listOf(Rect(0, 0, 80, 30))
        assertNull(HostTextColor.check(listOf(entry("Desk lamp")), ha, vitro, maskCss, 1.5f))
    }

    @Test
    fun invisibleTextDrawnInBackgroundColorFailsAsNotVisible() {
        val ha = textBitmap(bg, Color.rgb(225, 225, 225))
        val vitroFlat = Bitmap.createBitmap(120, 40, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(bg) }
        val f = HostTextColor.check(listOf(entry("Desk lamp", "rgb(225, 225, 225)", bg)), ha, vitroFlat, emptyList(), 1.5f)
        assertNotNull("flat Vitro box where HA draws white text must fail", f)
        assertTrue(f!!.why, f.why.contains("not visible") && f.why.contains("#1c1c1c") && f.why.contains("#e1e1e1"))
        assertTrue(f.delta > 190)

        // Both flat on matching background: no readable ink on HA, so skipped.
        val haFlat = Bitmap.createBitmap(120, 40, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(bg) }
        assertNull(HostTextColor.check(listOf(entry("Desk lamp", "rgb(28, 28, 28)", bg)), haFlat, vitroFlat, emptyList(), 1.5f))

        // Flat Vitro box over a different background (> 16 off): skipped as differing background.
        val vitroOtherBg = Bitmap.createBitmap(120, 40, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(Color.rgb(80, 80, 80)) }
        assertNull(HostTextColor.check(listOf(entry("Desk lamp", "rgb(225, 225, 225)", Color.rgb(80, 80, 80))), ha, vitroOtherBg, emptyList(), 1.5f))
    }

    /** A reference with no clip has no picture (a test's own): no colors to read. A broken clip, or a case without one, still fails. */
    @Test
    fun onlyAReferenceWithoutAClipIsLeftOut() {
        val slot = FrameLayout(RuntimeEnvironment.getApplication())
        slot.addView(TextView(slot.context).apply { text = "Kitchen"; textSize = 14f; setPadding(0, 0, 0, 0) }, FrameLayout.LayoutParams(100, 20))
        slot.measure(View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        slot.layout(0, 0, 240, 100)
        val case = ParityCase.parse("clip", JSONObject("""{"card":{"type":"tile"}}"""))
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val render = VitroRender(bitmap, 1f, listOf(CssRect(0.0, 0.0, 240.0, 100.0)), listOf(slot), slot, emptyList(), emptyList(), emptyList())
        fun ref(clip: String?) = ParityReference(File("none.png"), JSONObject()
            .put("slots", JSONArray().put(JSONObject("""{"x":0,"y":0,"w":240,"h":100}""")))
            .put("texts", JSONArray().put(JSONObject("""{"slot":0,"text":"Kitchen","size":14,"clipped":false,"x":0,"y":0,"w":60,"h":20}""")))
            .apply { clip?.let { put("clip", JSONObject(it)) } })
        fun entries(clip: String?) = ParityCompare.measureStructure(case, ref(clip), render).textColorEntries
        assertEquals(listOf("Kitchen"), entries("""{"x":0,"y":0,"w":240,"h":100}""").map { it.text })
        assertEquals(emptyList<HostTextColor.Entry>(), entries(null))
        assertThrows(IllegalArgumentException::class.java) { entries("""{"x":0}""") }
        assertThrows(JSONException::class.java) { ParityCompare.measureColors(case, ParityFrame.load().first(), ref(null), render, emptyList()) }
        bitmap.recycle()
    }

    @Test
    fun parseCssColorHandlesRgbRgbaPercentAndHex() {
        val a = HostTextColor.parseCssColor("rgb(225, 10, 5)")!!
        assertEquals(listOf(225, 10, 5), a.first.toList())
        assertEquals(1.0, a.second, 1e-6)
        val b = HostTextColor.parseCssColor("rgba(255, 0, 128, 50%)")!!
        assertEquals(listOf(255, 0, 128), b.first.toList())
        assertEquals(0.5, b.second, 1e-6)
        val c = HostTextColor.parseCssColor("#8000cadb")!!
        assertEquals(listOf(0, 202, 219), c.first.toList())
        assertEquals(128.0 / 255.0, c.second, 1e-6)
    }
}
