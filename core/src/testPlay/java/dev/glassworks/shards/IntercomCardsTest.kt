/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.OpenDecoders
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.PanelVolume
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.Words
import dev.glassworks.shard.intercom.CallVolume
import dev.glassworks.shard.intercom.IntercomCards
import dev.glassworks.shard.intercom.OverlayCallScreen
import dev.glassworks.shard.intercom.Pairing
import dev.glassworks.shard.intercom.PairingCards
import dev.glassworks.testing.FreshFrames
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy
import java.time.Duration

/**
 * The Intercom's cards in Core's own overlays, as on a panel: only a person ends, declines or answers a call, whatever the
 * panel does to its card. Here and not with the shard, whose tests only have a stand-in for the overlays; the Play build
 * has the shard compiled in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class IntercomCardsTest {
    @get:Rule val frames = FreshFrames()

    /** Back reaches the overlays as in MainActivity. */
    class Panel : Activity() {
        var back: () -> Unit = {}
        @Deprecated("Deprecated in Java") override fun onBackPressed() = back()
    }

    private var wakes = 0
    private val controller = Robolectric.buildActivity(Panel::class.java).setup()
    private val activity = controller.get()
    private var layer = FrameLayout(activity).also(activity::setContentView)
    private val overlays = ShardOverlays().apply { attach(layer, { false }, { wakes++ }) }
    private val host = overlays.Host("intercom", "Intercom") { it() }

    private val words = object : Words {
        override val language = "en"
        override fun invoke(key: String, vararg args: Pair<String, Any?>) = key
    }
    private val level = object : PanelVolume {
        override val level = 0.6f
        override fun set(level: Float) {}
        override fun stepUp() {}
        override fun stepDown() {}
    }
    /** Only what the cards use. */
    private val context = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ShardContext::class.java)) { _, method, _ ->
        when (method.name) {
            "getOverlays" -> host
            "getWords" -> words
            "getAppContext" -> RuntimeEnvironment.getApplication()
            "getTheme" -> PanelShardTheme(RuntimeEnvironment.getApplication())
            else -> error("the cards asked for ${method.name}")
        }
    } as ShardContext

    private val cards = IntercomCards({ host })
    /** How many times a person closed a call's card, and what its buttons asked. */
    private var closed = 0
    private var commands = 0
    private val screen = OverlayCallScreen(context, cards, { commands++ }, { error("no calls here") }, CallVolume(level, apply = {}), { closed++ })
    private val pairing = PairingCards(context, cards) {}

    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun text(t: String) = all(layer).filterIsInstance<TextView>().firstOrNull { it.text.toString() == t }

    private fun ringing(caller: String = "Front door") {
        assertTrue("its card is up", overlays.urgentShowing())
        assertNotNull(text("intercom.decline"))
        assertNotNull(text(caller))
        assertEquals("nobody ended it", 0, closed + commands)
    }

    private fun press(key: Int) {
        keyDown(key)
        idle()
    }

    /** A key as the window gets it. ViewRootImpl opens each one to those who listen for it first, which nothing does for an activity alone. */
    private fun keyDown(key: Int) {
        val keys = ReflectionHelpers.getField<Any>(activity.window.decorView.parent, "mUnhandledKeyManager")
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), action, key, 0)
            for (step in listOf("preDispatch", "preViewDispatch")) ReflectionHelpers.callInstanceMethod<Any?>(keys, step, ReflectionHelpers.ClassParameter.from(KeyEvent::class.java, event))
            activity.dispatchKeyEvent(event)
        }
    }

    init { activity.back = { overlays.back() } }

    @After fun stop() {
        screen.dismiss(); idle(1_000)
        overlays.detach(layer)
        controller.pause().stop().destroy()
        idle()
        OpenDecoders.forgetForTests()
    }

    private fun everythingAboutPairing() {
        pairing.confirmThere("Kitchen", "123456"); idle()
        pairing.askHere("Kitchen", "123456"); idle()
        for (outcome in Pairing.Outcome.entries) { pairing.done("Kitchen", outcome); idle() }
    }

    @Test fun `nothing about pairing touches a call, ringing, placed or on`() {
        screen.incoming("Front door", camera = false); idle()
        everythingAboutPairing()
        ringing()
        screen.dismiss(); idle(1_000)
        screen.calling("Kitchen", camera = false); idle()
        everythingAboutPairing()
        assertTrue(overlays.urgentShowing() && text("intercom.calling.title") != null)
        screen.inCall("Kitchen", SystemClock.elapsedRealtime(), false, null, null, null); idle()
        everythingAboutPairing()
        assertTrue(overlays.urgentShowing() && text("intercom.in_call") != null)
        assertEquals(0, closed + commands)
    }

    @Test fun `a pairing card makes way for a call, and its end says nothing about the call`() {
        pairing.askHere("Kitchen", "123456"); idle()
        assertNotNull(text("intercom.pair.confirm"))
        screen.incoming("Front door", camera = false); idle()
        assertNull(text("intercom.pair.confirm"))
        ringing()
        // The pairing's own time runs out.
        idle(Pairing.EXPIRES_MS + 1_000)
        ringing()
    }

    @Test fun `a call refused for too many cards rings on, and its card comes as soon as the panel takes it`() {
        repeat(6) { host.showText("Something", "else", OverlayOptions(timeoutMs = 1_000)) }
        idle()
        screen.incoming("Front door", camera = false); idle()
        assertFalse("the panel took six", overlays.urgentShowing())
        idle(30_000)
        assertEquals("unseen isn't declined", 0, closed + commands)
        assertEquals(0, wakes)
        idle(31_000)
        ringing()
        assertEquals("seen for the first time", 1, wakes)
        // While it waited the call went on: what's shown is what's true now.
        screen.dismiss(); idle(1_000)
        repeat(6) { host.showText("Something", "else", OverlayOptions(timeoutMs = 1_000)) }
        screen.incoming("Front door", camera = false); idle()
        screen.incoming("Back door", camera = false); idle(61_000)
        ringing("Back door")
        assertNull(text("Front door"))
    }

    @Test fun `a call that ended while its card waited never shows`() {
        repeat(6) { host.showText("Something", "else", OverlayOptions(timeoutMs = 1_000)) }
        screen.incoming("Front door", camera = false); idle()
        screen.dismiss()
        idle(120_000)
        assertFalse(overlays.urgentShowing())
        assertEquals(0, closed)
    }

    @Test fun `pairing and calls that failed leave the next call its card`() {
        pairing.confirmThere("Kitchen", "123456"); idle()
        pairing.done("Kitchen", Pairing.Outcome.PAIRED); idle()
        repeat(2) {
            screen.calling("Kitchen", camera = false); idle()
            screen.failed("Kitchen", "Kitchen didn't answer."); idle()
        }
        screen.incoming("Front door", camera = false); idle()
        ringing()
    }

    @Test fun `news nobody asked for waits sooner than a failure does`() {
        screen.incoming("Front door", camera = false); idle()
        screen.ended("Front door", "ended one"); idle()
        assertNotNull("one call's end has room", text("ended one"))
        screen.incoming("Front door", camera = false); idle()
        screen.ended("Front door", "ended two"); idle()
        assertNull("the second's in the same minute doesn't", text("ended two"))
        screen.calling("Kitchen", camera = false); idle()
        screen.failed("Kitchen", "failed"); idle()
        assertNotNull(text("failed"))
    }

    @Test fun `another card in its place, or a new activity, brings the call's card back`() {
        screen.incoming("Front door", camera = false); idle()
        host.showText("Something", "else", OverlayOptions(timeoutMs = 1_000)); idle()
        ringing()
        val old = layer
        overlays.detach(old)
        idle(3_000)
        assertEquals("the call goes on with no screen to show it on", 0, closed + commands)
        layer = FrameLayout(activity).also(activity::setContentView)
        overlays.attach(layer, { false }, { wakes++ })
        idle(1_100)
        ringing()
        assertEquals("it woke the screen when it first rang, and not again", 1, wakes)
    }

    @Test fun `Back closes the card, once, and only Back does`() {
        screen.incoming("Front door", camera = false); idle()
        press(KeyEvent.KEYCODE_VOLUME_UP)
        ringing()
        press(KeyEvent.KEYCODE_BACK)
        assertEquals(1, closed)
        assertFalse(overlays.urgentShowing())
        // The next call isn't the one that was closed.
        screen.incoming("Back door", camera = false); idle(1_000)
        assertEquals(1, closed)
        assertTrue(overlays.urgentShowing())
        // Taken down with no key pressed on it, by whatever it is: it's back.
        overlays.back(); idle()
        assertEquals(1, closed)
        assertTrue(overlays.urgentShowing())
    }

    @Test fun `a Back isn't forgotten when the call changes in the same moment`() {
        screen.incoming("Front door", camera = false); idle()
        // Home Assistant answered: the new card waits its turn while Back closes the one that's up.
        screen.inCall("Front door", SystemClock.elapsedRealtime(), false, null, null, null)
        keyDown(KeyEvent.KEYCODE_BACK)
        idle()
        assertEquals(1, closed)
        assertFalse(overlays.urgentShowing())
        idle(5_000)
        assertEquals("once, and nothing of it runs on", 1, closed)
        assertFalse(overlays.urgentShowing())
        // The next call is another.
        screen.incoming("Back door", camera = false); idle(1_000)
        assertTrue(overlays.urgentShowing())
        assertEquals(1, closed)
    }

    @Test fun `once the shard stops no card comes or tries to`() {
        repeat(6) { host.showText("Something", "else", OverlayOptions(timeoutMs = 1_000)) }
        idle(2_000)
        screen.incoming("Front door", camera = false); idle()
        cards.stop()
        // What its thread still says afterwards.
        screen.incoming("Front door", camera = false)
        screen.inCall("Front door", SystemClock.elapsedRealtime(), false, null, null, null)
        idle(120_000)
        assertFalse(overlays.urgentShowing())
        assertTrue("nothing waits", shadowOf(Looper.getMainLooper()).nextScheduledTaskTime.isZero)
        assertEquals(0, closed)
    }

    @Test fun `a Back that closed something else isn't about the call`() {
        screen.incoming("Front door", camera = false); idle()
        activity.back = {}
        press(KeyEvent.KEYCODE_BACK)
        host.showText("Something", "else", OverlayOptions(timeoutMs = 1_000)); idle()
        ringing()
    }

    @Test fun `its buttons ask, and take no card down themselves`() {
        screen.incoming("Front door", camera = false); idle()
        text("intercom.decline")!!.performClick(); idle()
        assertEquals(1, commands)
        assertEquals(0, closed)
    }
}
