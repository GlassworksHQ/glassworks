/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.cards.CoverControlView
import dev.glassworks.engine.vitro.cards.CoverMode
import dev.glassworks.engine.vitro.cards.HaProgressBar
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.VacuumStatusView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

/**
 * The views that ask for their next frame from onDraw pay nothing per frame they needn't: the animator scale
 * ("Remove animations") is read as a loop starts, not on each frame, a scale of 0 still stops them, and Bubble's
 * marquee asks for no frames while it is scrolled or hidden out of sight, and runs again as it comes back.
 * On API 23 (the Mirror) and 34.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class OnDrawLoopTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val defaultReader = AnimatorScale.reader
    private var reads = 0
    private var scale = 1f

    @After
    fun restore() {
        AnimatorScale.reader = defaultReader
    }

    /** The scale reader swapped for one that counts its reads and answers [scale]. */
    private fun counting() {
        AnimatorScale.reader = { reads++; scale }
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun px(dp: Int) = (dp * activity.resources.displayMetrics.density).toInt()

    private fun <T : View> attach(v: T, w: Int, h: Int): T {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(v, FrameLayout.LayoutParams(w, h))
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        return v
    }

    /** One frame: a frame's time passes (the view's own posted frame runs), then it draws. */
    private fun frame(v: View) {
        ShadowLooper.idleMainLooper(17, TimeUnit.MILLISECONDS)
        v.draw(Canvas(Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)))
    }

    /** Whether [v], drawn now, asks for another frame: its posted invalidate runs as the next frame's time passes. */
    private fun asksForFrames(v: View): Boolean {
        v.draw(Canvas(Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)))
        shadowOf(v).clearWasInvalidated()
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
        return shadowOf(v).wasInvalidated()
    }

    /** [v] animating over 30 frames reads the scale on its first and never after. */
    private fun assertReadsOncePerLoop(name: String, v: View) {
        frame(v)
        val first = reads
        assertTrue("$name: the scale was read as the loop started", first >= 1)
        repeat(29) { frame(v) }
        assertEquals("$name: scale reads after 30 frames", first, reads)
        assertTrue("$name: it still animates", asksForFrames(v))
    }

    @Test
    fun theProgressBarReadsTheScaleOncePerLoop() {
        counting()
        val bar = attach(HaProgressBar(ctx()).apply { bind(42f) }, 300, px(12))
        assertReadsOncePerLoop("progress", bar)
        // Detached, the loop ends; attached again, it reads once more as it starts.
        val parent = bar.parent as ViewGroup
        parent.removeView(bar)
        parent.addView(bar, FrameLayout.LayoutParams(300, px(12)))
        bar.layout(0, 0, 300, px(12))
        val before = reads
        frame(bar)
        frame(bar)
        assertEquals("one read as the loop starts again", before + 1, reads)
    }

    @Test
    fun theSpinnerReadsTheScaleOncePerLoop() {
        counting()
        assertReadsOncePerLoop("spinner", attach(HaSpinner(ctx(), 48f), px(48), px(48)))
    }

    @Test
    fun theVacuumReadsTheScaleOncePerLoop() {
        counting()
        val v = VacuumStatusView(ctx()).apply { bind(EntityState("vacuum.robot", "cleaning", mapOf("friendly_name" to "Robot"))) }
        assertReadsOncePerLoop("vacuum", attach(v, px(200), px(200)))
    }

    @Test
    fun theCoverReadsTheScaleAsItsSpringsAndHintStart() {
        counting()
        val v = CoverControlView(ctx(), wide = true)
        fun shade(state: String, position: Int) =
            EntityState("cover.shade", state, mapOf("supported_features" to 255, "friendly_name" to "Shade", "device_class" to "shade", "current_position" to position))
        v.bind(shade("open", 60), CoverMode.POSITION, null)
        attach(v, 300, 300)
        // Opening from 60 to 20: the springs run, the chevrons drift; neither reads the setting again for each frame.
        v.bind(shade("opening", 20), CoverMode.POSITION, null)
        assertReadsOncePerLoop("cover", v)
    }

    @Test
    fun withAnimationsOffNoViewAsksForAFrame() {
        counting()
        scale = 0f
        assertFalse("progress", asksForFrames(attach(HaProgressBar(ctx()).apply { bind(42f) }, 300, px(12))))
        assertFalse("progress, indeterminate", asksForFrames(attach(HaProgressBar(ctx()).apply { bind(null) }, 300, px(12))))
        assertFalse("spinner", asksForFrames(attach(HaSpinner(ctx(), 48f), px(48), px(48))))
        val vacuum = VacuumStatusView(ctx()).apply { bind(EntityState("vacuum.robot", "cleaning", mapOf("friendly_name" to "Robot"))) }
        assertFalse("vacuum", asksForFrames(attach(vacuum, px(200), px(200))))
        val cover = CoverControlView(ctx(), wide = true)
        cover.bind(EntityState("cover.shade", "opening", mapOf("supported_features" to 255, "device_class" to "shade", "current_position" to 40)), CoverMode.POSITION, null)
        assertFalse("cover", asksForFrames(attach(cover, 300, 300)))
        // And with animations back on, the next start picks that up.
        scale = 1f
        assertTrue("progress, animations on again", asksForFrames(attach(HaProgressBar(ctx()).apply { bind(42f) }, 300, px(12))))
    }

    // ---- Bubble's marquee

    private fun scrollingName(): Triple<ScrollView, View, BubbleTextLine> {
        // Long enough to overflow its line on any graphics (Robolectric's legacy paint measures a px a char).
        val name = "Kitchen Pendant over the island ".repeat(8).trim()
        store.putLocal(EntityState("light.k", "off", mapOf("friendly_name" to name)))
        val json = """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "light.k", "card_layout": "large"}"""
        val card = BubbleCardView(ctx(), LovelaceParser.parseCard(JSONObject(json)))
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        column.addView(card, LinearLayout.LayoutParams(px(150), px(56)))
        column.addView(View(activity), LinearLayout.LayoutParams(px(150), px(3000)))
        val scroll = ScrollView(activity).apply { addView(column) }
        activity.setContentView(scroll, ViewGroup.LayoutParams(px(300), px(200)))
        ShadowLooper.idleMainLooper()
        fun walk(v: View): BubbleTextLine? {
            if (v is BubbleTextLine && v.wholeText.toString() == name) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
            return null
        }
        val line = walk(card)!!
        assertTrue("laid out", line.width > 0 && line.height > 0)
        return Triple(scroll, card, line)
    }

    /** What the window does after a scroll, at its next frame: tell the listeners. */
    private fun scrolled(v: View) {
        ReflectionHelpers.callInstanceMethod<Any>(v.viewTreeObserver, "dispatchOnScrollChanged")
    }

    // Whether a line scrolls is by its glyphs' own widths, which only the native fonts have (from Android 8).
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [29, 34])
    fun theMarqueeStopsScrolledOutOfSightAndRunsAgainBackInView() {
        val (scroll, _, line) = scrollingName()
        assertTrue("on screen, the marquee runs", asksForFrames(line))
        scroll.scrollTo(0, px(2000))
        scrolled(line)
        assertFalse("scrolled out of sight, it asks for no frame", asksForFrames(line))
        assertFalse("nor on the next draw", asksForFrames(line))
        shadowOf(line).clearWasInvalidated()
        scroll.scrollTo(0, 0)
        scrolled(line)
        assertTrue("back in view, it draws again at once", shadowOf(line).wasInvalidated())
        assertTrue("and runs", asksForFrames(line))
    }

    // Whether a line scrolls is by its glyphs' own widths, which only the native fonts have (from Android 8).
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [29, 34])
    fun theMarqueeStopsWhileHiddenAndRunsAgainShown() {
        val (_, card, line) = scrollingName()
        assertTrue(asksForFrames(line))
        card.visibility = View.INVISIBLE
        assertFalse("hidden, it asks for no frame", asksForFrames(line))
        shadowOf(line).clearWasInvalidated()
        card.visibility = View.VISIBLE
        assertTrue("shown again, it draws again at once", shadowOf(line).wasInvalidated())
        assertTrue("and runs", asksForFrames(line))
    }
}
