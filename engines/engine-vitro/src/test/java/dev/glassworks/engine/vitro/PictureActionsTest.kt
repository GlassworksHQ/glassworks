/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroSession
import java.util.concurrent.TimeUnit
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
import org.robolectric.annotation.GraphicsMode

/** Tap, hold and double-tap actions on `picture` cards (#3354). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureActionsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val navigated = ArrayList<String>()
    private val moreInfo = ArrayList<String>()
    private val services = ArrayList<String>()

    private fun makeCtx(store: EntityStore = EntityStore()): VitroCardContext {
        val session = VitroSession(
            haBase = "http://homeassistant.local:8123",
            store = store,
            accessToken = { "test-token" },
            callService = { domain, service, _, _ -> services += "$domain.$service" },
            navigate = { navigated += it },
            openMoreInfo = { moreInfo += it },
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
        )
        return VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))
    }

    private fun layout(v: View, w: Int = 600, h: Int = 300) {
        activity.setContentView(v)
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST),
        )
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun tapAt(target: View, x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        val eDown = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0)
        val eUp = MotionEvent.obtain(down, down + 40, MotionEvent.ACTION_UP, x, y, 0)
        target.dispatchTouchEvent(eDown)
        target.dispatchTouchEvent(eUp)
        eDown.recycle()
        eUp.recycle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun longPressAt(target: View, x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        val eDown = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0)
        target.dispatchTouchEvent(eDown)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.HOLD_MS + 100L, TimeUnit.MILLISECONDS)
        val eUp = MotionEvent.obtain(down, down + ActionGestures.HOLD_MS + 100L, MotionEvent.ACTION_UP, x, y, 0)
        target.dispatchTouchEvent(eUp)
        eDown.recycle()
        eUp.recycle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aGlanceWithOnlyACameraNeverTogglesIt() {
        // #3741: handle-action.ts toggles the card's `entity` alone.
        fun tap(extra: String) {
            services.clear()
            val card = PictureCardView(makeCtx(), LovelaceParser.parseCard(JSONObject(
                """{"type": "picture-glance", "camera_image": "camera.porch", "entities": [], "tap_action": {"action": "toggle"}$extra}""")))
            layout(card)
            card.performClick()
            shadowOf(Looper.getMainLooper()).idle()
        }
        tap("")
        assertEquals(emptyList<String>(), services)
        tap(", \"entity\": \"light.porch\"")
        assertEquals(1, services.size)
    }

    @Test
    fun pictureCardWithoutActionsIsNotInteractive() {
        val card = PictureCardView(makeCtx(), CardConfig("picture", raw = JSONObject("""{"type":"picture","image":"/local/a.png"}""")))
        assertFalse(card.isClickable)
        assertFalse(card.isFocusable)
        val info = AccessibilityNodeInfo.obtain()
        card.onInitializeAccessibilityNodeInfo(info)
        assertEquals("android.widget.ImageView", info.className)
        info.recycle()
    }

    @Test
    fun pictureCardRunsTapHoldAndDoubleTapActionsAndExposesButtonA11y() {
        val card = PictureCardView(
            makeCtx(),
            CardConfig(
                "picture",
                raw = JSONObject(
                    """{
                        "type": "picture",
                        "image": "/local/rooms/kitchen.jpg",
                        "tap_action": {"action": "navigate", "navigation_path": "/lovelace/kitchen"},
                        "hold_action": {"action": "perform-action", "perform_action": "light.toggle"},
                        "double_tap_action": {"action": "more-info", "entity": "light.hall"}
                    }""",
                ),
            ),
        )
        assertTrue(card.isClickable)
        assertTrue(card.isFocusable)
        assertEquals("kitchen.jpg", card.contentDescription)
        val info = AccessibilityNodeInfo.obtain()
        card.onInitializeAccessibilityNodeInfo(info)
        assertEquals("android.widget.Button", info.className)
        info.recycle()

        layout(card)
        tapAt(card, 100f, 50f)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertEquals(listOf("/lovelace/kitchen"), navigated)

        longPressAt(card, 100f, 50f)
        assertEquals(listOf("light.toggle"), services)

        tapAt(card, 100f, 50f)
        tapAt(card, 100f, 50f)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertEquals(listOf("light.hall"), moreInfo)
    }

    @Test
    fun pictureCardWithImageEntityDefaultsTapToMoreInfoAndSupportsHoldAndDoubleTap() {
        val store = EntityStore().apply {
            putLocal(EntityState("image.front", "2026-12-22T00:00:00+00:00", mapOf("friendly_name" to "Front")))
        }
        val card = PictureCardView(
            makeCtx(store),
            CardConfig(
                "picture",
                raw = JSONObject(
                    """{
                        "type": "picture",
                        "image_entity": "image.front",
                        "hold_action": {"action": "navigate", "navigation_path": "/cameras"},
                        "double_tap_action": {"action": "perform-action", "perform_action": "script.snap"}
                    }""",
                ),
            ),
        )
        assertTrue(card.isClickable)
        assertTrue(card.isFocusable)
        layout(card)

        tapAt(card, 100f, 50f)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertEquals(listOf("image.front"), moreInfo)

        longPressAt(card, 100f, 50f)
        assertEquals(listOf("/cameras"), navigated)

        tapAt(card, 100f, 50f)
        tapAt(card, 100f, 50f)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertEquals(listOf("script.snap"), services)

        // Explicit tap_action: none with no hold/double-tap makes card non-interactive.
        val disabled = PictureCardView(
            makeCtx(store),
            CardConfig("picture", raw = JSONObject("""{"type":"picture","image_entity":"image.front","tap_action":{"action":"none"}}""")),
        )
        assertFalse(disabled.isClickable)
        assertFalse(disabled.isFocusable)
    }

    @Test
    fun pictureGlanceWithOnlyImageAndActionsBindsTapHoldAndDoubleTap() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen")))
        }
        val card = PictureCardView(
            makeCtx(store),
            CardConfig(
                "picture-glance",
                raw = JSONObject(
                    """{
                        "type": "picture-glance",
                        "title": "Kitchen",
                        "image": "/local/rooms/kitchen.jpg",
                        "entities": ["light.kitchen"],
                        "tap_action": {"action": "navigate", "navigation_path": "/lovelace/kitchen"},
                        "hold_action": {"action": "perform-action", "perform_action": "light.toggle"},
                        "double_tap_action": {"action": "more-info", "entity": "light.kitchen"}
                    }""",
                ),
            ),
        )
        assertTrue(card.isClickable)
        assertTrue(card.isFocusable)
        layout(card)

        tapAt(card, 100f, 50f)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertEquals(listOf("/lovelace/kitchen"), navigated)

        longPressAt(card, 100f, 50f)
        assertEquals(listOf("light.toggle"), services)

        tapAt(card, 100f, 50f)
        tapAt(card, 100f, 50f)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertEquals(listOf("light.kitchen"), moreInfo)

        // Without entity, camera_image, or configured actions, picture-glance card surface stays non-interactive.
        val plain = PictureCardView(
            makeCtx(store),
            CardConfig(
                "picture-glance",
                raw = JSONObject("""{"type":"picture-glance","title":"Kitchen","image":"/local/rooms/kitchen.jpg","entities":["light.kitchen"]}"""),
            ),
        )
        assertFalse(plain.isClickable)
        assertFalse(plain.isFocusable)
    }
}
