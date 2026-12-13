/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.i18n.Language
import dev.glassworks.shard.OverlayOptions
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardOverlaysTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val layer = FrameLayout(app)
    private var quiet = false
    private var wakes = 0
    private val manager = ShardOverlays().apply { attach(layer, { quiet }, { wakes++ }) }
    private val host = manager.Host("hello", "Hello") { it() }
    private val loop get() = shadowOf(Looper.getMainLooper())
    private val urgent = OverlayOptions(urgent = true, wakeScreen = true)

    @After fun stop() {
        manager.detach(layer)
        loop.idle()
        Language.reset()
    }

    @Test fun quietHoldsOrdinaryOverlaysWithoutWakingAndUrgentOnesStillShow() {
        quiet = true
        val other = manager.Host("call", "Call") { it() }
        val greeting = host.showText("Title", "Message", OverlayOptions(5_000, wakeScreen = true))
        assertFalse(greeting.isShowing)
        assertEquals(0, wakes)
        val call = other.show(FrameLayout(app), urgent)
        assertTrue(call.isShowing)
        assertEquals(1, wakes)
        quiet = false
        loop.idleFor(1, TimeUnit.SECONDS)
        assertTrue(greeting.isShowing)
        assertEquals(2, wakes)
        quiet = true
        loop.idleFor(4, TimeUnit.SECONDS)
        quiet = false
        loop.idleFor(1, TimeUnit.SECONDS)
        assertFalse(greeting.isShowing)
        assertTrue(call.isShowing)
        assertEquals(1, layer.childCount)
    }

    @Test fun eachShardHasItsOwnRollingLimitIncludingUrgentRequests() {
        repeat(6) { assertTrue(host.show(View(app), if (it % 2 == 0) urgent else OverlayOptions(500)).isShowing) }
        assertEquals(1, layer.childCount)
        var refused = 0
        assertFalse(host.show(View(app), OverlayOptions(urgent = true) { refused++ }).isShowing)
        loop.idle()
        assertEquals(1, refused)
        assertTrue(manager.Host("call", "Call") { it() }.show(View(app), urgent).isShowing)
        loop.idleFor(60, TimeUnit.SECONDS)
        assertTrue(host.show(View(app), urgent).isShowing)
    }

    @Test fun ordinaryOverlaysHaveABoundedDeadlineEvenAcrossUpdates() {
        assertThrows(IllegalArgumentException::class.java) { OverlayOptions() }
        assertThrows(IllegalArgumentException::class.java) { OverlayOptions(0) }
        val first = FrameLayout(app)
        val overlay = host.show(first, OverlayOptions(Long.MAX_VALUE))
        loop.idleFor(299, TimeUnit.SECONDS)
        assertTrue(overlay.isShowing)
        overlay.update(View(app), urgent)
        assertNull(first.parent)
        loop.idleFor(1, TimeUnit.SECONDS)
        assertFalse(overlay.isShowing)
    }

    @Test fun thePanelOwnsTheNameAndCloseEvenForCustomContent() {
        Language.setProfile("de")
        var closed = 0
        val first = host.show(View(app), OverlayOptions(1_000) { closed++ })
        val second = host.show(FrameLayout(app), OverlayOptions(urgent = true) { closed++ })
        first.dismiss()
        assertFalse(first.isShowing)
        fun texts(v: View): List<TextView> = when (v) {
            is TextView -> listOf(v)
            is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
            else -> emptyList()
        }
        val labels = texts(layer)
        assertTrue(labels.any { it.text.toString() == "Hello" })
        labels.single { it.text.toString() == "Schließen" }.performClick()
        second.dismiss()
        loop.idle()
        assertEquals(2, closed)
        assertEquals(0, layer.childCount)
        host.stop()
        assertFalse(host.show(View(app), urgent).isShowing)
    }
}
