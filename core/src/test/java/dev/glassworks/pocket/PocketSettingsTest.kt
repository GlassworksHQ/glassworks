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

    /** The same for a list to pick from: its last choice was under the edge. */
    @Test fun whatCanBePickedComesIntoView() {
        val a = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val home = Home("home", "Home")
        val homes = (1..4).map { Home("home$it", "Home $it") }
        val none = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PocketSettings.Actions::class.java)) { _, _, _ -> null } as PocketSettings.Actions
        val settings = PocketSettings(a, PocketSettings.Now({ home }, { listOf(home) + homes }, { "Default" }, true, "1.3", false, false), OverlayLook(Themes.DEFAULT.palette), none)
        a.setContentView(settings, android.view.ViewGroup.LayoutParams(320, 340))
        fun settle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        settle()
        fun label(text: String) = ArrayList<View>().also { settings.findViewsWithText(it, text, View.FIND_VIEWS_WITH_TEXT) }.filterIsInstance<TextView>().first { it.text.toString() == text && it.isShown }
        generateSequence<View>(label("Home")) { it.parent as? View }.first { it.isClickable }.performClick()
        settle()
        val last = label("Home 4")
        val scroll = generateSequence<View>(last) { it.parent as? View }.filterIsInstance<android.widget.ScrollView>().first()
        repeat(20) { settle(); scroll.computeScroll() }
        val seen = android.graphics.Rect()
        assertEquals("scrolled ${scroll.scrollY} in ${scroll.height} of ${scroll.getChildAt(0).height}: $seen", last.height, if (last.getGlobalVisibleRect(seen)) seen.height() else 0)
    }

    /** "Remove this home" is the last row: what it opens was under the screen's edge, and nothing seemed to happen. */
    @Test fun whatARowOpensComesIntoView() {
        val a = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val home = Home("home", "Home")
        val none = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PocketSettings.Actions::class.java)) { _, _, _ -> null } as PocketSettings.Actions
        val settings = PocketSettings(a, PocketSettings.Now({ home }, { listOf(home) }, { "Default" }, true, "1.3", false, false), OverlayLook(Themes.DEFAULT.palette), none)
        a.setContentView(settings, android.view.ViewGroup.LayoutParams(320, 400)) // less than the window leaves under its title
        fun settle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        settle()
        fun label(text: String) = ArrayList<View>().also { settings.findViewsWithText(it, text, View.FIND_VIEWS_WITH_TEXT) }.filterIsInstance<TextView>().first { it.text.toString() == text && it.isShown }
        generateSequence<View>(label("Remove this home")) { it.parent as? View }.first { it.isClickable }.performClick()
        val scroll = generateSequence<View>(label("Remove this home")) { it.parent as? View }.filterIsInstance<android.widget.ScrollView>().first()
        repeat(20) { settle(); scroll.computeScroll() } // as each frame does
        val seen = android.graphics.Rect()
        val button = label("Remove")
        val shown = button.getGlobalVisibleRect(seen)
        assertEquals("its button (${button.height} px) is on the screen: $seen, scrolled ${scroll.scrollY} in ${scroll.height} of ${scroll.getChildAt(0).height}", button.height, if (shown) seen.height() else 0)
    }
}
