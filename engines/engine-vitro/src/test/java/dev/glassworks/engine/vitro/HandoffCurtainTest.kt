/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.HandoffCurtain.Step
import dev.glassworks.engine.vitro.theme.ThemeCatalog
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

    private fun curtain() = HandoffCurtain(container, native, Handler(Looper.getMainLooper()), look = { HandoffLook.of(testTheme()) }, animating = { animations })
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
        c.forward(nativeShown = true, title = "Energy") { settled += "gone" }
        assertEquals(Step.OPENING, c.step)
        assertTrue(c.covering)
        after(HandoffCurtain.VEIL_DELAY_MS - 10)
        assertNull("no veil within the first 150 ms", c.veil)
        after(20)
        val veil = c.veil ?: throw AssertionError("a veil after 150 ms")
        assertEquals("Opening Energy", veil.label.text.toString())
        assertTrue("over everything", veil.translationZ > native.translationZ)
        assertTrue("it takes the touches meant for the native view", veil.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 1f, 1f, 0)))
        after(1_000)
        assertEquals("still loading: the native view stays", emptyList<String>(), settled)
        assertEquals(1f, native.alpha)

        c.reveal()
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
        c.reveal()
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
        c.reveal()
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
        c.reveal()
        after(HandoffCurtain.FADE_MS + 50)
        assertEquals("one hide, the page on screen's", listOf("second"), settled)
    }

    @Test
    fun anotherPageWhileTheNativeViewFadesOutCoversAgain() {
        val c = curtain()
        c.forward(nativeShown = true) { settled += "first" }
        after(HandoffCurtain.VEIL_DELAY_MS + 10)
        c.reveal()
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
        c.reveal()
        assertEquals("before the first faded frame", listOf("surfaces hidden"), settled)
        after(HandoffCurtain.FADE_MS + 50)
        assertEquals(listOf("surfaces hidden", "gone"), settled)
    }

    @Test
    fun aFadeCalledOffByAnotherPageBringsBackWhatItsStartTookAway() {
        val c = curtain()
        c.forward(nativeShown = true, beforeFade = { settled += "surfaces hidden" }, fadeCancelled = { settled += "surfaces back" }) { settled += "first gone" }
        after(HandoffCurtain.VEIL_DELAY_MS + 10)
        c.reveal()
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
        c.reveal()
        assertEquals(listOf("second gone"), settled)
        assertEquals(Step.IDLE, c.step)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theMarksLoopDrawsItsEndAsItsStart() {
        for (ink in listOf(Color.WHITE, Color.BLACK)) {
            fun drawn(flowing: Boolean, phase: Float?): android.graphics.Bitmap {
                val mark = GlassMarkView(activity, ink, flowing).apply { this.phase = phase }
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
    fun cancelComesAfterTwoSecondsAndAWordAfterEightAndNothingMoves() {
        val c = curtain()
        c.forward(nativeShown = true, title = "Energy", cancel = { settled += "cancel" }) { settled += "gone" }
        c.loading()
        after(HandoffCurtain.VEIL_DELAY_MS + 50)
        val veil = c.veil!!
        fun place(): List<Int> {
            veil.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            veil.layout(0, 0, 480, 480)
            return listOf(veil.label, veil.slow, veil.cancel).map { it.top }
        }
        val at = place()
        assertEquals(View.INVISIBLE, veil.cancel.visibility)
        after(HandoffCurtain.CANCEL_AFTER_MS)
        assertEquals(View.VISIBLE, veil.cancel.visibility)
        assertEquals("Cancel", veil.cancel.text.toString())
        assertEquals(View.INVISIBLE, veil.slow.visibility)
        assertEquals(at, place())
        after(HandoffCurtain.SLOW_AFTER_MS)
        assertEquals(View.VISIBLE, veil.slow.visibility)
        assertEquals(at, place())
        veil.cancel.performClick()
        assertEquals(listOf("cancel"), settled)
    }

    @Test
    fun aSecondPageStartsItsOwnWait() {
        val c = curtain()
        c.forward(nativeShown = true, title = "Energy", cancel = { settled += "cancel" }) { settled += "first" }
        c.loading()
        after(HandoffCurtain.SLOW_AFTER_MS + 500)
        val veil = c.veil!!
        assertEquals(View.VISIBLE, veil.slow.visibility)
        c.forward(nativeShown = true, title = "To-do lists", cancel = { settled += "cancel" }) { settled += "second" }
        assertEquals("Opening To-do lists", veil.label.text.toString())
        assertEquals("the first page's slow word went with it", View.INVISIBLE, veil.slow.visibility)
        assertEquals("the way out stays", View.VISIBLE, veil.cancel.visibility)
        after(HandoffCurtain.SLOW_AFTER_MS + 500)
        assertEquals("its own", View.VISIBLE, veil.slow.visibility)
    }

    @Test
    fun cancelDoesNothingOnceThePageIsComingIn() {
        val c = curtain()
        c.forward(nativeShown = true, cancel = { settled += "cancel" }) { settled += "gone" }
        after(HandoffCurtain.CANCEL_AFTER_MS + 500)
        val veil = c.veil!!
        c.reveal()
        after(HandoffCurtain.FADE_MS / 2)
        veil.cancel.performClick()
        after(HandoffCurtain.FADE_MS)
        assertEquals(listOf("gone"), settled)
    }

    @Test
    @Config(sdk = [26])
    fun beforePaneTitlesTheVeilIsSaidOutLoud() {
        val manager = activity.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        shadowOf(manager).apply { setEnabled(true); setTouchExplorationEnabled(true) }
        fun said() = shadowOf(manager).sentAccessibilityEvents.filter { it.eventType == android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT }.map { it.text.joinToString("") }
        val c = curtain()
        idle()
        c.forward(nativeShown = true, title = "Energy") {}
        after(HandoffCurtain.VEIL_DELAY_MS + 50)
        assertEquals(listOf("Opening Energy"), said())
        c.forward(nativeShown = true, title = "To-do lists") {}
        idle()
        assertEquals(listOf("Opening Energy", "Opening To-do lists"), said())
    }

    @Test
    fun aViewThatTakesTheFocusByTouchCanAsSoonAsItMayAgain() {
        // Android 6 to 8.1 gives the focus to a view the moment it can have it, by touch too: HA's search then opens the
        // keyboard without another tap. A view that can't take it by touch yet at that moment never gets it.
        val offered = ArrayList<Boolean>()
        val parent = object : FrameLayout(activity) {
            override fun focusableViewAvailable(v: View) { offered += v.isFocusableInTouchMode; super.focusableViewAvailable(v) }
        }
        activity.setContentView(parent)
        val gecko = View(activity).apply { isFocusableInTouchMode = true; layoutParams = FrameLayout.LayoutParams(50, 50) }
        parent.addView(gecko)
        idle()
        val focus = HandoffFocus(parent)
        focus.block()
        assertFalse(gecko.isFocusable)
        offered.clear()
        focus.open()
        assertTrue(gecko.isFocusable && gecko.isFocusableInTouchMode)
        assertEquals(listOf(true), offered.distinct())
    }

    /** The native view and HA's page, each with something to press in it. */
    private inner class Pages {
        val card = button()
        val native = FrameLayout(activity).also { it.addView(card); container.addView(it) }
        val link = button()
        val page = FrameLayout(activity).apply { isFocusable = true; isFocusableInTouchMode = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES; addView(link); container.addView(this) }
        val curtain = HandoffCurtain(container, native, Handler(Looper.getMainLooper()), look = { HandoffLook.of(testTheme()) }, animating = { animations })
        private fun button() = View(activity).apply { isFocusable = true; isClickable = true; layoutParams = FrameLayout.LayoutParams(50, 50) }
        fun hidden() = listOf(native, page).map { it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    }

    @Test
    fun keysAndTalkBackReachOnlyTheVeilWhileItCovers() {
        val p = Pages()
        idle()
        assertTrue(p.card.requestFocus())
        p.curtain.forward(nativeShown = true, title = "Energy", cancel = { settled += "cancel" }) { p.native.visibility = View.GONE }
        // From the start: OK on a D-pad presses whatever has the focus, veil or not.
        assertNull("the card under it lost the focus", container.findFocus())
        assertFalse(p.card.requestFocus())
        assertFalse(p.page.requestFocus())
        assertFalse(p.link.requestFocus())
        assertEquals(listOf(true, true), p.hidden())
        after(HandoffCurtain.CANCEL_AFTER_MS + 500)
        val veil = p.curtain.veil!!
        assertEquals("a D-pad's OK cancels", veil.cancel, container.findFocus())
        assertEquals("Opening Energy", veil.accessibilityPaneTitle?.toString())
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, veil.slow.accessibilityLiveRegion)

        p.curtain.reveal()
        after(HandoffCurtain.FADE_MS / 2)
        assertEquals("until it's gone", listOf(true, true), p.hidden())
        after(HandoffCurtain.FADE_MS)
        assertEquals(listOf(false, false), p.hidden())
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, p.page.importantForAccessibility)
        assertTrue("keys go to HA's page", p.page.hasFocus())
        assertTrue(p.page.isFocusableInTouchMode)
    }

    @Test
    fun aCancelledTripGivesTheFocusBackToTheCard() {
        val p = Pages()
        idle()
        p.card.requestFocus()
        p.curtain.forward(nativeShown = true, cancel = { p.curtain.back(fallbackShown = true) {} }) { settled += "gone" }
        after(HandoffCurtain.CANCEL_AFTER_MS + 500)
        // Another page while it covers: still shut, and still the first one's to give back.
        p.curtain.forward(nativeShown = true, cancel = { p.curtain.back(fallbackShown = true) {} }) { settled += "gone" }
        assertEquals(listOf(true, true), p.hidden())
        p.curtain.veil!!.cancel.performClick()
        assertEquals(listOf(false, false), p.hidden())
        assertEquals(p.card, container.findFocus())
        assertEquals(emptyList<String>(), settled)
    }

    @Test
    fun aPageReadyBeforeThenNeverFlashesACancel() {
        val c = curtain()
        c.forward(nativeShown = true) { settled += "gone" }
        after(1_500)
        val veil = c.veil!!
        assertEquals("a page with no name", "Opening page", veil.label.text.toString())
        c.reveal()
        after(5_000)
        assertEquals(View.INVISIBLE, veil.cancel.visibility)
        assertEquals(listOf("gone"), settled)
    }

    @Test
    fun aStartingHomeAssistantGetsLonger() {
        val c = curtain()
        c.forward(nativeShown = true) { settled += "gone" }
        after(5_000)
        c.loading()
        after(HandoffCurtain.LAUNCH_CAP_MS - 5_100)
        assertEquals(emptyList<String>(), settled)
        after(100 + HandoffCurtain.FADE_MS + 50)
        assertEquals(listOf("gone"), settled)
        // Nor does a page before it lend the next one its time.
        c.forward(nativeShown = true) { settled += "again" }
        after(HandoffCurtain.CAP_MS + HandoffCurtain.FADE_MS + 50)
        assertEquals(listOf("gone", "again"), settled)
    }

    @Test
    fun theVeilIsSolidAndReadsInAnyTheme() {
        fun look(dark: Boolean, vararg vars: Pair<String, String>) = HandoffLook.of(
            testTheme(dark, ThemeCatalog(themes = mapOf("Mine" to ThemeCatalog.ThemeDefinition(base = mapOf(*vars)))), "Mine"))
        val sepia = look(false, "primary-background-color" to "#f4ecd8", "primary-text-color" to "#5b4636", "secondary-text-color" to "#8a7560")
        assertEquals(HandoffLook(0xFFF4ECD8.toInt(), 0xFF5B4636.toInt(), 0xFF8A7560.toInt()), sepia)
        // Something the dashboard would show through, or no color at all: Home Assistant's own background.
        for (own in listOf("rgba(10, 20, 30, 0.4)", "transparent", "linear-gradient(red, blue)", "url(/local/wall.jpg)")) {
            assertEquals(own, 0xFF111111.toInt(), look(true, "primary-background-color" to own).ground)
            assertEquals(own, 0xFFFAFAFA.toInt(), look(false, "primary-background-color" to own).ground)
        }
        // White text made for a dark picture, in a light theme: lost on the solid ground in its place.
        val wall = look(false, "primary-background-color" to "url(/local/night.jpg)", "primary-text-color" to "#ffffff", "secondary-text-color" to "rgba(255, 255, 255, 0.7)")
        assertEquals(HandoffLook(0xFFFAFAFA.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt()), wall)
        val veil = HandoffVeil(activity, sepia, flowing = false)
        assertEquals(sepia.ground, (veil.background as android.graphics.drawable.ColorDrawable).color)
        assertEquals(listOf(sepia.muted, sepia.muted, sepia.ink), listOf(veil.label, veil.slow, veil.cancel).map { it.currentTextColor })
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
