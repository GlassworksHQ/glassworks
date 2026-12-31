/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.PopupWindow
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleSliderFrame
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BubbleSubSliderTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = mutableListOf<String>()
    private val store = EntityStore()

    private fun put(value: Int) = store.putLocal(EntityState("input_number.desk", value.toString(),
        mapOf("friendly_name" to "Desk", "min" to 0, "max" to 100, "step" to 1)))

    private fun show(live: Boolean = false, color: String? = null): BubbleCardView {
        put(20)
        store.putLocal(EntityState("switch.lamp", "on", mapOf("friendly_name" to "Lamp")))
        val target = if (color == null) "input_number.desk" else "light.desk"
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "hs_color" to listOf(120, 80),
            "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6000)))
        fun send(domain: String, service: String, data: JSONObject?) {
            val value = data?.let { it.opt("hs_color") ?: it.opt("color_temp_kelvin") ?: it.opt("value") }
            calls += "$domain.$service ${data?.optString("entity_id")} $value ${data?.length()}"
        }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> send(d, s, data) },
            callServiceThen = { d, s, data, _, done -> send(d, s, data); done(true) },
            navigate = { calls += "navigate" }, openMoreInfo = { calls += "info" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val config = JSONObject("""{"type":"custom:bubble-card","card_type":"button","button_type":"switch",
            "entity":"switch.lamp","sub_button":{"main":[{"sub_button_type":"slider","entity":"$target",
            "tap_to_slide":true,"slider_live_update":$live,"always_visible":false,"show_background":true},
            {"sub_button_type":"slider","entity":"input_number.desk"}]}}""")
        if (color != null) config.getJSONObject("sub_button").getJSONArray("main").getJSONObject(0).put("light_slider_type", color)
        val card = LovelaceParser.parseCard(config)
        assertTrue(card.unsupportedOptions.toString(), card.unsupportedOptions.isEmpty())
        return BubbleCardView(ctx, card).also {
            activity.setContentView(it)
            fit(it)
        }
    }

    private val dp get() = activity.resources.displayMetrics.density

    private fun fit(card: View) = layout(card, (324 * dp).roundToInt(), (50 * dp).roundToInt())

    private fun layout(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    private fun open(card: BubbleCardView, which: Int = 0): PopupWindow {
        val anchor = card.subLayer!!.atEnd[which]
        assertTrue(anchor.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        ShadowLooper.idleMainLooper()
        val window = requireNotNull(shadowOf(activity.application).latestPopupWindow)
        assertTrue(window.isShowing)
        fit(card)
        layout(window.contentView, (600 * dp).roundToInt(), (700 * dp).roundToInt())
        return window
    }

    private fun PopupWindow.slider() = ParityViews.all(contentView).filterIsInstance<BubbleSliderFrame>().single()

    private fun View.touch(action: Int, fraction: Float, y: Float = height / 2f) {
        val now = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(now, now, action, width * fraction, y, 0)
        try { dispatchTouchEvent(e) } finally { e.recycle() }
    }

    @Test @Config(qualifiers = "mdpi") fun atMdpi() = positions()
    @Test @Config(qualifiers = "tvdpi") fun atTvdpi() = positions()
    @Test @Config(qualifiers = "hdpi") fun atHdpi() = positions()
    @Test @Config(qualifiers = "xhdpi") fun atXhdpi() = positions()
    @Test @Config(qualifiers = "420dpi") fun at420dpi() = positions()

    private fun positions() {
        for (rtl in listOf(false, true)) {
            if (rtl) HaLocale.set(FrontendLocale(language = "fa"))
            try {
                val card = show()
                val layer = requireNotNull(card.subLayer)
                val window = open(card)
                val slider = window.slider()
                val close = ParityViews.all(window.contentView).single { it.isClickable && it.contentDescription != null && it !== slider.track }
                val screen = IntArray(2).also(layer::getLocationOnScreen)
                val here = IntArray(2).also(window.contentView::getLocationOnScreen)
                val left = screen[0] - here[0]
                val top = screen[1] - here[1]
                // Bubble 3.4.3 getBoundingClientRect() on a 324 × 50 card at each density.
                fun bounds(view: View, x: Int, width: Int) {
                    assertEquals(x * dp, (view.left - left).toFloat(), 1f)
                    assertEquals(7 * dp, (view.top - top).toFloat(), 1f)
                    assertEquals(width * dp, view.width.toFloat(), 1f)
                    assertEquals(36 * dp, view.height.toFloat(), .6f)
                }
                bounds(slider, if (rtl) 52 else 8, 264)
                bounds(close, if (rtl) 8 else 280, 36)
                // The overlay retains the base .bubble-range-value end inset (14 px) and padding (6 px).
                val value = slider.number.drawnTexts().single()
                val start = value.left + value.layout.getLineLeft(0)
                val inset = if (rtl) start else slider.width - start - slider.number.textWidth * dp
                assertEquals(20 * dp, inset, 1f)
                slider.touch(MotionEvent.ACTION_DOWN, .75f)
                slider.touch(MotionEvent.ACTION_UP, .75f)
                assertEquals("input_number.set_value input_number.desk ${if (rtl) 25 else 75} 2", calls.single())
                calls.clear()
                window.dismiss()
            } finally {
                HaLocale.reset()
            }
        }
    }

    @Test fun aTapOnTheButtonOnlyOpensAndAColorEditGoesToItsOwnLight() {
        for ((mode, value) in listOf("hue" to "[270,80]", "white_temp" to "3000")) {
            val card = show(color = mode)
            val anchor = card.subLayer!!.atEnd.first()
            anchor.touch(MotionEvent.ACTION_DOWN, .5f)
            anchor.touch(MotionEvent.ACTION_UP, .5f)
            ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS)
            val window = requireNotNull(shadowOf(activity.application).latestPopupWindow)
            assertTrue(window.isShowing)
            assertTrue(calls.toString(), calls.isEmpty())
            val slider = window.slider()
            layout(slider, 264, 36)
            slider.touch(MotionEvent.ACTION_DOWN, .75f)
            slider.touch(MotionEvent.ACTION_UP, .75f)
            window.dismiss()
            assertEquals(listOf("light.turn_on light.desk $value 2"), calls)
            calls.clear()
        }
    }

    @Test fun outsideTapOnlyClosesThenAnotherButtonCanOpen() {
        val card = show()
        val first = open(card)
        first.contentView.touch(MotionEvent.ACTION_DOWN, .5f, 650f)
        assertTrue(first.isShowing)
        first.contentView.touch(MotionEvent.ACTION_CANCEL, .5f, 650f)
        ShadowLooper.idleMainLooper()
        assertTrue(first.isShowing)
        first.contentView.touch(MotionEvent.ACTION_DOWN, .5f, 650f)
        first.contentView.touch(MotionEvent.ACTION_UP, .5f, 650f)
        ShadowLooper.idleMainLooper()
        assertFalse(first.isShowing)
        val second = open(card, 1)
        activity.setContentView(View(activity))
        assertFalse(second.isShowing)
        assertTrue(calls.toString(), calls.isEmpty())
    }

    @Test fun losingTheTargetOrItsHostStopsTheDragAndShowsTheSliderIsDisabled() {
        for (id in listOf("input_number.desk", "switch.lamp")) {
            val card = show()
            val window = open(card)
            val slider = window.slider()
            slider.touch(MotionEvent.ACTION_DOWN, .4f)
            slider.touch(MotionEvent.ACTION_MOVE, .7f)
            assertTrue(slider.dragging)
            store.putLocal(EntityState(id, "unavailable", emptyMap()))
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
            assertTrue(window.isShowing)
            assertFalse(slider.dragging)
            assertFalse(slider.track.isEnabled)
            slider.touch(MotionEvent.ACTION_UP, .7f)
            slider.touch(MotionEvent.ACTION_DOWN, .4f)
            slider.touch(MotionEvent.ACTION_MOVE, .8f)
            slider.touch(MotionEvent.ACTION_UP, .8f)
            assertFalse(slider.track.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
            assertTrue(calls.toString(), calls.isEmpty())
            assertEquals(.5f, slider.alpha, .001f)
            put(30)
            store.putLocal(EntityState("switch.lamp", "on", mapOf("friendly_name" to "Lamp")))
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
            assertTrue(slider.track.isEnabled)
            assertEquals(1f, slider.alpha, .001f)
            window.dismiss()
        }
    }

    @Test fun theRowUpdatesBehindTheSliderWithoutReappearingOrLosingItsOpacity() {
        val card = show()
        val layer = requireNotNull(card.subLayer)
        val row = requireNotNull(layer.row)
        val button = layer.atEnd.first()
        fun names() = ParityViews.all(row).filterIsInstance<BubbleTextLine>().map { it.wholeText.toString() }
        assertTrue("Lamp" in names())
        row.alpha = .7f
        button.alpha = .6f
        val window = open(card)
        store.putLocal(EntityState("switch.lamp", "off", mapOf("friendly_name" to "Reading light")))
        put(30)
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        assertTrue("Reading light" in names())
        assertEquals(0f, row.alpha, .001f)
        assertTrue(layer.atEnd.all { it.alpha == 0f })
        window.dismiss()
        ShadowLooper.idleMainLooper()
        assertEquals(.7f, row.alpha, .001f)
        assertEquals(.6f, button.alpha, .001f)
        assertTrue("Reading light" in names())
        assertTrue(calls.toString(), calls.isEmpty())
    }

    @Test fun lateStateWaitsForTheFingerAndOnlyReleaseSends() {
        val slider = open(show()).slider()
        slider.touch(MotionEvent.ACTION_DOWN, .4f)
        slider.touch(MotionEvent.ACTION_MOVE, .8f)
        put(5)
        ShadowLooper.idleMainLooper()
        assertEquals(80.0, slider.percentage, .1)
        assertTrue(calls.isEmpty())
        slider.touch(MotionEvent.ACTION_UP, .8f)
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        assertEquals(listOf("input_number.set_value input_number.desk 80 2"), calls)
    }

    @Test fun cancellingScrollingAndClosingMidDragNeverSend() {
        val window = open(show())
        val slider = window.slider()
        slider.touch(MotionEvent.ACTION_DOWN, .4f)
        slider.touch(MotionEvent.ACTION_MOVE, .7f)
        slider.touch(MotionEvent.ACTION_CANCEL, .7f)
        slider.touch(MotionEvent.ACTION_DOWN, .4f)
        slider.touch(MotionEvent.ACTION_MOVE, .4f, 110f)
        slider.touch(MotionEvent.ACTION_UP, .4f, 110f)
        slider.touch(MotionEvent.ACTION_DOWN, .4f)
        slider.touch(MotionEvent.ACTION_MOVE, .9f)
        window.dismiss()
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        assertTrue(calls.toString(), calls.isEmpty())
    }

    @Test fun aLiveMoveDoesNotSendTheSameValueTwiceOnRelease() {
        val window = open(show(live = true))
        val slider = window.slider()
        slider.touch(MotionEvent.ACTION_DOWN, .4f)
        slider.touch(MotionEvent.ACTION_MOVE, .7f)
        assertEquals(listOf("input_number.set_value input_number.desk 70 2"), calls)
        slider.touch(MotionEvent.ACTION_UP, .701f) // same step
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        assertEquals(1, calls.size)
        window.dismiss()
    }

    @Test fun aDifferentFinalValueIsCommittedOnReleaseAndCancelDropsAQueuedMove() {
        val window = open(show(live = true))
        val slider = window.slider()
        slider.touch(MotionEvent.ACTION_DOWN, .4f)
        slider.touch(MotionEvent.ACTION_MOVE, .5f)
        slider.touch(MotionEvent.ACTION_MOVE, .6f)
        slider.touch(MotionEvent.ACTION_CANCEL, .6f)
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        assertEquals(listOf("input_number.set_value input_number.desk 50 2"), calls)
        calls.clear()
        slider.touch(MotionEvent.ACTION_DOWN, .4f)
        slider.touch(MotionEvent.ACTION_MOVE, .6f)
        slider.touch(MotionEvent.ACTION_MOVE, .7f)
        slider.touch(MotionEvent.ACTION_UP, .8f)
        val expected = listOf("input_number.set_value input_number.desk 60 2", "input_number.set_value input_number.desk 80 2")
        assertEquals(expected, calls)
        window.dismiss()
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        assertEquals(expected, calls)
    }

    @Test fun enterOpensAndEscapeReturnsFocusWithoutSending() {
        val trigger = show().subLayer!!.atEnd.first()
        trigger.requestFocusFromTouch()
        trigger.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        trigger.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        ShadowLooper.idleMainLooper()
        val window = requireNotNull(shadowOf(activity.application).latestPopupWindow)
        assertTrue(window.isShowing)
        assertTrue(window.slider().track.hasFocus())
        window.contentView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE))
        window.contentView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
        ShadowLooper.idleMainLooper()
        assertFalse(window.isShowing)
        assertTrue(trigger.hasFocus())
        assertTrue(calls.toString(), calls.isEmpty())
    }

    @Test fun theKeyboardAndTalkBackCanChangeTheValueAndClose() {
        val card = show()
        val trigger = card.subLayer!!.atEnd.first()
        trigger.requestFocusFromTouch()
        val window = open(card)
        val track = window.slider().track
        assertTrue(track.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        assertEquals(1, calls.size)
        track.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        track.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(2, calls.size)
        val close = ParityViews.all(window.contentView).single { it.isClickable && it.contentDescription == "Close" }
        assertTrue(close.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        ShadowLooper.idleMainLooper()
        assertFalse(window.isShowing)
        assertTrue(trigger.hasFocus())
        assertEquals(2, calls.size)
    }
}
