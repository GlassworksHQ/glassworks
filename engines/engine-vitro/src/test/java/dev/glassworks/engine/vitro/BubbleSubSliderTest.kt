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

    /** Tap-to-open sub-button sliders work with inherited entities, on slider/separator/media-player/sub-buttons/pop-up cards, and in bottom groups (scoped to the owning group). */
    @Test
    fun tapToOpenSlidersWorkAcrossAllCardsInheritedEntitiesAndBottomGroupsAtEveryPanelDensity() {
        val metrics = activity.resources.displayMetrics
        val saved = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 128, "entity_picture" to "/local/desk.jpg")))
                store.putLocal(EntityState("input_number.desk", "40", mapOf("friendly_name" to "Desk", "min" to 0, "max" to 100, "step" to 1)))
                store.putLocal(EntityState("media_player.tv", "playing", mapOf("friendly_name" to "TV", "volume_level" to 0.5, "supported_features" to 4)))
                store.putLocal(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
                fun makeCtx() = VitroCardContext(
                    context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                    accessToken = { FakeHaServer.TOKEN },
                    callService = { d, s, data, _ -> calls += "$d.$s ${data?.optString("entity_id")}" },
                    callServiceThen = { d, s, data, _, done -> calls += "$d.$s ${data?.optString("entity_id")}"; done(true) },
                    navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                )

                // 1. Inherited entity on button, slider button, separator, media-player, pop-up, and bottom sub-buttons are all native.
                val nativeConfigs = listOf(
                    """{"type":"custom:bubble-card","card_type":"button","entity":"light.desk","sub_button":[{"sub_button_type":"slider"}]}""",
                    """{"type":"custom:bubble-card","card_type":"button","button_type":"slider","entity":"light.desk","sub_button":[{"sub_button_type":"slider","entity":"input_number.desk"}]}""",
                    """{"type":"custom:bubble-card","card_type":"separator","entity":"light.desk","name":"Lights","sub_button":[{"sub_button_type":"slider"}]}""",
                    """{"type":"custom:bubble-card","card_type":"media-player","entity":"media_player.tv","sub_button":[{"sub_button_type":"slider","entity":"input_number.desk"}]}""",
                    """{"type":"custom:bubble-card","card_type":"sub-buttons","sub_button":{"bottom":[{"group":[{"sub_button_type":"slider","entity":"input_number.desk","tap_to_slide":true},{"entity":"switch.fan","icon":"mdi:fan"}],"justify_content":"start"},{"group":[{"entity":"switch.fan","icon":"mdi:lamp"}],"justify_content":"end"}]}}""",
                    """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#s","entity":"light.desk","sub_button":[{"sub_button_type":"slider"}],"cards":[]}""",
                    """{"type":"custom:bubble-card","card_type":"button","button_type":"name","name":"None","sub_button":[{"sub_button_type":"slider"}]}""",
                )
                for (raw in nativeConfigs) {
                    val parsed = LovelaceParser.parseCard(JSONObject(raw))
                    assertTrue("dp=$dp expected native for $raw, got ${parsed.unsupportedOptions}", parsed.unsupportedOptions.isEmpty())
                }

                // 2. Bottom group overlay on standalone sub-buttons card: scoped to its group bounds (LTR & RTL) and hides only its own group!
                for (rtl in listOf(false, true)) {
                    if (rtl) HaLocale.set(FrontendLocale(language = "fa"))
                    try {
                        val card = BubbleCardView(makeCtx(), LovelaceParser.parseCard(JSONObject(nativeConfigs[4])))
                        activity.setContentView(card)
                        layout(card, Math.round(324 * dp), Math.round(56 * dp))
                        val layer = requireNotNull(card.subLayer)
                        val allViews = layer.views.values.toList()
                        val group0Btn0 = allViews[0]
                        val group0Btn1 = allViews[1]
                        val group1Btn0 = allViews[2]
                        assertTrue(group0Btn0.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                        ShadowLooper.idleMainLooper()
                        val window = requireNotNull(shadowOf(activity.application).latestPopupWindow)
                        assertTrue("dp=$dp rtl=$rtl bottom slider opened", window.isShowing)
                        layout(card, Math.round(324 * dp), Math.round(56 * dp))
                        layout(window.contentView, Math.round(600 * dp), Math.round(700 * dp))
                        val slider = window.slider()
                        val close = ParityViews.all(window.contentView).single { it.isClickable && it.contentDescription != null && it !== slider.track }
                        // Group 0 views hidden, group 1 view stays visible!
                        assertEquals("dp=$dp rtl=$rtl group0 btn0 hidden", 0f, group0Btn0.alpha, 0.001f)
                        assertEquals("dp=$dp rtl=$rtl group0 btn1 hidden", 0f, group0Btn1.alpha, 0.001f)
                        assertEquals("dp=$dp rtl=$rtl group1 btn0 visible", 1f, group1Btn0.alpha, 0.001f)
                        // Overlay spans group 0's bounding box (width = left..right of group 0, centered vertically in group 0).
                        val gLeft = minOf(group0Btn0.left, group0Btn1.left)
                        val gRight = maxOf(group0Btn0.right, group0Btn1.right)
                        val gTop = minOf(group0Btn0.top, group0Btn1.top)
                        val screen = IntArray(2).also(layer::getLocationOnScreen)
                        val here = IntArray(2).also(window.contentView::getLocationOnScreen)
                        val ox = screen[0] - here[0]
                        val oy = screen[1] - here[1]
                        val minEdge = minOf(slider.left, close.left) - ox
                        val maxEdge = maxOf(slider.right, close.right) - ox
                        assertEquals("dp=$dp rtl=$rtl overlay starts at group0", gLeft.toFloat(), minEdge.toFloat(), 1.5f)
                        assertEquals("dp=$dp rtl=$rtl overlay ends at group0", gRight.toFloat(), maxEdge.toFloat(), 1.5f)
                        assertEquals("dp=$dp rtl=$rtl overlay top matches group0", gTop.toFloat(), (slider.top - oy).toFloat(), 1.5f)
                        assertEquals("dp=$dp rtl=$rtl close height 36dp", 36f * dp, close.height.toFloat(), 1f)
                        window.dismiss()
                        ShadowLooper.idleMainLooper()
                        assertEquals("dp=$dp rtl=$rtl group0 btn0 restored", 1f, group0Btn0.alpha, 0.001f)
                        assertEquals("dp=$dp rtl=$rtl group0 btn1 restored", 1f, group0Btn1.alpha, 0.001f)
                    } finally {
                        HaLocale.reset()
                    }
                }

                // 3. Media-player main tap-to-open slider hides transport buttons while open and restores on dismiss.
                val mediaCard = BubbleCardView(makeCtx(), LovelaceParser.parseCard(JSONObject(nativeConfigs[3])))
                activity.setContentView(mediaCard)
                layout(mediaCard, Math.round(324 * dp), Math.round(50 * dp))
                val mediaTrigger = mediaCard.subLayer!!.atEnd.first()
                assertTrue(mediaTrigger.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                ShadowLooper.idleMainLooper()
                val mediaWin = requireNotNull(shadowOf(activity.application).latestPopupWindow)
                assertTrue("dp=$dp media slider hides play button", mediaCard.media!!.buttons["play"]!!.alpha == 0f)
                mediaWin.dismiss()
                ShadowLooper.idleMainLooper()
                assertEquals("dp=$dp media slider restores play button", 1f, mediaCard.media!!.buttons["play"]!!.alpha, 0.001f)

                // 4. Separator main tap-to-open slider keeps separator title/line row visible (cards/separator/create.js has no iconContainer/nameContainer).
                val sepCard = BubbleCardView(makeCtx(), LovelaceParser.parseCard(JSONObject(nativeConfigs[2])))
                activity.setContentView(sepCard)
                layout(sepCard, Math.round(324 * dp), Math.round(40 * dp))
                assertTrue(sepCard.subLayer!!.atEnd.first().performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                ShadowLooper.idleMainLooper()
                val sepWin = requireNotNull(shadowOf(activity.application).latestPopupWindow)
                assertEquals("dp=$dp separator row stays visible", 1f, (sepCard.getChildAt(0) as android.view.ViewGroup).getChildAt(0).alpha, 0.001f)
                assertEquals("dp=$dp separator sub-button hidden", 0f, sepCard.subLayer!!.atEnd.first().alpha, 0.001f)
                sepWin.dismiss()
                ShadowLooper.idleMainLooper()

                // 5. Slider sub-button with no entity on sub-button or card still opens read-only overlay.
                val noEntCard = BubbleCardView(makeCtx(), LovelaceParser.parseCard(JSONObject(nativeConfigs[6])))
                activity.setContentView(noEntCard)
                layout(noEntCard, Math.round(324 * dp), Math.round(50 * dp))
                assertTrue(noEntCard.subLayer!!.atEnd.first().performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                ShadowLooper.idleMainLooper()
                val noEntWin = requireNotNull(shadowOf(activity.application).latestPopupWindow)
                assertTrue("dp=$dp entityless tap-to-open slider opens", noEntWin.isShowing)
                assertFalse("dp=$dp entityless slider is disabled", noEntWin.slider().track.isEnabled)
                noEntWin.dismiss()
                ShadowLooper.idleMainLooper()
            }
        } finally {
            metrics.density = saved
        }
    }
}
