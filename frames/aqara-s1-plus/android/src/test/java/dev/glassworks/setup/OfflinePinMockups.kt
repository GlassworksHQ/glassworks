/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.net.WifiChange
import dev.glassworks.pane.LocalRelay
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.relays.OfflineRelayScreen
import dev.glassworks.relays.OfflineStatus
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.settings.MenuFixture
import dev.glassworks.settings.WifiSettings
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Before/after screenshots for #4426 (offline panel with a settings PIN) at 1440x720. Illustrative values only.
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*OfflinePinMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflinePinMockups {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun interFromSources() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        Mockup.interFromSources()
    }

    private val app = RuntimeEnvironment.getApplication()
    private val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)
    private val offer = HotspotStep.card(SetupHotspot.View.Off(null, null), HotspotPermission.Step.Ready, "http://192.0.2.1:8099/setup")
    private val done = setOf(SetupFlow.HA, SetupFlow.SIGNIN, SetupFlow.PANES)

    private class OfflineRadio : WifiChange.Radio {
        override fun block(): WifiChange.Block? = null
        override fun current(): WifiChange.Network? = null
        override fun on() = true
        override fun inRange(name: String) = false
        override fun boot(): String? = null
        override fun useSaved(to: WifiChange.Network, done: (WifiChange.Joined) -> Unit) {}
        override fun before(name: String) = WifiChange.Before()
        override fun settle(p: WifiChange.Pending, stays: Boolean) = true
        override fun nearby() = emptyList<String>()
        override fun join(name: String, password: String, done: (WifiChange.Joined) -> Unit) {}
        override fun cancel() {}
        override fun saved() = emptyList<String>()
        override fun forget(name: String) = WifiChange.Forgot.UNKNOWN
        override fun goBack(p: WifiChange.Pending, done: (Boolean) -> Unit) = done(false)
        override fun reaches(done: (Boolean) -> Unit) = done(false)
        override fun armHotspot() {}
    }

    private fun setupShot(name: String, closable: Boolean) {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.s1(), emptyList())
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.render(
            SetupOverlay.Model(
                step = SetupFlow.WIFI,
                done = done,
                wifi = offline,
                haUrl = "http://homeassistant.local:8123",
                haSource = "mdns",
                panelIp = null,
                signedIn = true,
                hotspot = offer,
                closable = closable,
            ),
        )
        Mockup.idle()
        Mockup.save(name, s)
    }

    @Test fun mockups() {
        // 1. Before: after 30 s offline, the panel popped up Wi-Fi setup to anyone standing in front of it.
        setupShot("offline-pin-01-before-setup", closable = false)

        // 2. After (no relays / started offline): neutral connecting screen with no button or setup hint.
        run {
            val a = Mockup.activity()
            val o = LoadingOverlay(a)
            a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
            o.show(LoadingOverlay.State.Connecting(OfflineText.CONNECTING_TITLE, OfflineText.CONNECTING_DETAIL, host = false))
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            o.previewPhase(0.3f)
            Mockup.idle()
            Mockup.save("offline-pin-02-after-reconnecting", o)
        }

        // 3. After (S1 Plus with relays): local relays stay usable with neutral status and no "Set up Wi-Fi" button.
        run {
            val a = Mockup.activity()
            val root = FrameLayout(a)
            val loading = LoadingOverlay(a).apply {
                show(LoadingOverlay.State.Connecting(OfflineText.CONNECTING_TITLE, OfflineText.CONNECTING_DETAIL, host = false))
                previewBoot(LoadingOverlay.BOOT_END_MS)
            }
            root.addView(loading, FrameLayout.LayoutParams(-1, -1))
            val status = OfflineStatus()
            val screen = OfflineRelayScreen(a, { 0L }, { status }) { _, _, done -> done(true) }
            root.addView(screen, FrameLayout.LayoutParams(-1, -1))
            a.setContentView(root)
            val names = listOf("Kitchen", "Hallway", "Porch")
            val states = booleanArrayOf(true, false, false)
            screen.show(true, (1..3).map { n -> LocalRelay(n, { states[n - 1] }, {}, { names[n - 1] }) })
            Mockup.idle()
            Mockup.layout(root)
            Mockup.save("offline-pin-03-after-relays", root)
        }

        // 4. After entering the PIN: Settings -> Network shows "Set up Wi-Fi" while offline.
        run {
            KioskPrefs(app).urlSetting = "http://homeassistant.local:8123/lovelace/panel"
            val change = WifiChange(
                OfflineRadio(),
                object : WifiChange.Store {
                    override fun load(): WifiChange.Pending? = null
                    override fun choice(): WifiChange.Choice? = null
                    override fun choose(c: WifiChange.Choice?) = true
                    override fun save(p: WifiChange.Pending?) = true
                },
                clock = { 0L },
                schedule = { _, _ -> {} },
            )
            val model = MenuFixture.model(
                app,
                radioDefinition(app, FixedReadout(null, running = false)),
                wifi = WifiSettings.items(change, connected = { false }, setup = {}),
            )
            val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
            o.show(model)
            o.previewSection(CoreSettings.NETWORK)
            Mockup.idle()
            Mockup.layout(o)
            Mockup.save("offline-pin-04-after-network-settings", o)
        }

        // 5. After tapping Open: Wi-Fi setup opens on demand with Close to re-lock it.
        setupShot("offline-pin-05-after-wifi-setup-unlocked", closable = true)
    }
}
