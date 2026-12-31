/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import dev.glassworks.i18n.Language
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
 * Setup's radio pages in every state, on every panel, a phone and a tablet, in English and German. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*SetupRadioMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupRadioMockups {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun ready() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        Mockup.interFromSources()
    }

    @After fun language() = Language.setProfile(null)

    private fun save(on: RadioPages.Screen, language: String, page: RadioPages.Page, first: Boolean = false) =
        Mockup.save("radio-${on.w}x${on.h}-${on.dpi}-$language-${page.name.lowercase()}${if (first) "-first" else ""}", RadioPages.show(on, language, page, first = first), on.w, on.h)

    @Test fun radioErrors() {
        for (language in listOf("en", "de", "fr")) for (on in listOf(RadioPages.Screen(480, 480, 160), RadioPages.Screen(1440, 720, 240))) {
            save(on, language, RadioPages.Page.ERROR)
        }
    }

    @Test fun english() { for (on in RadioPages.SCREENS) for (page in RadioPages.Page.entries) save(on, "en", page) }
    @Test fun german() { for (on in RadioPages.SCREENS) for (page in RadioPages.Page.entries) save(on, "de", page) }
    @Test fun withLargeLetters() {
        for (on in RadioPages.SCREENS.filter { "${it.w}x${it.h}" in setOf("1440x720", "750x1334", "480x480") }) for (letters in listOf(1.15f, 1.3f, 2f)) for (page in listOf(RadioPages.Page.ZIGBEE, RadioPages.Page.ERROR))
            Mockup.save("letters-$letters-${on.w}x${on.h}-${on.dpi}-${page.name.lowercase()}", RadioPages.show(on, "en", page, letters = letters), on.w, on.h)
    }
    @Test fun asTheFirstPage() { for (on in RadioPages.SCREENS) save(on, "en", RadioPages.Page.ZIGBEE, first = true) }
}
