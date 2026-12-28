/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.auth.HaAuth.Checked
import dev.glassworks.testing.RepoFiles
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The order on screen, including the controls available to TalkBack and keyboard users. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h900dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeAddressesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val load = Inter.load
    private val local = "http://homeassistant.local:8123"
    private val away = "https://harbour.example"
    private val backup = "https://backup.example"
    private var home = Home("harbour", address = HomeAddress(local, "manual"), alternatives = listOf(
        HomeRoute(Where.AWAY, HomeAddress(away, HomeFacts.SOURCE, checked = true)),
        manualRoute(Where.AWAY, backup, false),
    ))
    private val actions = object : HomeAddresses.Actions {
        override fun check(where: Where, urls: List<String>, done: (Checked) -> Unit): () -> Unit = error("unexpected check")
        override fun set(previous: HomeRoute?, route: HomeRoute): Boolean = error("unexpected edit")
        override fun signInThere(previous: HomeRoute?, route: HomeRoute) = error("unexpected sign-in")
        override fun heard() = true
        override fun inUse() = away
        override fun shift(route: HomeRoute, by: Int) { home = home.shift(route.url, by) }
        override fun forget(route: HomeRoute) { home = home.replaceRoute(route, null) }
        override fun restoreSuggestions() = Unit
        override fun mayBeHere(): HomeNetwork? = null
        override fun here(on: HomeNetwork) = false
        override fun vpn(home: Boolean) = Unit
        override fun back() = Unit
    }
    private val screen by lazy {
        Inter.load = { RepoFiles.inModule("src/main/res/font/inter.ttf").readBytes() }
        val look = OverlayLook(Themes.Palette(Glass.SKY, Glass.VIOLET, Glass.BG))
        HomeAddresses(app, look, { home }, actions)
    }

    @After fun restore() { Inter.load = load }

    private fun layout() {
        val display = app.resources.displayMetrics
        fun size(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        screen.measure(size(display.widthPixels), size(display.heightPixels))
        screen.layout(0, 0, screen.measuredWidth, screen.measuredHeight)
    }

    private fun views(v: View = screen): List<View> =
        listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun text(words: String) = views().filterIsInstance<TextView>().single { it.text.toString() == words }

    private fun screenshot(name: String) {
        val dir = System.getProperty("s1.mockupDir") ?: return
        val image = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
        screen.draw(Canvas(image))
        File(dir, "pocket-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    @Test fun priorityAndCurrentConnectionAreIndependent() {
        layout()
        screenshot("order")
        fun button(label: String) = views().single { it.contentDescription == label }
        fun displayed() = views().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.startsWith("http") }
        assertEquals(listOf(local, away, backup), displayed())
        assertEquals(text(away).parent, text("In use").parent)
        assertTrue(views().none { it.contentDescription == "Move $local up" || it.contentDescription == "Move $backup down" })
        assertTrue(button("Move $away up").performClick())
        layout()
        assertTrue(screen.reordered)
        assertEquals(listOf(away, local, backup), displayed())
        assertEquals(text(away).parent, text("In use").parent)
        assertEquals("Address 1 of 3", text("1").contentDescription)
        assertTrue(button("Move $local down").performClick())
        assertEquals(listOf(away, backup, local), displayed())
        assertEquals(local, home.base)
    }

    @Test fun anExistingOriginIsRejectedBeforeAnyRequests() {
        layout()
        text("Add an address").performClick()
        layout()
        screenshot("add")
        generateSequence<View>(text("Away from home")) { it.parent as? View }.first { it.isClickable }.performClick()
        views().filterIsInstance<EditText>().single().setText("$away/")
        text("Save").performClick()
        assertEquals(View.VISIBLE, text("This address is already on the list.").visibility)
        assertTrue(screen.back())
        assertFalse(screen.back())
        assertEquals(3, home.routes.size)
    }

    @Test @Config(qualifiers = "de-w320dp-h568dp-xhdpi") fun controlsAndNamesFitOnASmallPhoneWithLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        home = home.replaceRoute(null, manualRoute(Where.AWAY, "https://a-long-hostname-for-this-home.example:8443", false))
        layout()
        screenshot("order-large")
        val controls = views().filter { it.isClickable && it.contentDescription?.contains("http") == true }
        assertEquals(6, controls.size)
        val finger = 48 * app.resources.displayMetrics.density
        assertTrue(controls.all { it.isFocusable && it.width >= finger && it.height >= finger })
        for (route in home.routes) {
            val label = text(route.url)
            assertTrue(label.width > 0)
            assertEquals(route.url.length, label.layout.getLineEnd(label.lineCount - 1))
            assertTrue(label.layout.height <= label.height)
        }
    }
}
