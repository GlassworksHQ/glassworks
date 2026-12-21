/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.HandoffCurtain.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The hand-off between the native view and HA's frontend (#1892): the native view stays over HA's page until it paints,
 * a veil says why after 150 ms, a quick page cuts straight in, and the way back fades the native view in over the page.
 * Under reduced motion nothing animates, and nothing ever leaves a blank frame.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HandoffCurtainTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val container by lazy { FrameLayout(activity).also { activity.setContentView(it) } }
    private val native by lazy { View(activity).also { container.addView(it) } }
    private var animations = true
    private val settled = ArrayList<String>()

    private fun curtain() = HandoffCurtain(container, native, Handler(Looper.getMainLooper()), dark = { true }, animating = { animations })
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test
    fun theNativeViewIsRaisedOverThePageWithoutAShadow() {
        curtain()
        assertEquals(HandoffCurtain.NATIVE_Z, native.translationZ)
        assertNull(native.outlineProvider)
    }

    @Test
    fun aSlowPageGetsTheVeilThenFadesInFromUnderTheNativeView() {
        val c = curtain()
        c.forward(nativeShown = true) { settled += "gone" }
        assertEquals(Step.OPENING, c.step)
        assertTrue(c.covering)
        after(HandoffCurtain.VEIL_DELAY_MS - 10)
        assertNull("no veil within the first 150 ms", c.veil)
        after(20)
        val veil = c.veil ?: throw AssertionError("a veil after 150 ms")
        assertEquals(HandoffCurtain.LABEL, veil.label.text.toString())
        assertTrue("over everything", veil.translationZ > native.translationZ)
        assertTrue("it takes the touches meant for the native view", veil.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 1f, 1f, 0)))
        after(1_000)
        assertEquals("still loading: the native view stays", emptyList<String>(), settled)
        assertEquals(1f, native.alpha)

        c.painted()
        assertEquals(Step.REVEALING, c.step)
        after(HandoffCurtain.FADE_MS / 2)
        assertTrue("half way out", native.alpha in 0.05f..0.95f)
        assertEquals(emptyList<String>(), settled)
        after(HandoffCurtain.FADE_MS)
        assertEquals(Step.IDLE, c.step)
        assertEquals(listOf("gone"), settled)
        assertNull(c.veil)
        assertEquals("the engine hides it; its alpha is back for next time", 1f, native.alpha)
        assertEquals(1, container.childCount)
    }

    @Test
    fun aQuickPageCutsStraightIn() {
        val c = curtain()
        c.forward(nativeShown = true) { settled += "gone" }
        after(HandoffCurtain.VEIL_DELAY_MS - 50)
        c.painted()
        assertEquals(listOf("gone"), settled)
        assertEquals(Step.IDLE, c.step)
        after(1_000)
        assertNull("no veil after either", c.veil)
    }

    @Test
    fun reducedMotionShowsTheVeilStillAndCuts() {
        animations = false
        val c = curtain()
        c.forward(nativeShown = true) { settled += "gone" }
        after(HandoffCurtain.VEIL_DELAY_MS + 10)
        assertEquals("no fade in", 1f, c.veil!!.alpha)
        c.painted()
        assertEquals(listOf("gone"), settled)
        assertEquals(Step.IDLE, c.step)

        native.alpha = 1f
        c.back(fallbackShown = true) { settled += "page gone" }
        assertEquals(listOf("gone", "page gone"), settled)
        assertEquals(1f, native.alpha)
    }

    @Test
    fun aPageThatNeverPaintsIsUncoveredAfterTheCap() {
        val c = curtain()
        c.forward(nativeShown = true) { settled += "gone" }
        after(HandoffCurtain.CAP_MS - 100)
        assertEquals(emptyList<String>(), settled)
        after(100 + HandoffCurtain.FADE_MS + 50)
        assertEquals(listOf("gone"), settled)
    }

    @Test
    fun withTheNativeViewNotOnScreenTheHandOffIsImmediate() {
        val c = curtain()
        c.forward(nativeShown = false) { settled += "gone" }
        assertEquals(listOf("gone"), settled)
        assertFalse(c.covering)
    }

    @Test
    fun theWayBackFadesTheNativeViewInOverThePage() {
        val c = curtain()
        c.back(fallbackShown = true) { settled += "page gone" }
        assertEquals(Step.RETURNING, c.step)
        assertEquals(0f, native.alpha)
        assertFalse("the page stays until the native view is in", c.covering)
        after(HandoffCurtain.FADE_MS / 2)
        assertTrue(native.alpha in 0.05f..0.95f)
        assertEquals(emptyList<String>(), settled)
        after(HandoffCurtain.FADE_MS)
        assertEquals(listOf("page gone"), settled)
        assertEquals(1f, native.alpha)
        assertEquals(Step.IDLE, c.step)
    }

    @Test
    fun backBeforeThePagePaintedNeedsNoFade() {
        val c = curtain()
        c.forward(nativeShown = true) { settled += "gone" }
        after(HandoffCurtain.VEIL_DELAY_MS + 10)
        c.back(fallbackShown = true) { settled += "page gone" }
        assertEquals("the native view never left: it isn't hidden", listOf("page gone"), settled)
        assertEquals(1f, native.alpha)
        assertNull(c.veil)
        assertEquals(Step.IDLE, c.step)
        after(HandoffCurtain.CAP_MS)
        assertEquals("nothing left to fire", listOf("page gone"), settled)
    }

    @Test
    fun aNewHandOffSettlesTheOneUnderWay() {
        val c = curtain()
        c.back(fallbackShown = true) { settled += "page gone" }
        after(HandoffCurtain.FADE_MS / 3)
        c.forward(nativeShown = true) { settled += "gone" }
        assertEquals("the return completes first", listOf("page gone"), settled)
        assertEquals(1f, native.alpha)
        assertEquals(Step.OPENING, c.step)
    }

    @Test
    fun anotherPageBeforeThisOnePaintedKeepsTheNativeViewCovering() {
        val c = curtain()
        c.forward(nativeShown = true) { settled += "first" }
        after(HandoffCurtain.VEIL_DELAY_MS + 10)
        val veil = c.veil
        // The engine asks again with the native view still on screen (it is: it covers the first page).
        c.forward(nativeShown = true) { settled += "second" }
        assertTrue("the same veil stays up, no flicker", veil != null && c.veil === veil)
        assertEquals("the native view isn't hidden by the first page's settle", emptyList<String>(), settled)
        assertTrue(c.covering)
        assertEquals(1f, native.alpha)
        c.painted()
        after(HandoffCurtain.FADE_MS + 50)
        assertEquals("one hide, the page on screen's", listOf("second"), settled)
    }

    @Test
    fun anotherPageWhileTheNativeViewFadesOutCoversAgain() {
        val c = curtain()
        c.forward(nativeShown = true) { settled += "first" }
        after(HandoffCurtain.VEIL_DELAY_MS + 10)
        c.painted()
        after(HandoffCurtain.FADE_MS / 2)
        c.forward(nativeShown = true) { settled += "second" }
        assertEquals(emptyList<String>(), settled)
        assertEquals(Step.OPENING, c.step)
        assertEquals("covering fully again", 1f, native.alpha)
        after(HandoffCurtain.FADE_MS * 2)
        assertEquals("still loading", emptyList<String>(), settled)
    }

    @Test
    fun aSecondReturnDuringTheFadeCompletesTheFirst() {
        val c = curtain()
        c.back(fallbackShown = true) { settled += "page gone, restarted" }
        after(HandoffCurtain.FADE_MS / 3)
        c.back(fallbackShown = false) { settled += "again" }
        assertEquals("the first return's page goes and starts over", listOf("page gone, restarted", "again"), settled)
        assertEquals(1f, native.alpha)
        assertEquals(Step.IDLE, c.step)
    }

    @Test
    fun whatCantFadeGoesAsTheFadeStarts() {
        val c = curtain()
        c.forward(nativeShown = true, beforeFade = { settled += "surfaces hidden" }) { settled += "gone" }
        after(HandoffCurtain.VEIL_DELAY_MS + 10)
        assertEquals("nothing while it covers", emptyList<String>(), settled)
        c.painted()
        assertEquals("before the first faded frame", listOf("surfaces hidden"), settled)
        after(HandoffCurtain.FADE_MS + 50)
        assertEquals(listOf("surfaces hidden", "gone"), settled)
    }

    @Test
    fun aFadeCalledOffByAnotherPageBringsBackWhatItsStartTookAway() {
        val c = curtain()
        c.forward(nativeShown = true, beforeFade = { settled += "surfaces hidden" }, fadeCancelled = { settled += "surfaces back" }) { settled += "first gone" }
        after(HandoffCurtain.VEIL_DELAY_MS + 10)
        c.painted()
        after(HandoffCurtain.FADE_MS / 2)
        c.forward(nativeShown = true, beforeFade = { settled += "hidden again" }, fadeCancelled = { settled += "back again" }) { settled += "second gone" }
        assertEquals("covering again, with the islands", listOf("surfaces hidden", "surfaces back"), settled)
        // A replacement while it only covered (no fade begun) has nothing to bring back.
        c.forward(nativeShown = true) { settled += "third gone" }
        assertEquals(listOf("surfaces hidden", "surfaces back"), settled)
    }

    @Test
    fun aReplacementThatPaintsQuicklyCutsInToo() {
        val c = curtain()
        c.forward(nativeShown = true) { settled += "first gone" }
        after(HandoffCurtain.VEIL_DELAY_MS - 10)
        c.forward(nativeShown = true) { settled += "second gone" }
        after(20)
        // 160 ms after the first page, 20 ms after the second: the second's own wait says cut.
        c.painted()
        assertEquals(listOf("second gone"), settled)
        assertEquals(Step.IDLE, c.step)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theMarksLoopDrawsItsEndAsItsStart() {
        for (dark in listOf(true, false)) {
            fun drawn(flowing: Boolean, phase: Float?): android.graphics.Bitmap {
                val mark = GlassMarkView(activity, dark, flowing).apply { this.phase = phase }
                mark.layout(0, 0, 120, 120)
                return android.graphics.Bitmap.createBitmap(120, 120, android.graphics.Bitmap.Config.ARGB_8888).also { mark.draw(android.graphics.Canvas(it)) }
            }
            assertTrue("the last frame is the first", drawn(true, 1f).sameAs(drawn(true, 0f)))
            assertFalse("the light moves", drawn(true, 0.4f).sameAs(drawn(true, 0f)))
            // Without animations: the mark as supplied, which the flow rests on.
            assertTrue("the still mark", drawn(false, null).sameAs(drawn(true, 0.78f)))
        }
    }

    @Test
    fun theMarksLightNeverJumpsNotEvenWhereItLoops() {
        val frames = (GlassMarkView.FLOW_MS / HandoffCurtain.FRAME_MS).toInt()
        for (pane in 0..2) for (frame in 0 until frames) {
            val from = GlassMarkView.glow(frame / frames.toFloat(), pane)
            val to = GlassMarkView.glow((frame + 1) % frames / frames.toFloat(), pane)
            assertEquals("pane $pane, frame $frame", from, to, 0.06f)
        }
    }

    @Test
    fun theMarksLightClimbsTheStackAndRestsOnTop() {
        assertEquals(1f, GlassMarkView.glow(0f, 0), 0.001f)
        assertEquals(1f, GlassMarkView.glow(0.375f, 1), 0.001f)
        assertEquals(1f, GlassMarkView.glow(0.75f, 2), 0.001f)
        assertEquals(1f, GlassMarkView.glow(0.8f, 2), 0.001f)
        assertEquals(0f, GlassMarkView.glow(0.8f, 0), 0.001f)
        assertEquals("the top pane keeps some light", 0.35f, GlassMarkView.glow(0f, 2), 0.001f)
    }

    @Test
    fun theMarksPanesAreTheSuppliedPaths() {
        val b = android.graphics.RectF()
        GlassMarkView.parse("M10 20L30 20L30 40Z").computeBounds(b, true)
        assertEquals(android.graphics.RectF(10f, 20f, 30f, 40f), b)
    }

}
