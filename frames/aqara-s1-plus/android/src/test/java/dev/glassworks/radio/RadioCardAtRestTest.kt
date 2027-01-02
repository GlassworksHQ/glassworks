/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.radio.ui.RadioFollowUp
import dev.glassworks.s1.PanePrefs
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.setup.SetupEyes
import dev.glassworks.setup.SetupOverlay
import dev.glassworks.setup.SetupPane
import dev.glassworks.setup.WifiSetupStatus
import dev.glassworks.ui.Mockup
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/** Setup binds the radio's follow-up card again every couple of seconds: with the same radio, nothing on it is drawn or laid out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class RadioCardAtRestTest {
    @get:Rule val light = LightInPlace()
    /** Counts what under it asks to be drawn or laid out. */
    private class Counter(context: Context) : FrameLayout(context) {
        var draws = 0
        var layouts = 0
        val by = ArrayList<String>()
        override fun onDescendantInvalidated(child: View, target: View) { draws++; by += "draw ${name(target)}"; super.onDescendantInvalidated(child, target) }
        @Deprecated("the software way") override fun invalidateChildInParent(location: IntArray?, dirty: android.graphics.Rect?): android.view.ViewParent? { draws++; by += "draw"; @Suppress("DEPRECATION") return super.invalidateChildInParent(location, dirty) }
        override fun requestLayout() { layouts++; super.requestLayout() }
        private fun name(v: View) = "${v.javaClass.simpleName} ${(v as? android.widget.TextView)?.text ?: ""}"
        fun reset() { draws = 0; layouts = 0; by.clear() }
    }

    private fun router(role: String) = RadioFollowUp.Facts(
        RadioMode.THREAD_ROUTER, "ok Thread router (repeater): $role on Example-Net", HelperFacts(true, 4), ZigbeeStack.AQARA,
        true, ThreadRouterState(true, role, "Example-Net"), "http://homeassistant.local:8123", "192.0.2.10",
    )

    private fun after(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    @Test fun aTickWithTheSameRadioDrawsNothing() {
        val a = Mockup.activity()
        val readout = FixedReadout(router("router"))
        val radio = radioDefinition(a, readout)
        PanePrefs(RuntimeEnvironment.getApplication()).radio.mode = RadioMode.THREAD_ROUTER.id
        radio.followUpOpen = true
        val s = SetupOverlay(a, TestFrames.s1(), listOf(SetupPane(radio.setupChoice, radio.setupSteps, "radio")))
        val c = Counter(a).apply { addView(s, ViewGroup.LayoutParams(-1, -1)) }
        a.setContentView(c, ViewGroup.LayoutParams(-1, -1))
        fun show() = s.render(SetupOverlay.Model(step = "radio", done = setOf("wifi", "ha", "signin", "panes"), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Maple Street"),
            haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = "192.0.2.10", signedIn = true))
        show()
        after(6_000)
        assertTrue(SetupEyes.texts(s).toString(), SetupEyes.sees(s, "Thread repeater is on") && SetupEyes.sees(s, "Example-Net"))
        fun still(what: String) = assertEquals("$what: ${c.by.groupingBy { it }.eachCount()}", 0 to 0, c.draws to c.layouts)
        c.reset()
        repeat(2) { s.tick(); after(2_000) }
        still("two ticks")
        show(); after(2_000)
        still("setup drawing its page again")
        readout.facts = router("child")
        s.tick(); after(500)
        assertTrue("a change shows: ${SetupEyes.texts(s)}", SetupEyes.texts(s).any { it.startsWith("Child") } && c.draws > 0)
        c.reset()
        s.tick(); after(2_000)
        still("and then it rests again")
    }
}
