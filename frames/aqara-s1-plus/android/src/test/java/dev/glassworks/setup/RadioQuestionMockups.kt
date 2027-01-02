/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.content.pm.ApplicationInfo
import android.view.View
import dev.glassworks.i18n.Language
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.SetupLight
import org.junit.After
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
 * Setup's question about the radio as it opens and with each choice picked, in the colors of an untouched Home Assistant
 * and of a made-up home. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*RadioQuestionMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RadioQuestionMockups {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun ready() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        Mockup.interFromSources()
    }

    @After fun reset() { Language.setProfile(null); SetupLight.now = SetupLight.BRAND }

    private val sizes = listOf(Triple(480, 480, 160), Triple(720, 720, 240), Triple(1280, 800, 160), Triple(1440, 720, 240), Triple(720, 1440, 240), Triple(750, 1334, 240))
        .map { (w, h, dpi) -> RadioPages.Screen(w, h, dpi) }
    private val homes = mapOf(
        "ha" to SetupLight.forHome("#03a9f4", "#ff9800", accentChosen = false),
        "home" to SetupLight.forHome("#fbbf6b", "#2dd4bf", accentChosen = true),
        "before-sign-in" to null,
    )

    private fun shoot(on: RadioPages.Screen, language: String, home: String, letters: Float = 1f, rtl: Boolean = false, states: List<Pair<Int?, String?>> = STATES) {
        val s = RadioPages.show(on, language, RadioPages.Page.QUESTION, letters = letters)
        if (rtl) s.layoutDirection = View.LAYOUT_DIRECTION_RTL
        s.greet(null, homes.getValue(home))
        for ((tile, half) in states) {
            if (tile != null) { SetupEyes.tiles(s)[tile].performClick(); Mockup.idle() }
            if (half != null && SetupEyes.can(s, half)) SetupEyes.tap(s, half)
            RadioPages.draw(s, on)
            val state = when (tile) { null -> "opens"; 0 -> "join"; else -> "connect" } + (half?.let { "-${it.lowercase()}" } ?: if (tile != null) "-waits" else "")
            Mockup.save("question-${on.w}x${on.h}-$language-$home-$state${if (letters != 1f) "-letters$letters" else ""}${if (rtl) "-rtl" else ""}", s, on.w, on.h)
        }
    }

    @Test fun english() { for (on in sizes) for (home in listOf("ha", "home")) shoot(on, "en", home) }
    @Test fun german() { for (on in sizes) for (home in listOf("ha", "home")) shoot(on, "de", home) }
    @Test fun others() {
        for (on in sizes) for (language in listOf("en", "de")) shoot(on, language, "ha", letters = 1.3f, states = listOf(1 to "Zigbee"))
        shoot(sizes[3], "en", "before-sign-in", states = listOf(1 to "Zigbee"))
        val info = RuntimeEnvironment.getApplication().applicationInfo
        info.flags = info.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        for (on in listOf(sizes[0], sizes[3])) shoot(on, "en", "ha", rtl = true, states = listOf(1 to "Zigbee"))
    }

    /** Only Zigbee to join; and a try that failed (these panels have no radio running). */
    @Test fun theRareOnes() {
        for (on in listOf(sizes[0], sizes[3])) for (language in listOf("en", "de")) {
            val alone = RadioPages.show(on, language, RadioPages.Page.QUESTION, known = dev.glassworks.auth.ThreadKnown.NONE)
            alone.greet(null, homes.getValue("ha"))
            SetupEyes.tiles(alone)[0].performClick()
            Mockup.idle()
            RadioPages.draw(alone, on)
            Mockup.save("rare-${on.w}x${on.h}-$language-one-to-join", alone, on.w, on.h)

            val failed = RadioPages.show(on, language, RadioPages.Page.QUESTION)
            failed.greet(null, homes.getValue("ha"))
            SetupEyes.tiles(failed)[1].performClick()
            Mockup.idle()
            SetupEyes.tap(failed, "Zigbee")
            SetupEyes.go(failed)!!.performClick()
            repeat(20) { Thread.sleep(20); Mockup.idle() }
            RadioPages.draw(failed, on)
            Mockup.save("rare-${on.w}x${on.h}-$language-failed", failed, on.w, on.h)
        }
    }

    private companion object { val STATES = listOf(null to null, 0 to null, 0 to "Thread", 1 to "Zigbee") }
}
