/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.view.View
import android.widget.TextView
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.i18n.Language
import dev.glassworks.theme.Themes
import dev.glassworks.ui.OverlayLook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PocketSettingsTest {
    @After fun reset() {
        Language.reset()
        Dashboards.clear()
    }

    @Test fun selectedDashboardAndOpenPickerDistinguishTheTranslatedDefault() {
        val home = Home("home", "Home")
        Dashboards.report(listOf(Dashboard("dashboard-wall", "Standard")))
        for (language in listOf("de", "sv")) {
            Language.setProfile(language)
            var picked = ""
            val settings = PocketSettings(
                RuntimeEnvironment.getApplication(),
                PocketSettings.Now({ home }, { listOf(home) }, { "Standard" }, true, "1.3", false, false),
                OverlayLook(Themes.DEFAULT.palette),
                object : PocketSettings.Actions {
                    override fun openWith(option: String) { picked = option }
                    override fun back() {}
                    override fun drawWithVitro(on: Boolean) {}
                    override fun openHomeAssistantApp() {}
                    override fun useAsWallPanel() {}
                    override fun signOut() {}
                    override fun openHome(id: String) {}
                    override fun addHome() {}
                    override fun addresses() {}
                    override fun removeHome() {}
                },
            )
            fun labels() = ArrayList<View>().also {
                settings.findViewsWithText(it, "Standard", View.FIND_VIEWS_WITH_TEXT)
            }.filterIsInstance<TextView>()
            fun tap(label: TextView) {
                generateSequence<View>(label) { it.parent as? View }.first { it.isClickable }.performClick()
            }
            val selected = "Standard (dashboard-wall)"
            assertEquals(language, selected, labels().single().text.toString())
            tap(labels().single())
            assertEquals(language, listOf(selected, "Standard", selected), labels().map { it.text.toString() })
            tap(labels()[1])
            assertEquals("Default", picked)
        }
    }
}
