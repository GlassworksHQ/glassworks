/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.view.ViewGroup
import dev.glassworks.i18n.Language
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Use as an app instead" on setup's first step: the way back for whoever tapped "Wall panel" and meant the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupUseAsAppTest {
    @get:Rule val lightInPlace = LightInPlace()
    private val words = "Use as an app instead"
    private var may = true

    @Before fun ready() = Mockup.interFromSources()
    @After fun reset() = Language.setProfile(null)

    private fun model(online: Boolean = true, signedIn: Boolean = false, preview: Boolean = false) = SetupOverlay.Model(
        step = SetupFlow.WIFI, done = emptySet(), haUrl = null, haSource = "", panelIp = "192.0.2.10", signedIn = signedIn, preview = preview,
        wifi = if (online) WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Maple Street") else WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED),
        networks = if (online) null else Networks(listOf(WifiNetwork("Harbour", -48, true, "WPA2"), WifiNetwork("Lighthouse", -61, true, "WPA2"))),
    )

    private fun screen(w: Int, h: Int, m: SetupOverlay.Model, use: (() -> Unit)?): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.tablet(a), emptyList())
        s.onUseAsApp = use
        s.mayUseAsApp = { use != null && may }
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(m)
        Mockup.idle()
        Mockup.layout(s, w, h)
        return s
    }

    private fun on(w: Int, h: Int) {
        for (online in listOf(true, false)) {
            var used = 0
            val s = screen(w, h, model(online)) { used++ }
            if (Mockup.dir != null) Mockup.save("use-as-app-${w}x$h-${if (online) "online" else "offline"}", s, w, h)
            val link = SetupEyes.shown(s).single { it.text.toString() == words }
            assertTrue("$online: whole", SetupEyes.whole(s, link))
            SetupEyes.assertWhole("$online", s, w, h)
            SetupEyes.tap(s, words)
            assertEquals(1, used)
        }
        fun no(why: String, s: SetupOverlay) = assertFalse(why, words in SetupEyes.texts(s))
        no("a panel and nothing else", screen(w, h, model(), use = null))
        no("signed in", screen(w, h, model(signedIn = true)) {})
        val s = screen(w, h, model()) {}
        may = false
        s.render(model())
        no("somebody has set it up from a phone meanwhile", s)
        may = true
        no("a preview", screen(w, h, model(preview = true)) {})
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun tablet() = on(1280, 800)
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square() = on(480, 480)
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phone() = on(720, 1600)

    /** What Android is asked for once setup is over, on the dashboard: each with its reason, and the buttons always there. */
    private fun note(w: Int, h: Int) {
        val four = listOf(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.CAMERA, "android.permission.BLUETOOTH_SCAN", android.Manifest.permission.POST_NOTIFICATIONS)
        for ((language, letters) in listOf("en" to 1f, "de" to 1f, "de" to 1.3f, "de" to 2f)) for (many in listOf(1, 4)) {
            Language.setProfile(language)
            org.robolectric.RuntimeEnvironment.setFontScale(letters)
            val at = "$language $letters, $many"
            val a = Mockup.activity()
            val all = android.widget.FrameLayout(a).apply { setBackgroundColor(0xFF111111.toInt()) }
            val note = PermissionNote(a)
            all.addView(note, android.widget.FrameLayout.LayoutParams(-1, -1))
            a.setContentView(all)
            val asks = ArrayList<List<String>>()
            note.onAsk = { asks += it }
            note.show(four.take(many))
            Mockup.layout(all, w, h)
            if (Mockup.dir != null) Mockup.save("permissions-$many-${w}x$h-$language-$letters", all, w, h)
            val T = dev.glassworks.i18n.Catalog("onboarding")
            val reasons = PermissionNote.reasons(four.take(many))
            assertEquals(many, reasons.split('\n').size)
            for (t in SetupEyes.shown(all)) {
                assertTrue("$at: '${t.text}' fits", t.layout.height + t.paddingTop + t.paddingBottom <= t.height + 1)
                if (t.text.toString() != reasons) assertTrue("$at: '${t.text}' is on the screen", SetupEyes.whole(all, t))
            }
            // What doesn't fit is a scroll away.
            val scroll = SetupEyes.scroll(all)
            assertTrue("$at: room to read in", scroll.height >= minOf(scroll.getChildAt(0).height, (40 * a.resources.displayMetrics.density).toInt()))
            scroll.scrollTo(0, 10_000)
            assertEquals("$at: to the last line", scroll.getChildAt(0).height, scroll.scrollY + scroll.height)
            SetupEyes.tap(all, T("onboarding.continue"))
            assertEquals(listOf(four.take(many)), asks)
            note.show(emptyList())
            assertFalse(note.isShowing)
        }
        org.robolectric.RuntimeEnvironment.setFontScale(1f)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun theReasonsOnATablet() = note(1280, 800)
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun theReasonsOnASquare() = note(480, 480)
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun theReasonsOnAPhone() = note(720, 1600)
    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi") fun theReasonsOnALowScreen() = note(1280, 720)

    /** Only where the screen needs them for that is it what they're for. */
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun notificationsAreForWhatTheyDoHere() {
        val it = listOf(android.Manifest.permission.POST_NOTIFICATIONS)
        assertEquals("Notifications, so the screen can always turn on by itself.", PermissionNote.reasons(it, wakeNeedsNotifications = true))
        assertEquals("Notifications, for the one that opens this panel's settings.", PermissionNote.reasons(it))
    }
}
