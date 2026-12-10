/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The host's `extraText` rule (#1814): text Vitro shows that no HA text accounts for, judged as the capture judges HA's
 * runs (`lib/texts.mjs`): a run whole, through the ancestors that clip it, more than a pixel of it inside the slot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ParityExtraTextTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun label(text: String) = TextView(ctx).apply { this.text = text; textSize = 14f; includeFontPadding = false }

    /** [content] in a slot [slotW] px wide, laid out; the render's one slot is that view. */
    private fun render(content: View, slotW: Int): VitroRender {
        val slot = FrameLayout(ctx).apply { addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        val root = FrameLayout(ctx).apply { addView(slot, FrameLayout.LayoutParams(slotW, 80)) }
        root.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 600, 100)
        val d = ctx.resources.displayMetrics.density
        return VitroRender(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), d, listOf(CssRect(0.0, 0.0, slotW / d.toDouble(), 80 / d.toDouble())), listOf(slot), root, emptyList(), emptyList(), emptyList())
    }

    private fun claimAll(vt: VitroText) = BooleanArray(vt.normalized.length) { true }

    /**
     * `more-info-weather-hourly`: the forecast scrolls inside a dialog wider than it. HA's capture keeps a column only
     * where its scroller lets it show, and so must the rule: a column laid out past the scroller's edge, inside the
     * dialog, is no text Vitro shows. One the edge cuts is a whole text, as HA's run is ("9:00 PM", not "9:0").
     */
    @Test
    fun aTextPastAScrollersEdgeIsNoExtraTextAndOneItCutsIsWhole() {
        val cols = listOf("11:00 AM", "12:00 PM", "9:00 PM", "10:00 PM").map(::label)
        val row = LinearLayout(ctx).apply { cols.forEach { addView(it, LinearLayout.LayoutParams(90, ViewGroup.LayoutParams.WRAP_CONTENT)) } }
        val scroller = HorizontalScrollView(ctx).apply { addView(row) }
        val content = FrameLayout(ctx).apply { addView(scroller, FrameLayout.LayoutParams(200, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        val render = render(content, slotW = 400)
        val runs = render.texts(0)
        // HA shows the first two columns, and the edge of the third: "9:00 PM" starts 180 px in, 20 px before the edge.
        val claimed = runs.filter { it.view === cols[0] || it.view === cols[1] }.associateWith(::claimAll)
        assertEquals(listOf("9:00 PM"), ParityCompare.extraTexts(render, 0, runs, claimed))
        // Scrolled to its end, the last column shows too and the first two are past the scroller's start.
        scroller.scrollTo(160, 0)
        assertEquals(listOf("9:00 PM", "10:00 PM"), ParityCompare.extraTexts(render, 0, runs, claimed))
    }

    /**
     * On s1 the dialog's own edge cuts the forecast's next column. HA's capture keeps a run whole when more than a pixel
     * of it shows, so Vitro's is the whole "9:00 PM" too, not the "9:0" left of the edge.
     */
    @Test
    fun aTextTheSlotsEdgeCutsIsWhole() {
        val cols = listOf("11:00 AM", "12:00 PM", "9:00 PM").map(::label)
        val row = LinearLayout(ctx).apply { cols.forEach { addView(it, LinearLayout.LayoutParams(90, ViewGroup.LayoutParams.WRAP_CONTENT)) } }
        val render = render(row, slotW = 196)
        val runs = render.texts(0)
        val claimed = runs.filter { it.view !== cols[2] }.associateWith(::claimAll)
        assertEquals(listOf("9:00 PM"), ParityCompare.extraTexts(render, 0, runs, claimed))
        val past = render(LinearLayout(ctx).apply { addView(View(ctx), LinearLayout.LayoutParams(200, 1)); addView(label("9:00 PM"), LinearLayout.LayoutParams(90, ViewGroup.LayoutParams.WRAP_CONTENT)) }, slotW = 196)
        assertEquals("the setup: one run", 1, past.texts(0).size)
        assertEquals("nothing shows of a column wholly past the edge", emptyList<String>(), ParityCompare.extraTexts(past, 0, past.texts(0), emptyMap()))
    }

    /** "12 ms" where HA shows "12": what's left of a run HA claimed in part is a text of its own. */
    @Test
    fun whatAClaimedRunLeavesIsAText() {
        val ms = label("12 ms")
        val render = render(ms, slotW = 300)
        val vt = render.texts(0).single()
        val twelve = BooleanArray(vt.normalized.length) { it < 2 }
        assertEquals(listOf("ms"), ParityCompare.extraTexts(render, 0, listOf(vt), mapOf(vt to twelve)))
        assertEquals("a single letter isn't a word", emptyList<String>(), ParityCompare.extraTexts(render, 0, listOf(vt), mapOf(vt to BooleanArray(vt.normalized.length) { it != 3 })))
    }

    /**
     * `markdown-cardmod-line-clamp`: `-webkit-line-clamp: 1` on "Now playing: Track one<br>Up next: Track two". The
     * layout ends after its first line; the second is no text Vitro shows (and has no place to ask the layout for).
     */
    @Test
    fun textPastALineClampIsNotShown() {
        val clamped = label("Now playing: Track one\nUp next: Track two").apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val render = render(clamped, slotW = 300)
        val vt = render.texts(0).single()
        val extra = ParityCompare.extraTexts(render, 0, listOf(vt), emptyMap())
        assertEquals(1, extra.size)
        assertEquals("the second line isn't there: $extra", false, extra.single().contains("Up next"))
        assertEquals("the first line is", true, extra.single().startsWith("Now playing"))
        // MarkdownLineText shows the clamped text cut ("Now playing: Track one…", a TransformationMethod): its layout
        // holds 23 chars of the view's 41, and none of the rest is drawn.
        val full = clamped.text.toString()
        val cut = "Now playing: Track one…"
        val layout = android.text.StaticLayout.Builder.obtain(cut, 0, cut.length, clamped.paint, 300).build()
        val shown = VitroText(clamped, full, layout, 0f, 0f, clamped.paint, full.replace('\n', ' '), IntArray(full.length) { it })
        assertEquals(listOf("Now playing: Track one"), ParityCompare.extraTexts(render, 0, listOf(shown), emptyMap()))
    }
}
