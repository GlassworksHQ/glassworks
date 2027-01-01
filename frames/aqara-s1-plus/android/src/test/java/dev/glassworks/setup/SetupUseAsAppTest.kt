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
        no("a preview", screen(w, h, model(preview = true)) {})
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun tablet() = on(1280, 800)
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square() = on(480, 480)
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phone() = on(720, 1600)

    /** What Android is asked for once setup is over, on the dashboard: each with its reason, and room for a finger. */
    private fun note(w: Int, h: Int) {
        for (language in listOf("en", "de")) {
            Language.setProfile(language)
            val a = Mockup.activity()
            val all = android.widget.FrameLayout(a).apply { setBackgroundColor(0xFF111111.toInt()) }
            val note = PermissionNote(a)
            all.addView(note, android.widget.FrameLayout.LayoutParams(-1, -1))
            a.setContentView(all)
            val asks = ArrayList<List<String>>()
            note.onAsk = { asks += it }
            val both = listOf(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.POST_NOTIFICATIONS)
            note.show(both)
            Mockup.layout(all, w, h)
            if (Mockup.dir != null) Mockup.save("permissions-${w}x$h-$language", all, w, h)
            for (t in SetupEyes.shown(all)) {
                assertTrue("$language: '${t.text}' is on the screen", SetupEyes.whole(all, t))
                assertTrue("$language: '${t.text}' fits", t.layout.height + t.paddingTop + t.paddingBottom <= t.height + 1)
            }
            val lines = PermissionNote.reasons(both).split('\n')
            assertEquals(2, lines.size)
            SetupEyes.tap(all, dev.glassworks.i18n.Catalog("onboarding")("onboarding.continue"))
            assertEquals(listOf(both), asks)
            note.show(emptyList())
            assertFalse(note.isShowing)
        }
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun theReasonsOnATablet() = note(1280, 800)
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun theReasonsOnASquare() = note(480, 480)
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun theReasonsOnAPhone() = note(720, 1600)
}
