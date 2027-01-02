/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gestures

import android.content.pm.PackageManager
import dev.glassworks.esphome.EventEntity
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.ScreenCorner
import dev.glassworks.shard.Setting
import dev.glassworks.shard.ShardStatus
import dev.glassworks.shard.SwipeDirection
import dev.glassworks.shard.TouchGesture
import dev.glassworks.shard.testing.FakeShardContext
import dev.glassworks.shard.testing.gestureMade
import dev.glassworks.shard.testing.languageChanged
import dev.glassworks.shard.testing.runShard
import dev.glassworks.shard.testing.settingChanged
import dev.glassworks.shard.testing.viewChanged
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "finger")
class GesturesShardTest {
    private val app = RuntimeEnvironment.getApplication()
    private val context by lazy { FakeShardContext(app, id = "gestures") }
    private val left = TouchGesture.TwoFingerSwipe(SwipeDirection.LEFT)

    private fun touch(feature: String, has: Boolean) = shadowOf(app.packageManager).setSystemFeature(feature, has)

    @Before fun `a touchscreen with many fingers`() {
        touch(PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_DISTINCT, true)
        touch(PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_JAZZHAND, true)
    }

    private fun rows() = context.settings.current.filterIsInstance<Setting.Choice>().map { it.key }
    private fun events() = context.sentEvents.map { it.second }

    @Test fun `each gesture tells Home Assistant, one of its event types, and does nothing else until the owner says`() {
        context.runShard(GesturesShard()) { shard ->
            assertEquals("no view to know: it doesn't ask", setOf(PanelEventKind.GESTURES), context.panel.listening)
            val gestures = SwipeDirection.entries.map { TouchGesture.TwoFingerSwipe(it) } + TouchGesture.FingerHold(2) + TouchGesture.FingerHold(3) +
                ScreenCorner.entries.map { TouchGesture.CornerHold(it) } +
                (ScreenCorner.entries - ScreenCorner.TOP_LEFT).flatMap { listOf(TouchGesture.CornerTaps(it, 2), TouchGesture.CornerTaps(it, 3)) }
            gestures.forEach { context.gestureMade(shard, it) }
            val event = shard.entities().single() as EventEntity
            assertEquals("shard_gestures_gesture", event.objectId)
            assertEquals("every type but the sequence, which is off", (event.eventTypes - Gestures.SEQUENCE).toSet(), events().toSet())
            assertEquals(gestures.size, events().size)
            context.gestureMade(shard, TouchGesture.CornerTaps(ScreenCorner.TOP_RIGHT, 4))
            context.gestureMade(shard, TouchGesture.CornerSequence(Choices.DEFAULT_SEQUENCE))
            assertEquals("four taps are none of them", gestures.size, events().size)
            assertTrue(context.panel.views.isEmpty())
            assertEquals(0, context.panel.voiceTurns)
            assertEquals(0, context.panel.wakes)
        }
    }

    @Test fun `every gesture and choice has its words`() {
        context.runShard(GesturesShard()) { shard ->
            val english = org.json.JSONObject(java.io.File("src/main/shard/words/en.json").readText())
            context.settingChanged(shard, Choices.SEQUENCE_ON, true)
            for (c in context.settings.current.filterIsInstance<Setting.Choice>()) {
                // The fake's words are their keys, with the arguments after them.
                (c.options.map { it.label } + c.title).map { it.substringBefore('(') }.forEach { assertTrue(it, english.has(it)) }
            }
        }
    }

    @Test fun `a gesture shows the view the owner chose`() {
        context.runShard(GesturesShard()) { shard ->
            val id = "top_right_triple_tap"
            assertTrue(context.settings.current.none { it is Setting.Text })
            context.settingChanged(shard, id, "view")
            assertEquals(Choices.viewKey(id), context.settings.current.filterIsInstance<Setting.Text>().single().key)
            context.gestureMade(shard, TouchGesture.CornerTaps(ScreenCorner.TOP_RIGHT, 3))
            assertEquals("it says what's missing", ShardStatus.State.PROBLEM, context.status.current?.state)
            context.settingChanged(shard, Choices.viewKey(id), "http://homeassistant.local:8123/dashboard-admin/0")
            context.gestureMade(shard, TouchGesture.CornerTaps(ScreenCorner.TOP_RIGHT, 3))
            assertEquals(listOf("/dashboard-admin/0"), context.panel.views)
            assertNull("and it worked", context.status.current)
            context.gestureMade(shard, TouchGesture.CornerTaps(ScreenCorner.TOP_RIGHT, 2))
            assertEquals(1, context.panel.views.size)
            assertEquals(listOf(id, id, "top_right_double_tap"), events())
        }
    }

    @Test fun `it shows a view again after the page left the dashboards, and a problem goes once the gesture has none`() {
        context.runShard(GesturesShard()) { shard ->
            val id = "two_finger_swipe_left"
            context.settingChanged(shard, id, "view")
            context.settingChanged(shard, Choices.viewKey(id), "/lovelace/kitchen")
            context.viewChanged(shard, "/lovelace/kitchen")
            // Then the person opens /config: the panel says nothing of a page that isn't a view.
            context.gestureMade(shard, left)
            assertEquals(listOf("/lovelace/kitchen"), context.panel.views)
            context.settingChanged(shard, Choices.viewKey(id), "")
            context.gestureMade(shard, left)
            assertEquals(ShardStatus.State.PROBLEM, context.status.current?.state)
            context.settingChanged(shard, id, "event")
            context.gestureMade(shard, left)
            assertNull(context.status.current)
        }
    }

    @Test fun `a view written twice is one stop`() {
        context.runShard(GesturesShard()) { shard ->
            context.settingChanged(shard, "two_finger_swipe_left", "next")
            context.settingChanged(shard, Choices.VIEWS, listOf("/lovelace/kitchen", "lovelace/kitchen", "/lovelace/hall"))
            context.viewChanged(shard, "/lovelace/kitchen")
            context.gestureMade(shard, left)
            assertEquals(listOf("/lovelace/hall"), context.panel.views)
        }
    }

    @Test fun `next and previous flip through the owner's views from the one that shows`() {
        context.runShard(GesturesShard()) { shard ->
            context.settingChanged(shard, "two_finger_swipe_left", "next")
            context.settingChanged(shard, "two_finger_swipe_right", "previous")
            context.gestureMade(shard, left)
            assertEquals("no views yet", ShardStatus.State.PROBLEM, context.status.current?.state)
            context.settingChanged(shard, Choices.VIEWS, listOf("/lovelace/0", "/lovelace/kitchen", "/lovelace/hall"))
            context.viewChanged(shard, "/lovelace/0")
            context.gestureMade(shard, left)
            context.viewChanged(shard, "/lovelace/kitchen")
            context.gestureMade(shard, left)
            context.viewChanged(shard, "/lovelace/hall")
            context.gestureMade(shard, left)
            context.viewChanged(shard, "/lovelace/0")
            context.gestureMade(shard, TouchGesture.TwoFingerSwipe(SwipeDirection.RIGHT))
            assertEquals(listOf("/lovelace/kitchen", "/lovelace/hall", "/lovelace/0", "/lovelace/hall"), context.panel.views)
            context.panel.allowed = false
            context.gestureMade(shard, left)
            assertEquals("a path the panel refuses", ShardStatus.State.PROBLEM, context.status.current?.state)
            context.settingChanged(shard, "two_finger_swipe_left", "event")
            context.settingChanged(shard, "two_finger_swipe_right", "event")
            assertEquals("it stops asking for the view", setOf(PanelEventKind.GESTURES), context.panel.listening)
        }
    }

    @Test fun `two quick flips are two steps, though the dashboard hasn't shown the first yet`() {
        context.runShard(GesturesShard()) { shard ->
            context.settingChanged(shard, "two_finger_swipe_left", "next")
            context.settingChanged(shard, Choices.VIEWS, listOf("/lovelace/a", "/lovelace/b", "/lovelace/c", "/lovelace/d"))
            context.viewChanged(shard, "/lovelace/a")
            context.gestureMade(shard, left)
            context.gestureMade(shard, left)
            context.viewChanged(shard, "/lovelace/b") // on its way to c
            context.gestureMade(shard, left)
            assertEquals(listOf("/lovelace/b", "/lovelace/c", "/lovelace/d"), context.panel.views)
            context.viewChanged(shard, "/lovelace/a") // the person's own tap
            context.gestureMade(shard, left)
            assertEquals("/lovelace/b", context.panel.views.last())
        }
    }

    @Test fun `quick flips go on past a dashboard that opens a view of its own`() {
        for (reports in listOf(listOf("/hall/0"), listOf("/hall", "/hall/0"))) context.runShard(GesturesShard()) { shard ->
            context.settingChanged(shard, "two_finger_swipe_left", "next")
            context.settingChanged(shard, Choices.VIEWS, listOf("/lovelace", "/hall", "/media", "/cams"))
            context.viewChanged(shard, "/lovelace/0")
            context.panel.views.clear()
            context.gestureMade(shard, left)
            context.gestureMade(shard, left)
            reports.forEach { context.viewChanged(shard, it) } // on its way to /media
            context.gestureMade(shard, left)
            assertEquals("$reports", listOf("/hall", "/media", "/cams"), context.panel.views)
        }
    }

    @Test fun `a gesture starts Assist or keeps the screen on`() {
        context.runShard(GesturesShard()) { shard ->
            context.settingChanged(shard, "two_finger_hold", "assist")
            context.settingChanged(shard, "bottom_left_hold", "awake")
            context.gestureMade(shard, TouchGesture.FingerHold(2))
            context.gestureMade(shard, TouchGesture.CornerHold(ScreenCorner.BOTTOM_LEFT))
            assertEquals(1, context.panel.voiceTurns)
            assertTrue(context.panel.keepsScreenOn)
            assertNull(context.status.current)
            context.panel.allowed = false
            for (gesture in listOf(TouchGesture.FingerHold(2), TouchGesture.CornerHold(ScreenCorner.BOTTOM_LEFT))) {
                context.status.clear()
                context.gestureMade(shard, gesture)
                assertEquals("it says so when the panel can't", ShardStatus.State.PROBLEM, context.status.current?.state)
            }
        }
    }

    @Test fun `the corner sequence is the owner's order, after a stray tap too`() {
        context.runShard(GesturesShard()) { shard ->
            assertFalse(Gestures.SEQUENCE in rows())
            context.settingChanged(shard, Choices.SEQUENCE_ON, true)
            context.settingChanged(shard, Gestures.SEQUENCE, "view")
            context.settingChanged(shard, Choices.viewKey(Gestures.SEQUENCE), "/hidden/0")
            context.settingChanged(shard, Choices.cornerKey(0), "bottom_left")
            val order = listOf(ScreenCorner.BOTTOM_LEFT, ScreenCorner.BOTTOM_RIGHT, ScreenCorner.TOP_RIGHT, ScreenCorner.BOTTOM_LEFT)
            for (n in 2..3) context.gestureMade(shard, TouchGesture.CornerSequence(order.take(n)))
            assertTrue(context.panel.views.isEmpty())
            context.gestureMade(shard, TouchGesture.CornerSequence(listOf(ScreenCorner.TOP_RIGHT) + order))
            assertEquals(listOf("/hidden/0"), context.panel.views)
            assertEquals(listOf(Gestures.SEQUENCE), events())
        }
    }

    @Test fun `no corner of the sequence repeats the one before`() {
        context.runShard(GesturesShard()) { shard ->
            context.settingChanged(shard, Choices.SEQUENCE_ON, true)
            // The second corner was bottom right: it gives way.
            context.settingChanged(shard, Choices.cornerKey(0), "bottom_right")
            val rows = context.settings.current.filterIsInstance<Setting.Choice>().filter { it.key.startsWith("corner_") && it.key != Gestures.SEQUENCE }
            assertEquals(4, rows.size)
            val saved = rows.map { context.prefs.getString(it.key, null) }
            rows.forEachIndexed { n, row -> assertTrue("${row.key} shows one it offers", row.options.any { it.value == saved[n] }) }
            saved.zipWithNext { a, b -> assertFalse("$saved", a == b) }
            assertEquals("bottom_right", saved.first())
        }
    }

    @Test fun `gestures the touchscreen can't follow aren't offered`() {
        touch(PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_JAZZHAND, false)
        context.runShard(GesturesShard()) { assertTrue("two_finger_hold" in rows() && "three_finger_hold" !in rows()) }
        touch(PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_DISTINCT, false)
        FakeShardContext(app, id = "gestures").let { c ->
            c.runShard(GesturesShard()) { shard ->
                assertTrue((shard.entities().single() as EventEntity).eventTypes.none { "finger" in it })
                assertTrue(c.settings.current.filterIsInstance<Setting.Choice>().none { "finger" in it.key })
            }
        }
    }

    @Test @Config(qualifiers = "notouch") fun `a panel without a touchscreen says so and listens for nothing`() {
        context.runShard(GesturesShard()) { shard ->
            assertTrue(shard.entities().isEmpty())
            assertTrue(context.panel.listening.isEmpty())
            assertTrue(context.settings.current.single() is Setting.Note)
        }
    }

    @Test fun `the views to flip through are asked for right under the gesture that needs them, once`() {
        context.runShard(GesturesShard()) { shard ->
            fun at(key: String) = context.settings.current.indexOfFirst { it is Setting.Choice && it.key == key }
            context.settingChanged(shard, "bottom_right_double_tap", "next")
            assertEquals(Choices.VIEWS, (context.settings.current[at("bottom_right_double_tap") + 1] as Setting.TextList).key)
            context.settingChanged(shard, "two_finger_swipe_left", "previous")
            assertEquals(1, context.settings.current.count { it is Setting.TextList })
            assertTrue(context.settings.current[at("two_finger_swipe_left") + 1] is Setting.TextList)
        }
    }

    @Test fun `what a gesture asks for stands right under it, top left's too`() {
        context.runShard(GesturesShard()) { shard ->
            context.settingChanged(shard, "top_left_hold", "view")
            val rows = context.settings.current
            val at = rows.indexOfFirst { it is Setting.Choice && it.key == "top_left_hold" }
            assertEquals(Choices.viewKey("top_left_hold"), (rows[at + 1] as Setting.Text).key)
            assertEquals("gestures.topLeft", (rows[at + 2] as Setting.Note).text)
        }
    }

    @Test fun `a gesture that can't do its thing says why on the screen and on its page, until one works`() {
        context.runShard(GesturesShard()) { shard ->
            fun notes() = context.settings.current.filterIsInstance<Setting.Note>().map { it.text }
            context.settingChanged(shard, "two_finger_swipe_left", "next")
            context.gestureMade(shard, left)
            val card = context.overlays.current!!
            assertEquals("gestures.name.two_finger_swipe_left", card.title)
            assertEquals("gestures.noViews", card.message)
            assertFalse("it goes by itself, and wakes nothing", card.options.urgent || card.options.wakeScreen)
            assertTrue("gestures.noViews" in notes())
            context.settingChanged(shard, Choices.VIEWS, listOf("/lovelace/a", "/lovelace/b"))
            assertFalse("settled", "gestures.noViews" in notes())
            assertNull("the card goes with it", context.overlays.current)
            assertNull("and the status", context.status.current)
            // A problem, and then a gesture that works.
            context.panel.allowed = false
            context.gestureMade(shard, left)
            assertTrue(context.overlays.current != null && context.status.current != null)
            context.panel.allowed = true
            context.gestureMade(shard, left)
            assertNull(context.overlays.current)
            assertNull(context.status.current)
            // Not in the old language either.
            context.panel.allowed = false
            context.gestureMade(shard, left)
            context.languageChanged(shard, "de")
            assertNull(context.overlays.current)
            assertNull(context.status.current)
            context.panel.allowed = true
            val cards = context.overlays.shown.size
            context.gestureMade(shard, left)
            context.gestureMade(shard, TouchGesture.FingerHold(2))
            assertEquals("nothing to say, nor for one that only tells Home Assistant", cards, context.overlays.shown.size)
        }
    }

    @Test fun `the settings speak the panel's language`() {
        context.runShard(GesturesShard()) { shard ->
            context.words.messages["gestures.intro"] = "Hallo"
            context.languageChanged(shard, "de")
            assertEquals("Hallo", (context.settings.current.first() as Setting.Note).text)
        }
    }
}
