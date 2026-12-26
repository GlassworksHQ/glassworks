package dev.glassworks.setup

import android.app.Application
import android.view.ViewGroup
import dev.glassworks.frame.Frame
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A shard runs with the same access as Glassworks, and setup says so before it adds one (docs/principles.md): all of it is
 * on the screen with the button that adds, without a tap or a scroll, in every language and with letters twice their size.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShardsTrustTest {
    @get:Rule val lightInPlace = LightInPlace()
    @Before fun ready() = Mockup.interFromSources()
    @After fun reset() { RuntimeEnvironment.setFontScale(1f); Language.setProfile(null) }

    private val languages = listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")

    private fun said(w: Int, h: Int, frame: (android.content.Context) -> Frame = { TestFrames.tablet(it) }) {
        val wrong = ArrayList<String>()
        for (letters in listOf(1f, 1.3f, 2f)) for (l in languages) {
            RuntimeEnvironment.setFontScale(letters)
            Language.setProfile(l)
            val a = Mockup.activity()
            val shards = ShardsInSetup({ TestShards.BOTH }, { _, _ -> })
            val s = SetupOverlay(a, frame(a), emptyList(), listOf(ShardsStep(shards, { false }, {})), shards = shards)
            a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
            s.render(SetupOverlay.Model(step = ShardsStep.ID, done = setOf("wifi", "ha", "signin"), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Maple Street"),
                haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = "192.0.2.10", signedIn = true))
            Mockup.idle()
            Mockup.layout(s, w, h)
            val words = Catalog("settings")("settings.shards.trust")
            val go = SetupEyes.button(s, Catalog("onboarding")("onboarding.continue"))
            val line = SetupEyes.shown(s).firstOrNull { words in it.text }
            val at = "$l, letters x$letters, ${w}x$h"
            when {
                line == null -> wrong += "$at: not there: ${SetupEyes.texts(s)}"
                !SetupEyes.whole(s, line) -> wrong += "$at: only ${SetupEyes.seen(s, line)} of ${line.height}"
                !SetupEyes.whole(s, go) || !go.isEnabled -> wrong += "$at: the button isn't there with it"
            }
        }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun onTheS1() = said(1440, 720) { TestFrames.s1() }
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480() = said(480, 480)
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun tablet() = said(1280, 800)
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun upright() = said(800, 1280)
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phone() = said(720, 1600) { TestFrames.phone(it) }
}
