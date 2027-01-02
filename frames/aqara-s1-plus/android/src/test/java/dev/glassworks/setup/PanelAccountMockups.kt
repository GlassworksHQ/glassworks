/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.view.ViewGroup
import dev.glassworks.auth.PanelAccountCoordinator
import dev.glassworks.frame.Frame
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders real screenshots of [SetupFlow.ACCOUNT] / [PanelAccountScene] at S1 (1440x720) and
 * 480x480 (English + German) for visual comparison beside the approved mockups.
 * Run with `-Ps1MockupDir=<dir>`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelAccountMockups {
    @get:Rule val lightInPlace = LightInPlace()
    private val T = Catalog("onboarding")

    @Before
    fun ready() {
        assumeTrue("set -Ps1MockupDir=<dir>", Mockup.dir != null)
        Mockup.interFromSources()
    }

    @After
    fun resetLanguage() = Language.setProfile(null)

    private fun drawAll(w: Int, h: Int, prefix: String, lang: String?, frame: (Context) -> Frame) {
        Language.setProfile(lang)
        val a = Mockup.activity()
        val s = SetupOverlay(a, frame(a))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        SetupEyes.stage(s).inPlace = true
        val name = T("onboarding.account.default_name")
        fun save(tag: String, state: PanelAccountCoordinator.UiState) {
            s.render(SetupOverlay.Model(
                step = SetupFlow.ACCOUNT,
                done = setOf(SetupFlow.WIFI, SetupFlow.SIGNIN, SetupFlow.HA),
                wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Maple Street"),
                haUrl = "http://homeassistant.local:8123",
                haSource = "mdns",
                panelIp = "192.0.2.10",
                signedIn = true,
                homeChosen = true,
                account = state,
            ))
            Mockup.idle()
            Mockup.layout(s, w, h)
            Mockup.save("$prefix-$tag", s, w, h)
        }
        save("1-choice", PanelAccountCoordinator.UiState.Offer(false, null))
        SetupEyes.tap(s, T("onboarding.more"))
        Mockup.idle()
        Mockup.layout(s, w, h)
        Mockup.save("$prefix-1-choice-more", s, w, h)
        s.back()
        Mockup.idle()
        save("2-working", PanelAccountCoordinator.UiState.Working)
        save("3-done", PanelAccountCoordinator.UiState.Done(name))
        save("4-failed", PanelAccountCoordinator.UiState.FailedClean)
        save("4b-leftover-uncertain", PanelAccountCoordinator.UiState.FailedLeftover(name, maybeOtherPanel = true))
        save("4c-superseded-uncertain", PanelAccountCoordinator.UiState.SupersededLeftover(name, maybeOtherPanel = true))
        save("5-not-ended", PanelAccountCoordinator.UiState.RevokeUnconfirmed(name))
        save("5b-not-ended-uncertain", PanelAccountCoordinator.UiState.RevokeUnconfirmed(name, switchConfirmed = false))
        save("6-admin-dash", PanelAccountCoordinator.UiState.Offer(true, "Admin"))
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun s1() = drawAll(1440, 720, "real-s1", null) { TestFrames.s1() }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun s1De() = drawAll(1440, 720, "real-s1-de", "de") { TestFrames.s1() }

    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi")
    fun squareEn() = drawAll(480, 480, "real-480-en", null) { TestFrames.tablet(it) }

    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi")
    fun squareDe() = drawAll(480, 480, "real-480-de", "de") { TestFrames.tablet(it) }
}
