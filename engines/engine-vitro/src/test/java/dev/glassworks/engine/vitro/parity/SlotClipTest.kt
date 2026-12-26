/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Point
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.device.SlotClip
import dev.glassworks.engine.vitro.testContext
import dev.glassworks.engine.vitro.ui.BadgePill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The clip a text is read under on the device run: the clipping ancestors up to its card, with no window in them, as
 * the web probe reads HA's (device run 46832386994: the last column's tile of a layout-card at 324 px, whose "Reading
 * Lamp Reading" runs past the canvas's right edge, read "Reading Lam" in Vitro and whole in HA).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SlotClipTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun box(w: Int, h: Int, clipChildren: Boolean = true) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        this.clipChildren = clipChildren
        layout(0, 0, w, h)
    }

    /** A 300 px wide window, a card at x = 250 and a text laid out 200 px wide inside it: 150 px of it is past the window. */
    private fun spill(windowClips: Boolean, cardClips: Boolean): Triple<View, View, TextView> {
        val window = FrameLayout(context).apply { clipChildren = windowClips; layout(0, 0, 300, 100) }
        val card = box(100, 50, clipChildren = cardClips).also { it.layout(250, 0, 350, 50) }
        val text = TextView(context).apply { text = "Reading Lamp Reading"; layout(0, 0, 200, 20) }
        window.addView(card, FrameLayout.LayoutParams(100, 50))
        card.addView(text, LinearLayout.LayoutParams(200, 20))
        // addView lays nothing out: put the boxes where the test says again.
        card.layout(250, 0, 350, 50)
        text.layout(0, 0, 200, 20)
        return Triple(window, card, text)
    }

    @Test
    fun aTextSpillingPastTheWindowIsReadWholeWhenTheCardDoesNotClip() {
        val (_, card, text) = spill(windowClips = false, cardClips = false)
        val r = SlotClip.visibleRect(text, card)!!
        assertEquals("its whole width, in card px (the window isn't a clip, nor the card)", 0 to 200, r.left to r.right)
        assertEquals(0 to 20, r.top to r.bottom)
    }

    @Test
    fun aBadgeScrolledOutOfItsRowIsntRead() {
        val badges = List(3) { i -> BadgePill(testContext(context)).apply { state.text = "Badge $i" } }
        val row = LinearLayout(context).apply { badges.forEach { addView(it, LinearLayout.LayoutParams(150, 54)) } }
        val scroller = HorizontalScrollView(context).apply { addView(row) }
        val page = FrameLayout(context).apply { addView(scroller, FrameLayout.LayoutParams(200, 54)) }
        page.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 300, 100)
        fun shown() = badges.map { SlotClip.visibleRect(it.state, it) != null }
        assertEquals(listOf(true, true, false), shown())
        scroller.scrollTo(200, 0)
        assertEquals("scrolled on", listOf(false, true, true), shown())
    }

    @Test
    fun aCardThatClipsItsChildrenCutsAtItsOwnEdge() {
        // The card is a child of a group that clips children: the card's own bounds clip what it draws (AOSP's rule),
        // as `overflow: hidden` on the card does in HA.
        val (_, card, text) = spill(windowClips = true, cardClips = true)
        val r = SlotClip.visibleRect(text, card)!!
        assertEquals("cut at the card's 100 px", 0 to 100, r.left to r.right)
    }

    @Test
    fun aClipBelowTheCardStillCuts() {
        val (_, card, _) = spill(windowClips = false, cardClips = false)
        // A track of 80 px inside the card, which clips its children: the text is read to 80 px as an `overflow: hidden` box.
        val track = box(80, 20, clipChildren = true)
        val inner = TextView(context).apply { text = "Reading Lamp Reading"; layout(0, 0, 200, 20) }
        (card as LinearLayout).addView(track, LinearLayout.LayoutParams(80, 20))
        track.addView(inner, LinearLayout.LayoutParams(200, 20))
        track.layout(0, 20, 80, 40)
        inner.layout(0, 0, 200, 20)
        // The track's parent (the card) doesn't clip children, so AOSP doesn't clip the track's bounds either: it asks the
        // parent. Make the card clip, as a layout-card's tile row does inside a tile.
        card.clipChildren = true
        val r = SlotClip.visibleRect(inner, card)!!
        assertEquals("cut at the track", 0 to 80, r.left to r.right)
    }

    @Test
    fun aTextOutsideAClipIsNotShown() {
        val (_, card, _) = spill(windowClips = false, cardClips = true)
        val off = TextView(context).apply { text = "x"; layout(0, 0, 20, 20) }
        val track = box(80, 20, clipChildren = true).also { it.layout(0, 0, 80, 20) }
        (card as LinearLayout).addView(track, LinearLayout.LayoutParams(80, 20))
        track.addView(off, LinearLayout.LayoutParams(20, 20))
        off.layout(120, 0, 140, 20)
        assertNull(SlotClip.visibleRect(off, card))
    }

    @Test
    fun aCardThatClipsToItsOutlineCutsAtItsEdge() {
        // Neither the window nor the card clips children, but the card clips to its outline, as Vitro's Markdown card
        // does: its spilling table's "21.4°" draws as "21." at the card's edge (device run 2026-12-02, w150/markdown-table).
        val (_, card, text) = spill(windowClips = false, cardClips = false)
        card.outlineProvider = android.view.ViewOutlineProvider.BOUNDS
        card.clipToOutline = true
        val r = SlotClip.visibleRect(text, card)!!
        assertEquals("cut at the card's 100 px", 0 to 100, r.left to r.right)
        // Without the outline clip the text is read whole, as before.
        card.clipToOutline = false
        assertEquals(0 to 200, SlotClip.visibleRect(text, card)!!.let { it.left to it.right })
    }

    @Test
    fun anEmptyOutlineHidesEverythingANullProviderNothing() {
        // hwui's RenderNode::nothingToDraw: a node that clips to its outline draws nothing when the outline is empty.
        // With no provider View.rebuildOutline sets no outline at all, and nothing is clipped.
        val (_, card, text) = spill(windowClips = false, cardClips = false)
        card.clipToOutline = true
        card.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) = outline.setEmpty()
        }
        assertNull("an empty outline: nothing shows", SlotClip.visibleRect(text, card))
        card.outlineProvider = null
        assertEquals("no provider: the whole text", 0 to 200, SlotClip.visibleRect(text, card)!!.let { it.left to it.right })
    }

    @Test
    fun aCardOnAHardwareLayerCutsAtItsEdge() {
        // The layer is the card's size: what spills past the card isn't drawn, as Vitro's Markdown card shows its
        // spilling table at 150 px ("21." on both screens, device run 2026-12-02).
        val (_, card, text) = spill(windowClips = false, cardClips = false)
        card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        assertEquals("cut at the card's 100 px", 0 to 100, SlotClip.visibleRect(text, card)!!.let { it.left to it.right })
        card.setLayerType(View.LAYER_TYPE_NONE, null)
        assertEquals("read whole without it", 0 to 200, SlotClip.visibleRect(text, card)!!.let { it.left to it.right })
    }

    @Test
    fun aCardsOwnClipBoundsCutWhatItDraws() {
        // The Markdown card's side clip (MarkdownCardView.syncSideClip): a card whose parent doesn't clip children, so its
        // bounds aren't a clip, sets clipBounds to cut a nowrap table at its sides. The dump read past it before
        // (w150/markdown-table: "21.4°" and "47%" where both screenshots show "21.").
        val (_, card, text) = spill(windowClips = false, cardClips = false)
        card.clipBounds = Rect(0, -1000, 100, 1050)
        val r = SlotClip.visibleRect(text, card)!!
        assertEquals("cut at the card's clipBounds", 0 to 100, r.left to r.right)
        assertEquals("and not across: the bounds reach past the text's height", 0 to 20, r.top to r.bottom)
    }

    @Test
    fun clipBoundsBelowTheCardCutToo() {
        val (_, card, _) = spill(windowClips = false, cardClips = false)
        val track = box(150, 20, clipChildren = false).apply { clipBounds = Rect(10, 0, 60, 20) }
        val inner = TextView(context).apply { text = "Reading Lamp Reading"; layout(0, 0, 200, 20) }
        (card as LinearLayout).addView(track, LinearLayout.LayoutParams(150, 20))
        track.addView(inner, LinearLayout.LayoutParams(200, 20))
        track.layout(0, 20, 150, 40)
        inner.layout(0, 0, 200, 20)
        val r = SlotClip.visibleRect(inner, card)!!
        assertEquals("the track's clipBounds, in card px", 10 to 60, r.left to r.right)
        track.clipBounds = Rect(300, 0, 400, 20)
        assertNull("clipBounds that miss the text hide it", SlotClip.visibleRect(inner, card))
    }

    @Test
    fun aospsOwnWalkHonorsClipBoundsAsThisOneDoes() {
        // What this walk copies: ViewGroup.getChildVisibleRect (the framework's own code under Robolectric) applies a
        // group's clipBounds. A root card 400 px wide, so its own bounds (a root clips to them) don't cut the text.
        val card = box(400, 50, clipChildren = false)
        val text = TextView(context).apply { text = "Reading Lamp Reading" }
        card.addView(text, LinearLayout.LayoutParams(200, 20))
        text.layout(0, 0, 200, 20)
        val r = Rect(0, 0, 200, 20)
        card.getChildVisibleRect(text, r, Point())
        assertEquals("no clipBounds: the whole text", 0 to 200, r.left to r.right)
        card.clipBounds = Rect(0, 0, 100, 50)
        r.set(0, 0, 200, 20)
        card.getChildVisibleRect(text, r, Point())
        assertEquals("AOSP cuts the child at the card's clipBounds", 0 to 100, r.left to r.right)
        assertEquals("as the dump's walk does", 0 to 100, SlotClip.visibleRect(text, card)!!.let { it.left to it.right })
    }
}
